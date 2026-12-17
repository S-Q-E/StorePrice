import { createClient } from "npm:@supabase/supabase-js@2.47.10";

/**
 * StorePrice employee administration.
 *
 * Only an active administrator can create an employee account or reset an
 * employee's password. Supabase Auth requires the service role for these
 * operations, so they cannot be performed by the Android client with the
 * publishable key. The caller's JWT is verified and the role/activity are
 * re-checked against public.profiles on every request.
 *
 * The new auth user gets an inactive `employee` profile from the database
 * trigger `handle_new_user`; activating it is a separate, audited RPC
 * (`admin_set_employee_active`). Password hashes never reach the app or logs.
 */

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
const PASSWORD_MIN_LENGTH = 6;
const PASSWORD_MAX_LENGTH = 72;
const MAX_DISPLAY_NAME_LENGTH = 100;
const MIN_PHONE_DIGITS = 8;
const MAX_PHONE_DIGITS = 15;

type AdminAction = "create" | "reset_password";

type ProfileRow = {
  id: string;
  display_name: string;
  role: string;
  is_active: boolean;
};

Deno.serve(async (request) => {
  if (request.method !== "POST") {
    return json({ error: "method_not_allowed" }, 405);
  }
  if (!SUPABASE_URL || !SERVICE_ROLE_KEY) {
    console.error("Supabase service configuration is missing");
    return json({ error: "server_error" }, 500);
  }

  const token = bearerToken(request.headers.get("Authorization"));
  if (!token) return json({ error: "unauthorized" }, 401);

  const admin = createClient(SUPABASE_URL, SERVICE_ROLE_KEY, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  const { data: userData, error: userError } = await admin.auth.getUser(token);
  if (userError || !userData?.user) {
    return json({ error: "unauthorized" }, 401);
  }
  const actor = userData.user;

  const { data: actorProfile, error: actorError } = await admin
    .from("profiles")
    .select("id, role, is_active")
    .eq("id", actor.id)
    .maybeSingle();
  if (actorError) {
    console.error("Could not read the administrator profile", actorError);
    return json({ error: "server_error" }, 500);
  }
  if (
    !actorProfile ||
    !actorProfile.is_active ||
    actorProfile.role !== "admin"
  ) {
    return json({ error: "forbidden" }, 403);
  }

  let body: Record<string, unknown>;
  try {
    body = await request.json() as Record<string, unknown>;
  } catch (_) {
    return json({ error: "invalid_request" }, 400);
  }

  const action = typeof body.action === "string"
    ? body.action as AdminAction
    : null;
  if (action === "create") {
    return await createEmployee(admin, actor.id, body);
  }
  if (action === "reset_password") {
    return await resetPassword(admin, actor.id, body);
  }
  return json({ error: "invalid_request" }, 400);
});

async function createEmployee(
  admin: ReturnType<typeof createClient>,
  actorId: string,
  body: Record<string, unknown>,
) {
  const displayName = typeof body.display_name === "string"
    ? body.display_name.replace(/\s+/g, " ").trim()
    : "";
  if (!displayName || displayName.length > MAX_DISPLAY_NAME_LENGTH) {
    return json({ error: "invalid_display_name" }, 400);
  }

  const phoneDigits = normalizePhone(body.phone);
  if (!phoneDigits) {
    return json({ error: "invalid_phone" }, 400);
  }

  const password = typeof body.password === "string" ? body.password : "";
  if (
    password.length < PASSWORD_MIN_LENGTH ||
    password.length > PASSWORD_MAX_LENGTH
  ) {
    return json({ error: "invalid_password" }, 400);
  }

  const { data: created, error: createError } = await admin.auth.admin
    .createUser({
      phone: phoneDigits,
      password,
      phone_confirm: true,
      user_metadata: { display_name: displayName },
    });
  if (createError || !created?.user) {
    const message = String(createError?.message ?? "").toLowerCase();
    if (
      message.includes("already") ||
      message.includes("registered") ||
      message.includes("exists") ||
      createError?.status === 422
    ) {
      return json({ error: "phone_exists" }, 409);
    }
    console.error("Could not create the employee auth user", createError);
    return json({ error: "server_error" }, 500);
  }

  const userId = created.user.id;
  const { data: profile, error: profileError } = await admin
    .from("profiles")
    .select("id, display_name, role, is_active")
    .eq("id", userId)
    .maybeSingle();
  if (profileError || !profile) {
    console.error("Employee profile was not created by the trigger", profileError);
    return json({ error: "server_error" }, 500);
  }

  const deviceId = typeof body.device_id === "string"
    ? body.device_id.slice(0, 128)
    : null;
  const { error: auditError } = await admin.from("audit_log").insert({
    product_id: null,
    user_id: actorId,
    action: "profile_update",
    device_id: deviceId,
    details: {
      target_user_id: userId,
      target_name: displayName,
      created: true,
      phone: phoneDigits,
      role: "employee",
      is_active: false,
    },
  });
  if (auditError) {
    console.error("Could not write the employee creation audit entry", auditError);
  }

  return json({
    user_id: userId,
    display_name: profile.display_name,
    role: profile.role,
    is_active: profile.is_active,
  }, 201);
}

async function resetPassword(
  admin: ReturnType<typeof createClient>,
  actorId: string,
  body: Record<string, unknown>,
) {
  const userId = typeof body.user_id === "string" ? body.user_id.trim() : "";
  if (!isUuid(userId)) return json({ error: "invalid_request" }, 400);

  const password = typeof body.password === "string" ? body.password : "";
  if (
    password.length < PASSWORD_MIN_LENGTH ||
    password.length > PASSWORD_MAX_LENGTH
  ) {
    return json({ error: "invalid_password" }, 400);
  }

  const { data: profile, error: profileError } = await admin
    .from("profiles")
    .select("id, display_name, role, is_active")
    .eq("id", userId)
    .maybeSingle();
  if (profileError) {
    console.error("Could not read the employee profile", profileError);
    return json({ error: "server_error" }, 500);
  }
  if (!profile) return json({ error: "not_found" }, 404);

  const { error: updateError } = await admin.auth.admin.updateUserById(userId, {
    password,
  });
  if (updateError) {
    console.error("Could not reset the employee password", updateError);
    return json({ error: "server_error" }, 500);
  }

  const deviceId = typeof body.device_id === "string"
    ? body.device_id.slice(0, 128)
    : null;
  const { error: auditError } = await admin.from("audit_log").insert({
    product_id: null,
    user_id: actorId,
    action: "profile_update",
    device_id: deviceId,
    details: {
      target_user_id: userId,
      target_name: profile.display_name,
      password_reset: true,
    },
  });
  if (auditError) {
    console.error("Could not write the password reset audit entry", auditError);
  }

  return json({ user_id: userId, password_reset: true }, 200);
}

function bearerToken(header: string | null): string | null {
  if (!header) return null;
  const match = header.match(/^Bearer\s+(.+)$/i);
  return match ? match[1].trim() : null;
}

function normalizePhone(value: unknown): string | null {
  if (typeof value !== "string") return null;
  let digits = value.replace(/\D/g, "");
  if (digits.length === 11 && digits.startsWith("8")) {
    digits = `7${digits.slice(1)}`;
  } else if (digits.length === 10) {
    digits = `7${digits}`;
  }
  if (digits.length < MIN_PHONE_DIGITS || digits.length > MAX_PHONE_DIGITS) {
    return null;
  }
  return digits;
}

function isUuid(value: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(
    value,
  );
}

function json(body: unknown, status: number): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}
