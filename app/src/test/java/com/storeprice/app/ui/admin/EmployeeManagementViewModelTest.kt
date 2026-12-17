package com.storeprice.app.ui.admin

import com.storeprice.app.data.repository.EmployeeRepository
import com.storeprice.app.domain.admin.AdminActionResult
import com.storeprice.app.domain.admin.AdminOverview
import com.storeprice.app.domain.admin.AdminOverviewResult
import com.storeprice.app.domain.admin.AuditEntry
import com.storeprice.app.domain.admin.EmployeeAccount
import com.storeprice.app.domain.model.EmployeeRole
import com.storeprice.app.testutil.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EmployeeManagementViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `load exposes employees and audit entries`() = runTest {
        val repository = FakeEmployeeRepository()
        val viewModel = EmployeeManagementViewModel(repository)

        viewModel.load()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(listOf("admin-1", "employee-1"), state.employees.map { it.id })
        assertEquals(1, state.auditItems.size)
        assertTrue(repository.loadCalls > 0)
    }

    @Test
    fun `forbidden load shows error and keeps empty state`() = runTest {
        val repository = FakeEmployeeRepository().apply {
            overviewResult = AdminOverviewResult.Forbidden
        }
        val viewModel = EmployeeManagementViewModel(repository)

        viewModel.load()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.loadFailed)
        assertEquals(EmployeeAdminMessage.FORBIDDEN, state.message)
    }

    @Test
    fun `invalid create input is rejected before repository call`() = runTest {
        val repository = FakeEmployeeRepository()
        val viewModel = EmployeeManagementViewModel(repository)

        viewModel.createEmployee("Новый", "123", "Password2026")
        assertEquals(EmployeeAdminMessage.INVALID_INPUT, viewModel.uiState.value.message)

        viewModel.createEmployee("Новый", "+7 700 123 45 67", "12345")
        assertEquals(EmployeeAdminMessage.INVALID_INPUT, viewModel.uiState.value.message)
        assertEquals(0, repository.createCalls)
    }

    @Test
    fun `successful create calls repository closes dialog and reloads list`() = runTest {
        val repository = FakeEmployeeRepository()
        val viewModel = EmployeeManagementViewModel(repository)
        var closed = false

        viewModel.createEmployee("Новый", "8 700 123 45 67", "Password2026") {
            closed = true
        }

        assertTrue(closed)
        assertEquals(1, repository.createCalls)
        assertEquals("Новый", repository.lastCreateName)
        assertEquals("8 700 123 45 67", repository.lastCreatePhone)
        assertEquals(EmployeeAdminMessage.CREATED, viewModel.uiState.value.message)
        assertEquals(1, repository.loadCalls)
    }

    @Test
    fun `create errors are mapped to ui messages`() = runTest {
        val cases = mapOf(
            AdminActionResult.PhoneExists to EmployeeAdminMessage.PHONE_EXISTS,
            AdminActionResult.Forbidden to EmployeeAdminMessage.FORBIDDEN,
            AdminActionResult.NetworkUnavailable to EmployeeAdminMessage.NETWORK,
            AdminActionResult.InvalidInput to EmployeeAdminMessage.INVALID_INPUT,
            AdminActionResult.ServerError to EmployeeAdminMessage.FAILED,
            AdminActionResult.NotFound to EmployeeAdminMessage.NOT_FOUND,
            AdminActionResult.Unauthorized to EmployeeAdminMessage.UNAUTHORIZED,
        )
        cases.forEach { (result, message) ->
            val repository = FakeEmployeeRepository().apply { actionResult = result }
            val viewModel = EmployeeManagementViewModel(repository)
            viewModel.createEmployee("Новый", "+7 700 123 45 67", "Password2026")
            assertEquals(message, viewModel.uiState.value.message)
        }
    }

    @Test
    fun `set active and role call repository and surface success`() = runTest {
        val repository = FakeEmployeeRepository()
        val viewModel = EmployeeManagementViewModel(repository)

        viewModel.setActive("employee-1", false)
        assertEquals(Triple("employee-1", false, null), repository.lastSetActive)

        viewModel.setRole("employee-1", EmployeeRole.ADMIN)
        assertEquals("employee-1" to EmployeeRole.ADMIN, repository.lastSetRole)
    }

    @Test
    fun `reset password validates length and calls repository`() = runTest {
        val repository = FakeEmployeeRepository()
        val viewModel = EmployeeManagementViewModel(repository)
        var closed = false

        viewModel.resetPassword("employee-1", "12345")
        assertEquals(EmployeeAdminMessage.INVALID_INPUT, viewModel.uiState.value.message)
        assertEquals(0, repository.resetCalls)

        viewModel.resetPassword("employee-1", "newPassword") {
            closed = true
        }
        assertTrue(closed)
        assertEquals(1, repository.resetCalls)
        assertEquals(EmployeeAdminMessage.PASSWORD_RESET, viewModel.uiState.value.message)
    }

    private class FakeEmployeeRepository : EmployeeRepository {
        var overviewResult: AdminOverviewResult = AdminOverviewResult.Success(
            AdminOverview(
                employees = listOf(
                    EmployeeAccount("admin-1", "Администратор", EmployeeRole.ADMIN, true),
                    EmployeeAccount("employee-1", "Сотрудник", EmployeeRole.EMPLOYEE, false),
                ),
                auditEntries = listOf(
                    AuditEntry(
                        id = "audit-1",
                        action = "profile_update",
                        actorId = "admin-1",
                        createdAt = 1_700_000_000_000,
                        details = mapOf(
                            "target_user_id" to "employee-1",
                            "is_active" to "true",
                        ),
                    ),
                ),
            ),
        )
        var actionResult: AdminActionResult = AdminActionResult.Success()
        var loadCalls = 0
            private set
        var createCalls = 0
            private set
        var resetCalls = 0
            private set
        var lastCreateName: String? = null
            private set
        var lastCreatePhone: String? = null
            private set
        var lastSetActive: Triple<String, Boolean, String?>? = null
            private set
        var lastSetRole: Pair<String, EmployeeRole>? = null
            private set

        override suspend fun loadOverview(): AdminOverviewResult {
            loadCalls++
            return overviewResult
        }

        override suspend fun setActive(userId: String, isActive: Boolean): AdminActionResult {
            lastSetActive = Triple(userId, isActive, null)
            return actionResult
        }

        override suspend fun setRole(userId: String, role: EmployeeRole): AdminActionResult {
            lastSetRole = userId to role
            return actionResult
        }

        override suspend fun createEmployee(
            displayName: String,
            phone: String,
            password: String,
        ): AdminActionResult {
            createCalls++
            lastCreateName = displayName
            lastCreatePhone = phone
            return actionResult
        }

        override suspend fun resetPassword(userId: String, password: String): AdminActionResult {
            resetCalls++
            return actionResult
        }
    }
}
