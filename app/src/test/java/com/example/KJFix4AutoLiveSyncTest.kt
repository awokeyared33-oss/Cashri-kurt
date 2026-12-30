package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.OwnerV2AutoSyncManager
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerLiveConnectionState
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRetryPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFix4AutoLiveSyncTest {

  private lateinit var db: KurtJamboDatabase
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private lateinit var identityStore: InMemoryOwnerV2IdentityStore

  private val bizId = "biz_fix4"
  private var fakeNowMs = 1_750_000_000_000L

  @Before
  fun setUp() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    db = Room.inMemoryDatabaseBuilder(ctx, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .setQueryExecutor { it.run() }
      .setTransactionExecutor { it.run() }
      .build()
    catalogRepo = RoomCatalogRepository(db.catalogDao())
    saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = InMemoryCartRepository(taxConfiguration = TaxConfiguration.ZeroTax),
      clockMs = { fakeNowMs },
    )
    pairingStorage = InMemoryOwnerPairingStorage()
    pairingStorage.save(
      OwnerPairingSnapshot(
        OwnerPairingRecord(
          pairedBusinessId = bizId,
          pairedBusinessName = "Kurt & Jambo",
          pairedOwnerId = "owner_01",
          pairedAtEpochMs = fakeNowMs,
          lastVerifiedEpochMs = fakeNowMs,
          expiresAtEpochMs = null,
          verificationStatus = BusinessVerificationStatus.VERIFIED,
        ),
        "tok_live",
      ),
    )
    identityStore = InMemoryOwnerV2IdentityStore(
      initialConfig = OwnerV2ConnectionConfig(
        ownerHost = "192.168.43.1",
        ownerPort = 8089,
        businessId = bizId,
        trustedOwnerPublicKey = "pk_owner_valid",
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
      ),
    )
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun ownerSession(): CashierSession = CashierSession(
    sessionId = "sess_fix4",
    cashierId = "c_01",
    displayName = "Hanna",
    businessId = bizId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fakeNowMs,
    expiresAtEpochMs = null,
  )

  private fun createSaleRepo(dispatcher: kotlinx.coroutines.CoroutineDispatcher): RoomSaleRepository =
    RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = InMemoryCartRepository(taxConfiguration = TaxConfiguration.ZeroTax),
      ioDispatcher = dispatcher,
      clockMs = { fakeNowMs },
    )

  private suspend fun createSale(
    idempotencyKey: String,
    repo: RoomSaleRepository = saleRepo,
  ) = (
    repo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = idempotencyKey,
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = listOf(
          CartLineItem(
            lineId = "l_$idempotencyKey",
            cartId = "c1",
            businessId = bizId,
            productId = "p1",
            productName = "Tea",
            categoryName = "Drinks",
            currencyCode = "ETB",
            capturedBasePriceMinor = 3_000L,
            quantity = 1,
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 3_000L,
      ),
    ) as SaleFinalizationResult.Success
    ).sale

  @Test
  fun autoSync_pushesSalesAndPullsCatalogUpdatesWithoutManualSyncNow() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val scope = TestScope(dispatcher)
    val uploaded = mutableListOf<String>()
    val priceMinor = AtomicInteger(10_000)

    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck {
        uploaded.add(payload.saleId)
        return SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
      }
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizId,
            categories = listOf(CatalogCategory("c1", bizId, "Food", 1, isActive = true)),
            products = listOf(
              CatalogProduct("p1", bizId, "c1", "Food", "Tibs", unitPriceMinor = priceMinor.get().toLong(), currencyCode = "ETB", isAvailable = true),
            ),
            serverTimestampEpochMs = fakeNowMs,
          ),
        )
    }

    val testSaleRepo = createSaleRepo(dispatcher)
    val testCatalogRepo = RoomCatalogRepository(db.catalogDao(), ioDispatcher = dispatcher)
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = testSaleRepo,
      catalogRepository = testCatalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transport,
      clockMs = { fakeNowMs },
      ioDispatcher = dispatcher,
      retryPolicy = SyncRetryPolicy(batchSize = 10, baseBackoffMs = 0L, maxBackoffMs = 0L),
    )

    val manager = OwnerV2AutoSyncManager(
      scope = scope,
      identityStore = identityStore,
      syncCoordinator = coordinator,
      sessionProvider = { ownerSession() },
      dispatcher = dispatcher,
      clockMs = { fakeNowMs },
      foregroundPollIntervalMs = 0L,
    )

    val sale = createSale("auto_1", testSaleRepo)
    manager.triggerSingleSync(forceImmediate = true)
    advanceUntilIdle()

    assertEquals(OwnerLiveConnectionState.CONNECTED, manager.liveState.value)
    assertEquals(listOf(sale.saleId), uploaded)
    assertEquals(SyncOutboxStatus.SYNCED.name, db.saleDao().getOutboxEntryForSale(bizId, sale.saleId)!!.status)
    assertEquals(10_000L, testCatalogRepo.observeProducts(bizId, null, "", false).first().single().unitPriceMinor)

    // Price updated on Owner -> next automatic reconciliation updates local Room catalog
    priceMinor.set(14_500)
    fakeNowMs += 20_000L
    manager.onAppForegrounded()
    advanceUntilIdle()
    assertEquals(14_500L, testCatalogRepo.observeProducts(bizId, null, "", false).first().single().unitPriceMinor)
  }

  @Test
  fun autoSync_networkLossAndRecoveryTransitionsLiveStateTruthfullyAndCatchesUp() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val scope = TestScope(dispatcher)
    val ownerOnline = AtomicBoolean(false)
    val uploadedCount = AtomicInteger(0)

    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck =
        if (ownerOnline.get()) {
          uploadedCount.incrementAndGet()
          SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
        } else {
          SaleSyncAck.TransientFailure("Owner unreachable")
        }
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        if (ownerOnline.get()) CatalogSyncResult.NoChanges else CatalogSyncResult.Failed("Owner unreachable")
    }

    val testSaleRepo = createSaleRepo(dispatcher)
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = testSaleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transport,
      clockMs = { fakeNowMs },
      ioDispatcher = dispatcher,
      retryPolicy = SyncRetryPolicy(batchSize = 10, baseBackoffMs = 0L, maxBackoffMs = 0L),
    )

    val manager = OwnerV2AutoSyncManager(
      scope = scope,
      identityStore = identityStore,
      syncCoordinator = coordinator,
      sessionProvider = { ownerSession() },
      dispatcher = dispatcher,
      clockMs = { fakeNowMs },
      maxRetryAttempts = 2,
      baseBackoffMs = 1L,
      maxBackoffMs = 2L,
      foregroundPollIntervalMs = 0L,
      delayFn = { /* instant deterministic test backoff */ },
    )

    createSale("offline_1", testSaleRepo)
    manager.onNetworkLost()
    assertEquals(OwnerLiveConnectionState.NETWORK_UNAVAILABLE, manager.liveState.value)

    // Owner comes back on a new network -> automatic catch-up succeeds
    ownerOnline.set(true)
    manager.onNetworkChanged()
    advanceUntilIdle()

    assertEquals(OwnerLiveConnectionState.CONNECTED, manager.liveState.value)
    assertEquals(1, uploadedCount.get())
  }

  @Test
  fun autoSync_stopsImmediatelyWhenRevoked() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val scope = TestScope(dispatcher)
    val calls = AtomicInteger(0)

    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck {
        calls.incrementAndGet()
        return SaleSyncAck.AuthFailed("Revoked", isPermanent = true)
      }
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        CatalogSyncResult.AuthFailed("Revoked", isPermanent = true)
    }

    val testSaleRepo = createSaleRepo(dispatcher)
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = testSaleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transport,
      clockMs = { fakeNowMs },
      ioDispatcher = dispatcher,
    )

    val manager = OwnerV2AutoSyncManager(
      scope = scope,
      identityStore = identityStore,
      syncCoordinator = coordinator,
      sessionProvider = { ownerSession() },
      dispatcher = dispatcher,
      clockMs = { fakeNowMs },
      foregroundPollIntervalMs = 0L,
      delayFn = {},
    )

    createSale("revoked_1", testSaleRepo)
    manager.triggerSingleSync(forceImmediate = true)
    advanceUntilIdle()

    assertEquals(1, calls.get())
    assertEquals(OwnerLiveConnectionState.AUTHENTICATION_FAILED, manager.liveState.value)
  }

  @Test
  fun autoSync_periodicForegroundLoopReconnectsAfterFastRetriesExhausted() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val scope = TestScope(dispatcher)
    val ownerOnline = AtomicBoolean(false)
    val pollGate = CompletableDeferred<Unit>()
    val pollTicks = AtomicInteger(0)

    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload) =
        if (ownerOnline.get()) SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
        else SaleSyncAck.TransientFailure("Offline")
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        if (ownerOnline.get()) CatalogSyncResult.NoChanges else CatalogSyncResult.Failed("Offline")
    }

    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transport,
      clockMs = { fakeNowMs },
      ioDispatcher = dispatcher,
      retryPolicy = SyncRetryPolicy(batchSize = 10, baseBackoffMs = 0L, maxBackoffMs = 0L),
    )

    val manager = OwnerV2AutoSyncManager(
      scope = scope,
      identityStore = identityStore,
      syncCoordinator = coordinator,
      sessionProvider = { ownerSession() },
      dispatcher = dispatcher,
      clockMs = { fakeNowMs },
      maxRetryAttempts = 1,
      foregroundPollIntervalMs = 5_000L,
      delayFn = {},
      pollDelayFn = {
        val tick = pollTicks.incrementAndGet()
        if (tick == 1) {
          ownerOnline.set(true)
        } else {
          pollGate.await()
        }
      },
    )

    manager.onAppForegrounded()
    advanceUntilIdle()
    assertEquals(OwnerLiveConnectionState.CONNECTED, manager.liveState.value)
    assertTrue(pollTicks.get() >= 1)
    manager.cancelPendingRetries()
  }
}
