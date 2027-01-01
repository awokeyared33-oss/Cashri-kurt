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
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2AutoSyncManager
import com.example.data.sync.v2.OwnerV2CallResult
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2EndpointResolver
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2QrPairing
import com.example.data.sync.v2.ResolvedOwnerEndpoint
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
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
import com.example.domain.sync.SyncRunResult
import com.example.ui.sync.SyncViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFix1PermanentPairingTest {

  private lateinit var db: KurtJamboDatabase
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository

  private val bizId = "biz_fix1"
  private var fakeNowMs = 1_750_000_000_000L

  @Before
  fun setUp() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    db = Room.inMemoryDatabaseBuilder(ctx, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    pairingStorage = InMemoryOwnerPairingStorage()
    catalogRepo = RoomCatalogRepository(db.catalogDao())
    saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = InMemoryCartRepository(taxConfiguration = TaxConfiguration.ZeroTax),
      clockMs = { fakeNowMs },
    )
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun ownerSession(now: Long = fakeNowMs): CashierSession = CashierSession(
    sessionId = "sess_fix1",
    cashierId = "c_01",
    displayName = "Mina",
    businessId = bizId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = now,
    expiresAtEpochMs = null,
  )

  private fun verifiedPairing(pairedAt: Long): OwnerPairingRecord = OwnerPairingRecord(
    pairedBusinessId = bizId,
    pairedBusinessName = "Kurt & Jambo",
    pairedOwnerId = "owner_01",
    pairedAtEpochMs = pairedAt,
    lastVerifiedEpochMs = pairedAt,
    expiresAtEpochMs = null,
    verificationStatus = BusinessVerificationStatus.VERIFIED,
    isRevoked = false,
  )

  private suspend fun createSale(idempotencyKey: String) = (
    saleRepo.finalizeCashSale(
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
            productName = "Buna",
            categoryName = "Drinks",
            currencyCode = "ETB",
            capturedBasePriceMinor = 5_000L,
            quantity = 1,
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 5_000L,
      ),
    ) as SaleFinalizationResult.Success
    ).sale

  @Test
  fun pairingRemainsValidAfterFourHoursAndTwoWeeks() = runBlocking {
    val pairedAt = fakeNowMs
    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(pairedAt), "tok_1"))

    // Jump 4 hours (> 3 hours) and verify sync still succeeds
    fakeNowMs = pairedAt + 4L * 60L * 60L * 1000L
    createSale("idem_4h")
    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload) =
        SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        CatalogSyncResult.NoChanges
    }
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transport,
      clockMs = { fakeNowMs },
      retryPolicy = SyncRetryPolicy(batchSize = 10, baseBackoffMs = 0L, maxBackoffMs = 0L),
    )
    val res4h = coordinator.syncNow(ownerSession())
    assertTrue(res4h is SyncRunResult.Completed)

    // Jump 14 days and verify pairing is still active and valid
    fakeNowMs = pairedAt + 14L * 24L * 60L * 60L * 1000L
    createSale("idem_14d")
    val res14d = coordinator.syncNow(ownerSession())
    assertTrue(res14d is SyncRunResult.Completed)
    assertFalse(pairingStorage.load().pairingRecord!!.isExpired(fakeNowMs))
  }

  @Test
  fun transientAuthFailureOnCatalogDoesNotPoisonPersistentPairing() = runBlocking {
    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(fakeNowMs), "tok_1"))
    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload) =
        SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        CatalogSyncResult.AuthFailed("Session token expired", isPermanent = false)
    }
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transport,
      clockMs = { fakeNowMs },
    )
    val res = coordinator.syncNow(ownerSession())
    assertTrue(res is SyncRunResult.AuthRequired)
    val rec = pairingStorage.load().pairingRecord!!
    assertFalse(rec.isExpired(fakeNowMs))
    assertFalse(rec.isRevoked)
    assertEquals(BusinessVerificationStatus.VERIFIED, rec.verificationStatus)
  }

  @Test
  fun clockSkewChallengeReturnsAuthErrorNotIdentityMismatch() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerEphemeralKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val ownerEphPkB64 = LanV2SecureChannel.encodePublicKey(ownerEphemeralKp.public)
    val skewedServerTs = System.currentTimeMillis() + 10L * 60L * 1000L // +10 min skew (> 5 min window)

    val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val serverThread = thread(isDaemon = true) {
      try {
        server.accept().use { sock ->
          val body = readSimpleHttpRequest(sock)
          val sigPayload = LanV2SecureChannel.buildServerEphemeralSignaturePayload(
            nonce = "nonce_skew_1",
            timestamp = skewedServerTs,
            businessId = bizId,
            serverEphemeralPublicKey = ownerEphPkB64,
          )
          val sig = LanV2SecureChannel.signWithKey(ownerKp.private, sigPayload)
          val resp = """{"nonce":"nonce_skew_1","serverTimestamp":$skewedServerTs,"businessId":"$bizId","serverPublicKey":"$ownerPkB64","serverEphemeralPublicKey":"$ownerEphPkB64","serverEphemeralSignature":"$sig","protocolVersion":2}"""
          writeHttpJsonResponse(sock, 200, resp)
          @Suppress("UNUSED_VARIABLE")
          val ignored = body
        }
      } catch (_: Exception) {
      } finally {
        runCatching { server.close() }
      }
    }

    val identityStore = InMemoryOwnerV2IdentityStore(
      initialConfig = OwnerV2ConnectionConfig(
        ownerHost = "127.0.0.1",
        ownerPort = server.localPort,
        businessId = bizId,
        trustedOwnerPublicKey = ownerPkB64,
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
      ),
    )
    val client = OwnerV2LanClient(identityStore = identityStore)
    val challengeRes = client.fetchVerifiedChallenge(
      host = "127.0.0.1",
      port = server.localPort,
      expectedBusinessId = bizId,
      trustedOwnerPublicKey = ownerPkB64,
    )
    serverThread.join(2000)

    assertTrue("Expected AuthOrApprovalError (not IdentityMismatch) for clock skew, got $challengeRes", challengeRes is OwnerV2CallResult.AuthOrApprovalError)
    val err = challengeRes as OwnerV2CallResult.AuthOrApprovalError
    assertTrue(err.httpCode == 401)
    assertTrue(err.message.contains("clock", ignoreCase = true) || err.message.contains("time", ignoreCase = true))
  }

  @Test
  fun syncViewModelDoesNotClaimConnectedSolelyFromStoredPairingWhenLiveFeedOffline() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(fakeNowMs), "tok_1"))
    val liveFeed = MutableStateFlow(OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED)
    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload) =
        SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?) =
        CatalogSyncResult.NoChanges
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
    )
    val vm = SyncViewModel(
      coordinator = coordinator,
      activeSession = ownerSession(),
      clockMs = { fakeNowMs },
      liveConnectionStateFlow = liveFeed,
    )
    advanceUntilIdle()

    assertEquals(OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED, vm.uiState.value.liveConnectionState)
    assertTrue(vm.uiState.value.connectionStatus != com.example.domain.sync.OwnerConnectionStatus.CONNECTED)

    liveFeed.value = OwnerLiveConnectionState.CONNECTED
    advanceUntilIdle()
    assertEquals(OwnerLiveConnectionState.CONNECTED, vm.uiState.value.liveConnectionState)
  }

  @Test
  fun endpointResolverRediscoversChangedHostOnTransportRetry() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val identityStore = InMemoryOwnerV2IdentityStore(
      initialConfig = OwnerV2ConnectionConfig(
        ownerHost = "127.0.0.1",
        ownerPort = 1, // Unreachable stale port
        businessId = bizId,
        trustedOwnerPublicKey = ownerPkB64,
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
      ),
    )
    val client = OwnerV2LanClient(identityStore = identityStore)
    val resolverCalls = AtomicInteger(0)
    val resolver = object : OwnerV2EndpointResolver {
      override suspend fun resolveOwnerEndpoint(config: OwnerV2ConnectionConfig): ResolvedOwnerEndpoint? {
        resolverCalls.incrementAndGet()
        val updated = config.copy(ownerHost = "127.0.0.1", ownerPort = 19999)
        identityStore.saveConfig(updated)
        return ResolvedOwnerEndpoint("127.0.0.1", 19999, "test_rediscovery")
      }
    }
    val transport = LanV2OwnerSyncTransport(
      identityStore = identityStore,
      client = client,
      endpointResolver = resolver,
    )
    val result = transport.fetchCatalog(bizId, null, null)
    assertTrue(resolverCalls.get() >= 1)
    assertTrue(result is CatalogSyncResult.Failed || result is CatalogSyncResult.Unavailable)
  }

  @Test
  fun expiredQrMessageExplainsTemporaryExpiryAndClockDifference() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val expiredTs = 1_000L
    val payload = """{"v":2,"host":"192.168.43.1","port":8089,"businessId":"$bizId","ownerPublicKey":"$ownerPkB64","pairingToken":"tok","expiresAtEpochMs":$expiredTs}"""
    val parsed = OwnerV2QrPairing.parsePairingPayload(payload)
    assertTrue(parsed is com.example.data.sync.v2.OwnerV2PairingParseResult.Invalid)
    val reason = (parsed as com.example.data.sync.v2.OwnerV2PairingParseResult.Invalid).reason
    assertTrue("Expected clock/time note in '$reason'", reason.contains("clock", ignoreCase = true) || reason.contains("expired", ignoreCase = true))
  }

  private fun readSimpleHttpRequest(sock: Socket): String {
    val input = sock.getInputStream()
    val buf = ByteArrayOutputStream()
    val tmp = ByteArray(1024)
    sock.soTimeout = 1000
    return try {
      val n = input.read(tmp)
      if (n > 0) buf.write(tmp, 0, n)
      buf.toString(Charsets.UTF_8.name())
    } catch (_: Exception) {
      ""
    }
  }

  private fun writeHttpJsonResponse(sock: Socket, code: Int, jsonBody: String) {
    val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
    val out = DataOutputStream(sock.getOutputStream())
    val header = "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
    out.write(header.toByteArray(Charsets.UTF_8))
    out.write(bodyBytes)
    out.flush()
  }
}
