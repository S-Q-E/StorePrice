package com.storeprice.app.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.storeprice.app.R
import com.storeprice.app.domain.auth.AuthState
import com.storeprice.app.domain.model.EmployeeProfile
import com.storeprice.app.domain.model.EmployeeRole
import com.storeprice.app.ui.admin.CatalogTransferScreen
import com.storeprice.app.ui.admin.EmployeeManagementScreen
import com.storeprice.app.ui.auth.AuthLoadingScreen
import com.storeprice.app.ui.auth.AuthViewModel
import com.storeprice.app.ui.auth.LoginScreen
import com.storeprice.app.ui.auth.SessionUnavailableScreen
import com.storeprice.app.ui.product.ProductDetailScreen
import com.storeprice.app.ui.product.ProductEditorScreen
import com.storeprice.app.ui.products.ProductListScreen
import com.storeprice.app.ui.scanner.ScannerScreen

private object Routes {
    const val PRODUCTS = "products"
    const val SCANNER = "scanner"
    const val NEW_PRODUCT = "product/new?barcode={barcode}"
    const val EDIT_PRODUCT = "product/{productId}/edit"
    const val PRODUCT_DETAIL = "product/{productId}"
    const val EMPLOYEES = "admin/employees"
    const val CATALOG_TRANSFER = "admin/catalog-transfer"

    fun newProduct(barcode: String? = null): String =
        if (barcode.isNullOrBlank()) {
            "product/new"
        } else {
            "product/new?barcode=${Uri.encode(barcode)}"
        }

    fun editProduct(id: String): String = "product/$id/edit"
    fun productDetail(id: String): String = "product/$id"
}

/** Каталог редактирует только активный администратор и только при связи. */
internal fun canEditCatalog(employee: EmployeeProfile, isOffline: Boolean): Boolean =
    employee.role == EmployeeRole.ADMIN && !isOffline

@Composable
fun StorePriceApp(
    modifier: Modifier = Modifier,
    pendingProductId: String? = null,
    onPendingProductHandled: () -> Unit = {},
) {
    val authViewModel: AuthViewModel = viewModel(
        factory = AuthViewModel.factory(rememberAuthRepository()),
    )
    val uiState by authViewModel.uiState.collectAsStateWithLifecycle()
    val networkAvailable = rememberNetworkAvailable()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, authViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                authViewModel.onAppResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    when (val authState = uiState.authState) {
        AuthState.Initializing -> AuthLoadingScreen(modifier = modifier)

        is AuthState.SignedOut -> LoginScreen(
            uiState = uiState,
            onPhoneChange = authViewModel::onPhoneChange,
            onPasswordChange = authViewModel::onPasswordChange,
            onSignIn = authViewModel::signIn,
            modifier = modifier,
        )

        is AuthState.SignedIn -> {
            val isOffline = authState.isOffline || !networkAvailable
            CatalogApp(
                employee = authState.employee,
                isOffline = isOffline,
                // Первая версия общей базы не ставит изменения в очередь: без
                // подтверждённого онлайн-сеанса редактирование скрыто. Роль
                // проверяется и на клиенте, и серверными RPC.
                canEdit = canEditCatalog(authState.employee, isOffline),
                onSignOut = authViewModel::signOut,
                pendingProductId = pendingProductId,
                onPendingProductHandled = onPendingProductHandled,
                modifier = modifier,
            )
        }

        is AuthState.Unavailable -> SessionUnavailableScreen(
            reason = authState.reason,
            onRetry = authViewModel::retrySession,
            onSignOut = authViewModel::signOut,
            modifier = modifier,
        )
    }
}

@Composable
private fun CatalogApp(
    employee: EmployeeProfile,
    onSignOut: () -> Unit,
    isOffline: Boolean,
    canEdit: Boolean,
    pendingProductId: String?,
    onPendingProductHandled: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()
    val context = LocalContext.current

    NavHost(
        navController = navController,
        startDestination = Routes.PRODUCTS,
        modifier = modifier,
    ) {
        composable(Routes.PRODUCTS) {
            ProductListScreen(
                employee = employee,
                isOffline = isOffline,
                canEdit = canEdit,
                onAddProduct = { navController.navigate(Routes.newProduct()) },
                onProductClick = { id ->
                    navController.navigate(Routes.productDetail(id))
                },
                onScanBarcode = { navController.navigate(Routes.SCANNER) },
                onSignOut = onSignOut,
                onOpenEmployees = { navController.navigate(Routes.EMPLOYEES) },
                onOpenCatalogTransfer = { navController.navigate(Routes.CATALOG_TRANSFER) },
            )
        }

        composable(Routes.EMPLOYEES) {
            if (employee.role == EmployeeRole.ADMIN) {
                EmployeeManagementScreen(
                    currentEmployee = employee,
                    isOnline = !isOffline,
                    onBack = { navController.popBackStack() },
                )
            } else {
                LaunchedEffect(Unit) {
                    if (!navController.popBackStack()) {
                        navController.navigate(Routes.PRODUCTS)
                    }
                }
            }
        }

        composable(Routes.CATALOG_TRANSFER) {
            if (employee.role == EmployeeRole.ADMIN) {
                CatalogTransferScreen(
                    isOnline = !isOffline,
                    onBack = { navController.popBackStack() },
                )
            } else {
                LaunchedEffect(Unit) {
                    if (!navController.popBackStack()) {
                        navController.navigate(Routes.PRODUCTS)
                    }
                }
            }
        }

        composable(Routes.SCANNER) {
            ScannerScreen(
                canEdit = canEdit,
                onBack = { navController.popBackStack() },
                onExistingProduct = { id ->
                    navController.navigate(Routes.productDetail(id)) {
                        popUpTo(Routes.SCANNER) { inclusive = true }
                    }
                },
                onNewProduct = { barcode ->
                    if (canEdit) {
                        navController.navigate(Routes.newProduct(barcode)) {
                            popUpTo(Routes.SCANNER) { inclusive = true }
                        }
                    } else {
                        Toast.makeText(
                            context,
                            if (isOffline) {
                                R.string.offline_edit_disabled
                            } else {
                                R.string.admin_edit_only
                            },
                            Toast.LENGTH_SHORT,
                        ).show()
                        navController.popBackStack(Routes.SCANNER, inclusive = true)
                    }
                },
            )
        }

        composable(
            route = Routes.NEW_PRODUCT,
            arguments = listOf(
                navArgument("barcode") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { backStackEntry ->
            if (canEdit) {
                val scannedBarcode = backStackEntry.arguments?.getString("barcode")
                ProductEditorScreen(
                    productId = null,
                    initialBarcode = scannedBarcode,
                    onBack = { navController.popBackStack() },
                    onSaved = { id ->
                        navController.navigate(Routes.productDetail(id)) {
                            popUpTo(Routes.NEW_PRODUCT) { inclusive = true }
                        }
                    },
                )
            } else {
                LaunchedEffect(Unit) {
                    if (!navController.popBackStack()) {
                        navController.navigate(Routes.PRODUCTS)
                    }
                }
            }
        }

        composable(
            route = Routes.EDIT_PRODUCT,
            arguments = listOf(navArgument("productId") { type = NavType.StringType }),
        ) { backStackEntry ->
            if (canEdit) {
                val productId = requireNotNull(backStackEntry.arguments?.getString("productId"))
                ProductEditorScreen(
                    productId = productId,
                    onBack = { navController.popBackStack() },
                    onSaved = { _ -> navController.popBackStack() },
                )
            } else {
                LaunchedEffect(Unit) {
                    if (!navController.popBackStack()) {
                        navController.navigate(Routes.PRODUCTS)
                    }
                }
            }
        }

        composable(
            route = Routes.PRODUCT_DETAIL,
            arguments = listOf(navArgument("productId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val productId = requireNotNull(backStackEntry.arguments?.getString("productId"))
            ProductDetailScreen(
                productId = productId,
                onBack = { navController.popBackStack() },
                canEdit = canEdit,
                isOffline = isOffline,
                onEdit = { id -> navController.navigate(Routes.editProduct(id)) },
                onDeleted = {
                    if (!navController.popBackStack(Routes.PRODUCTS, inclusive = false)) {
                        navController.navigate(Routes.PRODUCTS)
                    }
                },
            )
        }
    }

    // Переход по нажатию на push-уведомление. Эффект запускается после того,
    // как NavHost установил граф, и повторяется для нового onNewIntent.
    LaunchedEffect(pendingProductId) {
        val productId = pendingProductId ?: return@LaunchedEffect
        navController.navigate(Routes.productDetail(productId)) {
            launchSingleTop = true
        }
        onPendingProductHandled()
    }
}
