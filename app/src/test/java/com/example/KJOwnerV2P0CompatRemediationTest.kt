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
import com.example.data.sync.v2.OwnerV2AutoSyncManager
import com.example.data.sync.v2.OwnerV2CallResult
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2ErrorCodes
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2Session
import com.example.data.sync.v2.ProductImageSyncRequestWireDto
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
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.ProductImageDescriptor
import com.example.domain.sync.ProductImageDownloadResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRetryPolicy
import com.example.domain.sync.SyncRunResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJOwnerV2P0CompatRemediationTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var db: KurtJamboDatabase
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var imageStorage: ProductImageStorage
  private lateinit var versionStore: InMemoryOwnerV2CatalogVersionStore

  private val bizId = "biz_p0"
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
    imageStorage = ProductImageStorage(tempFolder.newFolder("p0_images"))
    versionStore = InMemoryOwnerV2CatalogVersionStore()
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun ownerSession(now: Long = fakeNowMs): CashierSession = CashierSession(
    sessionId = "sess_p0",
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
    pairedOwnerId = "owner_p0",
    pairedAtEpochMs = pairedAt,
    lastVerifiedEpochMs = pairedAt,
    expiresAtEpochMs = null,
    verificationStatus = BusinessVerificationStatus.VERIFIED,
    isRevoked = false,
  )

  private fun makePngBytes(color: Int = Color.GREEN): ByteArray {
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

  private fun makeFakeSession(
    host: String,
    port: Int,
    ownerPkB64: String,
    deviceId: String = "dev_p0",
    sessionId: String = "sess_tok_1",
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
      challengeNonce = "n_p0",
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
    var prev = 0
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
      prev = b
    }
    @Suppress("UNUSED_VARIABLE")
    val ignored = prev
    val headers = headerBuf.toString(Charsets.UTF_8.name())
    val firstLine = headers.lineSequence().firstOrNull().orEmpty()
    val path = firstLine.split(" ").getOrNull(1).orEmpty()
    val contentLength = headers.lineSequence()
      .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
      ?.substringAfter(":")
      ?.trim()
      ?.toIntOrNull()
      ?: 0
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
    extraHeaders: Map<String, String> = emptyMap(),
  ) {
    val payload = json.toByteArray(Charsets.UTF_8)
    val sb = StringBuilder()
    sb.append("HTTP/1.1 $code OK\r\n")
    sb.append("Content-Type: application/json; charset=utf-8\r\n")
    for ((k, v) in extraHeaders) sb.append("$k: $v\r\n")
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
    deviceId: String,
    businessId: String,
    endpoint: String,
    seq: Long,
    plainJson: String,
  ) {
    val enc = LanV2SecureChannel.encryptFrame(
      keys = keys,
      direction = LanV2SecureChannel.DIR_S2C,
      sessionId = sessionId,
      deviceId = deviceId,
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

  private fun buildIdentityStore(
    host: String,
    port: Int,
    ownerPkB64: String,
    deviceId: String = "dev_p0",
  ): InMemoryOwnerV2IdentityStore = InMemoryOwnerV2IdentityStore(
    initialConfig = OwnerV2ConnectionConfig(
      deviceId = deviceId,
      ownerHost = host,
      ownerPort = port,
      businessId = bizId,
      trustedOwnerPublicKey = ownerPkB64,
      deviceStatus = OwnerV2DeviceStatus.APPROVED,
    ),
  )

  private fun handleHandshake(
    path: String,
    body: String,
    sock: Socket,
    ownerKp: KeyPair,
    ownerPkB64: String,
    activeSessionId: AtomicReference<String>,
    activeKeys: AtomicReference<LanV2SecureChannel.SessionKeys>,
    lastChallengeNonce: AtomicReference<String>,
    lastServerEphKp: AtomicReference<KeyPair>,
    sessionExpiresAtMs: Long = fakeNowMs + 600_000L,
    refreshRecommended: Boolean = false,
  ): Boolean {
    if (path == "/api/v2/handshake/init") {
      val nonce = "hc_${System.nanoTime()}"
      val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
      val ephPkB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
      lastChallengeNonce.set(nonce)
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
      val deviceId = req.getString("deviceId")
      val clientEph = req.getString("clientEphemeralPublicKey")
      val serverEphKp = lastServerEphKp.get()
      val serverEphB64 = LanV2SecureChannel.encodePublicKey(serverEphKp.public)
      val secret = LanV2SecureChannel.computeEcdhSharedSecret(serverEphKp.private, clientEph)
      val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphB64, clientEph)
      val hsKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "HANDSHAKE_REPLY", "HS-$nonce", deviceId, bizId)
      val newSessionId = "sess_${System.nanoTime()}"
      val trafficKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "TRAFFIC", newSessionId, deviceId, bizId)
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
      writeEncryptedReply(sock, hsKeys, "HS-$nonce", deviceId, bizId, path, 1L, plain)
      hsKeys.wipe()
      return true
    }
    return false
  }

  // ---- GROUP 1: Product image compatibility ----

  @Test
  fun group1_multiChunkImageDownloadUses128KiBDefaultAndNewContractFields() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val imageBytes = ByteArray(150_000) { (it * 31).toByte() }
    val sha = sha256Hex(imageBytes)
    val requestedChunkSizes = CopyOnWriteArrayList<Int>()
    val requestedOffsets = CopyOnWriteArrayList<Long>()
    val sKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val seqCounter = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      val (env, plain) = decryptIncoming(body, sKeysRef.get(), path)
      val req = JSONObject(plain)
      val offset = req.getLong("offsetBytes").toInt()
      val chunkSize = req.getInt("maxChunkBytes")
      requestedOffsets.add(offset.toLong())
      requestedChunkSizes.add(chunkSize)
      val end = (offset + chunkSize).coerceAtMost(imageBytes.size)
      val chunk = imageBytes.copyOfRange(offset, end)
      val hasMore = end < imageBytes.size
      val resp = JSONObject().apply {
        put("businessId", bizId)
        put("productId", req.getString("productId"))
        put("imageId", req.getString("imageId"))
        put("mimeType", "image/png")
        put("totalSizeBytes", imageBytes.size.toLong())
        put("sha256", sha)
        put("offsetBytes", offset.toLong())
        put("chunkSizeBytes", chunk.size)
        put("hasMore", hasMore)
        put("nextOffsetBytes", end.toLong())
        put("dataB64", Base64.encodeToString(chunk, Base64.NO_WRAP))
        put("serverTimestamp", fakeNowMs)
      }.toString()
      writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, bizId, path, seqCounter.incrementAndGet().toLong(), resp)
    }
    try {
      val (session, serverKeys) = makeFakeSession("127.0.0.1", server.localPort, ownerPkB64)
      sKeysRef.set(serverKeys)
      val client = OwnerV2LanClient(buildIdentityStore("127.0.0.1", server.localPort, ownerPkB64), clockMs = { fakeNowMs })
      val res = client.downloadProductImage(session, "p1", "img1")
      assertTrue("Expected Success, got $res", res is OwnerV2CallResult.Success)
      val downloaded = (res as OwnerV2CallResult.Success).value
      assertArrayEquals(imageBytes, downloaded.bytes)
      assertEquals(sha, downloaded.sha256)
      assertEquals(ProductImageSyncRequestWireDto.DEFAULT_IMAGE_CHUNK_BYTES, requestedChunkSizes.first())
      assertEquals(131_072, requestedChunkSizes.first())
      assertEquals(listOf(0L, 131_072L), requestedOffsets)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun group1_imageBusinessIdMismatchFailsClosedAnd416And409RestartFromZero() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val png = makePngBytes()
    val sha = sha256Hex(png)
    val sKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val mode = AtomicReference("MISMATCH")
    val seqCounter = AtomicInteger(0)
    val hit416Once = AtomicInteger(0)
    val hit409Once = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      val (env, plain) = decryptIncoming(body, sKeysRef.get(), path)
      val req = JSONObject(plain)
      when (mode.get()) {
        "MISMATCH" -> {
          val resp = JSONObject().apply {
            put("businessId", "biz_wrong")
            put("productId", "p1")
            put("imageId", "img1")
            put("mimeType", "image/png")
            put("totalSizeBytes", png.size.toLong())
            put("sha256", sha)
            put("offsetBytes", 0L)
            put("chunkSizeBytes", png.size)
            put("hasMore", false)
            put("nextOffsetBytes", png.size.toLong())
            put("dataB64", Base64.encodeToString(png, Base64.NO_WRAP))
            put("serverTimestamp", fakeNowMs)
          }.toString()
          writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, "biz_wrong", path, seqCounter.incrementAndGet().toLong(), resp)
        }
        "RETRY_416" -> {
          if (hit416Once.getAndIncrement() == 0) {
            writeJsonResponse(sock, 416, """{"code":"RANGE_NOT_SATISFIABLE","message":"Invalid range"}""")
          } else {
            val resp = JSONObject().apply {
              put("businessId", bizId)
              put("productId", req.getString("productId"))
              put("imageId", req.getString("imageId"))
              put("mimeType", "image/png")
              put("totalSizeBytes", png.size.toLong())
              put("sha256", sha)
              put("offsetBytes", 0L)
              put("chunkSizeBytes", png.size)
              put("hasMore", false)
              put("nextOffsetBytes", png.size.toLong())
              put("dataB64", Base64.encodeToString(png, Base64.NO_WRAP))
              put("serverTimestamp", fakeNowMs)
            }.toString()
            writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, bizId, path, seqCounter.incrementAndGet().toLong(), resp)
          }
        }
        "RETRY_409" -> {
          if (hit409Once.getAndIncrement() == 0) {
            writeJsonResponse(sock, 409, """{"code":"IMAGE_REPLACED","message":"Image replaced"}""")
          } else {
            val resp = JSONObject().apply {
              put("businessId", bizId)
              put("productId", req.getString("productId"))
              put("imageId", req.getString("imageId"))
              put("mimeType", "image/png")
              put("totalSizeBytes", png.size.toLong())
              put("sha256", sha)
              put("offsetBytes", 0L)
              put("chunkSizeBytes", png.size)
              put("hasMore", false)
              put("nextOffsetBytes", png.size.toLong())
              put("dataB64", Base64.encodeToString(png, Base64.NO_WRAP))
              put("serverTimestamp", fakeNowMs)
            }.toString()
            writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, bizId, path, seqCounter.incrementAndGet().toLong(), resp)
          }
        }
        "REMOVE_404" -> {
          writeJsonResponse(sock, 404, """{"code":"IMAGE_REMOVED","message":"Image removed"}""")
        }
      }
    }
    try {
      val client = OwnerV2LanClient(buildIdentityStore("127.0.0.1", server.localPort, ownerPkB64), clockMs = { fakeNowMs })

      val (s1, k1) = makeFakeSession("127.0.0.1", server.localPort, ownerPkB64, sessionId = "s1")
      sKeysRef.set(k1); seqCounter.set(0)
      assertTrue(client.downloadProductImage(s1, "p1", "img1") is OwnerV2CallResult.IdentityMismatch)

      mode.set("RETRY_416")
      val (s2, k2) = makeFakeSession("127.0.0.1", server.localPort, ownerPkB64, sessionId = "s2")
      sKeysRef.set(k2); seqCounter.set(0)
      val r416 = client.downloadProductImage(s2, "p1", "img1")
      assertTrue("Expected Success after 416 restart, got $r416", r416 is OwnerV2CallResult.Success)
      assertArrayEquals(png, (r416 as OwnerV2CallResult.Success).value.bytes)

      mode.set("RETRY_409")
      val (s3, k3) = makeFakeSession("127.0.0.1", server.localPort, ownerPkB64, sessionId = "s3")
      sKeysRef.set(k3); seqCounter.set(0)
      val r409 = client.downloadProductImage(s3, "p1", "img1")
      assertTrue("Expected Success after 409 restart, got $r409", r409 is OwnerV2CallResult.Success)
      assertArrayEquals(png, (r409 as OwnerV2CallResult.Success).value.bytes)

      mode.set("REMOVE_404")
      val (s4, k4) = makeFakeSession("127.0.0.1", server.localPort, ownerPkB64, sessionId = "s4")
      sKeysRef.set(k4); seqCounter.set(0)
      val r404 = client.downloadProductImage(s4, "p1", "img1")
      assertTrue("Expected HttpApiError 404, got $r404", r404 is OwnerV2CallResult.HttpApiError)
      assertEquals(OwnerV2ErrorCodes.IMAGE_REMOVED, (r404 as OwnerV2CallResult.HttpApiError).errorCode)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun group1_coordinatorHandlesImageRemovedAndBoundedReplacedRefresh() = runBlocking {
    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok"))
    val png1 = makePngBytes(Color.BLUE)
    val png2 = makePngBytes(Color.RED)
    val sha1 = sha256Hex(png1)
    val sha2 = sha256Hex(png2)
    val fetchCount = AtomicInteger(0)
    val downloadMode = AtomicReference("NORMAL")

    val transport = object : OwnerSyncTransport {
      override val isConfigured = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload) =
        SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult {
        val count = fetchCount.incrementAndGet()
        val imgId = if (downloadMode.get() == "REPLACED" && count >= 2) "img_v2" else "img_v1"
        val sha = if (imgId == "img_v2") sha2 else sha1
        val size = if (imgId == "img_v2") png2.size.toLong() else png1.size.toLong()
        val ts = if (imgId == "img_v2") 2_000L else 1_000L
        return CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizId,
            categories = listOf(CatalogCategory("c1", bizId, "Drinks", sortOrder = 0, isActive = true)),
            products = listOf(
              CatalogProduct(
                id = "p1",
                businessId = bizId,
                categoryId = "c1",
                categoryName = "Drinks",
                name = "Tea",
                unitPriceMinor = 1000L,
                currencyCode = "ETB",
                isAvailable = true,
                isActive = true,
              ),
            ),
            serverTimestampEpochMs = fakeNowMs,
            productImageDescriptors = listOf(
              ProductImageDescriptor("p1", bizId, imgId, "image/png", size, sha, imageUpdatedAtMs = ts),
            ),
          ),
        )
      }
      override suspend fun downloadProductImage(businessId: String, descriptor: ProductImageDescriptor): ProductImageDownloadResult {
        return when (downloadMode.get()) {
          "NORMAL" -> ProductImageDownloadResult.Success(png1, "image/png", sha1, "v1")
          "REPLACED" -> if (descriptor.imageId == "img_v1") {
            ProductImageDownloadResult.Replaced("Image replaced on Owner")
          } else {
            ProductImageDownloadResult.Success(png2, "image/png", sha2, "v2")
          }
          "REMOVED" -> ProductImageDownloadResult.Removed("Image removed on Owner")
          else -> ProductImageDownloadResult.NotFound("Missing")
        }
      }
    }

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

    // Initial download saves image + imageUpdatedAtMs
    assertTrue(coordinator.syncNow(ownerSession()) is SyncRunResult.Completed)
    val initialPath = catalogRepo.observeProducts(bizId).first().single().imageLocalPath!!
    assertTrue(File(initialPath).exists())
    assertEquals(1_000L, versionStore.getImageUpdatedAtMs(bizId, "p1"))

    // 409 IMAGE_REPLACED triggers exactly 1 bounded catalog refresh + retries download with img_v2
    downloadMode.set("REPLACED")
    fetchCount.set(0)
    // Bump timestamp so coordinator attempts download again
    versionStore.saveImageUpdatedAtMs(bizId, "p1", 500L)
    assertTrue(coordinator.syncNow(ownerSession()) is SyncRunResult.Completed)
    assertEquals(2, fetchCount.get())
    assertEquals(2_000L, versionStore.getImageUpdatedAtMs(bizId, "p1"))
    val replacedPath = catalogRepo.observeProducts(bizId).first().single().imageLocalPath!!
    assertTrue(File(replacedPath).exists())

    // 404 IMAGE_REMOVED deletes stale local file & clears Room path + stored timestamp
    downloadMode.set("REMOVED")
    versionStore.saveImageUpdatedAtMs(bizId, "p1", 999L)
    assertTrue(coordinator.syncNow(ownerSession()) is SyncRunResult.Completed)
    assertNull(catalogRepo.observeProducts(bizId).first().single().imageLocalPath)
    assertFalse(File(replacedPath).exists())
    assertNull(versionStore.getImageUpdatedAtMs(bizId, "p1"))
  }

  // ---- GROUP 2: Structured errors & HTTP handling ----

  @Test
  fun group2_clockSkewExceededAdjustsOffsetAndRetriesOnce() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val sKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val calls = AtomicInteger(0)
    val serverNow = fakeNowMs + 12L * 60L * 1000L

    val (server, thread) = startMockServer { path, body, sock ->
      val (env, plain) = decryptIncoming(body, sKeysRef.get(), path)
      val req = JSONObject(plain)
      val ts = req.getLong("clientTimestamp")
      if (calls.getAndIncrement() == 0) {
        assertTrue(Math.abs(ts - serverNow) > 5L * 60L * 1000L)
        writeJsonResponse(sock, 401, """{"code":"CLOCK_SKEW_EXCEEDED","message":"Clock skew too large","serverTimestamp":$serverNow}""")
      } else {
        assertTrue("Adjusted clock should align with serverTimestamp", Math.abs(ts - serverNow) < 10_000L)
        val resp = JSONObject().apply {
          put("businessId", bizId)
          put("catalogVersion", 3L)
          put("productsVersion", 3L)
          put("categoriesVersion", 1L)
          put("imagesVersion", 1L)
          put("settingsVersion", 1L)
          put("recoveryInProgress", false)
          put("serverTimestamp", serverNow)
        }.toString()
        writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, bizId, path, 1L, resp)
      }
    }
    try {
      val (session, serverKeys) = makeFakeSession("127.0.0.1", server.localPort, ownerPkB64)
      sKeysRef.set(serverKeys)
      val client = OwnerV2LanClient(buildIdentityStore("127.0.0.1", server.localPort, ownerPkB64), clockMs = { fakeNowMs })
      val res = client.fetchSyncState(session)
      assertTrue("Expected Success after clock offset retry, got $res", res is OwnerV2CallResult.Success)
      assertEquals(2, calls.get())
      assertEquals(3L, (res as OwnerV2CallResult.Success).value.catalogVersion)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun group2_http413SplitsBatchSafelyAndPreservesSequences() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val idStore = buildIdentityStore("127.0.0.1", 0, ownerPkB64)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastNonce = AtomicReference<String>()
    val lastEph = AtomicReference<KeyPair>()
    val batchSizes = CopyOnWriteArrayList<Int>()
    val seenSeqs = CopyOnWriteArrayList<Long>()
    val s2cSeq = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastNonce, lastEph)) return@startMockServer
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      val req = JSONObject(plain)
      val txs = req.getJSONArray("transactions")
      batchSizes.add(txs.length())
      if (txs.length() > 2) {
        writeJsonResponse(sock, 413, """{"code":"PAYLOAD_TOO_LARGE","message":"Batch too big"}""")
      } else {
        val acks = JSONArray()
        for (i in 0 until txs.length()) {
          val tx = txs.getJSONObject(i)
          acks.put(tx.getString("id"))
          seenSeqs.add(tx.getLong("sequenceNumber"))
        }
        val resp = JSONObject().apply {
          put("success", true)
          put("acknowledgedIds", acks)
          put("rejectedIds", JSONArray())
          put("message", "Accepted")
          put("serverTimestamp", fakeNowMs)
        }.toString()
        writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), resp)
      }
    }
    try {
      idStore.saveConfig(idStore.loadConfig().copy(ownerPort = server.localPort))
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val transport = LanV2OwnerSyncTransport(idStore, client, clockMs = { fakeNowMs }, catalogVersionStore = versionStore)
      val sales = (1..4).map { idx -> createSale("idem_413_$idx") }
      val payloads = sales.map { SaleSyncPayload.fromFinalizedSale("out_${it.saleId}", it) }

      val acks = transport.uploadSalesBatch(bizId, null, payloads)
      assertEquals(4, acks.size)
      assertTrue(acks.values.all { it is SaleSyncAck.Accepted })
      assertEquals(listOf(4, 2, 2), batchSizes)
      assertEquals(listOf(1L, 2L, 3L, 4L), seenSeqs.sorted())
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun group2_http429And503HonorRetryAfterWithoutClearingPairing() = runBlocking {
    val dispatcher = kotlinx.coroutines.Dispatchers.Unconfined
    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok"))
    val idStore = buildIdentityStore("127.0.0.1", 8089, "pk")
    val recordedDelays = CopyOnWriteArrayList<Long>()
    val attempts = AtomicInteger(0)

    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = object : OwnerSyncTransport {
        override val isConfigured = true
        override val unavailableReason: String? = null
        override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload) =
          SaleSyncAck.Accepted(payload.saleId, fakeNowMs)
        override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
          when (attempts.incrementAndGet()) {
            1 -> CatalogSyncResult.RecoveryInProgress("Owner recovering", retryAfterSeconds = 12)
            2 -> CatalogSyncResult.Unavailable("Rate limited", retryAfterSeconds = 18)
            else -> CatalogSyncResult.NoChanges
          }
      },
      clockMs = { fakeNowMs },
      ioDispatcher = dispatcher,
    )

    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
    try {
      val manager = OwnerV2AutoSyncManager(
        scope = scope,
        identityStore = idStore,
        syncCoordinator = coordinator,
        sessionProvider = { ownerSession() },
        dispatcher = dispatcher,
        clockMs = { fakeNowMs },
        maxRetryAttempts = 3,
        baseBackoffMs = 1_000L,
        maxBackoffMs = 30_000L,
        foregroundPollIntervalMs = 0L,
        jitterFactorProvider = { 1.0 },
        delayFn = { recordedDelays.add(it) },
      )

      manager.triggerSingleSync(forceImmediate = true)
      val deadline = System.currentTimeMillis() + 5_000L
      while (attempts.get() < 3 && System.currentTimeMillis() < deadline) {
        kotlinx.coroutines.delay(10L)
      }

      assertEquals(listOf(12_000L, 18_000L), recordedDelays.toList())
      assertFalse(pairingStorage.load().pairingRecord!!.isRevoked)
      assertEquals(OwnerV2DeviceStatus.APPROVED, idStore.loadConfig().deviceStatus)
    } finally {
      scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
  }

  // ---- GROUP 3: Persistent session refresh ----

  @Test
  fun group3_refreshSessionRotatesSessionIdReKeysAndWipesOldSession() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val sKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val newServerEphKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val newServerEphB64 = LanV2SecureChannel.encodePublicKey(newServerEphKp.public)
    val expectedNewExp = fakeNowMs + 900_000L

    val idStoreRef = AtomicReference<InMemoryOwnerV2IdentityStore>()
    val (server, thread) = startMockServer { path, body, sock ->
      val (env, plain) = decryptIncoming(body, sKeysRef.get(), path)
      val req = JSONObject(plain)
      val oldSid = req.getString("oldSessionId")
      val rNonce = req.getString("refreshNonce")
      val reqDevId = req.getString("deviceId")
      val reqBizId = req.getString("businessId")
      val reqTs = req.getLong("clientTimestamp")
      val clientEph = req.getString("clientEphemeralPublicKey")
      val clientSig = req.getString("clientSignature")
      assertTrue(
        LanV2SecureChannel.verifySignature(
          LanV2SecureChannel.buildClientRefreshSignaturePayload(oldSid, rNonce, reqDevId, reqBizId, reqTs, clientEph),
          clientSig,
          idStoreRef.get().getDevicePublicKeyBase64(),
        ),
      )
      val serverNonce = LanV2SecureChannel.generateRefreshNonce()
      val newSid = "sess_v2_rotated_2"
      val serverSig = LanV2SecureChannel.signWithKey(
        ownerKp.private,
        LanV2SecureChannel.buildServerRefreshSignaturePayload(
          oldSessionId = oldSid,
          newSessionId = newSid,
          refreshNonce = rNonce,
          serverNonce = serverNonce,
          deviceId = reqDevId,
          businessId = reqBizId,
          serverTimestamp = fakeNowMs,
          sessionExpiresAtMs = expectedNewExp,
          clientEphemeralPublicKey = clientEph,
          serverEphemeralPublicKey = newServerEphB64,
        ),
      )
      val resp = JSONObject().apply {
        put("authorized", true)
        put("authToken", newSid)
        put("message", "Encrypted LAN v2 session refreshed with fresh ECDH traffic keys")
        put("serverTimestamp", fakeNowMs)
        put("sessionExpiresAtMs", expectedNewExp)
        put("clockOffsetMs", fakeNowMs - reqTs)
        put("refreshNonce", rNonce)
        put("serverNonce", serverNonce)
        put("serverEphemeralPublicKey", newServerEphB64)
        put("serverSignature", serverSig)
      }.toString()
      writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, bizId, path, 1L, resp)
    }
    try {
      val (oldSession, serverKeys) = makeFakeSession(
        host = "127.0.0.1",
        port = server.localPort,
        ownerPkB64 = ownerPkB64,
        sessionId = "sess_old_1",
        expiresAtMs = fakeNowMs + 60_000L,
        refreshRecommended = true,
      )
      sKeysRef.set(serverKeys)
      assertTrue(oldSession.shouldRefresh(fakeNowMs))
      val idStore = buildIdentityStore("127.0.0.1", server.localPort, ownerPkB64)
      idStoreRef.set(idStore)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val res = client.refreshSession(oldSession)
      assertTrue("Expected Success, got $res", res is OwnerV2CallResult.Success)
      val rotated = (res as OwnerV2CallResult.Success).value
      assertEquals("sess_v2_rotated_2", rotated.sessionId)
      assertEquals(expectedNewExp, rotated.expiresAtEpochMs)
      assertEquals(1L, rotated.nextC2sSeq)
      assertEquals(1L, rotated.expectedS2cSeq)
      assertFalse(rotated.refreshRecommended)
      assertTrue("Old session must be closed and wiped", oldSession.isClosed)
      assertEquals(OwnerV2DeviceStatus.APPROVED, idStore.loadConfig().deviceStatus)
      rotated.close()
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- GROUP 4: Automatic incremental sync ----

  @Test
  fun group4_syncStateShortCircuitsAndHandlesRecoveryInProgressAndIncrementalDelta() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val idStore = buildIdentityStore("127.0.0.1", 0, ownerPkB64)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastNonce = AtomicReference<String>()
    val lastEph = AtomicReference<KeyPair>()
    val serverMode = AtomicReference("FULL")
    val catalogHits = AtomicInteger(0)
    val lastCatalogReq = AtomicReference<JSONObject>()
    val s2cSeq = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastNonce, lastEph)) {
        if (path == "/api/v2/handshake/complete") s2cSeq.set(0)
        return@startMockServer
      }
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      val req = JSONObject(plain)
      when (path) {
        "/api/v2/sync/state" -> {
          val stateResp = when (serverMode.get()) {
            "NO_CHANGES" -> JSONObject().apply {
              put("businessId", bizId)
              put("catalogVersion", 10L)
              put("productsVersion", 8L)
              put("categoriesVersion", 2L)
              put("imagesVersion", 3L)
              put("settingsVersion", 1L)
              put("recoveryInProgress", false)
              put("serverTimestamp", fakeNowMs)
            }
            "RECOVERY" -> JSONObject().apply {
              put("businessId", bizId)
              put("catalogVersion", 11L)
              put("productsVersion", 9L)
              put("categoriesVersion", 2L)
              put("imagesVersion", 3L)
              put("settingsVersion", 1L)
              put("recoveryInProgress", true)
              put("serverTimestamp", fakeNowMs)
            }
            "DELTA" -> JSONObject().apply {
              put("businessId", bizId)
              put("catalogVersion", 12L)
              put("productsVersion", 10L)
              put("categoriesVersion", 2L)
              put("imagesVersion", 3L)
              put("settingsVersion", 1L)
              put("recoveryInProgress", false)
              put("serverTimestamp", fakeNowMs)
            }
            else -> JSONObject().apply {
              put("businessId", bizId)
              put("catalogVersion", 10L)
              put("productsVersion", 8L)
              put("categoriesVersion", 2L)
              put("imagesVersion", 3L)
              put("settingsVersion", 1L)
              put("recoveryInProgress", false)
              put("serverTimestamp", fakeNowMs)
            }
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), stateResp)
        }
        "/api/v2/catalog" -> {
          catalogHits.incrementAndGet()
          lastCatalogReq.set(req)
          val catResp = if (serverMode.get() == "DELTA") {
            JSONObject().apply {
              put("businessId", bizId)
              put("serverPublicKey", ownerPkB64)
              put("serverTimestamp", fakeNowMs)
              put("catalogVersion", 12L)
              put("productsVersion", 10L)
              put("categoriesVersion", 2L)
              put("imagesVersion", 3L)
              put("settingsVersion", 1L)
              put("deletedProductIds", JSONArray(listOf("p_old")))
              put("categories", JSONArray())
              put("products", JSONArray().put(JSONObject().apply {
                put("id", "p_new")
                put("name", "Shiro")
                put("price", 12.5)
                put("costPrice", 5.0)
                put("categoryId", "c1")
                put("isAvailable", false)
                put("isActive", true)
                put("updatedAtEpochMs", 1_760_000_005_000L)
                put("imageUpdatedAtMs", 1_760_000_004_000L)
              }))
            }
          } else {
            JSONObject().apply {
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
                put("name", "Mains")
              }))
              put("products", JSONArray().put(JSONObject().apply {
                put("id", "p_old")
                put("name", "Firfir")
                put("price", 10.0)
                put("categoryId", "c1")
                put("isAvailable", true)
                put("isActive", true)
              }))
            }
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), catResp)
        }
      }
    }
    try {
      idStore.saveConfig(idStore.loadConfig().copy(ownerPort = server.localPort))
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

      // 1. Full initial sync commits p_old and saves version snapshot 10
      val r1 = coordinator.syncNow(ownerSession())
      assertTrue("Expected Completed, got $r1", r1 is SyncRunResult.Completed)
      assertEquals(10L, versionStore.load(bizId).catalogVersion)
      assertEquals(1, catalogHits.get())
      assertEquals(false, lastCatalogReq.get().getBoolean("includeUnchanged"))

      // 2. Same versions -> sync/state short-circuits without hitting /api/v2/catalog
      serverMode.set("NO_CHANGES")
      catalogHits.set(0)
      val r2 = coordinator.syncNow(ownerSession())
      assertTrue(r2 is SyncRunResult.Completed)
      assertEquals(0, catalogHits.get())

      // 3. recoveryInProgress=true -> returns PartialFailure with isRecoveryInProgress=true without hitting /api/v2/catalog
      serverMode.set("RECOVERY")
      catalogHits.set(0)
      val r3 = coordinator.syncNow(ownerSession())
      assertTrue(r3 is SyncRunResult.PartialFailure)
      assertTrue((r3 as SyncRunResult.PartialFailure).isRecoveryInProgress)
      assertEquals(0, catalogHits.get())

      // 4. Incremental delta sends sinceCatalogVersion=10, deactivates p_old, inserts p_new with isAvailable=false
      serverMode.set("DELTA")
      catalogHits.set(0)
      val r4 = coordinator.syncNow(ownerSession())
      assertTrue("Expected Completed delta, got $r4", r4 is SyncRunResult.Completed)
      assertEquals(1, catalogHits.get())
      assertEquals(10L, lastCatalogReq.get().getLong("sinceCatalogVersion"))
      assertEquals(false, lastCatalogReq.get().getBoolean("includeUnchanged"))
      assertEquals(12L, versionStore.load(bizId).catalogVersion)

      val activeProducts = catalogRepo.observeProducts(bizId).first()
      assertEquals(1, activeProducts.size)
      assertEquals("p_new", activeProducts.single().id)
      assertFalse(activeProducts.single().isAvailable)
      assertEquals(1_760_000_005_000L, activeProducts.single().updatedAtEpochMs)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun group4_catalogCodecAcceptsUpToDateWithoutProductListsAndParsesStructuredApiError() {
    val upToDateJson = """{"businessId":"$bizId","serverPublicKey":"pk","serverTimestamp":1760000000000,"catalogVersion":5,"productsVersion":4,"categoriesVersion":2,"imagesVersion":1,"settingsVersion":1,"upToDate":true}"""
    val dto = OwnerV2JsonCodec.decodeCatalogResponse(upToDateJson)
    assertNotNull(dto)
    assertTrue(dto!!.upToDate)
    assertEquals(5L, dto.catalogVersion)
    assertTrue(dto.products.isEmpty())
    assertTrue(dto.categories.isEmpty())

    val apiErr = OwnerV2JsonCodec.decodeApiError(
      """{"code":"RECOVERY_IN_PROGRESS","message":"Restoring DB","retryAfterSeconds":7,"serverTimestamp":1760000000000}""",
    )
    assertNotNull(apiErr)
    assertEquals("RECOVERY_IN_PROGRESS", apiErr!!.code)
    assertEquals("Restoring DB", apiErr.message)
    assertEquals(7, apiErr.retryAfterSeconds)
    assertEquals(1760000000000L, apiErr.serverTimestamp)
  }

  @Test
  fun group4_versionSnapshotMatchesRequiresAllFiveCounters() {
    val base = CatalogVersionSnapshot(10, 8, 2, 3, 1, 100L)
    assertTrue(base.matches(CatalogVersionSnapshot(10, 8, 2, 3, 1, 200L)))
    assertFalse(base.matches(CatalogVersionSnapshot(10, 8, 2, 4, 1, 200L)))
    assertFalse(CatalogVersionSnapshot(0, 0, 0, 0, 0).matches(CatalogVersionSnapshot(0, 0, 0, 0, 0)))
  }
}
