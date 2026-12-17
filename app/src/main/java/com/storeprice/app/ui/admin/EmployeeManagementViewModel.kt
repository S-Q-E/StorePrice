package com.storeprice.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.storeprice.app.core.PhoneNumber
import com.storeprice.app.data.repository.EmployeeRepository
import com.storeprice.app.domain.admin.AdminActionResult
import com.storeprice.app.domain.admin.AdminOverviewResult
import com.storeprice.app.domain.admin.AuditItem
import com.storeprice.app.domain.admin.AuditMapper
import com.storeprice.app.domain.admin.EmployeeAccount
import com.storeprice.app.domain.model.EmployeeRole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Сообщения экрана сотрудников, локализуемые в UI. */
enum class EmployeeAdminMessage {
    CREATED,
    PASSWORD_RESET,
    FORBIDDEN,
    UNAUTHORIZED,
    NOT_FOUND,
    PHONE_EXISTS,
    INVALID_INPUT,
    NETWORK,
    FAILED,
}

data class EmployeeManagementUiState(
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val employees: List<EmployeeAccount> = emptyList(),
    val auditItems: List<AuditItem> = emptyList(),
    val loadFailed: Boolean = false,
    val message: EmployeeAdminMessage? = null,
)

/**
 * Управление сотрудниками и журналом административных действий.
 *
 * Все решения о правах принимает сервер: UI скрывает недоступные действия,
 * RPC и Edge Function повторно проверяют активного администратора.
 */
class EmployeeManagementViewModel(
    private val repository: EmployeeRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EmployeeManagementUiState())
    val uiState: StateFlow<EmployeeManagementUiState> = _uiState.asStateFlow()

    fun load() {
        if (_uiState.value.isBusy) return
        _uiState.update {
            it.copy(isLoading = it.employees.isEmpty(), loadFailed = false)
        }
        viewModelScope.launch {
            when (val result = repository.loadOverview()) {
                is AdminOverviewResult.Success -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadFailed = false,
                        employees = result.overview.employees,
                        auditItems = AuditMapper.map(
                            result.overview.auditEntries,
                            result.overview.employees,
                        ),
                    )
                }

                AdminOverviewResult.Forbidden -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadFailed = true,
                        message = EmployeeAdminMessage.FORBIDDEN,
                    )
                }

                AdminOverviewResult.Unauthorized -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadFailed = true,
                        message = EmployeeAdminMessage.UNAUTHORIZED,
                    )
                }

                AdminOverviewResult.NetworkUnavailable -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadFailed = true,
                        message = EmployeeAdminMessage.NETWORK,
                    )
                }

                AdminOverviewResult.ServerError -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadFailed = true,
                        message = EmployeeAdminMessage.FAILED,
                    )
                }
            }
        }
    }

    fun setActive(userId: String, isActive: Boolean) {
        runAction(successMessage = null) { repository.setActive(userId, isActive) }
    }

    fun setRole(userId: String, role: EmployeeRole) {
        runAction(successMessage = null) { repository.setRole(userId, role) }
    }

    /**
     * Создаёт сотрудника. После успеха вызывает [onSuccess], чтобы UI закрыл
     * диалог, и перезагружает список: новый профиль появляется неактивным.
     */
    fun createEmployee(
        displayName: String,
        phone: String,
        password: String,
        onSuccess: () -> Unit = {},
    ) {
        val valid = displayName.isNotBlank() &&
            PhoneNumber.normalize(phone) != null &&
            isValidPassword(password)
        if (!valid) {
            _uiState.update { it.copy(message = EmployeeAdminMessage.INVALID_INPUT) }
            return
        }
        runAction(successMessage = EmployeeAdminMessage.CREATED, onSuccess = onSuccess) {
            repository.createEmployee(displayName, phone, password)
        }
    }

    fun resetPassword(
        userId: String,
        password: String,
        onSuccess: () -> Unit = {},
    ) {
        if (userId.isBlank() || !isValidPassword(password)) {
            _uiState.update { it.copy(message = EmployeeAdminMessage.INVALID_INPUT) }
            return
        }
        runAction(successMessage = EmployeeAdminMessage.PASSWORD_RESET, onSuccess = onSuccess) {
            repository.resetPassword(userId, password)
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun runAction(
        successMessage: EmployeeAdminMessage?,
        onSuccess: () -> Unit = {},
        block: suspend () -> AdminActionResult,
    ) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true, message = null) }
        viewModelScope.launch {
            val result = block()
            if (result is AdminActionResult.Success) {
                _uiState.update { it.copy(isBusy = false, message = successMessage) }
                onSuccess()
                reloadSilently()
            } else {
                _uiState.update {
                    it.copy(isBusy = false, message = result.toMessage())
                }
            }
        }
    }

    private suspend fun reloadSilently() {
        when (val result = repository.loadOverview()) {
            is AdminOverviewResult.Success -> _uiState.update {
                it.copy(
                    isLoading = false,
                    loadFailed = false,
                    employees = result.overview.employees,
                    auditItems = AuditMapper.map(
                        result.overview.auditEntries,
                        result.overview.employees,
                    ),
                )
            }

            else -> Unit
        }
    }

    private fun AdminActionResult.toMessage(): EmployeeAdminMessage = when (this) {
        is AdminActionResult.Success -> EmployeeAdminMessage.CREATED
        AdminActionResult.Forbidden -> EmployeeAdminMessage.FORBIDDEN
        AdminActionResult.Unauthorized -> EmployeeAdminMessage.UNAUTHORIZED
        AdminActionResult.NotFound -> EmployeeAdminMessage.NOT_FOUND
        AdminActionResult.PhoneExists -> EmployeeAdminMessage.PHONE_EXISTS
        AdminActionResult.InvalidInput -> EmployeeAdminMessage.INVALID_INPUT
        AdminActionResult.NetworkUnavailable -> EmployeeAdminMessage.NETWORK
        AdminActionResult.ServerError -> EmployeeAdminMessage.FAILED
    }

    private fun isValidPassword(password: String): Boolean =
        password.length in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH

    companion object {
        private const val MIN_PASSWORD_LENGTH = 6
        private const val MAX_PASSWORD_LENGTH = 72

        fun factory(repository: EmployeeRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { EmployeeManagementViewModel(repository) }
        }
    }
}
