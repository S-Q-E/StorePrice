package com.storeprice.app.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.storeprice.app.R
import com.storeprice.app.core.PhoneNumber
import com.storeprice.app.core.formatTimestamp
import com.storeprice.app.domain.admin.AuditItem
import com.storeprice.app.domain.admin.AuditKind
import com.storeprice.app.domain.admin.EmployeeAccount
import com.storeprice.app.domain.model.EmployeeProfile
import com.storeprice.app.domain.model.EmployeeRole
import com.storeprice.app.ui.rememberEmployeeRepository

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmployeeManagementScreen(
    currentEmployee: EmployeeProfile,
    isOnline: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EmployeeManagementViewModel = viewModel(
        factory = EmployeeManagementViewModel.factory(rememberEmployeeRepository()),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var resetPasswordTarget by remember { mutableStateOf<EmployeeAccount?>(null) }
    var deactivateTarget by remember { mutableStateOf<EmployeeAccount?>(null) }

    LaunchedEffect(isOnline) {
        viewModel.load()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.employees_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = viewModel::load,
                        enabled = isOnline && !uiState.isBusy,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.employees_refresh),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!isOnline) {
                AdminNoticeBanner(
                    text = stringResource(R.string.employees_offline_banner),
                    isError = true,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            uiState.message?.let { message ->
                AdminNoticeBanner(
                    text = employeeMessageText(message),
                    isError = message !in setOf(
                        EmployeeAdminMessage.CREATED,
                        EmployeeAdminMessage.PASSWORD_RESET,
                    ),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text(stringResource(R.string.employees_tab_employees)) },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text(stringResource(R.string.employees_tab_audit)) },
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (selectedTab == 0) {
                    EmployeesTab(
                        uiState = uiState,
                        currentUserId = currentEmployee.id,
                        isOnline = isOnline,
                        onAdd = {
                            viewModel.clearMessage()
                            showCreateDialog = true
                        },
                        onActivate = { id -> viewModel.setActive(id, true) },
                        onDeactivate = { account -> deactivateTarget = account },
                        onChangeRole = { account ->
                            val newRole = if (account.role == EmployeeRole.ADMIN) {
                                EmployeeRole.EMPLOYEE
                            } else {
                                EmployeeRole.ADMIN
                            }
                            viewModel.setRole(account.id, newRole)
                        },
                        onResetPassword = { account ->
                            viewModel.clearMessage()
                            resetPasswordTarget = account
                        },
                        onRetry = viewModel::load,
                    )
                } else {
                    AuditTab(uiState = uiState, onRetry = viewModel::load)
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateEmployeeDialog(
            isBusy = uiState.isBusy,
            message = uiState.message,
            onDismiss = {
                if (!uiState.isBusy) {
                    viewModel.clearMessage()
                    showCreateDialog = false
                }
            },
            onSubmit = { displayName, phone, password ->
                viewModel.createEmployee(displayName, phone, password) {
                    showCreateDialog = false
                }
            },
        )
    }

    resetPasswordTarget?.let { target ->
        ResetPasswordDialog(
            employee = target,
            isBusy = uiState.isBusy,
            message = uiState.message,
            onDismiss = {
                if (!uiState.isBusy) {
                    viewModel.clearMessage()
                    resetPasswordTarget = null
                }
            },
            onSubmit = { password ->
                viewModel.resetPassword(target.id, password) {
                    resetPasswordTarget = null
                }
            },
        )
    }

    deactivateTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!uiState.isBusy) deactivateTarget = null },
            title = { Text(stringResource(R.string.employees_deactivate_title)) },
            text = {
                Text(stringResource(R.string.employees_deactivate_message, target.displayName))
            },
            confirmButton = {
                Button(
                    onClick = {
                        deactivateTarget = null
                        viewModel.setActive(target.id, false)
                    },
                    enabled = !uiState.isBusy,
                ) {
                    Text(stringResource(R.string.employees_deactivate))
                }
            },
            dismissButton = {
                TextButton(onClick = { deactivateTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun EmployeesTab(
    uiState: EmployeeManagementUiState,
    currentUserId: String,
    isOnline: Boolean,
    onAdd: () -> Unit,
    onActivate: (String) -> Unit,
    onDeactivate: (EmployeeAccount) -> Unit,
    onChangeRole: (EmployeeAccount) -> Unit,
    onResetPassword: (EmployeeAccount) -> Unit,
    onRetry: () -> Unit,
) {
    when {
        uiState.isLoading -> LoadingBox()

        uiState.loadFailed && uiState.employees.isEmpty() -> LoadFailedBox(onRetry)

        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Button(
                    onClick = onAdd,
                    enabled = isOnline && !uiState.isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.employees_add))
                }
            }

            if (uiState.employees.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.employees_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(uiState.employees, key = { it.id }) { account ->
                    EmployeeCard(
                        account = account,
                        isSelf = account.id == currentUserId,
                        actionsEnabled = isOnline && !uiState.isBusy,
                        onActivate = { onActivate(account.id) },
                        onDeactivate = { onDeactivate(account) },
                        onChangeRole = { onChangeRole(account) },
                        onResetPassword = { onResetPassword(account) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmployeeCard(
    account: EmployeeAccount,
    isSelf: Boolean,
    actionsEnabled: Boolean,
    onActivate: () -> Unit,
    onDeactivate: () -> Unit,
    onChangeRole: () -> Unit,
    onResetPassword: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = account.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = if (account.isActive) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    },
                    contentColor = if (account.isActive) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    },
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (account.isActive) {
                                R.string.employees_status_active
                            } else {
                                R.string.employees_status_inactive
                            },
                        ),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            Text(
                text = stringResource(
                    if (account.role == EmployeeRole.ADMIN) {
                        R.string.auth_role_admin
                    } else {
                        R.string.auth_role_employee
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (isSelf) {
                Text(
                    text = stringResource(R.string.employees_you),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (account.isActive) {
                        OutlinedButton(
                            onClick = onDeactivate,
                            enabled = actionsEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.employees_deactivate))
                        }
                    } else {
                        Button(
                            onClick = onActivate,
                            enabled = actionsEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.employees_activate))
                        }
                    }

                    OutlinedButton(
                        onClick = onChangeRole,
                        enabled = actionsEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                if (account.role == EmployeeRole.ADMIN) {
                                    R.string.employees_make_employee
                                } else {
                                    R.string.employees_make_admin
                                },
                            ),
                        )
                    }

                    TextButton(
                        onClick = onResetPassword,
                        enabled = actionsEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.employees_reset_password))
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditTab(uiState: EmployeeManagementUiState, onRetry: () -> Unit) {
    when {
        uiState.isLoading -> LoadingBox()

        uiState.loadFailed && uiState.auditItems.isEmpty() -> LoadFailedBox(onRetry)

        uiState.auditItems.isEmpty() -> Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.employees_audit_empty),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(uiState.auditItems, key = { it.id }) { item ->
                AuditCard(item)
            }
        }
    }
}

@Composable
private fun AuditCard(item: AuditItem) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = auditItemText(item),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = formatTimestamp(item.createdAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LoadingBox() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.employees_loading),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun LoadFailedBox(onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.employees_load_failed),
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onRetry) {
                Text(stringResource(R.string.auth_retry))
            }
        }
    }
}

@Composable
private fun AdminNoticeBanner(
    text: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CreateEmployeeDialog(
    isBusy: Boolean,
    message: EmployeeAdminMessage?,
    onDismiss: () -> Unit,
    onSubmit: (displayName: String, phone: String, password: String) -> Unit,
) {
    var displayName by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var nameError by remember { mutableStateOf<Int?>(null) }
    var phoneError by remember { mutableStateOf<Int?>(null) }
    var passwordError by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text(stringResource(R.string.employees_create_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = {
                        displayName = it
                        nameError = null
                    },
                    label = { Text(stringResource(R.string.employees_create_name_label)) },
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = nameError?.let { { Text(stringResource(it)) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = {
                        phone = it
                        phoneError = null
                    },
                    label = { Text(stringResource(R.string.employees_create_phone_label)) },
                    singleLine = true,
                    isError = phoneError != null,
                    supportingText = phoneError?.let { { Text(stringResource(it)) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        passwordError = null
                    },
                    label = { Text(stringResource(R.string.employees_create_password_label)) },
                    singleLine = true,
                    isError = passwordError != null,
                    supportingText = {
                        Text(
                            stringResource(
                                passwordError ?: R.string.employees_create_password_hint,
                            ),
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (message != null && message != EmployeeAdminMessage.CREATED) {
                    Text(
                        text = employeeMessageText(message),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val localNameError = if (displayName.isBlank()) {
                        R.string.employees_error_name
                    } else {
                        null
                    }
                    val localPhoneError = if (PhoneNumber.normalize(phone) == null) {
                        R.string.employees_error_phone
                    } else {
                        null
                    }
                    val localPasswordError = if (password.length < MIN_PASSWORD_LENGTH) {
                        R.string.employees_error_password
                    } else {
                        null
                    }
                    nameError = localNameError
                    phoneError = localPhoneError
                    passwordError = localPasswordError
                    if (localNameError == null && localPhoneError == null && localPasswordError == null) {
                        onSubmit(displayName, phone, password)
                    }
                },
                enabled = !isBusy,
            ) {
                Text(
                    stringResource(
                        if (isBusy) R.string.employees_create_creating else R.string.employees_create_submit,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isBusy) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun ResetPasswordDialog(
    employee: EmployeeAccount,
    isBusy: Boolean,
    message: EmployeeAdminMessage?,
    onDismiss: () -> Unit,
    onSubmit: (password: String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text(stringResource(R.string.employees_reset_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = employee.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        passwordError = null
                    },
                    label = { Text(stringResource(R.string.employees_reset_title)) },
                    singleLine = true,
                    isError = passwordError != null,
                    supportingText = passwordError?.let { { Text(stringResource(it)) } },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (message != null && message != EmployeeAdminMessage.PASSWORD_RESET) {
                    Text(
                        text = employeeMessageText(message),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (password.length < MIN_PASSWORD_LENGTH) {
                        passwordError = R.string.employees_error_password
                    } else {
                        onSubmit(password)
                    }
                },
                enabled = !isBusy,
            ) {
                Text(stringResource(R.string.employees_reset_submit))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isBusy) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun employeeMessageText(message: EmployeeAdminMessage): String = when (message) {
    EmployeeAdminMessage.CREATED -> stringResource(R.string.employees_created)
    EmployeeAdminMessage.PASSWORD_RESET -> stringResource(R.string.employees_reset_done)
    EmployeeAdminMessage.FORBIDDEN -> stringResource(R.string.employees_action_forbidden)
    EmployeeAdminMessage.UNAUTHORIZED -> stringResource(R.string.employees_action_unauthorized)
    EmployeeAdminMessage.NOT_FOUND -> stringResource(R.string.employees_action_not_found)
    EmployeeAdminMessage.PHONE_EXISTS -> stringResource(R.string.employees_action_phone_exists)
    EmployeeAdminMessage.INVALID_INPUT -> stringResource(R.string.employees_action_invalid)
    EmployeeAdminMessage.NETWORK -> stringResource(R.string.employees_action_network)
    EmployeeAdminMessage.FAILED -> stringResource(R.string.employees_action_failed)
}

@Composable
private fun auditItemText(item: AuditItem): String {
    fun arg(index: Int): String = item.args.getOrElse(index) { "—" }
    return when (item.kind) {
        AuditKind.PRODUCT_CREATED -> stringResource(R.string.audit_product_created, arg(0))
        AuditKind.PRODUCT_UPDATED -> stringResource(R.string.audit_product_updated, arg(0))
        AuditKind.PRODUCT_PRICE_CHANGED -> stringResource(
            R.string.audit_product_price_changed,
            arg(0),
            arg(1),
            arg(2),
        )

        AuditKind.PRODUCT_DELETED -> stringResource(R.string.audit_product_deleted, arg(0))
        AuditKind.PRODUCT_RESTORED -> stringResource(R.string.audit_product_restored, arg(0))
        AuditKind.PRODUCT_HARD_DELETED -> stringResource(R.string.audit_product_hard_deleted, arg(0))
        AuditKind.EMPLOYEE_CREATED -> stringResource(R.string.audit_employee_created, arg(0))
        AuditKind.EMPLOYEE_ACTIVATED -> stringResource(R.string.audit_employee_activated, arg(0))
        AuditKind.EMPLOYEE_DEACTIVATED -> stringResource(R.string.audit_employee_deactivated, arg(0))
        AuditKind.EMPLOYEE_ROLE_CHANGED -> {
            val roleLabel = stringResource(
                if (arg(1) == "admin") R.string.auth_role_admin else R.string.auth_role_employee,
            )
            stringResource(R.string.audit_employee_role_changed, arg(0), roleLabel)
        }

        AuditKind.EMPLOYEE_PASSWORD_RESET ->
            stringResource(R.string.audit_employee_password_reset, arg(0))

        AuditKind.UNKNOWN -> stringResource(R.string.audit_unknown, arg(0))
    }
}

private const val MIN_PASSWORD_LENGTH = 6
