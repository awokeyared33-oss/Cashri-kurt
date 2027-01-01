package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.catalog.ProductImageStorage
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.CatalogVersionSnapshot
import com.example.data.sync.v2.InMemoryOwnerV2CatalogVersionStore
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2CallResult
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2ErrorCodes
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2PreAuthPairingController
import com.example.data.sync.v2.OwnerV2Session
import com.example.data.sync.v2.PreAuthPairingOutcome
import com.example.data.sync.v2.SecureFrameEnvelopeDto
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
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.ProductImageDescriptor
import com.example.domain.sync.ProductImageDownloadResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncLineItemPayload
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRetryPolicy
import com.example.domain.sync.SyncRunResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFinalCompatRemediationTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var db: KurtJamboDatabase
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var imageStorage: ProductImageStorage
  private lateinit var versionStore: InMemoryOwnerV2CatalogVersionStore

  private val bizId = "biz_remed"
  private val deviceId = "dev_remed"
  private var fakeNowMs = 1_760_000_000_000L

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
    imageStorage = ProductImageStorage(tempFolder.newFolder("remed_images"))
    versionStore = InMemoryOwnerV2CatalogVersionStore()
  }

  @After
  fun tearDown() {
    db.close()
  }

  // ---- Helpers ----

  private fun ownerSession(now: Long = fakeNowMs): CashierSession = CashierSession(
    sessionId = "sess_remed",
    cashierId = "c_01",
    displayName = "Hana",
    businessId = bizId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = now,
    expiresAtEpochMs = null,
  )

  private fun verifiedPairing(pairedAt: Long = fakeNowMs): OwnerPairingRecord = OwnerPairingRecord(
    pairedBusinessId = bizId,
    pairedBusinessName = "Kurt & Jambo",
    pairedOwnerId = "owner_remed",
    pairedAtEpochMs = pairedAt,
    lastVerifiedEpochMs = pairedAt,
    expiresAtEpochMs = null,
    verificationStatus = BusinessVerificationStatus.VERIFIED,
    isRevoked = false,
  )

  private fun buildIdentityStore(
    host: String = "127.0.0.1",
    port: Int,
    ownerPkB64: String,
    pendingSequences: Map<String, Long> = emptyMap(),
    nextSeq: Long = 1L,
  ): InMemoryOwnerV2IdentityStore = InMemoryOwnerV2IdentityStore(
    initialConfig = OwnerV2ConnectionConfig(
      deviceId = deviceId,
      ownerHost = host,
      ownerPort = port,
      businessId = bizId,
      trustedOwnerPublicKey = ownerPkB64,
      deviceStatus = OwnerV2DeviceStatus.APPROVED,
      nextTxSequenceNumber = nextSeq,
      pendingSaleSequences = pendingSequences,
    ),
  )

  private fun makeSession(
    host: String,
    port: Int,
    ownerPkB64: String,
    sessionId: String = "sess_old_1",
    expiresAtMs: Long = fakeNowMs + 600_000L,
    refreshRecommended: Boolean = false,
  ): Pair<OwnerV2Session, LanV2SecureChannel.SessionKeys> {
    val serverKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val clientKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val secret = LanV2SecureChannel.computeEcdhSharedSecret(
      clientKp.private,
      LanV2SecureChannel.encodePublicKey(serverKp.public),
    )
    val salt = LanV2SecureChannel.computeChallengeSalt(
      challengeNonce = "n_remed",
      ownerEphemeralPublicKeyB64 = LanV2SecureChannel.encodePublicKey(serverKp.public),
      cashierEphemeralPublicKeyB64 = LanV2SecureChannel.encodePublicKey(clientKp.public),
    )
    val clientKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "TRAFFIC", sessionId, deviceId, bizId)
    val serverKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "TRAFFIC", sessionId, deviceId, bizId)
    secret.fill(0)
    val session = OwnerV2Session(
      sessionId = sessionId,
      deviceId = deviceId,
      businessId = bizId,
      host = host,
      port = port,
      trustedOwnerPublicKey = ownerPkB64,
      trafficKeys = clientKeys,
      expiresAtEpochMs = expiresAtMs,
      refreshRecommended = refreshRecommended,
    )
    return session to serverKeys
  }

  private fun makePngBytes(color: Int = Color.BLUE): ByteArray {
    val bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    bmp.eraseColor(color)
    return ByteArrayOutputStream().use { bos ->
      bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
      bmp.recycle()
      bos.toByteArray()
    }
  }

  private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private suspend fun createFinalizedCashSale(
    key: String,
    productId: String = "p_1",
    categoryName: String = "Drinks",
    unitPriceMinor: Long = 5_000L,
  ) = (
    saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = key,
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = listOf(
          CartLineItem(
            lineId = "l_$key",
            cartId = "c1",
            businessId = bizId,
            productId = productId,
            productName = "Buna",
            categoryName = categoryName,
            currencyCode = "ETB",
            capturedBasePriceMinor = unitPriceMinor,
            quantity = 1,
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = unitPriceMinor,
      ),
    ) as SaleFinalizationResult.Success
    ).sale

  private fun makeSamplePayload(
    saleId: String,
    paymentMethodCode: String = PaymentMethod.CASH.code,
    productId: String = "p_1",
    categoryNameSnapshot: String = "Hot Drinks",
    taxRateBasisPoints: Int? = 1500,
  ): SaleSyncPayload = SaleSyncPayload(
    outboxId = "out_$saleId",
    saleId = saleId,
    idempotencyKey = "idem_$saleId",
    businessId = bizId,
    localReference = "ORD-$saleId",
    cashierId = "c_01",
    createdAtEpochMs = fakeNowMs,
    currencyCode = "ETB",
    currencyFractionDigits = 2,
    subtotalMinor = 10_000L,
    discountAmountMinor = 0L,
    taxableBaseMinor = 10_000L,
    taxAmountMinor = if (taxRateBasisPoints == 1500) 1_500L else 0L,
    taxMode = if (taxRateBasisPoints != null) "EXCLUSIVE" else null,
    taxRateBasisPoints = taxRateBasisPoints,
    grandTotalMinor = if (taxRateBasisPoints == 1500) 11_500L else 10_000L,
    roundingMode = "HALF_UP",
    paymentMethodCode = paymentMethodCode,
    paymentAmountDueMinor = if (taxRateBasisPoints == 1500) 11_500L else 10_000L,
    paymentAmountReceivedMinor = if (taxRateBasisPoints == 1500) 11_500L else 10_000L,
    paymentChangeDueMinor = 0L,
    localPaymentReference = "",
    items = listOf(
      SaleSyncLineItemPayload(
        saleItemId = "li_$saleId",
        productId = productId,
        productNameSnapshot = "Buna",
        productCodeSnapshot = "SKU1",
        categoryNameSnapshot = categoryNameSnapshot,
        configurationSummary = "",
        quantity = 1,
        unitPriceSnapshotMinor = 10_000L,
        lineSubtotalMinor = 10_000L,
        discountAllocationMinor = 0L,
        taxAllocationMinor = if (taxRateBasisPoints == 1500) 1_500L else 0L,
        finalLineTotalMinor = if (taxRateBasisPoints == 1500) 11_500L else 10_000L,
        isTaxable = taxRateBasisPoints != null,
      ),
    ),
    cashierDisplayName = "Hana",
  )

  private fun startMockServer(
    handler: (path: String, body: String, sock: Socket) -> Unit,
  ): Pair<ServerSocket, Thread> {
    val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val t = thread(isDaemon = true) {
      try {
        while (!server.isClosed) {
          val sock = try {
            server.accept()
          } catch (_: Exception) {
            break
          }
          sock.use {
            val (path, body) = readHttpRequest(it)
            handler(path, body, it)
          }
        }
      } finally {
        runCatching { server.close() }
      }
    }
    return server to t
  }

  private fun readHttpRequest(sock: Socket): Pair<String, String> {
    val input = sock.getInputStream()
    val headerBuf = ByteArrayOutputStream()
    var state = 0
    while (true) {
      val b = input.read()
      if (b == -1) break
      headerBuf.write(b)
      state = when {
        state == 0 && b == '\r'.code -> 1
        state == 1 && b == '\n'.code -> 2
        state == 2 && b == '\r'.code -> 3
        state == 3 && b == '\n'.code -> break
        else -> 0
      }
    }
    val headers = headerBuf.toString(Charsets.UTF_8.name())
    val path = headers.lineSequence().firstOrNull().orEmpty().split(" ").getOrNull(1).orEmpty()
    val contentLength = headers.lineSequence()
      .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
      ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
    val bodyBytes = ByteArray(contentLength)
    var read = 0
    while (read < contentLength) {
      val r = input.read(bodyBytes, read, contentLength - read)
      if (r <= 0) break
      read += r
    }
    return path to String(bodyBytes, 0, read, Charsets.UTF_8)
  }

  private fun writeJsonResponse(
    sock: Socket,
    code: Int,
    json: String,
  ) {
    val payload = json.toByteArray(Charsets.UTF_8)
    val sb = StringBuilder()
    sb.append("HTTP/1.1 $code Status\r\n")
    sb.append("Content-Type: application/json; charset=utf-8\r\n")
    sb.append("Content-Length: ${payload.size}\r\n")
    sb.append("Connection: close\r\n\r\n")
    val out = DataOutputStream(sock.getOutputStream())
    out.write(sb.toString().toByteArray(Charsets.UTF_8))
    out.write(payload)
    out.flush()
  }

  private fun writeEncryptedReply(
    sock: Socket,
    keys: LanV2SecureChannel.SessionKeys,
    sessionId: String,
    devId: String,
    businessId: String,
    endpoint: String,
    seq: Long,
    plainJson: String,
  ) {
    val enc = LanV2SecureChannel.encryptFrame(
      keys = keys,
      direction = LanV2SecureChannel.DIR_S2C,
      sessionId = sessionId,
      deviceId = devId,
      businessId = businessId,
      endpoint = endpoint,
      seq = seq,
      plaintextJson = plainJson,
    )
    writeJsonResponse(sock, 200, OwnerV2JsonCodec.encodeSecureFrame(enc))
  }

  private fun decryptIncoming(
    body: String,
    keys: LanV2SecureChannel.SessionKeys,
    endpoint: String,
  ): Pair<SecureFrameEnvelopeDto, String> {
    val env = OwnerV2JsonCodec.decodeSecureFrame(body)!!
    val plain = LanV2SecureChannel.decryptFrame(
      keys = keys,
      expectedDirection = LanV2SecureChannel.DIR_C2S,
      expectedEndpoint = endpoint,
      envelope = env,
    )
    return env to plain
  }

  private fun handleHandshake(
    path: String,
    body: String,
    sock: Socket,
    ownerKp: KeyPair,
    ownerPkB64: String,
    activeSessionId: AtomicReference<String>,
    activeKeys: AtomicReference<LanV2SecureChannel.SessionKeys>,
    lastServerEphKp: AtomicReference<KeyPair>,
    sessionExpiresAtMs: Long = fakeNowMs + 600_000L,
    refreshRecommended: Boolean = false,
  ): Boolean {
    if (path == "/api/v2/handshake/init") {
      val nonce = "hc_${System.nanoTime()}"
      val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
      val ephPkB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
      lastServerEphKp.set(ephKp)
      val ts = fakeNowMs
      val sig = LanV2SecureChannel.signWithKey(
        ownerKp.private,
        LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, ts, bizId, ephPkB64),
      )
      val resp = """{"nonce":"$nonce","serverTimestamp":$ts,"businessId":"$bizId","serverPublicKey":"$ownerPkB64","serverEphemeralPublicKey":"$ephPkB64","serverEphemeralSignature":"$sig","protocolVersion":2}"""
      writeJsonResponse(sock, 200, resp)
      return true
    }
    if (path == "/api/v2/handshake/complete") {
      val req = JSONObject(body)
      val nonce = req.getString("challengeNonce")
      val reqDevId = req.getString("deviceId")
      val clientEph = req.getString("clientEphemeralPublicKey")
      val serverEphKp = lastServerEphKp.get()
      val serverEphB64 = LanV2SecureChannel.encodePublicKey(serverEphKp.public)
      val secret = LanV2SecureChannel.computeEcdhSharedSecret(serverEphKp.private, clientEph)
      val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphB64, clientEph)
      val hsKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "HANDSHAKE_REPLY", "HS-$nonce", reqDevId, bizId)
      val newSessionId = "sess_${System.nanoTime()}"
      val trafficKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "TRAFFIC", newSessionId, reqDevId, bizId)
      secret.fill(0)
      activeSessionId.set(newSessionId)
      activeKeys.set(trafficKeys)
      val plain = JSONObject().apply {
        put("authorized", true)
        put("authToken", newSessionId)
        put("businessId", bizId)
        put("sessionExpiresAtMs", sessionExpiresAtMs)
        put("refreshRecommended", refreshRecommended)
      }.toString()
      writeEncryptedReply(sock, hsKeys, "HS-$nonce", reqDevId, bizId, path, 1L, plain)
      hsKeys.wipe()
      return true
    }
    return false
  }

  // ---- P0 #1: AES-256-GCM nonce/key reuse prevention in refreshSession ----

  @Test
  fun p0_1_refreshSessionFailsClosedWithoutValidFreshServerEphemeralKey() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val replyEphMode = AtomicReference("MISSING")
    val serverKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val s2cSeq = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      val keys = serverKeysRef.get()
      val (env, plain) = decryptIncoming(body, keys, path)
      val req = JSONObject(plain)
      val oldSid = req.optString("oldSessionId", env.sessionId)
      val rNonce = req.optString("refreshNonce", "")
      val clientEph = req.optString("clientEphemeralPublicKey", "")
      val clientTs = req.optLong("clientTimestamp", fakeNowMs)
      val newSid = "sess_v2_new_${s2cSeq.incrementAndGet()}"
      val serverNonce = LanV2SecureChannel.generateRefreshNonce()
      val expMs = fakeNowMs + LanV2SecureChannel.SESSION_TTL_MS
      val serverEph = when (replyEphMode.get()) {
        "BLANK" -> "   "
        "INVALID" -> "not-a-valid-ec-key"
        "VALID" -> LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)
        else -> ""
      }
      val sig = if (replyEphMode.get() == "VALID") {
        LanV2SecureChannel.signWithKey(
          ownerKp.private,
          LanV2SecureChannel.buildServerRefreshSignaturePayload(
            oldSessionId = oldSid,
            newSessionId = newSid,
            refreshNonce = rNonce,
            serverNonce = serverNonce,
            deviceId = deviceId,
            businessId = bizId,
            serverTimestamp = fakeNowMs,
            sessionExpiresAtMs = expMs,
            clientEphemeralPublicKey = clientEph,
            serverEphemeralPublicKey = serverEph,
          ),
        )
      } else {
        ""
      }
      val resp = JSONObject().apply {
        put("authorized", true)
        put("authToken", newSid)
        put("message", "Encrypted LAN v2 session refreshed with fresh ECDH traffic keys")
        put("serverTimestamp", fakeNowMs)
        put("sessionExpiresAtMs", expMs)
        put("clockOffsetMs", fakeNowMs - clientTs)
        put("refreshNonce", rNonce)
        put("serverNonce", serverNonce)
        if (replyEphMode.get() != "MISSING") {
          put("serverEphemeralPublicKey", serverEph)
        }
        put("serverSignature", sig)
      }.toString()
      writeEncryptedReply(sock, keys, env.sessionId, env.deviceId, bizId, path, 1L, resp)
    }

    try {
      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })

      for (mode in listOf("MISSING", "BLANK", "INVALID")) {
        replyEphMode.set(mode)
        val (oldSession, sKeys) = makeSession("127.0.0.1", server.localPort, ownerPkB64, refreshRecommended = true)
        serverKeysRef.set(sKeys)
        val res = client.refreshSession(oldSession)
        assertTrue("Expected AuthOrApprovalError for mode=$mode, got $res", res is OwnerV2CallResult.AuthOrApprovalError)
        val err = res as OwnerV2CallResult.AuthOrApprovalError
        assertEquals(401, err.httpCode)
        assertEquals(OwnerV2ErrorCodes.SESSION_EXPIRED, err.errorCode)
        assertTrue("Old session must be closed after failed refresh ($mode)", oldSession.isClosed)
      }

      // Valid fresh server ephemeral key MUST derive distinct AES keys and IV prefixes.
      replyEphMode.set("VALID")
      val (oldSession, sKeys) = makeSession("127.0.0.1", server.localPort, ownerPkB64, refreshRecommended = true)
      val oldC2sKey = oldSession.trafficKeys.c2sKeyBytes.copyOf()
      val oldS2cKey = oldSession.trafficKeys.s2cKeyBytes.copyOf()
      val oldC2sIv = oldSession.trafficKeys.c2sIvPrefix4.copyOf()
      val oldS2cIv = oldSession.trafficKeys.s2cIvPrefix4.copyOf()
      serverKeysRef.set(sKeys)

      val res = client.refreshSession(oldSession)
      assertTrue("Expected Success for valid fresh ECDH key, got $res", res is OwnerV2CallResult.Success)
      val rotated = (res as OwnerV2CallResult.Success).value
      assertTrue(oldSession.isClosed)
      assertFalse(rotated.trafficKeys.c2sKeyBytes.contentEquals(oldC2sKey))
      assertFalse(rotated.trafficKeys.s2cKeyBytes.contentEquals(oldS2cKey))
      assertFalse(rotated.trafficKeys.c2sIvPrefix4.contentEquals(oldC2sIv))
      assertFalse(rotated.trafficKeys.s2cIvPrefix4.contentEquals(oldS2cIv))
      rotated.close()
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun p0_1_fetchCatalogReEstablishesFreshHandshakeWhenProactiveRefreshFails() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val handshakes = AtomicInteger(0)
    val refreshAttempts = AtomicInteger(0)
    val catalogHits = AtomicInteger(0)
    val s2cSeq = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(
          path = path,
          body = body,
          sock = sock,
          ownerKp = ownerKp,
          ownerPkB64 = ownerPkB64,
          activeSessionId = activeSid,
          activeKeys = activeKeys,
          lastServerEphKp = lastEph,
          refreshRecommended = handshakes.get() == 0,
        )
      ) {
        if (path == "/api/v2/handshake/complete") {
          handshakes.incrementAndGet()
          s2cSeq.set(0)
        }
        return@startMockServer
      }
      val (env, _) = decryptIncoming(body, activeKeys.get(), path)
      when (path) {
        "/api/v2/sync/state" -> {
          val stateJson = JSONObject().apply {
            put("businessId", bizId)
            put("catalogVersion", 2L)
            put("productsVersion", 2L)
            put("categoriesVersion", 1L)
            put("imagesVersion", 0L)
            put("settingsVersion", 1L)
            put("recoveryInProgress", false)
            put("serverTimestamp", fakeNowMs)
            put("refreshRecommended", handshakes.get() == 1)
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), stateJson)
        }
        OwnerV2LanClient.ENDPOINT_HANDSHAKE_REFRESH -> {
          refreshAttempts.incrementAndGet()
          // Omit serverEphemeralPublicKey to force fail-closed refresh rejection.
          val resp = JSONObject().apply {
            put("sessionId", "sess_bad_refresh")
            put("businessId", bizId)
            put("deviceId", deviceId)
            put("sessionExpiresAtMs", fakeNowMs + 600_000L)
            put("refreshRecommended", false)
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), resp)
        }
        "/api/v2/catalog" -> {
          catalogHits.incrementAndGet()
          val catJson = JSONObject().apply {
            put("businessId", bizId)
            put("serverPublicKey", ownerPkB64)
            put("serverTimestamp", fakeNowMs)
            put("catalogVersion", 2L)
            put("productsVersion", 2L)
            put("categoriesVersion", 1L)
            put("imagesVersion", 0L)
            put("settingsVersion", 1L)
            put("categories", JSONArray())
            put("products", JSONArray())
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), catJson)
        }
      }
    }

    try {
      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(idStore, client, clockMs = { fakeNowMs }, catalogVersionStore = versionStore)
      val res = transport.fetchCatalog(bizId, connectionToken = "tok", sinceEpochMs = null)
      assertTrue("Expected Updated after fresh re-handshake, got $res", res is CatalogSyncResult.Updated)
      assertEquals(1, refreshAttempts.get())
      assertEquals("Must establish a fresh second ECDH handshake after failed refresh", 2, handshakes.get())
      assertEquals(1, catalogHits.get())
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- P0 #2: Preserve pendingSaleSequences during pre-auth re-pairing ----

  @Test
  fun p0_2_preAuthRePairingPreservesPendingSaleSequencesAcrossBothSaves() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val preservedPending = mapOf("sale_a" to 7L, "sale_b" to 8L)
    val serverSeenPendingOnRegister = AtomicReference<Map<String, Long>>()

    val lastServerEphKp = AtomicReference<KeyPair>()
    val lastNonce = AtomicReference<String>()
    lateinit var idStore: InMemoryOwnerV2IdentityStore
    val (server, thread) = startMockServer { path, body, sock ->
      when (path) {
        "/api/status" -> writeJsonResponse(
          sock,
          200,
          """{"status":"ok","businessId":"$bizId","deviceName":"Kurt & Jambo","serverPublicKey":"$ownerPkB64","protocolVersion":2}""",
        )
        "/api/v2/handshake/init" -> {
          val nonce = "hc_reg_${System.nanoTime()}"
          val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
          val ephPkB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
          lastNonce.set(nonce)
          lastServerEphKp.set(ephKp)
          val sig = LanV2SecureChannel.signWithKey(
            ownerKp.private,
            LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, fakeNowMs, bizId, ephPkB64),
          )
          writeJsonResponse(
            sock,
            200,
            """{"nonce":"$nonce","serverTimestamp":$fakeNowMs,"businessId":"$bizId","serverPublicKey":"$ownerPkB64","serverEphemeralPublicKey":"$ephPkB64","serverEphemeralSignature":"$sig","protocolVersion":2}""",
          )
        }
        "/api/v2/register/complete" -> {
          // Verify pendingSaleSequences was preserved on the intermediate NOT_PAIRED save too.
          serverSeenPendingOnRegister.set(idStore.loadConfig().pendingSaleSequences)
          val req = JSONObject(body)
          val nonce = req.getString("challengeNonce")
          val reqDevId = req.getString("deviceId")
          val clientEph = req.getString("clientEphemeralPublicKey")
          val serverEphKp = lastServerEphKp.get()
          val serverEphB64 = LanV2SecureChannel.encodePublicKey(serverEphKp.public)
          val secret = LanV2SecureChannel.computeEcdhSharedSecret(serverEphKp.private, clientEph)
          val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphB64, clientEph)
          val regKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "REGISTER", "REG-$nonce", reqDevId, bizId)
          secret.fill(0)
          val resp = JSONObject().apply {
            put("authorized", false)
            put("status", "PENDING_APPROVAL")
            put("deviceId", reqDevId)
            put("businessId", bizId)
            put("businessName", "Kurt & Jambo")
            put("serverPublicKey", ownerPkB64)
            put("message", "Waiting for approval")
          }.toString()
          writeEncryptedReply(sock, regKeys, "REG-$nonce", reqDevId, bizId, path, 1L, resp)
          regKeys.wipe()
        }
      }
    }

    try {
      idStore = buildIdentityStore(
        port = server.localPort,
        ownerPkB64 = ownerPkB64,
        pendingSequences = preservedPending,
        nextSeq = 9L,
      )
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val controller = OwnerV2PreAuthPairingController(
        identityStore = idStore,
        client = client,
        pairingStorage = pairingStorage,
        ioDispatcher = Dispatchers.Unconfined,
        clockMs = { fakeNowMs },
      )
      val qr = JSONObject().apply {
        put("host", "127.0.0.1")
        put("port", server.localPort)
        put("businessId", bizId)
        put("deviceName", "Kurt & Jambo")
        put("publicKey", ownerPkB64)
        put("pairingToken", "tok_123456")
        put("protocolVersion", 2)
      }.toString()

      val outcome = controller.pairFromQr(qr, allowReplaceExistingOwner = true)
      assertTrue("Expected PendingApproval, got $outcome", outcome is PreAuthPairingOutcome.PendingApproval)
      assertEquals(preservedPending, serverSeenPendingOnRegister.get())
      assertEquals(preservedPending, idStore.loadConfig().pendingSaleSequences)
      assertEquals(9L, idStore.loadConfig().nextTxSequenceNumber)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- P0 #3: HTTP 413 recursive batch splitting session handling ----

  @Test
  fun p0_3_http413SplitRecoversFreshSessionAfterNetworkErrorAndPreservesSequences() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val handshakes = AtomicInteger(0)
    val pushAttempt = AtomicInteger(0)
    val s2cSeq = AtomicInteger(0)
    val receivedBatches = CopyOnWriteArrayList<Pair<String, List<Pair<String, Long>>>>()

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastEph)) {
        if (path == "/api/v2/handshake/complete") {
          handshakes.incrementAndGet()
          s2cSeq.set(0)
        }
        return@startMockServer
      }
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      val req = JSONObject(plain)
      val txs = req.getJSONArray("transactions")
      val txPairs = (0 until txs.length()).map { i ->
        val t = txs.getJSONObject(i)
        t.getString("id") to t.getLong("sequenceNumber")
      }
      receivedBatches.add(env.sessionId to txPairs)
      when (pushAttempt.incrementAndGet()) {
        1 -> writeJsonResponse(sock, 413, """{"code":"PAYLOAD_TOO_LARGE","message":"Too large"}""")
        2 -> sock.close() // Simulate NetworkError on left chunk so session is closed.
        else -> {
          val acks = JSONArray(txPairs.map { it.first })
          val resp = JSONObject().apply {
            put("success", true)
            put("acknowledgedIds", acks)
            put("rejectedIds", JSONArray())
            put("serverTimestamp", fakeNowMs)
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), resp)
        }
      }
    }

    try {
      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(idStore, client, clockMs = { fakeNowMs })

      val p1 = makeSamplePayload("s1")
      val p2 = makeSamplePayload("s2")
      val res = transport.uploadSalesBatch(bizId, "tok", listOf(p1, p2))

      assertTrue("Left chunk should be TransientFailure, got ${res["s1"]}", res["s1"] is SaleSyncAck.TransientFailure)
      assertTrue("Right chunk should succeed on fresh session, got ${res["s2"]}", res["s2"] is SaleSyncAck.Accepted)
      assertEquals("Right chunk must trigger fresh ECDH handshake", 2, handshakes.get())
      val s1SeqInitial = receivedBatches[0].second.first { it.first == "s1" }.second
      val s2SeqInitial = receivedBatches[0].second.first { it.first == "s2" }.second
      val s2SeqFinal = receivedBatches[2].second.single().second
      assertEquals("Reserved sequence for s2 must be preserved", s2SeqInitial, s2SeqFinal)
      assertEquals("Failed s1 must retain reserved sequence", s1SeqInitial, idStore.loadConfig().pendingSaleSequences["s1"])
      assertFalse("Accepted s2 sequence must be released", idStore.loadConfig().pendingSaleSequences.containsKey("s2"))
      assertTrue("Right chunk must run on a new sessionId", receivedBatches[0].first != receivedBatches[2].first)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun p0_3_http413SplitStopsCleanlyOnPermanentAuthFailureWithoutReusingClosedSession() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val pushAttempt = AtomicInteger(0)
    val handshakes = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastEph)) {
        if (path == "/api/v2/handshake/complete") handshakes.incrementAndGet()
        return@startMockServer
      }
      decryptIncoming(body, activeKeys.get(), path)
      when (pushAttempt.incrementAndGet()) {
        1 -> writeJsonResponse(sock, 413, """{"code":"PAYLOAD_TOO_LARGE","message":"Too large"}""")
        else -> writeJsonResponse(sock, 403, """{"code":"DEVICE_REVOKED","message":"Device revoked by owner"}""")
      }
    }

    try {
      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(idStore, client, clockMs = { fakeNowMs })

      val res = transport.uploadSalesBatch(bizId, "tok", listOf(makeSamplePayload("s1"), makeSamplePayload("s2")))
      assertEquals("Right chunk must NOT be sent after permanent auth failure", 2, pushAttempt.get())
      assertEquals(1, handshakes.get())
      assertTrue(res["s1"] is SaleSyncAck.AuthFailed && (res["s1"] as SaleSyncAck.AuthFailed).isPermanent)
      assertTrue(res["s2"] is SaleSyncAck.AuthFailed && (res["s2"] as SaleSyncAck.AuthFailed).isPermanent)
      assertTrue(idStore.loadConfig().pendingSaleSequences.containsKey("s1"))
      assertTrue(idStore.loadConfig().pendingSaleSequences.containsKey("s2"))
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- P0 #4: Adjusted clock validation in verifyCashierCredentials ----

  @Test
  fun p0_4_verifyCashierCredentialsUsesAdjustedClockOffset() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val serverKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val deviceClockAheadMs = fakeNowMs + 180_000L // Device clock is +3 min ahead of Owner
    val ownerTimeMs = fakeNowMs

    val (server, thread) = startMockServer { path, body, sock ->
      val keys = serverKeysRef.get()
      val (env, _) = decryptIncoming(body, keys, path)
      val resp = JSONObject().apply {
        put("authorized", true)
        put("status", "VERIFIED")
        put("cashierId", "KJ-001")
        put("cashierName", "Hana")
        put("credentialVersion", 1)
        put("businessId", bizId)
        put("deviceId", deviceId)
        put("verifiedAtMs", ownerTimeMs)
        put("retryAfterSeconds", 0)
        put("message", "OK")
      }.toString()
      writeEncryptedReply(sock, keys, env.sessionId, env.deviceId, bizId, path, 1L, resp)
    }

    try {
      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      val client = OwnerV2LanClient(idStore, clockMs = { deviceClockAheadMs })
      assertTrue(client.applyClockOffsetFromServerTimestamp(ownerTimeMs))

      // Session expires at ownerTimeMs + 60_000 (which is BEFORE raw device clock, but AFTER adjusted clock).
      val (validSession, sKeys) = makeSession(
        "127.0.0.1",
        server.localPort,
        ownerPkB64,
        expiresAtMs = ownerTimeMs + 60_000L,
      )
      serverKeysRef.set(sKeys)
      val okRes = client.verifyCashierCredentials(validSession, "KJ-001", "1234".toCharArray())
      assertTrue("Expected Success using adjustedClockMs(), got $okRes", okRes is OwnerV2CallResult.Success)
      assertTrue((okRes as OwnerV2CallResult.Success).value.authorized)
      validSession.close()

      // Session expired relative to adjusted clock MUST be rejected locally with 401.
      val (expiredSession, _) = makeSession(
        "127.0.0.1",
        server.localPort,
        ownerPkB64,
        expiresAtMs = ownerTimeMs - 1_000L,
      )
      val expiredRes = client.verifyCashierCredentials(expiredSession, "KJ-001", "1234".toCharArray())
      assertTrue(expiredRes is OwnerV2CallResult.AuthOrApprovalError)
      assertEquals(401, (expiredRes as OwnerV2CallResult.AuthOrApprovalError).httpCode)
      expiredSession.close()
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- P1 #5: Real categoryId lookup, strict PaymentMethod parsing, exact tax rate ----

  @Test
  fun p1_5_transactionDtoUsesRealCategoryIdStrictPaymentMethodAndExactTaxRate() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val capturedTxJson = AtomicReference<JSONObject>()

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastEph)) return@startMockServer
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      val req = JSONObject(plain)
      val tx = req.getJSONArray("transactions").getJSONObject(0)
      capturedTxJson.set(tx)
      val resp = JSONObject().apply {
        put("success", true)
        put("acknowledgedIds", JSONArray(listOf(tx.getString("id"))))
        put("rejectedIds", JSONArray())
        put("serverTimestamp", fakeNowMs)
      }.toString()
      writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, 1L, resp)
    }

    try {
      // Seed Room catalog with real categoryId "cat_hot_01" and display name "Hot Drinks".
      catalogRepo.saveFullCatalogSnapshot(
        businessId = bizId,
        categories = listOf(CatalogCategory("cat_hot_01", bizId, "Hot Drinks", 0, true)),
        products = listOf(
          CatalogProduct(
            id = "p_buna",
            businessId = bizId,
            categoryId = "cat_hot_01",
            categoryName = "Hot Drinks",
            name = "Buna",
            code = "SKU1",
            unitPriceMinor = 10_000L,
            currencyCode = "ETB",
            isAvailable = true,
            isActive = true,
          ),
        ),
        updatedAtEpochMs = fakeNowMs,
      )

      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(
        identityStore = idStore,
        client = client,
        clockMs = { fakeNowMs },
        productCategoryIdLookup = { bId, ids -> catalogRepo.getProductCategoryIds(bId, ids) },
      )

      // Wrong-case and unmapped payment methods must fail closed without inventing mappings.
      val badMethods = listOf("cash", "CARD", "MOBILE_MONEY", "BANK_TRANSFER", "SPLIT", "telebirr")
      val badResults = transport.uploadSalesBatch(
        bizId,
        "tok",
        badMethods.mapIndexed { idx, code -> makeSamplePayload("bad_$idx", paymentMethodCode = code) },
      )
      for ((idx, code) in badMethods.withIndex()) {
        val ack = badResults["bad_$idx"]
        assertTrue("Expected Rejected for '$code', got $ack", ack is SaleSyncAck.Rejected)
        assertEquals("UNMAPPED_PAYMENT_METHOD", (ack as SaleSyncAck.Rejected).code)
      }

      // Valid CASH sale must carry real categoryId "cat_hot_01" and exact expectedTaxRate 0.15.
      val good = makeSamplePayload(
        saleId = "good_1",
        paymentMethodCode = PaymentMethod.CASH.code,
        productId = "p_buna",
        categoryNameSnapshot = "Hot Drinks",
        taxRateBasisPoints = 1500,
      )
      val okMap = transport.uploadSalesBatch(bizId, "tok", listOf(good))
      assertTrue(okMap["good_1"] is SaleSyncAck.Accepted)
      val tx = capturedTxJson.get()
      assertNotNull(tx)
      assertEquals("cat_hot_01", tx.getJSONArray("items").getJSONObject(0).getString("productCategoryId"))
      assertEquals(0.15, tx.getDouble("expectedTaxRate"), 0.0)
      assertEquals("cash", tx.getString("paymentMethod"))
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- P1 #6: Retry exhaustion must not permanently strand transient failed sales ----

  @Test
  fun p1_6_transientFailedSaleBeyondMaxAttemptsIsEventuallyRetriedWithoutStranding() = runBlocking {
    val sale = createFinalizedCashSale("k_retry_exhaust")
    val rejectedSale = createFinalizedCashSale("k_perm_rejected")

    val existingOutbox = db.saleDao().getOutboxEntryForSale(bizId, sale.saleId)!!
    val rejOutbox = db.saleDao().getOutboxEntryForSale(bizId, rejectedSale.saleId)!!

    // Simulate 6 transient failures (above DEFAULT_MAX_ATTEMPTS = 5).
    db.saleDao().updateOutboxState(
      businessId = bizId,
      outboxId = existingOutbox.outboxId,
      newStatus = SyncOutboxStatus.FAILED.name,
      attemptCount = SyncRetryPolicy.DEFAULT_MAX_ATTEMPTS + 1,
      updatedAtEpochMs = fakeNowMs,
    )
    db.saleDao().updateOutboxRejectionMetadata(
      businessId = bizId,
      outboxId = existingOutbox.outboxId,
      reasonCode = "TRANSIENT_FAILURE",
      reasonMessage = "Network down",
    )
    // Mark another sale as permanently rejected (must stay excluded).
    db.saleDao().updateSaleSyncState(
      businessId = bizId,
      saleId = rejectedSale.saleId,
      newSaleStatus = SaleStatus.REJECTED_BY_OWNER.name,
      newSyncStatus = "REJECTED",
    )
    db.saleDao().updateOutboxState(
      businessId = bizId,
      outboxId = rejOutbox.outboxId,
      newStatus = SyncOutboxStatus.FAILED.name,
      attemptCount = SyncRetryPolicy.DEFAULT_MAX_ATTEMPTS + 1,
      updatedAtEpochMs = fakeNowMs,
    )
    db.saleDao().updateOutboxRejectionMetadata(
      businessId = bizId,
      outboxId = rejOutbox.outboxId,
      reasonCode = "OWNER_REJECTED",
      reasonMessage = "Invalid",
    )

    val uploadedIds = CopyOnWriteArrayList<String>()
    val fakeTransport = object : com.example.domain.sync.OwnerSyncTransport {
      override val isConfigured: Boolean = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck {
        uploadedIds.add(payload.saleId)
        return SaleSyncAck.Accepted(acceptedAtEpochMs = fakeNowMs)
      }
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
        CatalogSyncResult.NoChanges
    }
    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok"))
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = fakeTransport,
      clockMs = { fakeNowMs + 900_000L }, // Past capped eventual backoff (15 min)
    )

    // Still inside backoff right now -> not retried prematurely.
    val beforeBackoff = db.saleDao().getRetryableTransientFailedOutboxEntries(bizId, 10)
    assertEquals(listOf(existingOutbox.outboxId), beforeBackoff.map { it.outboxId })
    assertFalse(SyncRetryPolicy().isEligibleForEventualRetryNow(6, fakeNowMs, fakeNowMs + 1_000L))
    assertTrue(SyncRetryPolicy().isEligibleForEventualRetryNow(6, fakeNowMs, fakeNowMs + 900_000L))

    val res = coordinator.retryFailed(ownerSession())
    assertTrue("Expected Completed, got $res", res is SyncRunResult.Completed)
    assertEquals(listOf(sale.saleId), uploadedIds)
    assertEquals(SaleStatus.ACCEPTED_BY_OWNER.name, db.saleDao().getSaleById(bizId, sale.saleId)!!.saleStatus)
    assertEquals(SaleStatus.REJECTED_BY_OWNER.name, db.saleDao().getSaleById(bizId, rejectedSale.saleId)!!.saleStatus)
  }

  // ---- P1 #7: Atomic incremental catalog delta, category isActive/deletion, and IMAGE_REPLACED refresh ----

  @Test
  fun p1_7_incrementalCatalogHandlesCategoryIsActiveAndDeletedCategoryIdsAtomically() = runBlocking {
    catalogRepo.saveFullCatalogSnapshot(
      businessId = bizId,
      categories = listOf(
        CatalogCategory("c_keep", bizId, "Drinks", 0, true),
        CatalogCategory("c_off", bizId, "Seasonal", 1, true),
        CatalogCategory("c_del", bizId, "Old", 2, true),
      ),
      products = listOf(
        CatalogProduct(
          id = "p_keep",
          businessId = bizId,
          categoryId = "c_keep",
          categoryName = "Drinks",
          name = "Buna",
          unitPriceMinor = 5_000L,
          currencyCode = "ETB",
          isAvailable = true,
          isActive = true,
        ),
        CatalogProduct(
          id = "p_del",
          businessId = bizId,
          categoryId = "c_del",
          categoryName = "Old",
          name = "Old Tea",
          unitPriceMinor = 3_000L,
          currencyCode = "ETB",
          isAvailable = true,
          isActive = true,
        ),
      ),
      updatedAtEpochMs = fakeNowMs,
    )

    val json = """
      {
        "businessId": "$bizId",
        "serverPublicKey": "pk",
        "serverTimestamp": $fakeNowMs,
        "catalogVersion": 5,
        "productsVersion": 5,
        "categoriesVersion": 3,
        "imagesVersion": 1,
        "settingsVersion": 1,
        "deletedProductIds": ["p_del"],
        "deletedCategoryIds": ["c_del"],
        "categories": [
          {"id": "c_off", "name": "Seasonal", "isActive": false}
        ],
        "products": [
          {"id": "p_new", "name": "Macchiato", "price": 65.0, "categoryId": "c_keep", "isAvailable": true, "isActive": true}
        ]
      }
    """.trimIndent()
    val decoded = OwnerV2JsonCodec.decodeCatalogResponse(json)!!
    assertEquals(listOf("c_del"), decoded.deletedCategoryIds)
    assertFalse(decoded.categories.single().isActive)

    catalogRepo.saveIncrementalCatalogDelta(
      businessId = bizId,
      categories = decoded.categories.map { CatalogCategory(it.id, bizId, it.englishName, 1, it.isActive) },
      products = listOf(
        CatalogProduct(
          id = "p_new",
          businessId = bizId,
          categoryId = "c_keep",
          categoryName = "Drinks",
          name = "Macchiato",
          unitPriceMinor = 6_500L,
          currencyCode = "ETB",
          isAvailable = true,
          isActive = true,
        ),
      ),
      deletedProductIds = decoded.deletedProductIds,
      deletedCategoryIds = decoded.deletedCategoryIds,
      updatedAtEpochMs = fakeNowMs + 1_000L,
    )

    val activeCategories = catalogRepo.observeCategories(bizId).first()
    assertEquals(listOf("c_keep"), activeCategories.map { it.id })
    val activeProducts = catalogRepo.observeProducts(bizId).first()
    assertEquals(setOf("p_keep", "p_new"), activeProducts.map { it.id }.toSet())
  }

  @Test
  fun p1_7_forceRefreshCatalogBypassesVersionShortCircuitOnImageReplacedEvenWithoutVersionBump() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val s2cSeq = AtomicInteger(0)
    val lastCatalogReq = AtomicReference<JSONObject>()
    val newBytes = makePngBytes(Color.MAGENTA)
    val newSha = sha256Hex(newBytes)
    val imageAttempts = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastEph)) {
        if (path == "/api/v2/handshake/complete") s2cSeq.set(0)
        return@startMockServer
      }
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      val req = JSONObject(plain)
      when (path) {
        "/api/v2/sync/state" -> {
          // Deliberately keep ALL version counters identical (10,8,2,3,1)!
          val stateJson = JSONObject().apply {
            put("businessId", bizId)
            put("catalogVersion", 10L)
            put("productsVersion", 8L)
            put("categoriesVersion", 2L)
            put("imagesVersion", 3L)
            put("settingsVersion", 1L)
            put("recoveryInProgress", false)
            put("serverTimestamp", fakeNowMs)
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), stateJson)
        }
        "/api/v2/catalog" -> {
          lastCatalogReq.set(req)
          val imgId = if (imageAttempts.get() == 0) "img_v1" else "img_v2"
          val imgVer = if (imageAttempts.get() == 0) "1" else "2"
          val catJson = JSONObject().apply {
            put("businessId", bizId)
            put("serverPublicKey", ownerPkB64)
            put("serverTimestamp", fakeNowMs)
            put("catalogVersion", 10L)
            put("productsVersion", 8L)
            put("categoriesVersion", 2L)
            put("imagesVersion", 3L)
            put("settingsVersion", 1L)
            put("categories", JSONArray().put(JSONObject().apply {
              put("id", "c1")
              put("name", "Drinks")
            }))
            put("products", JSONArray().put(JSONObject().apply {
              put("id", "p1")
              put("name", "Buna")
              put("price", 50.0)
              put("categoryId", "c1")
              put("imageId", imgId)
              put("imageMimeType", "image/png")
              put("imageSizeBytes", newBytes.size.toLong())
              put("imageSha256", newSha)
              put("imageVersion", imgVer)
              put("imageEndpoint", "/api/v2/catalog/product-image")
            }))
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), catJson)
        }
        "/api/v2/catalog/product-image" -> {
          val attempt = imageAttempts.incrementAndGet()
          if (req.getString("imageId") == "img_v1") {
            writeJsonResponse(sock, 409, """{"code":"IMAGE_REPLACED","message":"Replaced"}""")
          } else {
            val imgResp = JSONObject().apply {
              put("businessId", bizId)
              put("productId", "p1")
              put("imageId", "img_v2")
              put("mimeType", "image/png")
              put("sha256", newSha)
              put("version", "2")
              put("totalSizeBytes", newBytes.size.toLong())
              put("offsetBytes", 0L)
              put("chunkSizeBytes", newBytes.size)
              put("nextOffsetBytes", newBytes.size.toLong())
              put("hasMore", false)
              put("dataB64", Base64.encodeToString(newBytes, Base64.NO_WRAP))
            }.toString()
            writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), imgResp)
          }
          assertTrue(attempt >= 1)
        }
      }
    }

    try {
      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok"))
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(idStore, client, clockMs = { fakeNowMs }, catalogVersionStore = versionStore)
      val coordinator = RoomOwnerSyncCoordinator(
        saleDao = db.saleDao(),
        saleFinalizer = saleRepo,
        catalogRepository = catalogRepo,
        pairingStorage = pairingStorage,
        pairingGateway = FailClosedOwnerPairingGateway,
        syncTransport = transport,
        productImageStorage = imageStorage,
        catalogVersionStore = versionStore,
        clockMs = { fakeNowMs },
      )

      val res = coordinator.syncNow(ownerSession())
      assertTrue("Expected Completed, got $res", res is SyncRunResult.Completed)
      assertTrue("forceRefreshCatalog must set includeUnchanged=true", lastCatalogReq.get().getBoolean("includeUnchanged"))
      assertFalse("forceRefreshCatalog must omit sinceCatalogVersion", lastCatalogReq.get().has("sinceCatalogVersion"))
      val savedPath = catalogRepo.getProductImagePaths(bizId)["p1"]
      assertNotNull("Updated image img_v2 should be saved locally", savedPath)
      assertTrue("Saved image file must exist on disk", java.io.File(savedPath!!).exists())
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- P1 #8: Typed HTTP 404/405/501 handling (no fragile string parsing) ----

  @Test
  fun p1_8_typedHttp404And405And501ClassifiedWithoutMessageStringMatching() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val nextHttpCode = AtomicInteger(404)
    val nextBody = AtomicReference("""{"code":"IMAGE_REMOVED","message":"gone"}""")
    val s2cSeq = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastEph)) {
        if (path == "/api/v2/handshake/complete") s2cSeq.set(0)
        return@startMockServer
      }
      val (env, _) = decryptIncoming(body, activeKeys.get(), path)
      when (path) {
        "/api/v2/sync/state" -> writeJsonResponse(sock, 405, """{"message":"nope"}""")
        "/api/v2/catalog" -> {
          val catJson = JSONObject().apply {
            put("businessId", bizId)
            put("serverPublicKey", ownerPkB64)
            put("serverTimestamp", fakeNowMs)
            put("catalogVersion", 1L)
            put("categories", JSONArray())
            put("products", JSONArray())
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), catJson)
        }
        OwnerV2LanClient.ENDPOINT_PRODUCT_IMAGE -> writeJsonResponse(sock, nextHttpCode.get(), nextBody.get())
      }
    }

    try {
      val idStore = buildIdentityStore(port = server.localPort, ownerPkB64 = ownerPkB64)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(idStore, client, clockMs = { fakeNowMs }, catalogVersionStore = versionStore)
      val desc = ProductImageDescriptor(productId = "p1", businessId = bizId, imageId = "img1")

      // 1. /api/v2/sync/state returning HTTP 405 with generic message ("nope") still falls back cleanly.
      val catRes = transport.fetchCatalog(bizId, "tok", null)
      assertTrue("Expected Updated fallback from 405 sync/state, got $catRes", catRes is CatalogSyncResult.Updated)

      // 2. HTTP 404 IMAGE_REMOVED -> Removed
      nextHttpCode.set(404)
      nextBody.set("""{"code":"IMAGE_REMOVED","message":"xyz"}""")
      assertTrue(transport.downloadProductImage(bizId, desc) is ProductImageDownloadResult.Removed)

      // 3. HTTP 404 with non-IMAGE_REMOVED structured code (message has no "image" word) -> NotFound
      nextHttpCode.set(404)
      nextBody.set("""{"code":"NOT_FOUND","message":"xyz"}""")
      assertTrue(transport.downloadProductImage(bizId, desc) is ProductImageDownloadResult.NotFound)

      // 4. HTTP 404 without structured code, 405, 501 (message has no "endpoint" word) -> UnsupportedByOwner
      for ((code, body) in listOf(
        404 to """{"message":"xyz"}""",
        405 to """{"message":"xyz"}""",
        501 to """{"message":"xyz"}""",
      )) {
        nextHttpCode.set(code)
        nextBody.set(body)
        val res = transport.downloadProductImage(bizId, desc)
        assertTrue("Expected UnsupportedByOwner for HTTP $code, got $res", res is ProductImageDownloadResult.UnsupportedByOwner)
      }
    } finally {
      server.close()
      thread.join(2000)
    }
  }
}
