package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.data.auth.FailClosedOwnerAuthRepository
import com.example.data.auth.SessionManager
import com.example.data.cart.RoomCartRepository
import com.example.data.history.RoomTransactionHistoryRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.local.RoomSalesSummaryRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.reporting.RoomReportingRepository
import com.example.data.security.KeystoreOwnerPairingStorage
import com.example.data.security.KeystoreSessionStorage
import com.example.data.staff.RoomStaffAndShiftRepository
import androidx.lifecycle.lifecycleScope
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.AndroidOwnerV2NetworkHelper
import com.example.data.sync.v2.KeystoreOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerPairingGateway
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2NetworkMonitor
import com.example.data.sync.v2.OwnerV2PreAuthPairingController
import com.example.domain.auth.SessionSource
import com.example.domain.auth.SessionState
import com.example.ui.navigation.KJAppRoot
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  private lateinit var sessionManager: SessionManager
  private lateinit var ownerV2IdentityStore: KeystoreOwnerV2IdentityStore
  private lateinit var ownerSyncCoordinator: RoomOwnerSyncCoordinator
  private var networkMonitor: OwnerV2NetworkMonitor? = null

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
    val catalogRepository = RoomCatalogRepository(database.catalogDao())
    val salesSummaryRepository = RoomSalesSummaryRepository(
      dao = database.catalogDao(),
      saleDao = database.saleDao(),
    )
    val cartRepository = RoomCartRepository(database.cartDao())
    val saleRepository = RoomSaleRepository(
      saleDao = database.saleDao(),
      cartRepository = cartRepository,
      isDebugBuild = BuildConfig.DEBUG,
    )
    val transactionHistoryRepository = RoomTransactionHistoryRepository(database.saleDao())
    val reportingRepository = RoomReportingRepository(database.reportingDao())
    val ownerPairingStorage = KeystoreOwnerPairingStorage(applicationContext)
    ownerV2IdentityStore = KeystoreOwnerV2IdentityStore(applicationContext)
    val ownerV2Client = OwnerV2LanClient(identityStore = ownerV2IdentityStore)
    val ownerV2PairingGateway = LanV2OwnerPairingGateway(
      identityStore = ownerV2IdentityStore,
      client = ownerV2Client,
    )
    val ownerV2SyncTransport = LanV2OwnerSyncTransport(
      identityStore = ownerV2IdentityStore,
      client = ownerV2Client,
    )
    val networkHelper = AndroidOwnerV2NetworkHelper(applicationContext)
    val preAuthPairingController = OwnerV2PreAuthPairingController(
      identityStore = ownerV2IdentityStore,
      client = ownerV2Client,
      pairingStorage = ownerPairingStorage,
      networkHelper = networkHelper,
    )

    ownerSyncCoordinator = RoomOwnerSyncCoordinator(
      saleDao = database.saleDao(),
      saleFinalizer = saleRepository,
      catalogRepository = catalogRepository,
      pairingStorage = ownerPairingStorage,
      pairingGateway = ownerV2PairingGateway,
      syncTransport = ownerV2SyncTransport,
    )
    val staffAndShiftRepository = RoomStaffAndShiftRepository(database.staffShiftDao())

    sessionManager = SessionManager(
      authRepository = FailClosedOwnerAuthRepository(),
      sessionStorage = KeystoreSessionStorage(applicationContext),
      isDebugBuild = BuildConfig.DEBUG,
    )
    sessionManager.restoreSession()

    networkMonitor = OwnerV2NetworkMonitor(
      context = applicationContext,
      onLocalNetworkAvailable = {
        triggerBoundedAutoRetry()
      },
    )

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
        )
      }
    }
  }

  override fun onStart() {
    super.onStart()
    networkMonitor?.start()
  }

  override fun onStop() {
    networkMonitor?.stop()
    super.onStop()
  }

  override fun onResume() {
    super.onResume()
    if (::sessionManager.isInitialized) {
      sessionManager.verifyActiveSession()
    }
  }

  private fun triggerBoundedAutoRetry() {
    val active = (sessionManager.sessionState.value as? SessionState.Authenticated)?.session ?: return
    if (active.source != SessionSource.OWNER_AUTHENTICATED) return
    val cfg = ownerV2IdentityStore.loadConfig()
    if (!cfg.hasPinnedOwner || cfg.deviceStatus != OwnerV2DeviceStatus.APPROVED) return
    lifecycleScope.launch(Dispatchers.IO) {
      runCatching {
        ownerSyncCoordinator.retryFailed(active)
      }
    }
  }
}
