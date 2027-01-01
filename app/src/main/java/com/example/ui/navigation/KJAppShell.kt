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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import com.example.data.backup.BackupRotationManager
import com.example.data.backup.PortableBackupManager
import com.example.data.cart.InMemoryCartRepository
import com.example.data.diagnostics.SystemHealthDiagnosticsProvider
import com.example.data.history.TransactionHistoryRepository
import com.example.data.local.CatalogRepository
import com.example.data.local.DatabaseMaintenanceManager
import com.example.data.local.SalesSummaryRepository
import com.example.data.payment.SaleFinalizerRepository
import com.example.data.reporting.ReportingRepository
import com.example.data.staff.StaffAndShiftRepository
import com.example.data.sync.OwnerSyncCoordinator
import com.example.data.sync.v2.OwnerV2IdentityStore
import com.example.data.sync.v2.OwnerV2NetworkHelper
import com.example.data.sync.v2.OwnerV2PreAuthPairingController
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.auth.SessionState
import com.example.domain.cart.CartRepository
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.SalesSummarySnapshot
import com.example.domain.history.ResolvedDateRange
import com.example.domain.history.TransactionDetailRecord
import com.example.domain.history.TransactionHistoryPage
import com.example.domain.history.TransactionHistorySummary
import com.example.domain.payment.PaymentMethod
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.receipt.ReceiptPrinter
import com.example.domain.receipt.ReceiptShareHelper
import com.example.domain.receipt.ReceiptShareResult
import com.example.domain.receipt.UnconfiguredReceiptPrinter
import com.example.domain.staff.CashierShift
import com.example.domain.staff.ShiftActionError
import com.example.domain.staff.ShiftActionResult
import com.example.domain.staff.ShiftSummary
import com.example.domain.staff.StaffProfile
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.SyncCountsSnapshot
import com.example.domain.sync.SyncRunResult
import com.example.domain.sync.UnavailableOwnerSyncTransport
import com.example.ui.auth.LoginViewModel
import com.example.ui.cart.CartViewModel
import com.example.ui.checkout.CheckoutViewModel
import com.example.ui.components.KJBrandHeader
import com.example.ui.components.KJCustomBottomNavigation
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.components.KJReceiptPreviewDialog
import com.example.domain.reporting.CashierPerformancePage
import com.example.domain.reporting.ProductPerformancePage
import com.example.domain.reporting.ProductPerformanceSort
import com.example.domain.reporting.ReportExportTransactionRow
import com.example.domain.reporting.SalesPeriodSummary
import com.example.domain.reporting.SalesTrendReport
import com.example.domain.reporting.ShiftPerformancePage
import com.example.domain.reporting.TrendGranularity
import com.example.ui.history.TransactionDetailsViewModel
import com.example.ui.history.TransactionHistoryViewModel
import com.example.ui.profile.ProfileViewModel
import com.example.ui.reporting.ReportsViewModel
import com.example.ui.sales.SalesViewModel
import com.example.ui.screens.CartScreen
import com.example.ui.screens.CheckoutScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.ProductDetailsScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.ReportsScreen
import com.example.ui.screens.SaleSuccessScreen
import com.example.ui.screens.SalesScreen
import com.example.ui.screens.SyncScreen
import com.example.ui.screens.TransactionDetailsScreen
import com.example.ui.screens.TransactionHistoryScreen
import com.example.ui.sync.SyncViewModel
import androidx.compose.runtime.CompositionLocalProvider
import com.example.data.catalog.ProductImageStorage
import com.example.data.qr.QrHostController
import com.example.data.qr.QrNsdManagerHelper
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrTokenStorage
import com.example.data.qr.WaiterRemoteClient
import com.example.data.security.FinancialConfigStorage
import com.example.domain.sync.OwnerLiveConnectionState
import com.example.ui.components.LocalProductImageStorage
import com.example.ui.qr.QrOrderingViewModel
import com.example.ui.screens.QrOrdersAndTablesScreen
import com.example.ui.screens.StaffLoginDialog
import com.example.ui.screens.WaiterWorkspaceScreen
import com.example.data.local.AuditAndEventDao
import com.example.data.local.CatalogDao
import com.example.data.local.CustomerRepository
import com.example.data.local.DailyRollupRebuilder
import com.example.data.local.InventoryLedgerRepository
import com.example.data.local.InventoryMovementDao
import com.example.data.local.RefundDao
import com.example.data.local.RefundRepository
import com.example.data.local.SaleDao
import com.example.data.local.SecurityAuditLogger
import com.example.data.local.StockTransferDao
import com.example.data.local.StockTransferRepository
import com.example.ui.operations.OperationsTab
import com.example.ui.operations.OperationsViewModel
import com.example.ui.screens.OperationsHubScreen
import com.example.ui.theme.KJColors
import java.io.File
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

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

private object EmptyTransactionHistoryRepository : TransactionHistoryRepository {
  override fun observeHistory(
    businessId: String,
    query: String,
    dateRange: ResolvedDateRange,
    paymentMethod: PaymentMethod?,
    includeDebugPreview: Boolean,
    limit: Int,
  ): Flow<TransactionHistoryPage> = flowOf(TransactionHistoryPage(emptyList(), false, 0))

  override suspend fun getHistoryPage(
    businessId: String,
    query: String,
    dateRange: ResolvedDateRange,
    paymentMethod: PaymentMethod?,
    includeDebugPreview: Boolean,
    limit: Int,
    offset: Int,
  ): TransactionHistoryPage = TransactionHistoryPage(emptyList(), false, 0)

  override fun observeSummary(
    businessId: String,
    query: String,
    dateRange: ResolvedDateRange,
    paymentMethod: PaymentMethod?,
    includeDebugPreview: Boolean,
  ): Flow<TransactionHistorySummary> = flowOf(TransactionHistorySummary())

  override suspend fun getTransactionDetail(
    businessId: String,
    saleId: String,
    includeDebugPreview: Boolean,
  ): TransactionDetailRecord? = null

  override suspend fun getTransactionDetailByReference(
    businessId: String,
    localReference: String,
    includeDebugPreview: Boolean,
  ): TransactionDetailRecord? = null

  override suspend fun getReceiptForTransaction(
    businessId: String,
    saleId: String,
    includeDebugPreview: Boolean,
  ): ReceiptDocument? = null
}

private object EmptyOwnerSyncCoordinator : OwnerSyncCoordinator {
  override val isPairingContractConfigured: Boolean = false
  override val isSyncContractConfigured: Boolean = false
  override val unavailableContractReason: String =
    FailClosedOwnerPairingGateway.DEFAULT_UNAVAILABLE_REASON

  override fun observeCounts(businessId: String): Flow<SyncCountsSnapshot> =
    flowOf(SyncCountsSnapshot())

  override fun observeSnapshot(): Flow<OwnerPairingSnapshot> =
    flowOf(OwnerPairingSnapshot())

  override suspend fun loadSnapshot(): OwnerPairingSnapshot = OwnerPairingSnapshot()

  override suspend fun recoverStaleEntries(businessId: String): Int = 0

  override suspend fun pairWithOwner(
    activeSession: CashierSession?,
    pairingPayload: String,
  ): OwnerPairingResult = OwnerPairingResult.Unavailable(unavailableContractReason)

  override suspend fun unpair(activeSession: CashierSession?) = Unit

  override suspend fun syncNow(activeSession: CashierSession?): SyncRunResult =
    if (activeSession?.source == SessionSource.DEBUG_PREVIEW) {
      SyncRunResult.BlockedDebugSession("Debug preview sessions cannot sync sales to the Owner system.")
    } else {
      SyncRunResult.Unavailable(UnavailableOwnerSyncTransport.DEFAULT_UNAVAILABLE_REASON)
    }

  override suspend fun retryFailed(activeSession: CashierSession?): SyncRunResult =
    syncNow(activeSession)
}

private object EmptyStaffAndShiftRepository : StaffAndShiftRepository {
  override suspend fun recordAuthenticatedStaff(session: CashierSession) = Unit
  override fun observeStaffForBusiness(businessId: String, limit: Int): Flow<List<StaffProfile>> =
    flowOf(emptyList())
  override fun observeActiveShift(session: CashierSession?): Flow<CashierShift?> = flowOf(null)
  override fun observeActiveShiftSummary(session: CashierSession?): Flow<ShiftSummary?> = flowOf(null)
  override fun observeRecentShiftSummaries(
    session: CashierSession?,
    limit: Int,
  ): Flow<List<ShiftSummary>> = flowOf(emptyList())
  override suspend fun getActiveShift(session: CashierSession?): CashierShift? = null
  override suspend fun startShift(session: CashierSession?): ShiftActionResult =
    ShiftActionResult.Failure(ShiftActionError.PERSISTENCE_FAILED, "Shift storage is not configured.")
  override suspend fun endShift(session: CashierSession?, shiftId: String): ShiftActionResult =
    ShiftActionResult.Failure(ShiftActionError.PERSISTENCE_FAILED, "Shift storage is not configured.")
}

private object EmptyReportingRepository : ReportingRepository {
  override suspend fun getPeriodSummary(
    businessId: String,
    dateRange: ResolvedDateRange,
  ): SalesPeriodSummary = SalesPeriodSummary()

  override suspend fun getSalesTrend(
    businessId: String,
    dateRange: ResolvedDateRange,
    granularity: TrendGranularity,
    timeZone: TimeZone,
    maxSourceRows: Int,
  ): SalesTrendReport = SalesTrendReport(granularity = granularity)

  override suspend fun getProductPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    sort: ProductPerformanceSort,
    limit: Int,
    offset: Int,
  ): ProductPerformancePage = ProductPerformancePage()

  override suspend fun getCashierPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int,
    offset: Int,
  ): CashierPerformancePage = CashierPerformancePage()

  override suspend fun getShiftPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int,
    offset: Int,
  ): ShiftPerformancePage = ShiftPerformancePage()

  override suspend fun getTransactionsForExport(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int,
  ): Pair<List<ReportExportTransactionRow>, Boolean> = emptyList<ReportExportTransactionRow>() to false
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
  transactionHistoryRepository: TransactionHistoryRepository? = null,
  reportingRepository: ReportingRepository? = null,
  ownerSyncCoordinator: OwnerSyncCoordinator? = null,
  ownerV2IdentityStore: OwnerV2IdentityStore? = null,
  preAuthPairingController: OwnerV2PreAuthPairingController? = null,
  networkHelper: OwnerV2NetworkHelper? = null,
  staffAndShiftRepository: StaffAndShiftRepository? = null,
  receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
  diagnosticsProvider: SystemHealthDiagnosticsProvider? = null,
  maintenanceManager: DatabaseMaintenanceManager? = null,
  backupManager: PortableBackupManager? = null,
  backupRotationManager: BackupRotationManager? = null,
  onDatabaseRestored: () -> Unit = {},
  onSaleCompleted: (() -> Unit)? = null,
  financialConfigStorage: FinancialConfigStorage? = null,
  productImageStorage: ProductImageStorage? = null,
  liveConnectionStateFlow: StateFlow<OwnerLiveConnectionState>? = null,
  onManualSyncResult: ((SyncRunResult) -> Unit)? = null,
  onPairingStateChanged: (() -> Unit)? = null,
  qrOrderingRepository: QrOrderingRepository? = null,
  qrHostController: QrHostController? = null,
  waiterRemoteClient: WaiterRemoteClient? = null,
  qrTokenStorage: QrTokenStorage? = null,
  onStartStaffSession: ((CashierSession) -> Unit)? = null,
  refundRepository: RefundRepository? = null,
  stockTransferRepository: StockTransferRepository? = null,
  inventoryLedgerRepository: InventoryLedgerRepository? = null,
  customerRepository: CustomerRepository? = null,
  dailyRollupRebuilder: DailyRollupRebuilder? = null,
  auditLogger: SecurityAuditLogger? = null,
  saleDao: SaleDao? = null,
  catalogDao: CatalogDao? = null,
  refundDao: RefundDao? = null,
  stockTransferDao: StockTransferDao? = null,
  inventoryMovementDao: InventoryMovementDao? = null,
  auditAndEventDao: AuditAndEventDao? = null,
  mainDbFile: File? = null,
  qrDbFile: File? = null,
  productImagesDir: File? = null,
  backupStagingDir: File? = null,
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
      val loginContext = LocalContext.current
      val loginViewModel: LoginViewModel = viewModel(
        factory = LoginViewModel.Factory(
          sessionManager = sessionManager,
          preAuthPairingController = preAuthPairingController,
          networkHelper = networkHelper,
        ),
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

      var isStaffLoginOpen by remember { mutableStateOf(false) }
      if (isStaffLoginOpen) {
        val defaultBiz = ownerV2IdentityStore?.loadConfig()?.businessId.orEmpty()
        StaffLoginDialog(
          defaultBusinessId = defaultBiz,
          qrRepository = qrOrderingRepository,
          waiterRemoteClient = waiterRemoteClient,
          tokenStorage = qrTokenStorage,
          onAuthenticated = { staffSession ->
            isStaffLoginOpen = false
            onStartStaffSession?.invoke(staffSession)
          },
          onDismiss = { isStaffLoginOpen = false },
        )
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
        onScanOwnerQrClick = loginViewModel::onOpenQrScanner,
        onDismissQrScanner = loginViewModel::onDismissQrScanner,
        onQrScanned = loginViewModel::onQrScanned,
        onCheckApprovalStatus = loginViewModel::onCheckApprovalStatus,
        onRecheckNetworkAndPair = loginViewModel::onRecheckNetworkAndPair,
        onOpenWifiSettings = { loginViewModel.onOpenWifiSettings(loginContext) },
        onConfirmReplaceExistingOwner = loginViewModel::onConfirmReplaceExistingOwner,
        onCancelReplaceExistingOwner = loginViewModel::onCancelReplaceExistingOwner,
        onDismissPairingBanner = loginViewModel::onDismissPairingBanner,
        onOpenStaffLogin = if (qrOrderingRepository != null || waiterRemoteClient != null) {
          { isStaffLoginOpen = true }
        } else {
          null
        },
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
        onSwitchCashierConfirmed = {
          sessionManager.prepareCashierSwitch()
        },
        catalogRepository = catalogRepository,
        salesSummaryRepository = salesSummaryRepository,
        cartRepository = cartRepository,
        saleFinalizer = saleFinalizer,
        transactionHistoryRepository = transactionHistoryRepository,
        reportingRepository = reportingRepository,
        ownerSyncCoordinator = ownerSyncCoordinator,
        ownerV2IdentityStore = ownerV2IdentityStore,
        staffAndShiftRepository = staffAndShiftRepository,
        receiptPrinter = receiptPrinter,
        diagnosticsProvider = diagnosticsProvider,
        maintenanceManager = maintenanceManager,
        backupManager = backupManager,
        backupRotationManager = backupRotationManager,
        onDatabaseRestored = onDatabaseRestored,
        onSaleCompleted = onSaleCompleted,
        financialConfigStorage = financialConfigStorage,
        productImageStorage = productImageStorage,
        liveConnectionStateFlow = liveConnectionStateFlow,
        onManualSyncResult = onManualSyncResult,
        onPairingStateChanged = onPairingStateChanged,
        qrOrderingRepository = qrOrderingRepository,
        qrHostController = qrHostController,
        waiterRemoteClient = waiterRemoteClient,
        qrTokenStorage = qrTokenStorage,
        refundRepository = refundRepository,
        stockTransferRepository = stockTransferRepository,
        inventoryLedgerRepository = inventoryLedgerRepository,
        customerRepository = customerRepository,
        dailyRollupRebuilder = dailyRollupRebuilder,
        auditLogger = auditLogger,
        saleDao = saleDao,
        catalogDao = catalogDao,
        refundDao = refundDao,
        stockTransferDao = stockTransferDao,
        inventoryMovementDao = inventoryMovementDao,
        auditAndEventDao = auditAndEventDao,
        mainDbFile = mainDbFile,
        qrDbFile = qrDbFile,
        productImagesDir = productImagesDir,
        backupStagingDir = backupStagingDir,
        modifier = modifier,
      )
    }
  }
}

/**
 * Reusable Kurt & Jambo Cashier application shell.
 * Handles edge-to-edge system bar insets, Navigation Compose backstack state restoration,
 * live cart count badge, Product Details, Checkout, Sale Success, Transaction History & Details,
 * Owner Sync, Profile & Shift Operations, Receipt preview overlays, and the raised bottom nav.
 */
@Composable
fun KJAppShell(
  modifier: Modifier = Modifier,
  navController: NavHostController = rememberNavController(),
  activeSession: CashierSession? = null,
  onLogoutConfirmed: (() -> Unit)? = null,
  onSwitchCashierConfirmed: (() -> Unit)? = null,
  catalogRepository: CatalogRepository? = null,
  salesSummaryRepository: SalesSummaryRepository? = null,
  cartRepository: CartRepository? = null,
  saleFinalizer: SaleFinalizerRepository? = null,
  transactionHistoryRepository: TransactionHistoryRepository? = null,
  reportingRepository: ReportingRepository? = null,
  ownerSyncCoordinator: OwnerSyncCoordinator? = null,
  ownerV2IdentityStore: OwnerV2IdentityStore? = null,
  staffAndShiftRepository: StaffAndShiftRepository? = null,
  receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
  diagnosticsProvider: SystemHealthDiagnosticsProvider? = null,
  maintenanceManager: DatabaseMaintenanceManager? = null,
  backupManager: PortableBackupManager? = null,
  backupRotationManager: BackupRotationManager? = null,
  onDatabaseRestored: () -> Unit = {},
  onSaleCompleted: (() -> Unit)? = null,
  financialConfigStorage: FinancialConfigStorage? = null,
  productImageStorage: ProductImageStorage? = null,
  liveConnectionStateFlow: StateFlow<OwnerLiveConnectionState>? = null,
  onManualSyncResult: ((SyncRunResult) -> Unit)? = null,
  onPairingStateChanged: (() -> Unit)? = null,
  qrOrderingRepository: QrOrderingRepository? = null,
  qrHostController: QrHostController? = null,
  waiterRemoteClient: WaiterRemoteClient? = null,
  qrTokenStorage: QrTokenStorage? = null,
  refundRepository: RefundRepository? = null,
  stockTransferRepository: StockTransferRepository? = null,
  inventoryLedgerRepository: InventoryLedgerRepository? = null,
  customerRepository: CustomerRepository? = null,
  dailyRollupRebuilder: DailyRollupRebuilder? = null,
  auditLogger: SecurityAuditLogger? = null,
  saleDao: SaleDao? = null,
  catalogDao: CatalogDao? = null,
  refundDao: RefundDao? = null,
  stockTransferDao: StockTransferDao? = null,
  inventoryMovementDao: InventoryMovementDao? = null,
  auditAndEventDao: AuditAndEventDao? = null,
  mainDbFile: File? = null,
  qrDbFile: File? = null,
  productImagesDir: File? = null,
  backupStagingDir: File? = null,
) {
  val context = LocalContext.current

  // Hard RBAC gate: Waiter accounts inside the single Cashier APK ONLY see WaiterWorkspaceScreen.
  // POS, Cart, Checkout, Receipts, Reports, Sync, Inventory, and Admin controls are NEVER composed.
  if (activeSession?.isWaiterSession == true) {
    val nsdHelper = remember(context) { QrNsdManagerHelper(context) }
    val waiterVm: QrOrderingViewModel = viewModel(
      key = "waiter_qr_vm_${activeSession.sessionId}",
      factory = QrOrderingViewModel.Factory(
        activeSession = activeSession,
        repository = qrOrderingRepository,
        hostController = null,
        waiterRemoteClient = waiterRemoteClient,
        tokenStorage = qrTokenStorage,
        nsdHelper = nsdHelper,
      ),
    )
    val waiterState by waiterVm.uiState.collectAsStateWithLifecycle()
    val waiterProductImagePaths by produceState<Map<String, String>>(
      initialValue = emptyMap(),
      key1 = catalogRepository,
      key2 = activeSession.businessId,
    ) {
      val biz = activeSession.businessId?.trim().orEmpty()
      value = if (catalogRepository != null && biz.isNotEmpty()) {
        withContext(Dispatchers.IO) {
          runCatching { catalogRepository.getProductImagePaths(biz) }.getOrDefault(emptyMap())
        }
      } else {
        emptyMap()
      }
    }
    CompositionLocalProvider(LocalProductImageStorage provides productImageStorage) {
      WaiterWorkspaceScreen(
        session = activeSession,
        uiState = waiterState,
        productImagePaths = waiterProductImagePaths,
        onSelectOrderFilter = waiterVm::selectOrderFilter,
        onAdvanceOrderStatus = waiterVm::advanceOrderStatus,
        onOpenReportPaymentDialog = waiterVm::openReportPaymentDialog,
        onDismissReportPaymentDialog = waiterVm::dismissReportPaymentDialog,
        onSubmitPaymentReport = waiterVm::submitPaymentReport,
        onRefreshRemote = waiterVm::refreshRemoteOrders,
        onRediscoverHost = waiterVm::rediscoverCashierHost,
        onClearFeedback = waiterVm::clearFeedback,
        onSignOut = {
          qrTokenStorage?.clearWaiterHostConfig()
          onLogoutConfirmed?.invoke()
        },
        modifier = modifier
          .fillMaxSize()
          .windowInsetsPadding(WindowInsets.safeDrawing),
      )
    }
    return
  }
  val effectiveCatalogRepo = catalogRepository ?: EmptyCatalogRepository
  val effectiveSummaryRepo = salesSummaryRepository ?: EmptySalesSummaryRepository
  val effectiveCartRepo = remember(cartRepository) { cartRepository ?: InMemoryCartRepository() }
  val effectiveHistoryRepo = transactionHistoryRepository ?: EmptyTransactionHistoryRepository
  val effectiveReportingRepo = reportingRepository ?: EmptyReportingRepository
  val effectiveSyncCoordinator = ownerSyncCoordinator ?: EmptyOwnerSyncCoordinator
  val effectiveStaffShiftRepo = staffAndShiftRepository ?: EmptyStaffAndShiftRepository

  val cartItemCount by effectiveCartRepo.totalItemCount.collectAsStateWithLifecycle()
  val pendingSyncCountFlow = remember(effectiveSyncCoordinator, activeSession?.businessId) {
    val biz = activeSession?.businessId?.trim().orEmpty()
    if (biz.isBlank()) {
      flowOf(0)
    } else {
      effectiveSyncCoordinator.observeCounts(biz).map { counts ->
        counts.pendingCount + counts.inProgressCount + counts.failedCount
      }
    }
  }

  val salesViewModel: SalesViewModel = viewModel(
    key = "sales_vm_${activeSession?.sessionId ?: "anonymous"}",
    factory = SalesViewModel.Factory(
      catalogRepository = effectiveCatalogRepo,
      salesSummaryRepository = effectiveSummaryRepo,
      cartRepository = effectiveCartRepo,
      activeSession = activeSession,
      saleFinalizer = saleFinalizer,
      financialConfigStorage = financialConfigStorage,
      onSaleCompleted = onSaleCompleted,
      liveConnectionStateFlow = liveConnectionStateFlow,
      pendingSyncCountFlow = pendingSyncCountFlow,
    ),
  )

  val checkoutViewModel: CheckoutViewModel = viewModel(
    key = "checkout_vm_${activeSession?.sessionId ?: "anonymous"}",
    factory = CheckoutViewModel.Factory(
      cartRepository = effectiveCartRepo,
      saleFinalizer = saleFinalizer,
      activeSession = activeSession,
      receiptPrinter = receiptPrinter,
      onSaleCompleted = onSaleCompleted,
    ),
  )
  val checkoutUiState by checkoutViewModel.uiState.collectAsStateWithLifecycle()

  var activeProductDetails by remember(activeSession?.sessionId) { mutableStateOf<CatalogProduct?>(null) }
  var isCheckoutVisible by remember(activeSession?.sessionId) { mutableStateOf(false) }
  var activeTransactionSaleId by remember(activeSession?.sessionId) { mutableStateOf<String?>(null) }
  var isReportsVisible by remember(activeSession?.sessionId) { mutableStateOf(false) }
  var isSystemHealthVisible by remember(activeSession?.sessionId) { mutableStateOf(false) }
  var isQrOrderingVisible by remember(activeSession?.sessionId) { mutableStateOf(false) }
  var isOperationsVisible by remember(activeSession?.sessionId) { mutableStateOf(false) }
  var operationsInitialSaleId by remember(activeSession?.sessionId) { mutableStateOf<String?>(null) }
  var operationsInitialTab by remember(activeSession?.sessionId) { mutableStateOf(OperationsTab.REFUNDS) }

  val qrBusinessId = activeSession?.businessId?.trim().orEmpty()
  val pendingQrOrdersCount by remember(qrOrderingRepository, qrBusinessId) {
    if (qrOrderingRepository != null && qrBusinessId.isNotBlank()) {
      qrOrderingRepository.observePendingOrderCount(qrBusinessId)
    } else {
      flowOf(0)
    }
  }.collectAsStateWithLifecycle(initialValue = 0)

  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = KJDestination.fromRoute(backStackEntry?.destination?.route)

  val navigateToTab: (KJDestination) -> Unit = { destination ->
    activeProductDetails = null
    activeTransactionSaleId = null
    isReportsVisible = false
    isQrOrderingVisible = false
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

  CompositionLocalProvider(LocalProductImageStorage provides productImageStorage) {
  Scaffold(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background),
    containerColor = KJColors.Background,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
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
            onQuickSellQuantityChange = salesViewModel::onQuickSellQuantityChange,
            onQuickSellCashInputChange = salesViewModel::onQuickSellCashInputChange,
            onQuickSellSubmit = salesViewModel::onQuickSellSubmit,
            onShareReceipt = { receipt ->
              ReceiptShareHelper.shareReceiptText(context, receipt)
            },
            onOpenQrOrdering = if (qrOrderingRepository != null) {
              { isQrOrderingVisible = true }
            } else {
              null
            },
            onOpenOperations = if (refundRepository != null || stockTransferRepository != null || customerRepository != null) {
              {
                operationsInitialSaleId = null
                operationsInitialTab = OperationsTab.REFUNDS
                isOperationsVisible = true
              }
            } else {
              null
            },
            pendingQrOrdersCount = pendingQrOrdersCount,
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
          val historyViewModel: TransactionHistoryViewModel = viewModel(
            key = "history_vm_${activeSession?.sessionId ?: "anonymous"}",
            factory = TransactionHistoryViewModel.Factory(
              repository = effectiveHistoryRepo,
              activeSession = activeSession,
            ),
          )
          val historyUiState by historyViewModel.uiState.collectAsStateWithLifecycle()
          TransactionHistoryScreen(
            uiState = historyUiState,
            onSearchQueryChange = historyViewModel::onSearchQueryChange,
            onClearSearch = historyViewModel::onClearSearch,
            onDatePresetSelected = historyViewModel::onDatePresetSelected,
            onApplyCustomDateRange = historyViewModel::onApplyCustomDateRange,
            onDismissCustomDateDialog = historyViewModel::onDismissCustomDateDialog,
            onPaymentMethodSelected = historyViewModel::onPaymentMethodFilterSelected,
            onToggleFilterSheet = historyViewModel::onToggleFilterSheet,
            onClearAllFilters = historyViewModel::onClearAllFilters,
            onTransactionClick = { saleId -> activeTransactionSaleId = saleId },
            onLoadMore = historyViewModel::onLoadMore,
            onRetry = historyViewModel::onRetry,
            onOpenReports = { isReportsVisible = true },
          )
        }
        composable(KJDestination.ROUTE_SYNC) {
          val syncViewModel: SyncViewModel = viewModel(
            key = "sync_vm_${activeSession?.sessionId ?: "anonymous"}",
            factory = SyncViewModel.Factory(
              coordinator = effectiveSyncCoordinator,
              activeSession = activeSession,
              ownerV2IdentityStore = ownerV2IdentityStore,
              liveConnectionStateFlow = liveConnectionStateFlow,
              onManualSyncResult = onManualSyncResult,
              onPairingStateChanged = onPairingStateChanged,
            ),
          )
          val syncUiState by syncViewModel.uiState.collectAsStateWithLifecycle()
          SyncScreen(
            uiState = syncUiState,
            onConnectClick = syncViewModel::onOpenPairingDialog,
            onDismissPairingDialog = syncViewModel::onDismissPairingDialog,
            onPairingPayloadChange = syncViewModel::onPairingPayloadChange,
            onSubmitPairing = syncViewModel::onSubmitPairing,
            onSyncNow = syncViewModel::onSyncNow,
            onRetryFailed = syncViewModel::onRetryFailed,
            onRequestUnpair = syncViewModel::onRequestUnpair,
            onDismissUnpairDialog = syncViewModel::onDismissUnpairDialog,
            onConfirmUnpair = syncViewModel::onConfirmUnpair,
            onOpenQrScanner = syncViewModel::onOpenQrScanner,
            onDismissQrScanner = syncViewModel::onDismissQrScanner,
            onQrCodeScanned = syncViewModel::onQrCodeScanned,
            onSetManualPairingMode = syncViewModel::onSetManualPairingMode,
            onManualHostChange = syncViewModel::onManualHostChange,
            onManualPortChange = syncViewModel::onManualPortChange,
            onManualBusinessIdChange = syncViewModel::onManualBusinessIdChange,
            onManualPublicKeyChange = syncViewModel::onManualPublicKeyChange,
            onManualPairingTokenChange = syncViewModel::onManualPairingTokenChange,
            onManualOwnerPinChange = syncViewModel::onManualOwnerPinChange,
            onCheckApprovalStatus = syncViewModel::onCheckApprovalStatus,
            onConfirmReplaceOwner = syncViewModel::onConfirmReplaceExistingOwner,
            onDismissConflictDialog = syncViewModel::onDismissConflictDialog,
          )
        }
        composable(KJDestination.ROUTE_PROFILE) {
          val profileViewModel: ProfileViewModel = viewModel(
            key = "profile_vm_${activeSession?.sessionId ?: "anonymous"}",
            factory = ProfileViewModel.Factory(
              staffAndShiftRepository = effectiveStaffShiftRepo,
              ownerSyncCoordinator = effectiveSyncCoordinator,
              activeSession = activeSession,
            ),
          )
          val profileUiState by profileViewModel.uiState.collectAsStateWithLifecycle()
          ProfileScreen(
            uiState = profileUiState,
            onStartShift = profileViewModel::onStartShift,
            onRequestEndShift = profileViewModel::onRequestEndShift,
            onDismissEndShiftDialog = profileViewModel::onDismissEndShiftDialog,
            onConfirmEndShift = profileViewModel::onConfirmEndShift,
            onOpenPermissionsDialog = profileViewModel::onOpenPermissionsDialog,
            onDismissPermissionsDialog = profileViewModel::onDismissPermissionsDialog,
            onRequestSwitchCashier = profileViewModel::onRequestSwitchCashier,
            onDismissSwitchCashierDialog = profileViewModel::onDismissSwitchCashierDialog,
            onConfirmSwitchCashier = {
              profileViewModel.onDismissSwitchCashierDialog()
              (onSwitchCashierConfirmed ?: onLogoutConfirmed)?.invoke()
            },
            onRequestLogout = profileViewModel::onRequestLogout,
            onDismissLogoutDialog = profileViewModel::onDismissLogoutDialog,
            onConfirmLogout = {
              profileViewModel.onDismissLogoutDialog()
              onLogoutConfirmed?.invoke()
            },
            onOpenReports = { isReportsVisible = true },
            onOpenSystemHealth = { isSystemHealthVisible = true },
            onOpenQrOrdering = if (qrOrderingRepository != null) {
              { isQrOrderingVisible = true }
            } else {
              null
            },
            pendingQrOrdersCount = pendingQrOrdersCount,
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

      // Full-screen Batch 6 Transaction Details & Receipt Re-preview (hides bottom nav while active)
      activeTransactionSaleId?.let { selectedSaleId ->
        val detailsViewModel: TransactionDetailsViewModel = viewModel(
          key = "tx_detail_vm_${activeSession?.sessionId ?: "anonymous"}_$selectedSaleId",
          factory = TransactionDetailsViewModel.Factory(
            saleId = selectedSaleId,
            repository = effectiveHistoryRepo,
            activeSession = activeSession,
            receiptPrinter = receiptPrinter,
          ),
        )
        val detailsUiState by detailsViewModel.uiState.collectAsStateWithLifecycle()
        val detailReceipt = detailsUiState.receipt
        val shareDetailReceipt: () -> Unit = {
          if (detailReceipt != null) {
            when (val shareResult = ReceiptShareHelper.shareReceiptText(context, detailReceipt)) {
              ReceiptShareResult.Launched -> detailsViewModel.clearFeedback()
              is ReceiptShareResult.Unavailable -> detailsViewModel.onShareFeedback(
                shareResult.message,
                isError = true,
              )
            }
          }
        }

        TransactionDetailsScreen(
          uiState = detailsUiState,
          onBack = { activeTransactionSaleId = null },
          onRetry = detailsViewModel::loadDetail,
          onViewReceipt = detailsViewModel::onOpenReceipt,
          onPrintReceipt = detailsViewModel::onPrintReceipt,
          onShareReceipt = shareDetailReceipt,
          onRefundSale = if (refundRepository != null) {
            { saleId ->
              activeTransactionSaleId = null
              operationsInitialSaleId = saleId
              operationsInitialTab = OperationsTab.REFUNDS
              isOperationsVisible = true
            }
          } else {
            null
          },
          modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        )

        if (detailsUiState.isReceiptDialogVisible && detailReceipt != null) {
          KJReceiptPreviewDialog(
            receipt = detailReceipt,
            onDismiss = detailsViewModel::onDismissReceipt,
            onPrint = detailsViewModel::onPrintReceipt,
            onShare = shareDetailReceipt,
            isPrinting = detailsUiState.isPrinting,
            feedbackMessage = detailsUiState.receiptFeedback,
            isFeedbackError = detailsUiState.isFeedbackError,
          )
        }
      }

      // Full-screen Batch 9 Reports & Analytics overlay (hides bottom nav while active)
      if (isReportsVisible) {
        val reportsViewModel: ReportsViewModel = viewModel(
          key = "reports_vm_${activeSession?.sessionId ?: "anonymous"}",
          factory = ReportsViewModel.Factory(
            repository = effectiveReportingRepo,
            activeSession = activeSession,
          ),
        )
        val reportsUiState by reportsViewModel.uiState.collectAsStateWithLifecycle()
        ReportsScreen(
          uiState = reportsUiState,
          onBack = { isReportsVisible = false },
          onSectionSelected = reportsViewModel::onSectionSelected,
          onDatePresetSelected = reportsViewModel::onDatePresetSelected,
          onApplyCustomDateRange = reportsViewModel::onApplyCustomDateRange,
          onDismissCustomDateDialog = reportsViewModel::onDismissCustomDateDialog,
          onGranularitySelected = reportsViewModel::onGranularitySelected,
          onProductSortSelected = reportsViewModel::onProductSortSelected,
          onLoadMoreProducts = reportsViewModel::onLoadMoreProducts,
          onLoadMoreCashiers = reportsViewModel::onLoadMoreCashiers,
          onLoadMoreShifts = reportsViewModel::onLoadMoreShifts,
          onRefresh = reportsViewModel::refresh,
          onOpenExportDialog = reportsViewModel::onOpenExportDialog,
          onDismissExportDialog = reportsViewModel::onDismissExportDialog,
          onBuildExportPayload = reportsViewModel::buildExportPayload,
          onExportSaveResult = reportsViewModel::onSaveResult,
          modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        )
      }

      if (isSystemHealthVisible) {
        val syncSnapshot by effectiveSyncCoordinator.observeSnapshot()
          .collectAsStateWithLifecycle(initialValue = com.example.domain.sync.OwnerPairingSnapshot())
        com.example.ui.screens.SystemHealthAndBackupScreen(
          businessId = activeSession?.businessId?.takeIf { it.isNotBlank() },
          ownerPaired = syncSnapshot.pairingRecord != null,
          lastSyncAttemptEpochMs = syncSnapshot.syncMetadata.lastSyncAttemptEpochMs,
          diagnosticsProvider = diagnosticsProvider,
          maintenanceManager = maintenanceManager,
          backupManager = backupManager,
          backupRotationManager = backupRotationManager,
          onBack = { isSystemHealthVisible = false },
          onDatabaseRestored = onDatabaseRestored,
          mainDbFile = mainDbFile,
          qrDbFile = qrDbFile,
          productImagesDir = productImagesDir,
          backupStagingDir = backupStagingDir,
          financialConfigStorage = financialConfigStorage,
          dailyRollupRebuilder = dailyRollupRebuilder,
          auditLogger = auditLogger,
          actorStaffId = activeSession?.cashierId ?: "CASHIER",
          actorStaffName = activeSession?.displayName ?: "Cashier",
          actorRole = activeSession?.role ?: "CASHIER",
          modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        )
      }

      if (isQrOrderingVisible && qrOrderingRepository != null) {
        val qrViewModel: QrOrderingViewModel = viewModel(
          key = "cashier_qr_vm_${activeSession?.sessionId ?: "anonymous"}",
          factory = QrOrderingViewModel.Factory(
            activeSession = activeSession,
            repository = qrOrderingRepository,
            hostController = qrHostController,
            waiterRemoteClient = waiterRemoteClient,
            tokenStorage = qrTokenStorage,
          ),
        )
        val qrUiState by qrViewModel.uiState.collectAsStateWithLifecycle()
        QrOrdersAndTablesScreen(
          uiState = qrUiState,
          onBack = { isQrOrderingVisible = false },
          onSelectTab = qrViewModel::selectTab,
          onSelectOrderFilter = qrViewModel::selectOrderFilter,
          onAdvanceOrderStatus = qrViewModel::advanceOrderStatus,
          onOpenSettleDialog = qrViewModel::openSettleDialog,
          onDismissSettleDialog = qrViewModel::dismissSettleDialog,
          onSettleCashInputChange = qrViewModel::onSettleCashInputChange,
          onConfirmSettleOrder = qrViewModel::confirmSettleOrderAsCash,
          onDismissSettleReceipt = qrViewModel::dismissSettleReceipt,
          onCreateTable = qrViewModel::createTable,
          onRotateTableQr = qrViewModel::rotateTableQr,
          onToggleTableActive = qrViewModel::toggleTableActive,
          onAssignWaiterToTable = qrViewModel::assignWaiterToTable,
          onOpenTableQrModal = qrViewModel::openTableQrModal,
          onCloseTableQrModal = qrViewModel::closeTableQrModal,
          onSaveStaffAccount = qrViewModel::saveStaffAccount,
          onDeactivateStaffAccount = qrViewModel::deactivateStaffAccount,
          onStartServer = qrViewModel::startQrServer,
          onStopServer = qrViewModel::stopQrServer,
          onRefreshNetwork = qrViewModel::refreshNetworkAddress,
          onToggleStaffTokenVisibility = qrViewModel::toggleStaffTokenVisibility,
          onRotateStaffToken = qrViewModel::rotateStaffToken,
          onClearFeedback = qrViewModel::clearFeedback,
          modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        )
      }

      if (isOperationsVisible) {
        val opsViewModel: OperationsViewModel = viewModel(
          key = "ops_vm_${activeSession?.sessionId ?: "anonymous"}_${operationsInitialSaleId ?: "none"}_${operationsInitialTab.name}",
          factory = OperationsViewModel.Factory(
            activeSession = activeSession,
            refundRepository = refundRepository,
            stockTransferRepository = stockTransferRepository,
            inventoryLedgerRepository = inventoryLedgerRepository,
            customerRepository = customerRepository,
            dailyRollupRebuilder = dailyRollupRebuilder,
            saleDao = saleDao,
            catalogDao = catalogDao,
            refundDao = refundDao,
            stockTransferDao = stockTransferDao,
            inventoryMovementDao = inventoryMovementDao,
            auditAndEventDao = auditAndEventDao,
            initialSaleId = operationsInitialSaleId,
            initialTab = operationsInitialTab,
          ),
        )
        val opsUiState by opsViewModel.uiState.collectAsStateWithLifecycle()
        OperationsHubScreen(
          uiState = opsUiState,
          onBack = { isOperationsVisible = false },
          onSelectTab = opsViewModel::selectTab,
          onRefresh = opsViewModel::refreshAll,
          onSelectSale = opsViewModel::selectSale,
          onSubmitRefund = opsViewModel::submitRefundOrVoid,
          onCreateTransfer = opsViewModel::createTransfer,
          onAuthorizeTransfer = opsViewModel::authorizeTransfer,
          onDispatchTransfer = opsViewModel::dispatchTransfer,
          onReceiveTransfer = opsViewModel::receiveTransfer,
          onRejectTransfer = opsViewModel::rejectTransfer,
          onReverseTransfer = opsViewModel::reverseTransfer,
          onSelectProduct = opsViewModel::selectProduct,
          onRecordAdjustment = opsViewModel::recordInventoryAdjustment,
          onCustomerSearchChange = opsViewModel::updateCustomerSearch,
          onCreateCustomer = opsViewModel::createCustomer,
          onMergeCustomers = opsViewModel::mergeCustomers,
          onRebuildRollups = opsViewModel::rebuildDailyRollups,
          modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        )
      }

      if (activeProductDetails == null && !isCheckoutVisible && activeTransactionSaleId == null && !isReportsVisible && !isSystemHealthVisible && !isQrOrderingVisible && !isOperationsVisible) {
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
}
