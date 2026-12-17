package com.storeprice.app.domain.admin

import com.storeprice.app.domain.model.EmployeeRole

/** Сотрудник в административном списке (без секретов и токенов). */
data class EmployeeAccount(
    val id: String,
    val displayName: String,
    val role: EmployeeRole,
    val isActive: Boolean,
)

/** Запись журнала аудита в объёме, необходимом для отображения. */
data class AuditEntry(
    val id: String,
    val action: String,
    val actorId: String?,
    val createdAt: Long,
    val details: Map<String, String>,
)

/** Данные экрана управления сотрудниками: список и последние действия. */
data class AdminOverview(
    val employees: List<EmployeeAccount>,
    val auditEntries: List<AuditEntry>,
)

/** Результат загрузки списка сотрудников и журнала действий. */
sealed interface AdminOverviewResult {
    data class Success(val overview: AdminOverview) : AdminOverviewResult
    data object Forbidden : AdminOverviewResult
    data object Unauthorized : AdminOverviewResult
    data object NetworkUnavailable : AdminOverviewResult
    data object ServerError : AdminOverviewResult
}

/** Результат административного действия с сотрудником. */
sealed interface AdminActionResult {
    data class Success(val createdUserId: String? = null) : AdminActionResult
    data object Forbidden : AdminActionResult
    data object Unauthorized : AdminActionResult
    data object NotFound : AdminActionResult
    data object PhoneExists : AdminActionResult
    data object InvalidInput : AdminActionResult
    data object NetworkUnavailable : AdminActionResult
    data object ServerError : AdminActionResult
}

/** Вид записи журнала для локализованной строки в UI. */
enum class AuditKind {
    PRODUCT_CREATED,
    PRODUCT_UPDATED,
    PRODUCT_PRICE_CHANGED,
    PRODUCT_DELETED,
    PRODUCT_RESTORED,
    PRODUCT_HARD_DELETED,
    EMPLOYEE_CREATED,
    EMPLOYEE_ACTIVATED,
    EMPLOYEE_DEACTIVATED,
    EMPLOYEE_ROLE_CHANGED,
    EMPLOYEE_PASSWORD_RESET,
    UNKNOWN,
}

/**
 * Готовая к показу запись аудита.
 *
 * [args] содержит значения для строкового ресурса; для смены роли второй
 * аргумент — роль `admin`/`employee` или готовая строка для [AuditKind.UNKNOWN].
 */
data class AuditItem(
    val id: String,
    val kind: AuditKind,
    val args: List<String>,
    val createdAt: Long,
)

/** Превращает серверные записи аудита в понятные элементы списка. */
object AuditMapper {

    fun map(
        entries: List<AuditEntry>,
        employees: List<EmployeeAccount>,
    ): List<AuditItem> {
        val namesById = employees.associate { it.id to it.displayName }
        return entries.map { entry -> mapEntry(entry, namesById) }
    }

    private fun mapEntry(
        entry: AuditEntry,
        namesById: Map<String, String>,
    ): AuditItem {
        val details = entry.details
        val item = when (entry.action) {
            "create" -> AuditItem(
                id = entry.id,
                kind = AuditKind.PRODUCT_CREATED,
                args = listOf(details["name"].orEmpty().ifBlank { "—" }),
                createdAt = entry.createdAt,
            )

            "update" -> {
                val name = details["new_name"] ?: details["old_name"] ?: "—"
                val oldPrice = details["old_price_kzt"]
                val newPrice = details["new_price_kzt"]
                if (oldPrice != null && newPrice != null && oldPrice != newPrice) {
                    AuditItem(
                        id = entry.id,
                        kind = AuditKind.PRODUCT_PRICE_CHANGED,
                        args = listOf(
                            name.ifBlank { "—" },
                            formatRawKzt(oldPrice),
                            formatRawKzt(newPrice),
                        ),
                        createdAt = entry.createdAt,
                    )
                } else {
                    AuditItem(
                        id = entry.id,
                        kind = AuditKind.PRODUCT_UPDATED,
                        args = listOf(name.ifBlank { "—" }),
                        createdAt = entry.createdAt,
                    )
                }
            }

            "delete" -> AuditItem(
                id = entry.id,
                kind = AuditKind.PRODUCT_DELETED,
                args = listOf(
                    (details["new_name"] ?: details["old_name"] ?: "—").ifBlank { "—" },
                ),
                createdAt = entry.createdAt,
            )

            "restore" -> AuditItem(
                id = entry.id,
                kind = AuditKind.PRODUCT_RESTORED,
                args = listOf(
                    (details["new_name"] ?: details["old_name"] ?: "—").ifBlank { "—" },
                ),
                createdAt = entry.createdAt,
            )

            "hard_delete" -> AuditItem(
                id = entry.id,
                kind = AuditKind.PRODUCT_HARD_DELETED,
                args = listOf(details["name"].orEmpty().ifBlank { "—" }),
                createdAt = entry.createdAt,
            )

            "profile_update" -> mapProfileUpdate(entry, details, namesById)

            else -> AuditItem(
                id = entry.id,
                kind = AuditKind.UNKNOWN,
                args = listOf(entry.action),
                createdAt = entry.createdAt,
            )
        }
        return item
    }

    private fun mapProfileUpdate(
        entry: AuditEntry,
        details: Map<String, String>,
        namesById: Map<String, String>,
    ): AuditItem {
        val targetId = details["target_user_id"] ?: details["target_id"]
        val targetName = namesById[targetId]
            ?: details["target_name"]
            ?: targetId?.take(8)
            ?: "—"
        return when {
            details["created"] == "true" -> AuditItem(
                id = entry.id,
                kind = AuditKind.EMPLOYEE_CREATED,
                args = listOf(targetName),
                createdAt = entry.createdAt,
            )

            details["password_reset"] == "true" -> AuditItem(
                id = entry.id,
                kind = AuditKind.EMPLOYEE_PASSWORD_RESET,
                args = listOf(targetName),
                createdAt = entry.createdAt,
            )

            details.containsKey("role") -> AuditItem(
                id = entry.id,
                kind = AuditKind.EMPLOYEE_ROLE_CHANGED,
                args = listOf(targetName, details["role"].orEmpty()),
                createdAt = entry.createdAt,
            )

            details.containsKey("is_active") -> AuditItem(
                id = entry.id,
                kind = if (details["is_active"] == "true") {
                    AuditKind.EMPLOYEE_ACTIVATED
                } else {
                    AuditKind.EMPLOYEE_DEACTIVATED
                },
                args = listOf(targetName),
                createdAt = entry.createdAt,
            )

            else -> AuditItem(
                id = entry.id,
                kind = AuditKind.UNKNOWN,
                args = listOf("profile_update"),
                createdAt = entry.createdAt,
            )
        }
    }

    private fun formatRawKzt(raw: String): String {
        val amount = raw.toLongOrNull() ?: return "$raw ₸"
        return com.storeprice.app.core.formatKzt(amount)
    }
}
