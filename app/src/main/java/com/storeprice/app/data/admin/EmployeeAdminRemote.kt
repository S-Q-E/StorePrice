package com.storeprice.app.data.admin

import android.util.Log
import com.storeprice.app.domain.admin.AdminActionResult
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Вызовы Edge Function для операций, которые требуют service role:
 * создание учётной записи Auth и сброс пароля. Android использует только
 * publishable key и JWT администратора; service role остаётся на сервере.
 */
internal interface EmployeeAdminRemote {
    suspend fun createEmployee(
        displayName: String,
        phone: String,
        password: String,
        deviceId: String?,
    ): AdminActionResult

    suspend fun resetPassword(
        userId: String,
        password: String,
        deviceId: String?,
    ): AdminActionResult
}

internal class HttpEmployeeAdminRemote(
    supabaseUrl: String,
    private val publishableKey: String,
    private val accessTokenProvider: () -> String?,
    private val endpoint: String = "admin-manage-employee",
) : EmployeeAdminRemote {

    private val functionUrl = "${supabaseUrl.trimEnd('/')}/functions/v1/$endpoint"

    override suspend fun createEmployee(
        displayName: String,
        phone: String,
        password: String,
        deviceId: String?,
    ): AdminActionResult = invoke(
        buildJsonObject {
            put("action", "create")
            put("display_name", displayName)
            put("phone", phone)
            put("password", password)
            deviceId?.takeIf { it.isNotBlank() }?.let { put("device_id", it) }
        },
    )

    override suspend fun resetPassword(
        userId: String,
        password: String,
        deviceId: String?,
    ): AdminActionResult = invoke(
        buildJsonObject {
            put("action", "reset_password")
            put("user_id", userId)
            put("password", password)
            deviceId?.takeIf { it.isNotBlank() }?.let { put("device_id", it) }
        },
    )

    private suspend fun invoke(body: JsonObject): AdminActionResult =
        withContext(Dispatchers.IO) {
            val token = accessTokenProvider() ?: return@withContext AdminActionResult.Unauthorized
            val connection = try {
                (URL(functionUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("apikey", publishableKey)
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: IOException) {
                Log.w(TAG, "Could not open the employee admin function connection", error)
                return@withContext AdminActionResult.NetworkUnavailable
            }

            try {
                connection.outputStream.use { stream ->
                    stream.write(body.toString().toByteArray(Charsets.UTF_8))
                }
                val code = connection.responseCode
                (if (code in 200..299) connection.inputStream else connection.errorStream)
                    ?.use { it.readBytes() }
                code.toAdminResult()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: IOException) {
                Log.w(TAG, "Employee admin function request failed", error)
                AdminActionResult.NetworkUnavailable
            } finally {
                connection.disconnect()
            }
        }

    private fun Int.toAdminResult(): AdminActionResult = when (this) {
        200, 201 -> AdminActionResult.Success()
        400 -> AdminActionResult.InvalidInput
        401 -> AdminActionResult.Unauthorized
        403 -> AdminActionResult.Forbidden
        404 -> AdminActionResult.NotFound
        409 -> AdminActionResult.PhoneExists
        in 500..599 -> AdminActionResult.ServerError
        else -> AdminActionResult.ServerError
    }

    private companion object {
        const val TAG = "EmployeeAdminRemote"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
