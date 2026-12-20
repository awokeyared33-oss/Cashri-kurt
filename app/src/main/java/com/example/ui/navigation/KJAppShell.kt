package com.example.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.BuildConfig
import com.example.data.auth.SessionManager
import com.example.data.cart.InMemoryCartRepository
import com.example.data.local.CatalogRepository
import com.example.data.local.SalesSummaryRepository
import com.example.data.payment.SaleFinalizerRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionState
import com.example.domain.cart.CartRepository
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.SalesSummarySnapshot
import com.example.domain.receipt.ReceiptPrinter
import com.example.domain.receipt.ReceiptShareHelper
import com.example.domain.receipt.ReceiptShareResult
import com.example.domain.receipt.UnconfiguredReceiptPrinter
import com.example.ui.auth.LoginViewModel
import com.example.ui.cart.CartViewModel
import com.example.ui.checkout.CheckoutViewModel
import com.example.ui.components.KJBrandHeader
import com.example.ui.components.KJCustomBottomNavigation
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.components.KJReceiptPreviewDialog
import com.example.ui.sales.SalesViewModel
import com.example.ui.screens.CartScreen
import com.example.ui.screens.CheckoutScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.OrdersFoundationScreen
import com.example.ui.screens.ProductDetailsScreen
import com.example.ui.screens.ProfileFoundationScreen
import com.example.ui.screens.SaleSuccessScreen
import com.example.ui.screens.SalesScreen
import com.example.ui.screens.SyncFoundationScreen
import com.example.ui.theme.KJColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

private object EmptyCatalogRepository : CatalogRepository {
  override fun observeCategories(businessId: String): Flow<List<CatalogCategory>> = flowOf(emptyList())
  override fun observeProducts(
    businessId: String,
    categoryId: String?,
    query: String,
    availableOnly: Boolean,
  ): Flow<List<CatalogProduct>> = flowOf(emptyList())
  override fun observeTotalProductCount(businessId: String): Flow<Int> = flowOf(0)
  override suspend fun saveCatalog(
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    updatedAtEpochMs: Long,
  ) = Unit
  override suspend fun clearCatalogForBusiness(businessId: String) = Unit
}

private object EmptySalesSummaryRepository : SalesSummaryRepository {
  override fun observeTodaySummary(businessId: String): Flow<SalesSummarySnapshot> =
    flowOf(SalesSummarySnapshot())
}

/**
 * Top-level authenticated/unauthenticated gate for Kurt & Jambo Cashier.
 * Ensures the protected cashier workspace is NEVER rendered before authentication succeeds.
 */
@Composable
fun KJAppRoot(
  sessionManager: SessionManager,
  modifier: Modifier = Modifier,
  showDebugQuickAccess: Boolean = BuildConfig.DEBUG,
  catalogRepository: CatalogRepository? = null,
  salesSummaryRepository: SalesSummaryRepository? = null,
  cartRepository: CartRepository? = null,
  saleFinalizer: SaleFinalizerRepository? = null,
  receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
) {
  val sessionState by sessionManager.sessionState.collectAsStateWithLifecycle()

  when (val state = sessionState) {
    SessionState.Loading -> {
      Column(
        modifier = modifier
          .fillMaxSize()
          .background(KJColors.White)
          .windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        KJBrandHeader(showCashierBadge = true, showTagline = true, logoSize = 64.dp)
        KJLoadingIndicator()
      }
    }

    SessionState.Unauthenticated,
    is SessionState.Expired,
    is SessionState.Invalid,
    -> {
      val loginViewModel: LoginViewModel = viewModel(
        factory = LoginViewModel.Factory(sessionManager),
      )
      val loginUiState by loginViewModel.uiState.collectAsStateWithLifecycle()
      val sessionNotice = when (state) {
        is SessionState.Expired -> state.messageKey
        is SessionState.Invalid -> state.messageKey
        else -> null
      }

      LaunchedEffect(state) {
        loginViewModel.clearPinAndErrors()
      }

      LoginScreen(
        uiState = loginUiState,
        onCashierIdChange = loginViewModel::onCashierIdChange,
        onPinChange = loginViewModel::onPinChange,
        onTogglePinVisibility = loginViewModel::onTogglePinVisibility,
        onSubmitLogin = loginViewModel::submitLogin,
        onDebugPreviewAccess = loginViewModel::onDebugPreviewAccessClick,
        sessionNotice = sessionNotice,
        showDebugQuickAccess = showDebugQuickAccess,
        modifier = modifier,
      )
    }

    is SessionState.Authenticated -> {
      KJAppShell(
        activeSession = state.session,
        onLogoutConfirmed = {
          cartRepository?.clear()
          sessionManager.logout()
        },
        catalogRepository = catalogRepository,
        salesSummaryRepository = salesSummaryRepository,
        cartRepository = cartRepository,
        saleFinalizer = saleFinalizer,
        receiptPrinter = receiptPrinter,
        modifier = modifier,
      )
    }
  }
}

/**
 * Reusable Kurt & Jambo Cashier application shell.
 * Handles edge-to-edge system bar insets, Navigation Compose backstack state restoration,
 * live cart count badge, Product Details, Checkout, Sale Success, Receipt preview overlays,
 * and the raised bottom nav.
 */
@Composable
fun KJAppShell(
  modifier: Modifier = Modifier,
  navController: NavHostController = rememberNavController(),
  activeSession: CashierSession? = null,
  onLogoutConfirmed: (() -> Unit)? = null,
  catalogRepository: CatalogRepository? = null,
  salesSummaryRepository: SalesSummaryRepository? = null,
  cartRepository: CartRepository? = null,
  saleFinalizer: SaleFinalizerRepository? = null,
  receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
) {
  val context = LocalContext.current
  val effectiveCatalogRepo = catalogRepository ?: EmptyCatalogRepository
  val effectiveSummaryRepo = salesSummaryRepository ?: EmptySalesSummaryRepository
  val effectiveCartRepo = remember(cartRepository) { cartRepository ?: InMemoryCartRepository() }

  val cartItemCount by effectiveCartRepo.totalItemCount.collectAsStateWithLifecycle()

  val salesViewModel: SalesViewModel = viewModel(
    key = "sales_vm_${activeSession?.sessionId ?: "anonymous"}",
    factory = SalesViewModel.Factory(
      catalogRepository = effectiveCatalogRepo,
      salesSummaryRepository = effectiveSummaryRepo,
      cartRepository = effectiveCartRepo,
      activeSession = activeSession,
    ),
  )

  val checkoutViewModel: CheckoutViewModel = viewModel(
    key = "checkout_vm_${activeSession?.sessionId ?: "anonymous"}",
    factory = CheckoutViewModel.Factory(
      cartRepository = effectiveCartRepo,
      saleFinalizer = saleFinalizer,
      activeSession = activeSession,
      receiptPrinter = receiptPrinter,
    ),
  )
  val checkoutUiState by checkoutViewModel.uiState.collectAsStateWithLifecycle()

  var activeProductDetails by remember { mutableStateOf<CatalogProduct?>(null) }
  var isCheckoutVisible by remember { mutableStateOf(false) }

  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = KJDestination.fromRoute(backStackEntry?.destination?.route)

  val navigateToTab: (KJDestination) -> Unit = { destination ->
    activeProductDetails = null
    if (isCheckoutVisible) {
      isCheckoutVisible = false
      if (checkoutUiState.completedSale != null) {
        checkoutViewModel.resetForNewCheckout()
      }
    }
    if (destination != currentDestination) {
      navController.navigate(destination.route) {
        popUpTo(navController.graph.findStartDestination().id) {
          saveState = true
        }
        launchSingleTop = true
        restoreState = true
      }
    }
  }

  Scaffold(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background),
    containerColor = KJColors.Background,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { _ ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(KJColors.Background),
    ) {
      NavHost(
        navController = navController,
        startDestination = KJDestination.ROUTE_SALES,
        modifier = Modifier
          .fillMaxSize()
          .windowInsetsPadding(WindowInsets.safeDrawing),
      ) {
        composable(KJDestination.ROUTE_SALES) {
          val salesUiState by salesViewModel.uiState.collectAsStateWithLifecycle()
          SalesScreen(
            uiState = salesUiState,
            onSearchQueryChange = salesViewModel::onSearchQueryChange,
            onClearSearch = salesViewModel::onClearSearch,
            onCategorySelected = salesViewModel::onCategorySelected,
            onToggleFilterSheet = salesViewModel::onToggleFilterSheet,
            onAvailableOnlyChange = salesViewModel::onAvailableOnlyChange,
            onProductClick = salesViewModel::onProductClicked,
            onDismissProductPreview = salesViewModel::onDismissProductPreview,
            onAddToCart = salesViewModel::onAddToCart,
            onRetry = salesViewModel::onRetry,
            feedbackEvents = salesViewModel.feedbackEvents,
            onOpenProfile = { navigateToTab(KJDestination.PROFILE) },
            onOpenSync = { navigateToTab(KJDestination.SYNC) },
            onLoadDebugSamples = salesViewModel::onLoadDebugSampleCatalog,
            onClearDebugSamples = salesViewModel::onClearDebugSampleCatalog,
            onOpenProductDetails = { product -> activeProductDetails = product },
          )
        }
        composable(KJDestination.ROUTE_CART) {
          val cartViewModel: CartViewModel = viewModel(
            key = "cart_vm_${activeSession?.sessionId ?: "anonymous"}",
            factory = CartViewModel.Factory(
              cartRepository = effectiveCartRepo,
              catalogRepository = effectiveCatalogRepo,
              activeSession = activeSession,
            ),
          )
          val cartUiState by cartViewModel.uiState.collectAsStateWithLifecycle()
          CartScreen(
            uiState = cartUiState,
            onBackToSales = { navigateToTab(KJDestination.SALES) },
            onIncreaseQuantity = cartViewModel::onIncreaseQuantity,
            onDecreaseQuantity = cartViewModel::onDecreaseQuantity,
            onRequestRemove = cartViewModel::onRequestRemove,
            onConfirmRemove = cartViewModel::onConfirmRemove,
            onDismissRemoveDialog = cartViewModel::onDismissRemoveDialog,
            onRequestClearCart = cartViewModel::onRequestClearCart,
            onConfirmClearCart = cartViewModel::onConfirmClearCart,
            onDismissClearDialog = cartViewModel::onDismissClearDialog,
            onAcceptPriceUpdate = cartViewModel::onAcceptPriceUpdate,
            onRetryPersistence = cartViewModel::onRetryPersistence,
            onCheckoutClick = {
              checkoutViewModel.resetForNewCheckout()
              isCheckoutVisible = true
            },
            feedbackEvents = cartViewModel.feedbackEvents,
          )
        }
        composable(KJDestination.ROUTE_ORDERS) {
          OrdersFoundationScreen()
        }
        composable(KJDestination.ROUTE_SYNC) {
          SyncFoundationScreen(activeSession = activeSession)
        }
        composable(KJDestination.ROUTE_PROFILE) {
          ProfileFoundationScreen(
            activeSession = activeSession,
            onLogoutConfirmed = onLogoutConfirmed,
          )
        }
      }

      // Full-screen secondary Product Details view (hides bottom nav while active)
      activeProductDetails?.let { product ->
        ProductDetailsScreen(
          product = product,
          onBack = { activeProductDetails = null },
          onAddToCart = { quantity, selectedOptions ->
            salesViewModel.onAddConfiguredToCart(
              product = product,
              quantity = quantity,
              selectedOptions = selectedOptions,
            )
            activeProductDetails = null
          },
          modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        )
      }

      // Full-screen Batch 5 Checkout -> Sale Success -> Receipt flow (hides bottom nav while active)
      if (isCheckoutVisible) {
        val completedSale = checkoutUiState.completedSale
        val receipt = checkoutUiState.receiptDocument
        val shareCurrentReceipt: () -> Unit = {
          if (receipt != null) {
            when (val shareResult = ReceiptShareHelper.shareReceiptText(context, receipt)) {
              ReceiptShareResult.Launched -> checkoutViewModel.clearReceiptFeedback()
              is ReceiptShareResult.Unavailable -> checkoutViewModel.onShareFeedback(
                shareResult.message,
                isError = true,
              )
            }
          }
        }

        if (completedSale == null) {
          CheckoutScreen(
            uiState = checkoutUiState,
            onBack = { isCheckoutVisible = false },
            onSelectMethod = checkoutViewModel::onPaymentMethodSelected,
            onCashInputChanged = checkoutViewModel::onCashInputChanged,
            onQuickCashSelected = checkoutViewModel::onQuickCashSelected,
            onClearCashInput = checkoutViewModel::onClearCashInput,
            onCompleteCashSale = checkoutViewModel::onCompleteCashSale,
            modifier = Modifier
              .fillMaxSize()
              .windowInsetsPadding(WindowInsets.safeDrawing),
          )
        } else {
          SaleSuccessScreen(
            sale = completedSale,
            wasDuplicate = checkoutUiState.wasDuplicateResult,
            isPrinting = checkoutUiState.isPrinting,
            feedbackMessage = checkoutUiState.receiptFeedback,
            isFeedbackError = checkoutUiState.isPrinterError,
            onViewReceipt = checkoutViewModel::onShowReceiptPreview,
            onPrintReceipt = checkoutViewModel::onPrintReceipt,
            onShareReceipt = shareCurrentReceipt,
            onNewSale = {
              checkoutViewModel.resetForNewCheckout()
              isCheckoutVisible = false
              navigateToTab(KJDestination.SALES)
            },
            modifier = Modifier
              .fillMaxSize()
              .windowInsetsPadding(WindowInsets.safeDrawing),
          )
        }

        if (checkoutUiState.isReceiptDialogVisible && receipt != null) {
          KJReceiptPreviewDialog(
            receipt = receipt,
            onDismiss = checkoutViewModel::onDismissReceiptPreview,
            onPrint = checkoutViewModel::onPrintReceipt,
            onShare = shareCurrentReceipt,
            isPrinting = checkoutUiState.isPrinting,
            feedbackMessage = checkoutUiState.receiptFeedback,
            isFeedbackError = checkoutUiState.isPrinterError,
          )
        }
      }

      if (activeProductDetails == null && !isCheckoutVisible) {
        KJCustomBottomNavigation(
          destinations = KJDestination.entries,
          selectedDestination = currentDestination,
          onSelect = navigateToTab,
          cartBadgeCount = cartItemCount,
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 0.dp),
        )
      }
    }
  }
}
