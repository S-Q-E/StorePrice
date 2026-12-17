package com.storeprice.app.data.repository

import android.util.Log
import com.storeprice.app.core.PhoneNumber
import com.storeprice.app.data.admin.EmployeeAdminRemote
import com.storeprice.app.domain.admin.AdminActionResult
import com.storeprice.app.domain.admin.AdminOverview
import com.storeprice.app.domain.admin.AdminOverviewResult
import com.storeprice.app.domain.admin.AuditEntry
import com.storeprice.app.domain.admin.EmployeeAccount
import com.storeprice.app.domain.model.EmployeeRole
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.time.OffsetDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Supabase-реализация управления сотрудниками.
 *
 * Список профилей и журнал аудита читаются через PostgREST с RLS; изменение
 * активности и роли — через серверные RPC. Создание пользователя Auth и сброс
 * пароля делегируются Edge Function, потому что требуют service role.
 */
internal class SupabaseEmployeeRepository(
    private val supabase: SupabaseClient,
    private val adminRemote: EmployeeAdminRemote?,
    private val deviceIdProvider: () -> String? = { null },
) : EmployeeRepository {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun loadOverview(): AdminOverviewResult = try {
        val employees = supabase.postgrest
            .from(TABLE_PROFILES)
            .select(
                Columns.list(
                    "id",
                    "display_name",
                    "role",
                    "is_active",
                    "created_at",
                ),
            ) {
                order("created_at", Order.ASCENDING)
            }
            .let { json.decodeFromString<List<EmployeeRow>>(it.data) }
            .map { it.toDomain() }

        val auditEntries = supabase.postgrest
            .from(TABLE_AUDIT_LOG)
            .select(
                Columns.list(
                    "id",
                    "action",
                    "user_id",
                    "created_at",
                    "details",
                ),
            ) {
                order("created_at", Order.DESCENDING)
                limit(AUDIT_LIMIT)
            }
            .let { json.decodeFromString<List<AuditRow>>(it.data) }
            .map { it.toDomain() }

        AdminOverviewResult.Success(AdminOverview(employees, auditEntries))
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: RestException) {
        error.toOverviewFailure()
    } catch (error: HttpRequestException) {
        Log.w(TAG, "Employee overview request failed", error)
        AdminOverviewResult.NetworkUnavailable
    } catch (error: HttpRequestTimeoutException) {
        Log.w(TAG, "Employee overview request timed out", error)
        AdminOverviewResult.NetworkUnavailable
    } catch (error: Exception) {
        Log.e(TAG, "Unexpected employee overview error", error)
        AdminOverviewResult.ServerError
    }

    override suspend fun setActive(userId: String, isActive: Boolean): AdminActionResult =
        callProfileRpc(
            function = RPC_SET_ACTIVE,
            parameters = buildAdminParameters {
                put("p_user_id", userId)
                put("p_is_active", isActive)
            },
        )

    override suspend fun setRole(userId: String, role: EmployeeRole): AdminActionResult =
        callProfileRpc(
            function = RPC_SET_ROLE,
            parameters = buildAdminParameters {
                put("p_user_id", userId)
                put("p_role", role.toRemoteRole())
            },
        )

    override suspend fun createEmployee(
        displayName: String,
        phone: String,
        password: String,
    ): AdminActionResult {
        val cleanName = displayName.trim().replace(Regex("\\s+"), " ")
        val normalizedPhone = PhoneNumber.normalize(phone)
        if (cleanName.isEmpty() || normalizedPhone == null || !isValidPassword(password)) {
            return AdminActionResult.InvalidInput
        }
        val remote = adminRemote ?: return AdminActionResult.ServerError
        return remote.createEmployee(
            displayName = cleanName,
            phone = normalizedPhone,
            password = password,
            deviceId = deviceIdProvider(),
        )
    }

    override suspend fun resetPassword(userId: String, password: String): AdminActionResult {
        if (userId.isBlank() || !isValidPassword(password)) {
            return AdminActionResult.InvalidInput
        }
        val remote = adminRemote ?: return AdminActionResult.ServerError
        return remote.resetPassword(
            userId = userId,
            password = password,
            deviceId = deviceIdProvider(),
        )
    }

    private suspend fun callProfileRpc(
        function: String,
        parameters: JsonObject,
    ): AdminActionResult = try {
        supabase.postgrest.rpc(function = function, parameters = parameters)
        AdminActionResult.Success()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: RestException) {
        error.toAdminResult()
    } catch (error: HttpRequestException) {
        Log.w(TAG, "Employee admin RPC failed", error)
        AdminActionResult.NetworkUnavailable
    } catch (error: HttpRequestTimeoutException) {
        Log.w(TAG, "Employee admin RPC timed out", error)
        AdminActionResult.NetworkUnavailable
    } catch (error: Exception) {
        Log.e(TAG, "Unexpected employee admin RPC failure", error)
        AdminActionResult.ServerError
    }

    private fun buildAdminParameters(
        block: JsonObjectBuilder.() -> Unit,
    ): JsonObject = buildJsonObject {
        block()
        deviceIdProvider()?.takeIf { it.isNotBlank() }?.let { put("p_device_id", it) }
    }

    private fun RestException.toOverviewFailure(): AdminOverviewResult = when {
        statusCode == 401 -> AdminOverviewResult.Unauthorized
        statusCode == 403 || text().contains("только администратор") ->
            AdminOverviewResult.Forbidden

        else -> AdminOverviewResult.ServerError
    }

    private fun RestException.toAdminResult(): AdminActionResult = when {
        statusCode == 401 -> AdminActionResult.Unauthorized
        statusCode == 403 || text().contains("только администратор") ->
            AdminActionResult.Forbidden

        statusCode == 404 || text().contains("не найден") || text().contains("no rows") ->
            AdminActionResult.NotFound

        text().contains("нельзя") -> AdminActionResult.InvalidInput
        else -> AdminActionResult.ServerError
    }

    private fun RestException.text(): String =
        listOfNotNull(error, description).joinToString(" ").lowercase(Locale.ROOT)

    private fun isValidPassword(password: String): Boolean =
        password.length in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH

    private fun EmployeeRole.toRemoteRole(): String = when (this) {
        EmployeeRole.ADMIN -> "admin"
        EmployeeRole.EMPLOYEE -> "employee"
    }

    @Serializable
    private data class EmployeeRow(
        val id: String,
        @SerialName("display_name") val displayName: String,
        val role: String,
        @SerialName("is_active") val isActive: Boolean,
        @SerialName("created_at") val createdAt: String? = null,
    ) {
        fun toDomain(): EmployeeAccount = EmployeeAccount(
            id = id,
            displayName = displayName,
            role = if (role == "admin") EmployeeRole.ADMIN else EmployeeRole.EMPLOYEE,
            isActive = isActive,
        )
    }

    @Serializable
    private data class AuditRow(
        val id: String,
        val action: String,
        @SerialName("user_id") val userId: String? = null,
        @SerialName("created_at") val createdAt: String,
        val details: JsonObject? = null,
    ) {
        fun toDomain(): AuditEntry = AuditEntry(
            id = id,
            action = action,
            actorId = userId,
            createdAt = parseTimestamp(createdAt),
            details = details?.mapValues { (_, value) ->
                (value as? JsonPrimitive)?.content ?: value.toString()
            }.orEmpty(),
        )
    }

    private companion object {
        const val TAG = "EmployeeRepository"
        const val TABLE_PROFILES = "profiles"
        const val TABLE_AUDIT_LOG = "audit_log"
        const val RPC_SET_ACTIVE = "admin_set_employee_active"
        const val RPC_SET_ROLE = "admin_set_employee_role"
        const val AUDIT_LIMIT = 40L
        const val MIN_PASSWORD_LENGTH = 6
        const val MAX_PASSWORD_LENGTH = 72

        fun parseTimestamp(value: String): Long =
            OffsetDateTime.parse(value).toInstant().toEpochMilli()
    }
}
