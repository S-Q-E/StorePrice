package com.storeprice.app.data.repository

import com.storeprice.app.domain.admin.AdminActionResult
import com.storeprice.app.domain.admin.AdminOverviewResult
import com.storeprice.app.domain.model.EmployeeRole

/**
 * Административные операции над сотрудниками.
 *
 * Все изменения выполняются на сервере через RPC (`admin_set_employee_*`)
 * или Edge Function (`admin-manage-employee`), которые проверяют активного
 * администратора. Клиентская проверка роли нужна только для UI.
 */
interface EmployeeRepository {
    suspend fun loadOverview(): AdminOverviewResult
    suspend fun setActive(userId: String, isActive: Boolean): AdminActionResult
    suspend fun setRole(userId: String, role: EmployeeRole): AdminActionResult
    suspend fun createEmployee(
        displayName: String,
        phone: String,
        password: String,
    ): AdminActionResult

    suspend fun resetPassword(userId: String, password: String): AdminActionResult
}

/** Заглушка для локальной сборки без Supabase: управление недоступно. */
internal object UnavailableEmployeeRepository : EmployeeRepository {
    override suspend fun loadOverview(): AdminOverviewResult =
        AdminOverviewResult.ServerError

    override suspend fun setActive(userId: String, isActive: Boolean): AdminActionResult =
        AdminActionResult.ServerError

    override suspend fun setRole(userId: String, role: EmployeeRole): AdminActionResult =
        AdminActionResult.ServerError

    override suspend fun createEmployee(
        displayName: String,
        phone: String,
        password: String,
    ): AdminActionResult = AdminActionResult.ServerError

    override suspend fun resetPassword(userId: String, password: String): AdminActionResult =
        AdminActionResult.ServerError
}
