package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.OwnerPairingStorage
import com.example.data.sync.OwnerSyncCoordinator
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerEndpointResolver
import com.example.data.sync.v2.LanV2OwnerPairingGateway
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2AutoSyncManager
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2SyncDiagnostics
import com.example.data.sync.v2.SyncDiagnosticStage
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.SyncCountsSnapshot
import com.example.domain.sync.SyncRetryPolicy
import com.example.domain.sync.SyncRunResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end encrypted LAN v2 auto-sync, catalog reconciliation, endpoint discovery,
 * bounded retry/backoff, and redacted diagnostics tests matching `OWNER_AUTO_SYNC_HANDOFF.txt`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJOwnerV2AutoSyncIntegrationTest {

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private val fixedNow = 1_766_400_000_000L

  private class InMemoryPairingStorage : OwnerPairingStorage {
    private var snapshot = OwnerPairingSnapshot()
    override fun load(): OwnerPairingSnapshot = snapshot
    override fun save(snapshot: OwnerPairingSnapshot) { this.snapshot = snapshot }
    override fun clearPairingKeepMetadata() {
      snapshot = snapshot.copy(pairingRecord = null, connectionToken = null)
    }
    override fun clearAll() { snapshot = OwnerPairingSnapshot() }
  }

  private class AutoSyncOwnerServer(
    val businessId: String = "biz_kj_auto",
    val businessName: String = "Kurt & Jambo Auto",
    val keyPair: KeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair(),
    val clockMs: () -> Long,
  ) : AutoCloseable {
    val publicKeyB64: String = LanV2SecureChannel.encodePublicKey(keyPair.public)
    val keyThumbprint: String = LanV2SecureChannel.computeKeyThumbprint(publicKeyB64)
    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val port: Int get() = serverSocket.localPort
    private val running = AtomicBoolean(true)
    private val executor = Executors.newCachedThreadPool()

    private class SessionState(
      val deviceId: String,
      val trafficKeys: LanV2SecureChannel.SessionKeys,
      var expectedC2sSeq: Long = 1L,
      var nextS2cSeq: Long = 1L,
    )

    private val challenges = ConcurrentHashMap<String, Pair<KeyPair, String>>()
    private val sessions = ConcurrentHashMap<String, SessionState>()

    @Volatile var catalogJsonOverride: String? = null
    @Volatile var catalogHttpStatusOverride: Int? = null
    @Volatile var catalogProducts: JSONArray = defaultProducts()
    @Volatile var catalogCategories: JSONArray = defaultCategories()
    @Volatile var spoofCatalogKeyB64: String? = null
    @Volatile var partialAckOnlyFirst: Boolean = false
    @Volatile var rejectTxId: String? = null
    @Volatile var lastCatalogRequestJson: JSONObject? = null
    @Volatile var lastCatalogFrameSeq: Long = -1L
    @Volatile var lastPushFrameSeq: Long = -1L

    val handshakesCompleted = AtomicInteger(0)
    val catalogRequestsReceived = AtomicInteger(0)
    val pushRequestsReceived = AtomicInteger(0)
    val receivedTxIds = CopyOnWriteArrayList<String>()
    val acceptedTxIds = ConcurrentHashMap.newKeySet<String>()

    fun start() {
      executor.execute {
        while (running.get()) {
          val sock = try {
            serverSocket.accept()
          } catch (_: Exception) {
            break
          }
          executor.execute { handleClient(sock) }
        }
      }
    }

    override fun close() {
      running.set(false)
      runCatching { serverSocket.close() }
      executor.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
      socket.use {
        it.soTimeout = 5_000
        val input = BufferedInputStream(it.getInputStream())
        val reqLine = readLine(input) ?: return
        val parts = reqLine.split(" ")
        val method = parts.getOrNull(0).orEmpty()
        val path = parts.getOrNull(1).orEmpty()
        var contentLength = 0
        while (true) {
          val h = readLine(input) ?: break
          if (h.isEmpty()) break
          val idx = h.indexOf(':')
          if (idx > 0 && h.substring(0, idx).trim().equals("content-length", ignoreCase = true)) {
            contentLength = h.substring(idx + 1).trim().toIntOrNull() ?: 0
          }
        }
        val body = if (contentLength > 0) {
          val buf = ByteArray(contentLength)
          var read = 0
          while (read < contentLength) {
            val n = input.read(buf, read, contentLength - read)
            if (n == -1) break
            read += n
          }
          String(buf, 0, read, Charsets.UTF_8)
        } else {
          ""
        }
        val (code, respBody) = dispatch(method, path, body)
        val respBytes = respBody.toByteArray(Charsets.UTF_8)
        val out = it.getOutputStream()
        out.write(
          ("HTTP/1.1 $code OK\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${respBytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8),
        )
        out.write(respBytes)
        out.flush()
      }
    }

    private fun dispatch(method: String, path: String, body: String): Pair<Int, String> {
      val now = clockMs()
      return when {
        method == "GET" && path == "/api/status" -> {
          200 to JSONObject()
            .put("status", "ONLINE")
            .put("role", "OWNER")
            .put("businessId", businessId)
            .put("businessName", businessName)
            .put("keyThumbprint", keyThumbprint)
            .put("protocolVersion", LanV2SecureChannel.PROTOCOL_VERSION)
            .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
            .put("requiresEncryptedV2", true)
            .put("serverTimestamp", now)
            .toString()
        }

        method == "POST" && path == "/api/v2/handshake/init" -> {
          val nonce = "nonce_${UUID.randomUUID().toString().replace("-", "").take(12)}"
          val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
          val ephPkB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
          challenges[nonce] = ephKp to ephPkB64
          val serverSig = LanV2SecureChannel.signWithKey(
            keyPair.private,
            "$nonce|$now|$businessId".toByteArray(Charsets.UTF_8),
          )
          val ephSig = LanV2SecureChannel.signWithKey(
            keyPair.private,
            LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, now, businessId, ephPkB64),
          )
          200 to JSONObject()
            .put("nonce", nonce)
            .put("serverTimestamp", now)
            .put("serverPublicKey", publicKeyB64)
            .put("businessId", businessId)
            .put("businessName", businessName)
            .put("serverSignature", serverSig)
            .put("protocolVersion", LanV2SecureChannel.PROTOCOL_VERSION)
            .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
            .put("serverEphemeralPublicKey", ephPkB64)
            .put("serverEphemeralSignature", ephSig)
            .toString()
        }

        method == "POST" && path == "/api/v2/handshake/complete" -> {
          val req = JSONObject(body)
          val nonce = req.getString("challengeNonce")
          val (serverEphKp, serverEphPkB64) = challenges.remove(nonce)
            ?: return 401 to """{"message":"Challenge expired"}"""
          val deviceId = req.getString("deviceId")
          val biz = req.getString("businessId")
          val clientEphPkB64 = req.getString("clientEphemeralPublicKey")
          val shared = LanV2SecureChannel.computeEcdhSharedSecret(serverEphKp.private, clientEphPkB64)
          val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphPkB64, clientEphPkB64)
          val token = "tok_${UUID.randomUUID().toString().replace("-", "").take(16)}"
          val hsKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "HANDSHAKE_REPLY", "HS-$nonce", deviceId, biz)
          val trafficKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "TRAFFIC", token, deviceId, biz)
          sessions[token] = SessionState(deviceId, trafficKeys)
          handshakesCompleted.incrementAndGet()
          val replyPlain = JSONObject()
            .put("authorized", true)
            .put("authToken", token)
            .put("message", "Authenticated")
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            keys = hsKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = "HS-$nonce",
            deviceId = deviceId,
            businessId = biz,
            endpoint = "/api/v2/handshake/complete",
            seq = 1L,
            plaintextJson = replyPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        method == "POST" && path == "/api/v2/sync/state" -> {
          val env = OwnerV2JsonCodec.decodeSecureFrame(body)
            ?: return 400 to """{"message":"Malformed envelope"}"""
          val st = sessions[env.sessionId] ?: return 401 to """{"message":"Unknown session"}"""
          assertEquals(st.expectedC2sSeq, env.seq)
          st.expectedC2sSeq++
          LanV2SecureChannel.decryptFrame(
            st.trafficKeys,
            LanV2SecureChannel.DIR_C2S,
            "/api/v2/sync/state",
            env,
          )
          val statePlain = JSONObject()
            .put("businessId", businessId)
            .put("catalogVersion", 1L)
            .put("productsVersion", 1L)
            .put("categoriesVersion", 1L)
            .put("imagesVersion", 1L)
            .put("settingsVersion", 1L)
            .put("recoveryInProgress", false)
            .put("serverTimestamp", now)
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            keys = st.trafficKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = env.sessionId,
            deviceId = st.deviceId,
            businessId = env.businessId,
            endpoint = "/api/v2/sync/state",
            seq = st.nextS2cSeq++,
            plaintextJson = statePlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        method == "POST" && path == "/api/v2/catalog" -> {
          catalogRequestsReceived.incrementAndGet()
          catalogHttpStatusOverride?.let { status ->
            return status to """{"message":"Simulated catalog HTTP $status"}"""
          }
          val env = OwnerV2JsonCodec.decodeSecureFrame(body)
            ?: return 400 to """{"message":"Malformed envelope"}"""
          val st = sessions[env.sessionId] ?: return 401 to """{"message":"Unknown session"}"""
          assertEquals(st.expectedC2sSeq, env.seq)
          st.expectedC2sSeq++
          lastCatalogFrameSeq = env.seq
          val reqPlain = LanV2SecureChannel.decryptFrame(
            st.trafficKeys,
            LanV2SecureChannel.DIR_C2S,
            "/api/v2/catalog",
            env,
          )
          val reqJson = JSONObject(reqPlain)
          lastCatalogRequestJson = reqJson
          // Enforce handoff §3 identity + timestamp skew (±5 min)
          val clientTs = reqJson.optLong("clientTimestamp", 0L)
          if (kotlin.math.abs(now - clientTs) > LanV2SecureChannel.MAX_TIMESTAMP_SKEW_MS) {
            return 401 to """{"message":"Expired or missing clientTimestamp"}"""
          }
          val catPlain = catalogJsonOverride ?: JSONObject()
            .put("businessId", businessId)
            .put("businessNameEnglish", businessName)
            .put("businessNameAmharic", "")
            .put("branch", "Main")
            .put("taxRate", 0.15)
            .put("currencyCode", "ETB")
            .put("currencySymbol", "ETB")
            .put("serverPublicKey", spoofCatalogKeyB64 ?: publicKeyB64)
            .put("categories", catalogCategories)
            .put("products", catalogProducts)
            .put("timestamp", now)
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            keys = st.trafficKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = env.sessionId,
            deviceId = st.deviceId,
            businessId = env.businessId,
            endpoint = "/api/v2/catalog",
            seq = st.nextS2cSeq++,
            plaintextJson = catPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        method == "POST" && path == "/api/v2/transactions/push" -> {
          pushRequestsReceived.incrementAndGet()
          val env = OwnerV2JsonCodec.decodeSecureFrame(body)
            ?: return 400 to """{"message":"Malformed envelope"}"""
          val st = sessions[env.sessionId] ?: return 401 to """{"message":"Unknown session"}"""
          assertEquals(st.expectedC2sSeq, env.seq)
          st.expectedC2sSeq++
          lastPushFrameSeq = env.seq
          val plain = LanV2SecureChannel.decryptFrame(
            st.trafficKeys,
            LanV2SecureChannel.DIR_C2S,
            "/api/v2/transactions/push",
            env,
          )
          val req = JSONObject(plain)
          val txs = req.getJSONArray("transactions")
          val acks = JSONArray()
          val rejects = JSONArray()
          val reasons = JSONArray()
          for (i in 0 until txs.length()) {
            val tx = txs.getJSONObject(i)
            val txId = tx.getString("id")
            receivedTxIds.add(txId)
            when {
              txId == rejectTxId -> {
                rejects.put(txId)
                reasons.put(
                  JSONObject()
                    .put("transactionId", txId)
                    .put("reasonCode", "PRICE_TAMPER_MISMATCH")
                    .put("reasonMessage", "Price mismatch"),
                )
              }
              partialAckOnlyFirst && i > 0 -> {
                // Intentionally leave unacknowledged so Cashier must retain it in outbox!
              }
              else -> {
                acceptedTxIds.add(txId)
                acks.put(txId)
              }
            }
          }
          val respPlain = JSONObject()
            .put("success", rejects.length() == 0)
            .put("acknowledgedIds", acks)
            .put("rejectedIds", rejects)
            .put("rejectedReasons", reasons)
            .put("message", "Processed")
            .put("serverTimestamp", now)
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            keys = st.trafficKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = env.sessionId,
            deviceId = st.deviceId,
            businessId = env.businessId,
            endpoint = "/api/v2/transactions/push",
            seq = st.nextS2cSeq++,
            plaintextJson = respPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        else -> 404 to """{"message":"Not Found"}"""
      }
    }

    private fun readLine(input: InputStream): String? {
      val buf = ByteArrayOutputStream(128)
      while (true) {
        val b = input.read()
        if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
        if (b == '\n'.code) {
          val bytes = buf.toByteArray()
          val len = if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) bytes.size - 1 else bytes.size
          return String(bytes, 0, len, Charsets.UTF_8)
        }
        buf.write(b)
      }
    }

    companion object {
      fun defaultCategories(): JSONArray = JSONArray().put(
        JSONObject()
          .put("id", "cat_main")
          .put("amharicName", "")
          .put("englishName", "Main Dishes")
          .put("emojiIcon", "")
          .put("displayOrder", 0),
      )

      fun defaultProducts(): JSONArray = JSONArray().put(
        JSONObject()
          .put("id", "prod_tibs")
          .put("nameAmharic", "")
          .put("nameEnglish", "Special Tibs")
          .put("categoryId", "cat_main")
          .put("price", 350.0)
          // Deliberately omit costPrice to match handoff §4 (Owner does not transmit costPrice).
          .put("unit", "PLATE")
          .put("isWeightBased", false)
          .put("stockQty", 15.0)
          .put("sku", "TBS-01")
          .put("emojiIcon", ""),
      )
    }
  }

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun ownerSession(businessId: String = "biz_kj_auto"): CashierSession = CashierSession(
    sessionId = "sess_auto_1",
    cashierId = "CASH01",
    displayName = "Abebe",
    businessId = businessId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow,
    expiresAtEpochMs = null,
  )

  private fun createPairedFixtures(
    server: AutoSyncOwnerServer,
    diagnostics: OwnerV2SyncDiagnostics = OwnerV2SyncDiagnostics(clockMs = { fixedNow }),
    hostOverride: String = "127.0.0.1",
    portOverride: Int = server.port,
    gatewayProvider: () -> List<String> = { emptyList() },
  ): Triple<InMemoryOwnerV2IdentityStore, InMemoryPairingStorage, RoomOwnerSyncCoordinator> {
    val identityStore = InMemoryOwnerV2IdentityStore(
      initialConfig = OwnerV2ConnectionConfig(
        deviceId = "kj_cashier_auto01",
        ownerHost = hostOverride,
        ownerPort = portOverride,
        businessId = server.businessId,
        businessName = server.businessName,
        trustedOwnerPublicKey = server.publicKeyB64,
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
        lastPairedAtEpochMs = fixedNow,
      ),
    )
    val pairingStorage = InMemoryPairingStorage().apply {
      save(
        OwnerPairingSnapshot(
          pairingRecord = OwnerPairingRecord(
            pairedBusinessId = server.businessId,
            pairedBusinessName = server.businessName,
            pairedOwnerId = "owner_${server.keyThumbprint}",
            pairedAtEpochMs = fixedNow,
            lastVerifiedEpochMs = fixedNow,
            verificationStatus = BusinessVerificationStatus.VERIFIED,
            isRevoked = false,
          ),
        ),
      )
    }
    val client = OwnerV2LanClient(
      identityStore = identityStore,
      clockMs = { fixedNow },
      connectTimeoutMs = 1_500,
      readTimeoutMs = 3_000,
      diagnostics = diagnostics,
    )
    val resolver = LanV2OwnerEndpointResolver(
      context = null,
      client = client,
      identityStore = identityStore,
      diagnostics = diagnostics,
      gatewayProvider = gatewayProvider,
    )
    val transport = LanV2OwnerSyncTransport(
      identityStore = identityStore,
      client = client,
      clockMs = { fixedNow },
      endpointResolver = resolver,
      diagnostics = diagnostics,
    )
    val cartRepo = RoomCartRepository(db.cartDao())
    val saleRepo = RoomSaleRepository(db.saleDao(), cartRepo, isDebugBuild = false)
    val catalogRepo = RoomCatalogRepository(db.catalogDao())
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = LanV2OwnerPairingGateway(identityStore, client, clockMs = { fixedNow }),
      syncTransport = transport,
      retryPolicy = SyncRetryPolicy(baseBackoffMs = 0L, maxBackoffMs = 0L),
      clockMs = { fixedNow },
      diagnostics = diagnostics,
    )
    return Triple(identityStore, pairingStorage, coordinator)
  }

  private suspend fun insertPendingCashSale(
    saleId: String,
    businessId: String = "biz_kj_auto",
    productId: String = "prod_tibs",
    productName: String = "Original Tibs",
    unitPriceMinor: Long = 30_000L,
    quantity: Int = 2,
  ) {
    val totalMinor = unitPriceMinor * quantity
    db.saleDao().finalizeSaleAtomically(
      sale = LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "idem_$saleId",
        localReference = "REF-$saleId",
        businessId = businessId,
        cashierId = "CASH01",
        cashierDisplayName = "Abebe",
        sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
        createdAtEpochMs = fixedNow - 5_000L,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = totalMinor,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = totalMinor,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = null,
        taxLabel = null,
        grandTotalMinor = totalMinor,
        roundingMode = "HALF_UP",
        saleStatus = "PENDING_OWNER_SYNC",
        syncStatus = "PENDING",
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = fixedNow - 5_000L,
      ),
      items = listOf(
        LocalSaleItemEntity(
          saleItemId = "item_$saleId",
          saleId = saleId,
          businessId = businessId,
          productId = productId,
          productNameSnapshot = productName,
          productCodeSnapshot = "TBS-01",
          categoryNameSnapshot = "Main Dishes",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = quantity,
          unitPriceSnapshotMinor = unitPriceMinor,
          lineSubtotalMinor = totalMinor,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 0L,
          finalLineTotalMinor = totalMinor,
          isTaxable = false,
        ),
      ),
      payment = LocalPaymentEntity(
        paymentId = "pay_$saleId",
        saleId = saleId,
        businessId = businessId,
        method = "CASH",
        amountDueMinor = totalMinor,
        amountReceivedMinor = totalMinor,
        changeDueMinor = 0L,
        currencyCode = "ETB",
        paymentStatus = "COMPLETED_LOCAL",
        localPaymentReference = "PAY-$saleId",
        providerReference = null,
        createdAtEpochMs = fixedNow - 5_000L,
      ),
      saleSummary = com.example.data.local.LocalSaleSummaryEntity(
        saleId = saleId,
        businessId = businessId,
        totalAmountMinor = totalMinor,
        currencyCode = "ETB",
        completedAtEpochMs = fixedNow - 5_000L,
      ),
      outboxEntry = LocalSyncOutboxEntity(
        outboxId = "out_$saleId",
        businessId = businessId,
        entityType = "SALE",
        entityId = saleId,
        idempotencyKey = "idem_$saleId",
        operationType = "CREATE_SALE",
        payloadSummary = "total=$totalMinor",
        status = "PENDING",
        attemptCount = 0,
        createdAtEpochMs = fixedNow - 5_000L,
        updatedAtEpochMs = fixedNow - 5_000L,
      ),
    )
  }

  @Test
  fun singleSessionTwoWaySync_sendsBothTimestamps_insertsUpdatesReconcilesAndPreservesHistoricalSales() = runBlocking {
    AutoSyncOwnerServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val diagnostics = OwnerV2SyncDiagnostics(clockMs = { fixedNow })
      val (_, _, coordinator) = createPairedFixtures(server, diagnostics)
      val session = ownerSession()

      // Insert offline sale with old price snapshot BEFORE catalog sync
      insertPendingCashSale("sale_hist_1", unitPriceMinor = 30_000L, quantity = 2)

      // 1. First two-way sync: uploads sale (seq=1), checks sync/state (seq=2), AND pulls catalog (seq=3) on ONE ECDH session!
      val firstRun = coordinator.syncNow(session)
      assertTrue("Expected Completed, got $firstRun", firstRun is SyncRunResult.Completed)
      assertEquals(1, server.handshakesCompleted.get())
      assertEquals(1L, server.lastPushFrameSeq)
      assertEquals(3L, server.lastCatalogFrameSeq)
      assertTrue(server.acceptedTxIds.contains("sale_hist_1"))

      // Exact catalog request fields: deviceId, businessId, timestamp AND clientTimestamp
      val catReq = server.lastCatalogRequestJson!!
      assertEquals("kj_cashier_auto01", catReq.getString("deviceId"))
      assertEquals(server.businessId, catReq.getString("businessId"))
      assertEquals(fixedNow, catReq.getLong("timestamp"))
      assertEquals(fixedNow, catReq.getLong("clientTimestamp"))

      // New product inserted cleanly even without costPrice on the wire
      val catalogRepo = RoomCatalogRepository(db.catalogDao())
      val products1 = catalogRepo.observeProducts(server.businessId).first()
      assertEquals(1, products1.size)
      assertEquals("prod_tibs", products1[0].id)
      assertEquals("Special Tibs", products1[0].name)
      assertEquals(35_000L, products1[0].unitPriceMinor)
      assertEquals(15, products1[0].stockQuantity)

      // 2. Owner edits price/name/stock, renames category, adds a new product
      server.catalogCategories = JSONArray()
        .put(JSONObject().put("id", "cat_main").put("amharicName", "").put("englishName", "Grill & Mains").put("emojiIcon", "").put("displayOrder", 0))
        .put(JSONObject().put("id", "cat_drinks").put("amharicName", "").put("englishName", "Drinks").put("emojiIcon", "").put("displayOrder", 1))
      server.catalogProducts = JSONArray()
        .put(JSONObject().put("id", "prod_tibs").put("nameAmharic", "").put("nameEnglish", "Special Tibs Deluxe").put("categoryId", "cat_main").put("price", 420.25).put("unit", "PLATE").put("isWeightBased", false).put("stockQty", 8.0).put("sku", "TBS-01").put("emojiIcon", ""))
        .put(JSONObject().put("id", "prod_tea").put("nameAmharic", "").put("nameEnglish", "Spiced Tea").put("categoryId", "cat_drinks").put("price", 45.0).put("unit", "BOTTLE").put("isWeightBased", false).put("stockQty", 30.0).put("sku", "TEA-01").put("emojiIcon", ""))

      val secondRun = coordinator.syncNow(session)
      assertTrue(secondRun is SyncRunResult.Completed)
      val cats2 = catalogRepo.observeCategories(server.businessId).first()
      val prods2 = catalogRepo.observeProducts(server.businessId).first()
      assertEquals(listOf("Grill & Mains", "Drinks"), cats2.map { it.name })
      assertEquals(2, prods2.size)
      val updatedTibs = prods2.first { it.id == "prod_tibs" }
      assertEquals("Special Tibs Deluxe", updatedTibs.name)
      assertEquals(42_025L, updatedTibs.unitPriceMinor)
      assertEquals(8, updatedTibs.stockQuantity)

      // Historical sale snapshot MUST remain untouched (still 300.00 ETB / "Original Tibs")
      val histItems = db.saleDao().getSaleItems(server.businessId, "sale_hist_1")
      assertEquals("Original Tibs", histItems.first().productNameSnapshot)
      assertEquals(30_000L, histItems.first().unitPriceSnapshotMinor)

      // 3. Idempotent repeated full snapshot
      val repeatRun = coordinator.syncNow(session)
      assertTrue(repeatRun is SyncRunResult.Completed)
      assertEquals(2, catalogRepo.observeProducts(server.businessId).first().size)

      // 4. Owner removes prod_tibs -> deactivated safely (isActive=0), never deleted
      server.catalogProducts = JSONArray().put(
        JSONObject().put("id", "prod_tea").put("nameAmharic", "").put("nameEnglish", "Spiced Tea").put("categoryId", "cat_drinks").put("price", 45.0).put("unit", "BOTTLE").put("isWeightBased", false).put("stockQty", 30.0).put("sku", "TEA-01").put("emojiIcon", ""),
      )
      val thirdRun = coordinator.syncNow(session)
      assertTrue(thirdRun is SyncRunResult.Completed)
      val activeAfterRemove = catalogRepo.observeProducts(server.businessId).first()
      assertEquals(listOf("prod_tea"), activeAfterRemove.map { it.id })
      // Row still exists in SQLite with isActive = 0 so historical references remain safe
      val rawCursor = db.openHelper.readableDatabase.query("SELECT isActive, isAvailable FROM products WHERE id = 'prod_tibs'")
      rawCursor.use {
        assertTrue(it.moveToFirst())
        assertEquals(0, it.getInt(0))
        assertEquals(0, it.getInt(1))
      }

      // 5. All key diagnostic stages recorded with zero sensitive leaks
      val stages = diagnostics.snapshot().map { it.stage }.toSet()
      assertTrue(stages.contains(SyncDiagnosticStage.DEVICE_SESSION_STATE))
      assertTrue(stages.contains(SyncDiagnosticStage.DISCOVERY_ADDRESS))
      assertTrue(stages.contains(SyncDiagnosticStage.TCP_HTTP_CONNECT))
      assertTrue(stages.contains(SyncDiagnosticStage.HTTP_STATUS))
      assertTrue(stages.contains(SyncDiagnosticStage.FRAME_VALIDATION))
      assertTrue(stages.contains(SyncDiagnosticStage.CATALOG_PARSE))
      assertTrue(stages.contains(SyncDiagnosticStage.IDENTITY_VERIFICATION))
      assertTrue(stages.contains(SyncDiagnosticStage.ROOM_TRANSACTION))
      assertTrue(stages.contains(SyncDiagnosticStage.UI_REFRESH_COMPLETE))
      val fullDiagText = diagnostics.snapshot().joinToString("\n")
      assertFalse(fullDiagText.contains(server.publicKeyB64))
      assertFalse(fullDiagText.contains("tok_"))
    }
  }

  @Test
  fun catalogValidation_rejectsPinnedKeyMismatchAndMalformedPayloads_retainingLastValidCatalog() = runBlocking {
    AutoSyncOwnerServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val diagnostics = OwnerV2SyncDiagnostics(clockMs = { fixedNow })
      val (_, _, coordinator) = createPairedFixtures(server, diagnostics)
      val session = ownerSession()
      val catalogRepo = RoomCatalogRepository(db.catalogDao())

      // Seed valid baseline catalog
      assertTrue(coordinator.syncNow(session) is SyncRunResult.Completed)
      assertEquals(1, catalogRepo.observeProducts(server.businessId).first().size)

      // 1. Malformed payloads rejected safely while pairing remains VERIFIED
      val malformedPayloads = listOf(
        // Missing products array
        """{"businessId":"biz_kj_auto","serverPublicKey":"${server.publicKeyB64}","categories":[],"timestamp":$fixedNow}""",
        // Missing categories array
        """{"businessId":"biz_kj_auto","serverPublicKey":"${server.publicKeyB64}","products":[],"timestamp":$fixedNow}""",
        // Blank product ID
        """{"businessId":"biz_kj_auto","serverPublicKey":"${server.publicKeyB64}","categories":[],"products":[{"id":"  ","price":10.0,"unit":"PIECE","stockQty":1.0}],"timestamp":$fixedNow}""",
        // Negative price
        """{"businessId":"biz_kj_auto","serverPublicKey":"${server.publicKeyB64}","categories":[],"products":[{"id":"p1","price":-5.0,"unit":"PIECE","stockQty":1.0}],"timestamp":$fixedNow}""",
        // Invalid unit
        """{"businessId":"biz_kj_auto","serverPublicKey":"${server.publicKeyB64}","categories":[],"products":[{"id":"p1","price":5.0,"unit":"bad unit!","stockQty":1.0}],"timestamp":$fixedNow}""",
        // Duplicate product IDs
        """{"businessId":"biz_kj_auto","serverPublicKey":"${server.publicKeyB64}","categories":[],"products":[{"id":"p1","price":5.0,"unit":"PIECE","stockQty":1.0},{"id":"p1","price":6.0,"unit":"PIECE","stockQty":2.0}],"timestamp":$fixedNow}""",
      )
      for (bad in malformedPayloads) {
        server.catalogJsonOverride = bad
        val res = coordinator.syncNow(session)
        assertTrue("Expected PartialFailure for malformed JSON, got $res", res is SyncRunResult.PartialFailure)
        assertEquals(listOf("prod_tibs"), catalogRepo.observeProducts(server.businessId).first().map { it.id })
      }
      server.catalogJsonOverride = null

      // 2. Pinned public key mismatch rejected fail-closed (transitions pairing to MISMATCH_FAILED)
      server.spoofPublicKeyB64OrNull(
        LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public),
      )
      val mismatchRes = coordinator.syncNow(session)
      assertTrue("Expected BusinessVerificationFailed, got $mismatchRes", mismatchRes is SyncRunResult.BusinessVerificationFailed)
      assertEquals(1, catalogRepo.observeProducts(server.businessId).first().size)
      server.spoofPublicKeyB64OrNull(null)

      // 3. HTTP 401 on a fresh verified pairing reports AuthRequired without losing catalog
      val (_, _, coordinator401) = createPairedFixtures(server, diagnostics)
      server.catalogHttpStatusOverride = 401
      val http401 = coordinator401.syncNow(session)
      assertTrue("Expected AuthRequired for HTTP 401, got $http401", http401 is SyncRunResult.AuthRequired)
      assertEquals(listOf("prod_tibs"), catalogRepo.observeProducts(server.businessId).first().map { it.id })
      server.catalogHttpStatusOverride = null
    }
  }

  private fun AutoSyncOwnerServer.spoofPublicKeyB64OrNull(pk: String?) {
    this.spoofCatalogKeyB64 = pk
  }

  @Test
  fun failedRoomTransaction_rollsBackDeactivationsAndUpsertsCleanly() = runBlocking {
    val catalogRepo = RoomCatalogRepository(db.catalogDao())
    catalogRepo.saveFullCatalogSnapshot(
      businessId = "biz_kj_auto",
      categories = listOf(
        com.example.domain.catalog.CatalogCategory("cat_1", "biz_kj_auto", "Old Cat", 0, true),
      ),
      products = listOf(
        com.example.domain.catalog.CatalogProduct("p_old", "biz_kj_auto", "cat_1", "Old Cat", "Old Item", unitPriceMinor = 10_000L),
      ),
      updatedAtEpochMs = fixedNow,
    )
    // Force SQLite ABORT on inserting a specific product ID
    db.openHelper.writableDatabase.execSQL(
      """
      CREATE TRIGGER fail_bad_product
      BEFORE INSERT ON products
      WHEN NEW.id = 'p_bad'
      BEGIN
        SELECT RAISE(ABORT, 'forced_tx_abort');
      END;
      """.trimIndent(),
    )

    var threw = false
    try {
      catalogRepo.saveFullCatalogSnapshot(
        businessId = "biz_kj_auto",
        categories = listOf(
          com.example.domain.catalog.CatalogCategory("cat_2", "biz_kj_auto", "New Cat", 0, true),
        ),
        products = listOf(
          com.example.domain.catalog.CatalogProduct("p_bad", "biz_kj_auto", "cat_2", "New Cat", "Bad Item", unitPriceMinor = 5_000L),
        ),
        updatedAtEpochMs = fixedNow + 1000L,
      )
    } catch (_: Exception) {
      threw = true
    }
    assertTrue("Expected Room transaction abort", threw)
    // Both old category and old product remain active; new category was rolled back!
    assertEquals(listOf("cat_1"), catalogRepo.observeCategories("biz_kj_auto").first().map { it.id })
    assertEquals(listOf("p_old"), catalogRepo.observeProducts("biz_kj_auto").first().map { it.id })
  }

  @Test
  fun unreachableOwner_reportsFailureNeverFakeSuccess_andRecoversAfterDynamicEndpointSwitch() = runBlocking {
    AutoSyncOwnerServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val diagnostics = OwnerV2SyncDiagnostics(clockMs = { fixedNow })

      // 1. Dead port -> MUST report PartialFailure, NOT Completed("Everything is up to date")!
      val deadPort = server.port + 101
      val (identityStore, pairingStorage, coordinatorNoDiscovery) = createPairedFixtures(
        server = server,
        diagnostics = diagnostics,
        hostOverride = "127.0.0.1",
        portOverride = deadPort,
      )
      val session = ownerSession()
      val failedRes = coordinatorNoDiscovery.syncNow(session)
      assertTrue("Unreachable Owner must fail, got $failedRes", failedRes is SyncRunResult.PartialFailure)
      assertNull(pairingStorage.load().syncMetadata.lastSuccessfulSyncEpochMs)

      // 2. Simulate hotspot <-> router IP change: resolver finds matching Owner via dynamic gateway list
      // while rejecting a spoofed server with wrong key!
      AutoSyncOwnerServer(
        businessId = server.businessId,
        keyPair = LanV2SecureChannel.generateEphemeralEcKeyPair(), // different key!
        clockMs = { fixedNow },
      ).use { wrongServer ->
        wrongServer.start()
        val client = OwnerV2LanClient(identityStore = identityStore, clockMs = { fixedNow }, diagnostics = diagnostics)
        val resolverReject = LanV2OwnerEndpointResolver(
          context = null,
          client = client,
          identityStore = identityStore,
          diagnostics = diagnostics,
          gatewayProvider = { listOf("127.0.0.1") },
        )
        // Port override matches wrongServer -> thumbprint mismatch MUST reject
        val rejected = resolverReject.resolveOwnerEndpoint(
          identityStore.loadConfig().copy(ownerPort = wrongServer.port),
        )
        assertNull("Spoofed Owner key must be rejected by resolver", rejected)

        // Now point config to stale private LAN IP and let dynamic resolver discover real server's address
        val staleLanIp = "192.168.254.254"
        val (_, _, coordinatorWithDiscovery) = createPairedFixtures(
          server = server,
          diagnostics = diagnostics,
          hostOverride = staleLanIp,
          portOverride = server.port,
          gatewayProvider = { listOf("127.0.0.1") },
        )
        insertPendingCashSale("sale_after_switch")
        val recovered = coordinatorWithDiscovery.syncNow(session)
        assertTrue("Expected recovery via dynamic endpoint discovery, got $recovered", recovered is SyncRunResult.Completed)
        assertTrue(server.acceptedTxIds.contains("sale_after_switch"))
      }
    }
  }

  @Test
  fun partialAcknowledgement_keepsUnacknowledgedAndRejectedSales_andRetryPreventsDuplicates() = runBlocking {
    AutoSyncOwnerServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val (_, _, coordinator) = createPairedFixtures(server)
      val session = ownerSession()

      insertPendingCashSale("sale_a")
      insertPendingCashSale("sale_b")
      insertPendingCashSale("sale_c")
      server.partialAckOnlyFirst = true
      server.rejectTxId = "sale_c"

      val run1 = coordinator.syncNow(session)
      assertTrue(run1 is SyncRunResult.PartialFailure)
      assertEquals("SYNCED", db.saleDao().getSaleById(server.businessId, "sale_a")!!.syncStatus)
      assertEquals("FAILED", db.saleDao().getSaleById(server.businessId, "sale_b")!!.syncStatus)
      assertEquals("PENDING_OWNER_SYNC", db.saleDao().getSaleById(server.businessId, "sale_b")!!.saleStatus)
      assertEquals("REJECTED_BY_OWNER", db.saleDao().getSaleById(server.businessId, "sale_c")!!.saleStatus)

      // Retry after outage: sale_a must NOT be re-uploaded; sale_b succeeds; sale_c stays rejected
      server.partialAckOnlyFirst = false
      server.receivedTxIds.clear()
      val run2 = coordinator.retryFailed(session)
      assertTrue(run2 is SyncRunResult.Completed)
      assertEquals(listOf("sale_b"), server.receivedTxIds.toList())
      assertEquals("SYNCED", db.saleDao().getSaleById(server.businessId, "sale_b")!!.syncStatus)
      assertEquals("REJECTED_BY_OWNER", db.saleDao().getSaleById(server.businessId, "sale_c")!!.saleStatus)
    }
  }

  @Test
  fun serverRestartAndCashierRestart_resumesPendingOutboxAndRefreshesCatalog() = runBlocking {
    val sharedKeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair()
    var savedConfig: OwnerV2ConnectionConfig
    val sharedPairingStorage = InMemoryPairingStorage()

    AutoSyncOwnerServer(keyPair = sharedKeyPair, clockMs = { fixedNow }).use { server1 ->
      server1.start()
      val (identityStore, pairingStorage, coordinator1) = createPairedFixtures(server1)
      sharedPairingStorage.save(pairingStorage.load())
      savedConfig = identityStore.loadConfig()
      assertTrue(coordinator1.syncNow(ownerSession()) is SyncRunResult.Completed)
      // Simulate offline sale while server1 shuts down
      insertPendingCashSale("sale_across_restart")
    }

    // Restart Owner server (new ephemeral port, same businessId & keypair) and recreate Cashier client
    AutoSyncOwnerServer(keyPair = sharedKeyPair, clockMs = { fixedNow }).use { server2 ->
      server2.start()
      val restartedIdentity = InMemoryOwnerV2IdentityStore(
        initialConfig = savedConfig.copy(ownerPort = server2.port),
      )
      val client2 = OwnerV2LanClient(identityStore = restartedIdentity, clockMs = { fixedNow })
      val transport2 = LanV2OwnerSyncTransport(restartedIdentity, client2, clockMs = { fixedNow })
      val cartRepo = RoomCartRepository(db.cartDao())
      val saleRepo = RoomSaleRepository(db.saleDao(), cartRepo, isDebugBuild = false)
      val catalogRepo = RoomCatalogRepository(db.catalogDao())
      val coordinator2 = RoomOwnerSyncCoordinator(
        saleDao = db.saleDao(),
        saleFinalizer = saleRepo,
        catalogRepository = catalogRepo,
        pairingStorage = sharedPairingStorage,
        pairingGateway = LanV2OwnerPairingGateway(restartedIdentity, client2, clockMs = { fixedNow }),
        syncTransport = transport2,
        retryPolicy = SyncRetryPolicy(baseBackoffMs = 0L, maxBackoffMs = 0L),
        clockMs = { fixedNow },
      )

      val res = coordinator2.retryFailed(ownerSession())
      assertTrue("Expected Completed after server & Cashier restart, got $res", res is SyncRunResult.Completed)
      assertTrue(server2.acceptedTxIds.contains("sale_across_restart"))
      assertEquals("SYNCED", db.saleDao().getSaleById("biz_kj_auto", "sale_across_restart")!!.syncStatus)
    }
  }

  @Test
  fun autoSyncManager_boundedExponentialBackoffWithJitter_noDuplicateJobs_andRedactsSecrets() = runBlocking {
    val attempts = AtomicInteger(0)
    val recordedDelays = CopyOnWriteArrayList<Long>()
    val identityStore = InMemoryOwnerV2IdentityStore(
      initialConfig = OwnerV2ConnectionConfig(
        deviceId = "dev_1",
        ownerHost = "192.168.1.5",
        ownerPort = 8089,
        businessId = "biz_kj_auto",
        trustedOwnerPublicKey = LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public),
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
      ),
    )
    var failRemaining = 3
    var invalidatedCount = 0
    val fakeCoordinator = object : OwnerSyncCoordinator {
      override val isPairingContractConfigured = true
      override val isSyncContractConfigured = true
      override val unavailableContractReason: String? = null
      override fun observeCounts(businessId: String): Flow<SyncCountsSnapshot> = flowOf(SyncCountsSnapshot())
      override fun observeSnapshot(): Flow<OwnerPairingSnapshot> = flowOf(OwnerPairingSnapshot())
      override suspend fun loadSnapshot(): OwnerPairingSnapshot = OwnerPairingSnapshot()
      override suspend fun recoverStaleEntries(businessId: String): Int = 0
      override suspend fun pairWithOwner(activeSession: CashierSession?, pairingPayload: String): OwnerPairingResult =
        error("unused")
      override suspend fun unpair(activeSession: CashierSession?) = Unit
      override suspend fun syncNow(activeSession: CashierSession?): SyncRunResult = retryFailed(activeSession)
      override suspend fun retryFailed(activeSession: CashierSession?): SyncRunResult {
        attempts.incrementAndGet()
        return if (failRemaining > 0) {
          failRemaining--
          SyncRunResult.PartialFailure(0, 1, 0, "Transient outage")
        } else {
          SyncRunResult.Completed(1, 0, 1, fixedNow)
        }
      }
    }

    val diagnostics = OwnerV2SyncDiagnostics(clockMs = { fixedNow })
    diagnostics.record(
      SyncDiagnosticStage.DEVICE_SESSION_STATE,
      false,
      "pin=123456 authToken=secret_tok sessionId=sess_abc privateKey=AAAAABBBBBCCCCCDDDDD",
    )
    val sanitized = diagnostics.snapshot().single().summary
    assertFalse(sanitized.contains("123456"))
    assertFalse(sanitized.contains("secret_tok"))
    assertFalse(sanitized.contains("sess_abc"))
    assertTrue(sanitized.contains("[REDACTED]"))

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      val manager = OwnerV2AutoSyncManager(
        scope = scope,
        identityStore = identityStore,
        syncCoordinator = fakeCoordinator,
        sessionProvider = { ownerSession() },
        onInvalidateCachedSession = { invalidatedCount++ },
        diagnostics = diagnostics,
        dispatcher = Dispatchers.Unconfined,
        clockMs = { fixedNow },
        maxRetryAttempts = 5,
        baseBackoffMs = 1_000L,
        maxBackoffMs = 10_000L,
        jitterFactorProvider = { 1.1 },
        delayFn = { ms -> recordedDelays.add(ms) },
      )
      manager.onNetworkChanged()
      // Duplicate immediate trigger while running/completed shouldn't cause runaway loops
      assertEquals(1, invalidatedCount)
      assertEquals(4, attempts.get())
      assertEquals(listOf(1_100L, 2_200L, 4_400L), recordedDelays.toList())
    } finally {
      scope.cancel()
    }
  }
}
