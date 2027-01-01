package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.data.auth.SessionManager
import com.example.data.backup.BackupRotationManager
import com.example.data.backup.EncryptedBackupCrypto
import com.example.data.backup.PortableBackupManager
import com.example.data.cache.CacheHygieneManager
import com.example.data.cart.RoomCartRepository
import com.example.data.catalog.ProductImageStorage
import com.example.data.diagnostics.DataReconciliationService
import com.example.data.diagnostics.SystemHealthDiagnosticsProvider
import com.example.data.history.RoomTransactionHistoryRepository
import com.example.data.local.BusinessEventRecorder
import com.example.data.local.CustomerRepository
import com.example.data.local.DailyRollupRebuilder
import com.example.data.local.DatabaseMaintenanceManager
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.InventoryLedgerRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.MaintenanceJobService
import com.example.data.local.RefundRepository
import com.example.data.local.RoomCatalogRepository
import com.example.data.local.RoomSalesSummaryRepository
import com.example.data.local.SecurityAuditLogger
import com.example.data.local.StockTransferRepository
import com.example.data.local.StorageGuard
import com.example.data.payment.RoomSaleRepository
import com.example.data.reporting.RoomReportingRepository
import com.example.data.security.KeystoreFinancialConfigStorage
import com.example.data.security.KeystoreOwnerPairingStorage
import com.example.data.security.KeystoreSessionStorage
import com.example.data.staff.RoomStaffAndShiftRepository
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.AndroidOwnerV2NetworkHelper
import com.example.data.sync.v2.KeystoreOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerEndpointResolver
import com.example.data.sync.v2.LanV2OwnerPairingGateway
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.OwnerV2AutoSyncManager
import com.example.data.sync.v2.OwnerV2CashierAuthRepository
import com.example.data.sync.v2.OwnerV2IdentityStore
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2NetworkMonitor
import com.example.data.sync.v2.OwnerV2PreAuthPairingController
import com.example.data.sync.v2.OwnerV2SyncDiagnostics
import com.example.data.sync.v2.RoomBackedOwnerV2IdentityStore
import com.example.data.sync.v2.RoomOwnerV2CatalogVersionStore
import com.example.data.qr.KeystoreQrTokenStorage
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.QrHostController
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.WaiterRemoteClient
import com.example.domain.auth.SessionState
import com.example.ui.navigation.KJAppRoot
import com.example.ui.theme.KurtJamboCashierTheme

class MainActivity : ComponentActivity() {
  private lateinit var sessionManager: SessionManager
  private lateinit var ownerV2IdentityStore: OwnerV2IdentityStore
  private lateinit var ownerSyncCoordinator: RoomOwnerSyncCoordinator
  private var autoSyncManager: OwnerV2AutoSyncManager? = null
  private var networkMonitor: OwnerV2NetworkMonitor? = null
  private var qrHostController: QrHostController? = null
  @Volatile
  private var qrOrderingRepositoryRef: QrOrderingRepository? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.light(
        scrim = Color.TRANSPARENT,
        darkScrim = Color.TRANSPARENT,
      ),
      navigationBarStyle = SystemBarStyle.light(
        scrim = Color.TRANSPARENT,
        darkScrim = Color.TRANSPARENT,
      ),
    )

    val database = KurtJamboDatabase.getInstance(applicationContext)
    val dbDir = applicationContext.getDatabasePath(KurtJamboDatabase.DATABASE_NAME).parentFile
      ?: applicationContext.filesDir
    val storageGuard = StorageGuard.default
    val catalogRepository = RoomCatalogRepository(
      dao = database.catalogDao(),
      storageGuard = storageGuard,
      storageDir = dbDir,
    )
    val salesSummaryRepository = RoomSalesSummaryRepository(
      dao = database.catalogDao(),
      saleDao = database.saleDao(),
    )
    val financialConfigStorage = KeystoreFinancialConfigStorage(applicationContext)
    val cartRepository = RoomCartRepository(
      cartDao = database.cartDao(),
      financialConfigStorage = financialConfigStorage,
    )
    val securityAuditLogger = SecurityAuditLogger(database.auditAndEventDao())
    val businessEventRecorder = BusinessEventRecorder(database.auditAndEventDao())
    val customerRepository = CustomerRepository(
      customerDao = database.customerDao(),
      auditLogger = securityAuditLogger,
    )
    val inventoryLedgerRepository = InventoryLedgerRepository(db = database)
    val stockTransferRepository = StockTransferRepository(
      db = database,
      auditLogger = securityAuditLogger,
      eventRecorder = businessEventRecorder,
    )
    val refundRepository = RefundRepository(
      db = database,
      auditLogger = securityAuditLogger,
      eventRecorder = businessEventRecorder,
    )
    val dailyRollupRebuilder = DailyRollupRebuilder(db = database)
    val saleRepository = RoomSaleRepository(
      saleDao = database.saleDao(),
      cartRepository = cartRepository,
      isDebugBuild = BuildConfig.DEBUG,
      storageGuard = storageGuard,
      storageDir = dbDir,
      catalogDao = database.catalogDao(),
      inventoryMovementDao = database.inventoryMovementDao(),
      auditAndEventDao = database.auditAndEventDao(),
      syncMetadataDao = database.syncMetadataDao(),
      customerDao = database.customerDao(),
      database = database,
    )
    val transactionHistoryRepository = RoomTransactionHistoryRepository(database.saleDao())
    val reportingRepository = RoomReportingRepository(database.reportingDao())
    val ownerPairingStorage = KeystoreOwnerPairingStorage(applicationContext)
    ownerV2IdentityStore = RoomBackedOwnerV2IdentityStore(
      delegate = KeystoreOwnerV2IdentityStore(applicationContext),
      syncMetadataDao = database.syncMetadataDao(),
    )
    val syncDiagnostics = OwnerV2SyncDiagnostics.default
    val ownerV2Client = OwnerV2LanClient(
      identityStore = ownerV2IdentityStore,
      diagnostics = syncDiagnostics,
    )
    val endpointResolver = LanV2OwnerEndpointResolver(
      context = applicationContext,
      client = ownerV2Client,
      identityStore = ownerV2IdentityStore,
      diagnostics = syncDiagnostics,
    )
    val ownerV2PairingGateway = LanV2OwnerPairingGateway(
      identityStore = ownerV2IdentityStore,
      client = ownerV2Client,
    )
    val catalogVersionStore = RoomOwnerV2CatalogVersionStore(
      context = applicationContext,
      syncMetadataDao = database.syncMetadataDao(),
    )
    val ownerV2SyncTransport = LanV2OwnerSyncTransport(
      identityStore = ownerV2IdentityStore,
      client = ownerV2Client,
      endpointResolver = endpointResolver,
      diagnostics = syncDiagnostics,
      catalogVersionStore = catalogVersionStore,
      productCategoryIdLookup = { businessId, productIds ->
        catalogRepository.getProductCategoryIds(businessId, productIds)
      },
      includeQrSecrets = true,
      needsTablesRefresh = { businessId ->
        qrOrderingRepositoryRef?.getTableCount(businessId) == 0
      },
    )
    val networkHelper = AndroidOwnerV2NetworkHelper(applicationContext)
    val preAuthPairingController = OwnerV2PreAuthPairingController(
      identityStore = ownerV2IdentityStore,
      client = ownerV2Client,
      pairingStorage = ownerPairingStorage,
      networkHelper = networkHelper,
    )

    val productImageStorage = ProductImageStorage(
      imagesDir = java.io.File(applicationContext.filesDir, ProductImageStorage.MEDIA_SUBDIR_PATH),
      legacyDirs = listOf(java.io.File(applicationContext.filesDir, ProductImageStorage.DIRECTORY_NAME)),
    )
    val qrDatabase = KjQrOrderingDatabase.getInstance(applicationContext)
    val menuCmsStore = com.example.data.qr.RoomQrMenuCmsStore(qrDatabase.qrMenuCmsDao())

    ownerSyncCoordinator = RoomOwnerSyncCoordinator(
      saleDao = database.saleDao(),
      saleFinalizer = saleRepository,
      catalogRepository = catalogRepository,
      pairingStorage = ownerPairingStorage,
      pairingGateway = ownerV2PairingGateway,
      syncTransport = ownerV2SyncTransport,
      diagnostics = syncDiagnostics,
      financialConfigStorage = financialConfigStorage,
      onFinancialConfigUpdated = { config ->
        cartRepository.applyFinancialConfig(
          businessId = config.businessId,
          currencyConfig = config.currencyConfig,
          taxConfiguration = config.toTaxConfiguration(),
          roundingMode = config.roundingMode,
          currencySymbol = config.currencySymbol,
        )
      },
      productImageStorage = productImageStorage,
      catalogVersionStore = catalogVersionStore,
      onTablesSynced = { businessId, tables, syncedAtEpochMs ->
        val repo = qrOrderingRepositoryRef ?: return@RoomOwnerSyncCoordinator 0
        val res = repo.syncOwnerTables(
          businessId = businessId,
          tables = tables,
          syncedAtEpochMs = syncedAtEpochMs,
        )
        res.acceptedCount + res.updatedCount
      },
      menuCmsStore = menuCmsStore,
    )
    val staffAndShiftRepository = RoomStaffAndShiftRepository(database.staffShiftDao())

    val ownerV2CashierAuthRepository = OwnerV2CashierAuthRepository(
      identityStore = ownerV2IdentityStore,
      client = ownerV2Client,
      endpointResolver = endpointResolver,
    )
    sessionManager = SessionManager(
      authRepository = ownerV2CashierAuthRepository,
      sessionStorage = KeystoreSessionStorage(applicationContext),
      isDebugBuild = BuildConfig.DEBUG,
    )
    sessionManager.restoreSession()

    autoSyncManager = OwnerV2AutoSyncManager(
      scope = lifecycleScope,
      identityStore = ownerV2IdentityStore,
      syncCoordinator = ownerSyncCoordinator,
      sessionProvider = { (sessionManager.sessionState.value as? SessionState.Authenticated)?.session },
      onInvalidateCachedSession = { ownerV2CashierAuthRepository.clearCachedSession() },
      diagnostics = syncDiagnostics,
    )

    val qrTokenStorage = KeystoreQrTokenStorage(applicationContext)
    val qrOrderingRepository = QrOrderingRepository(
      qrDao = qrDatabase.qrOrderingDao(),
      catalogDao = database.catalogDao(),
      saleDao = database.saleDao(),
      saleFinalizer = saleRepository,
      tokenStorage = qrTokenStorage,
      financialConfigStorage = financialConfigStorage,
      onSaleSettled = {
        autoSyncManager?.triggerSingleSync(forceImmediate = true)
      },
      menuCmsStore = menuCmsStore,
      inventoryMovementDao = database.inventoryMovementDao(),
      auditLogger = securityAuditLogger,
      database = database,
    )
    qrOrderingRepositoryRef = qrOrderingRepository
    val waiterRemoteClient = WaiterRemoteClient()
    val hostCtrl = QrHostController(
      context = applicationContext,
      repository = qrOrderingRepository,
      tokenStorage = qrTokenStorage,
      productImageStorage = productImageStorage,
      onStaffAuthEvent = { biz, action, outcome, actorId, details ->
        lifecycleScope.launch(Dispatchers.IO) {
          runCatching {
            securityAuditLogger.record(
              businessId = biz,
              actorStaffId = actorId,
              actorRole = "STAFF_LAN",
              actorName = actorId,
              deviceId = "LAN",
              actionType = action,
              outcome = outcome,
              sourceEntityType = "QR_SERVER",
              details = details,
            )
          }
        }
      },
    )
    qrHostController = hostCtrl

    networkMonitor = OwnerV2NetworkMonitor(
      context = applicationContext,
      onLocalNetworkAvailable = {
        autoSyncManager?.onNetworkChanged()
        qrHostController?.onNetworkChanged()
      },
      onLocalNetworkLost = {
        autoSyncManager?.onNetworkLost()
        qrHostController?.onNetworkChanged()
      },
    )

    val dbFile = applicationContext.getDatabasePath(KurtJamboDatabase.DATABASE_NAME)
    val qrDbFile = applicationContext.getDatabasePath(KjQrOrderingDatabase.DATABASE_NAME)
    val productImagesDir = java.io.File(applicationContext.filesDir, ProductImageStorage.MEDIA_SUBDIR_PATH)
    val backupStagingDir = java.io.File(applicationContext.filesDir, "backup_staging")
    val backupRotationManager = BackupRotationManager(
      prefs = applicationContext.getSharedPreferences(BackupRotationManager.PREFS_NAME, MODE_PRIVATE),
    )
    val maintenanceManager = DatabaseMaintenanceManager(
      dbFile = dbFile,
      writableDatabaseProvider = { KurtJamboDatabase.getInstance(applicationContext).openHelper.writableDatabase },
      pruneSyncedOutbox = { cutoffMs, minRetain ->
        KurtJamboDatabase.getInstance(applicationContext).saleDao().pruneSyncedOutboxBefore(
          cutoffEpochMs = cutoffMs,
          minRetainCount = minRetain,
        )
      },
      tempDirsProvider = { listOf(backupStagingDir, applicationContext.cacheDir) },
      storageGuard = storageGuard,
      prefs = applicationContext.getSharedPreferences(DatabaseMaintenanceManager.PREFS_NAME, MODE_PRIVATE),
      secondaryDbFile = qrDbFile,
      secondaryDbProvider = { KjQrOrderingDatabase.getInstance(applicationContext).openHelper.writableDatabase },
    )
    val backupManager = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = backupStagingDir,
      storageGuard = storageGuard,
      rotationManager = backupRotationManager,
      financialConfigStorage = financialConfigStorage,
    )
    val reconciliationService = DataReconciliationService(
      dbProvider = { KurtJamboDatabase.getInstance(applicationContext) },
      qrDbProvider = { KjQrOrderingDatabase.getInstance(applicationContext) },
      productImagesDir = productImagesDir,
    )
    val diagnosticsProvider = SystemHealthDiagnosticsProvider(
      dbFile = dbFile,
      databaseProvider = { KurtJamboDatabase.getInstance(applicationContext) },
      maintenanceManager = maintenanceManager,
      backupRotationManager = backupRotationManager,
      cacheHygieneManager = CacheHygieneManager.shared,
      storageGuard = storageGuard,
      syncDiagnostics = syncDiagnostics,
      qrDbFile = qrDbFile,
      qrDatabaseProvider = { KjQrOrderingDatabase.getInstance(applicationContext) },
      reconciliationService = reconciliationService,
      productImagesDir = productImagesDir,
      qrServerStatusProvider = { hostCtrl.status.value.statusMessage },
    )

    CacheHygieneManager.shared.configureCacheDirsProvider {
      listOf(applicationContext.cacheDir, backupStagingDir)
    }
    CacheHygieneManager.shared.configureImageCacheClearCallback {
      productImageStorage.clearMemoryCache()
    }

    // Passive, non-blocking startup cleanup & maintenance check (never runs VACUUM on startup).
    lifecycleScope.launch(Dispatchers.IO) {
      runCatching {
        EncryptedBackupCrypto.cleanupInterruptedStagingFiles(
          stagingDir = backupStagingDir,
          isProtected = { DatabaseRecoveryGate.isProtectedFile(it) },
        )
      }
      runCatching { productImageStorage.cleanupInterruptedTempFiles() }
      runCatching {
        DatabaseMaintenanceManager.scheduleIdleJobIfSupported(
          context = applicationContext,
          serviceClass = MaintenanceJobService::class.java,
        )
      }
      if (maintenanceManager.shouldRunMaintenance()) {
        runCatching {
          maintenanceManager.runMaintenancePass(
            allowVacuum = false,
            useTruncateCheckpoint = false,
          )
        }
      }
      val activeBiz = (sessionManager.sessionState.value as? SessionState.Authenticated)
        ?.session?.businessId?.takeIf { it.isNotBlank() }
        ?: ownerV2IdentityStore.loadConfig().businessId.takeIf { it.isNotBlank() }
      if (!activeBiz.isNullOrBlank()) {
        runCatching { qrOrderingRepository.reconcilePendingSettlements(activeBiz) }
      }
    }

    setContent {
      KurtJamboCashierTheme {
        KJAppRoot(
          sessionManager = sessionManager,
          catalogRepository = catalogRepository,
          salesSummaryRepository = salesSummaryRepository,
          cartRepository = cartRepository,
          saleFinalizer = saleRepository,
          transactionHistoryRepository = transactionHistoryRepository,
          reportingRepository = reportingRepository,
          ownerSyncCoordinator = ownerSyncCoordinator,
          ownerV2IdentityStore = ownerV2IdentityStore,
          preAuthPairingController = preAuthPairingController,
          networkHelper = networkHelper,
          staffAndShiftRepository = staffAndShiftRepository,
          diagnosticsProvider = diagnosticsProvider,
          maintenanceManager = maintenanceManager,
          backupManager = backupManager,
          backupRotationManager = backupRotationManager,
          onDatabaseRestored = { recreate() },
          onSaleCompleted = {
            autoSyncManager?.triggerSingleSync(forceImmediate = true)
          },
          financialConfigStorage = financialConfigStorage,
          productImageStorage = productImageStorage,
          liveConnectionStateFlow = autoSyncManager?.liveState,
          onManualSyncResult = { result -> autoSyncManager?.recordManualSyncResult(result) },
          onPairingStateChanged = { autoSyncManager?.refreshLiveStateFromStore() },
          qrOrderingRepository = qrOrderingRepository,
          qrHostController = hostCtrl,
          waiterRemoteClient = waiterRemoteClient,
          qrTokenStorage = qrTokenStorage,
          onStartStaffSession = { staffSession ->
            sessionManager.startAuthenticatedStaffSession(staffSession)
          },
          refundRepository = refundRepository,
          stockTransferRepository = stockTransferRepository,
          inventoryLedgerRepository = inventoryLedgerRepository,
          customerRepository = customerRepository,
          dailyRollupRebuilder = dailyRollupRebuilder,
          auditLogger = securityAuditLogger,
          saleDao = database.saleDao(),
          catalogDao = database.catalogDao(),
          refundDao = database.refundDao(),
          stockTransferDao = database.stockTransferDao(),
          inventoryMovementDao = database.inventoryMovementDao(),
          auditAndEventDao = database.auditAndEventDao(),
          mainDbFile = dbFile,
          qrDbFile = qrDbFile,
          productImagesDir = productImagesDir,
          backupStagingDir = backupStagingDir,
        )
      }
    }
  }

  override fun onStart() {
    super.onStart()
    networkMonitor?.start()
    autoSyncManager?.onAppForegrounded()
  }

  override fun onStop() {
    networkMonitor?.stop()
    autoSyncManager?.cancelPendingRetries()
    super.onStop()
  }

  override fun onResume() {
    super.onResume()
    if (::sessionManager.isInitialized) {
      sessionManager.verifyActiveSession()
    }
    autoSyncManager?.onAppForegrounded()
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    CacheHygieneManager.shared.onTrimMemory(level)
  }

  override fun onLowMemory() {
    super.onLowMemory()
    CacheHygieneManager.shared.onLowMemory()
  }

  override fun onDestroy() {
    if (!isChangingConfigurations) {
      qrHostController?.stopHosting(persistDisabled = false)
    }
    super.onDestroy()
  }
}
