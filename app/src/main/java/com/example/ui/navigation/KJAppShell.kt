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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionState
import com.example.domain.cart.CartRepository
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.SalesSummarySnapshot
import com.example.ui.auth.LoginViewModel
import com.example.ui.components.KJBrandHeader
import com.example.ui.components.KJCustomBottomNavigation
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.sales.SalesViewModel
import com.example.ui.screens.CartFoundationScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.OrdersFoundationScreen
import com.example.ui.screens.ProfileFoundationScreen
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
        modifier = modifier,
      )
    }
  }
}

/**
 * Reusable Kurt & Jambo Cashier application shell.
 * Handles edge-to-edge system bar insets, Navigation Compose backstack state restoration,
 * live cart count badge, and overlays the floating raised circular bottom navigation tray.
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
) {
  val effectiveCatalogRepo = catalogRepository ?: EmptyCatalogRepository
  val effectiveSummaryRepo = salesSummaryRepository ?: EmptySalesSummaryRepository
  val effectiveCartRepo = remember(cartRepository) { cartRepository ?: InMemoryCartRepository() }

  val cartItemCount by effectiveCartRepo.totalItemCount.collectAsStateWithLifecycle()
  val cartItems by effectiveCartRepo.items.collectAsStateWithLifecycle()

  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = KJDestination.fromRoute(backStackEntry?.destination?.route)

  val navigateToTab: (KJDestination) -> Unit = { destination ->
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
          val salesViewModel: SalesViewModel = viewModel(
            key = "sales_vm_${activeSession?.sessionId ?: "anonymous"}",
            factory = SalesViewModel.Factory(
              catalogRepository = effectiveCatalogRepo,
              salesSummaryRepository = effectiveSummaryRepo,
              cartRepository = effectiveCartRepo,
              activeSession = activeSession,
            ),
          )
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
          )
        }
        composable(KJDestination.ROUTE_CART) {
          CartFoundationScreen(
            onBrowseSales = { navigateToTab(KJDestination.SALES) },
            cartItems = cartItems,
            onClearCart = effectiveCartRepo::clear,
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
