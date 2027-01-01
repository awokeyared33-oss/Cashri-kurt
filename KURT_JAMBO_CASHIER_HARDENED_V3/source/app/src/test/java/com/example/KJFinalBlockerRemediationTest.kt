package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.catalog.ProductImageSaveResult
import com.example.data.catalog.ProductImageStorage
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.CatalogVersionSnapshot
import com.example.data.sync.v2.InMemoryOwnerV2CatalogVersionStore
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerPairingGateway
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2IdentityStore
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2PairingData
import com.example.data.sync.v2.OwnerV2PreAuthPairingController
import com.example.data.sync.v2.PreAuthPairingOutcome
import com.example.data.sync.v2.SecureFrameEnvelopeDto
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.TaxConfiguration
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingRequest
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.ProductImageDescriptor
import com.example.domain.sync.ProductImageDownloadResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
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
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFinalBlockerRemediationTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var db: KurtJamboDatabase
  private lateinit var pairingStorage: InMemoryOwnerPairingStorage
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var imageStorage: ProductImageStorage
  private lateinit var versionStore: InMemoryOwnerV2CatalogVersionStore

  private val bizId = "biz_final"
  private val deviceId = "dev_final_01"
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
    imageStorage = ProductImageStorage(tempFolder.newFolder("final_images"))
    versionStore = InMemoryOwnerV2CatalogVersionStore()
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun ownerSession(now: Long = fakeNowMs): CashierSession = CashierSession(
    sessionId = "sess_final",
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
    pairedOwnerId = "owner_final",
    pairedAtEpochMs = pairedAt,
    lastVerifiedEpochMs = pairedAt,
    expiresAtEpochMs = null,
    verificationStatus = BusinessVerificationStatus.VERIFIED,
    isRevoked = false,
  )

  private fun buildStore(
    port: Int,
    ownerPkB64: String,
    initialPending: Map<String, Long> = mapOf("sale_initial" to 5L),
    initialNextSeq: Long = 6L,
  ): InMemoryOwnerV2IdentityStore = InMemoryOwnerV2IdentityStore(
    initialConfig = OwnerV2ConnectionConfig(
      deviceId = deviceId,
      ownerHost = "127.0.0.1",
      ownerPort = port,
      businessId = bizId,
      businessName = "Kurt & Jambo",
      trustedOwnerPublicKey = ownerPkB64,
      deviceStatus = OwnerV2DeviceStatus.APPROVED,
      nextTxSequenceNumber = initialNextSeq,
      pendingSaleSequences = initialPending,
    ),
  )

  private fun makePngBytes(color: Int): ByteArray {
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

  private fun writeJsonResponse(sock: Socket, code: Int, json: String) {
    val payload = json.toByteArray(Charsets.UTF_8)
    val headers = buildString {
      append("HTTP/1.1 $code Status\r\n")
      append("Content-Type: application/json; charset=utf-8\r\n")
      append("Content-Length: ${payload.size}\r\n")
      append("Connection: close\r\n\r\n")
    }
    DataOutputStream(sock.getOutputStream()).apply {
      write(headers.toByteArray(Charsets.UTF_8))
      write(payload)
      flush()
    }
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

  private fun handleServerRoute(
    path: String,
    body: String,
    sock: Socket,
    ownerKp: KeyPair,
    ownerPkB64: String,
    lastEph: AtomicReference<KeyPair>,
    onBeforeReply: (String) -> Unit = {},
    registerStatus: String = "APPROVED",
    handshakeAuthorized: Boolean = true,
  ) {
    when (path) {
      "/api/status" -> writeJsonResponse(
        sock,
        200,
        """{"status":"ok","businessId":"$bizId","deviceName":"Kurt & Jambo","serverPublicKey":"$ownerPkB64","protocolVersion":2}""",
      )
      "/api/v2/handshake/init" -> {
        val nonce = "hc_${System.nanoTime()}"
        val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
        val ephPkB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
        lastEph.set(ephKp)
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
        onBeforeReply(path)
        val req = JSONObject(body)
        val nonce = req.getString("challengeNonce")
        val reqDevId = req.getString("deviceId")
        val clientEph = req.getString("clientEphemeralPublicKey")
        val serverEphKp = lastEph.get()
        val secret = LanV2SecureChannel.computeEcdhSharedSecret(serverEphKp.private, clientEph)
        val salt = LanV2SecureChannel.computeChallengeSalt(nonce, LanV2SecureChannel.encodePublicKey(serverEphKp.public), clientEph)
        val regKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "REGISTER", "REG-$nonce", reqDevId, bizId)
        secret.fill(0)
        val resp = JSONObject().apply {
          put("authorized", registerStatus == "APPROVED")
          put("status", registerStatus)
          put("deviceId", reqDevId)
          put("businessId", bizId)
          put("businessName", "Kurt & Jambo")
          put("serverPublicKey", ownerPkB64)
          put("message", "OK")
        }.toString()
        writeEncryptedReply(sock, regKeys, "REG-$nonce", reqDevId, bizId, path, 1L, resp)
        regKeys.wipe()
      }
      "/api/v2/handshake/complete" -> {
        onBeforeReply(path)
        if (!handshakeAuthorized) {
          writeJsonResponse(sock, 403, """{"code":"DEVICE_REVOKED","status":"REVOKED","message":"Device revoked"}""")
          return
        }
        val req = JSONObject(body)
        val nonce = req.getString("challengeNonce")
        val reqDevId = req.getString("deviceId")
        val clientEph = req.getString("clientEphemeralPublicKey")
        val serverEphKp = lastEph.get()
        val secret = LanV2SecureChannel.computeEcdhSharedSecret(serverEphKp.private, clientEph)
        val salt = LanV2SecureChannel.computeChallengeSalt(nonce, LanV2SecureChannel.encodePublicKey(serverEphKp.public), clientEph)
        val hsKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "HANDSHAKE_REPLY", "HS-$nonce", reqDevId, bizId)
        secret.fill(0)
        val plain = JSONObject().apply {
          put("authorized", true)
          put("authToken", "sess_${System.nanoTime()}")
          put("businessId", bizId)
          put("sessionExpiresAtMs", fakeNowMs + 600_000L)
        }.toString()
        writeEncryptedReply(sock, hsKeys, "HS-$nonce", reqDevId, bizId, path, 1L, plain)
        hsKeys.wipe()
      }
    }
  }

  // ---- P0: Stale OwnerV2ConnectionConfig overwrite race regressions ----

  @Test
  fun p0_pairingGatewayPairPreservesConcurrentReservationsInFlight() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val lastEph = AtomicReference<KeyPair>()
    lateinit var idStore: InMemoryOwnerV2IdentityStore
    val injected = AtomicBoolean(false)

    val (server, thread) = startMockServer { path, body, sock ->
      handleServerRoute(
        path, body, sock, ownerKp, ownerPkB64, lastEph,
        onBeforeReply = {
          if (injected.compareAndSet(false, true)) {
            idStore.reserveSequenceForSales(listOf("sale_mid_pair_1", "sale_mid_pair_2"))
          }
        },
        registerStatus = "PENDING_APPROVAL",
      )
    }

    try {
      idStore = buildStore(server.localPort, ownerPkB64)
      val gateway = LanV2OwnerPairingGateway(idStore, OwnerV2LanClient(idStore, clockMs = { fakeNowMs }), clockMs = { fakeNowMs })
      val qr = JSONObject().apply {
        put("host", "127.0.0.1")
        put("port", server.localPort)
        put("businessId", bizId)
        put("deviceName", "Kurt & Jambo")
        put("publicKey", ownerPkB64)
        put("pairingToken", "tok_pair")
        put("protocolVersion", 2)
      }.toString()

      val res = gateway.pair(
        OwnerPairingRequest(
          pairingPayload = qr,
          activeSession = ownerSession(),
          requestedAtEpochMs = fakeNowMs,
        ),
      )
      assertTrue("Expected PendingApproval, got $res", res is OwnerPairingResult.PendingApproval)
      assertTrue(injected.get())

      val finalCfg = idStore.loadConfig()
      assertEquals(deviceId, finalCfg.deviceId)
      assertEquals(8L, finalCfg.nextTxSequenceNumber)
      assertEquals(mapOf("sale_initial" to 5L, "sale_mid_pair_1" to 6L, "sale_mid_pair_2" to 7L), finalCfg.pendingSaleSequences)
      assertEquals("", finalCfg.pendingPairingToken)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun p0_pairingGatewayVerifyConnectionPreservesConcurrentReservationsOnSuccessAndRevoked() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val lastEph = AtomicReference<KeyPair>()
    val allowHandshake = AtomicBoolean(true)
    val step = AtomicInteger(0)
    lateinit var idStore: InMemoryOwnerV2IdentityStore

    val (server, thread) = startMockServer { path, body, sock ->
      handleServerRoute(
        path, body, sock, ownerKp, ownerPkB64, lastEph,
        onBeforeReply = {
          val n = step.incrementAndGet()
          idStore.reserveSequenceForSales(listOf("sale_verify_$n"))
        },
        handshakeAuthorized = allowHandshake.get(),
      )
    }

    try {
      idStore = buildStore(server.localPort, ownerPkB64)
      val gateway = LanV2OwnerPairingGateway(idStore, OwnerV2LanClient(idStore, clockMs = { fakeNowMs }), clockMs = { fakeNowMs })

      val okRes = gateway.verifyConnection(verifiedPairing(), "tok", fakeNowMs)
      assertTrue("Expected Paired, got $okRes", okRes is OwnerPairingResult.Paired)
      assertEquals(7L, idStore.loadConfig().nextTxSequenceNumber)
      assertEquals(6L, idStore.loadConfig().pendingSaleSequences["sale_verify_1"])

      allowHandshake.set(false)
      val revRes = gateway.verifyConnection(verifiedPairing(), "tok", fakeNowMs)
      assertTrue("Expected Rejected(REVOKED), got $revRes", revRes is OwnerPairingResult.Rejected)
      val finalCfg = idStore.loadConfig()
      assertEquals(deviceId, finalCfg.deviceId)
      assertEquals(OwnerV2DeviceStatus.REVOKED, finalCfg.deviceStatus)
      assertEquals(8L, finalCfg.nextTxSequenceNumber)
      assertEquals(mapOf("sale_initial" to 5L, "sale_verify_1" to 6L, "sale_verify_2" to 7L), finalCfg.pendingSaleSequences)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun p0_preAuthControllerPreservesConcurrentReservationsInPairAndVerify() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val lastEph = AtomicReference<KeyPair>()
    val counter = AtomicInteger(0)
    val allowHandshake = AtomicBoolean(true)
    lateinit var idStore: InMemoryOwnerV2IdentityStore

    val (server, thread) = startMockServer { path, body, sock ->
      handleServerRoute(
        path, body, sock, ownerKp, ownerPkB64, lastEph,
        onBeforeReply = {
          val n = counter.incrementAndGet()
          idStore.reserveSequenceForSales(listOf("sale_preauth_$n"))
        },
        registerStatus = "APPROVED",
        handshakeAuthorized = allowHandshake.get(),
      )
    }

    try {
      idStore = buildStore(server.localPort, ownerPkB64)
      val controller = OwnerV2PreAuthPairingController(
        identityStore = idStore,
        client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs }),
        pairingStorage = pairingStorage,
        ioDispatcher = Dispatchers.Unconfined,
        clockMs = { fakeNowMs },
      )
      val data = OwnerV2PairingData(
        businessId = bizId,
        deviceName = "Kurt & Jambo",
        host = "127.0.0.1",
        port = server.localPort,
        publicKey = ownerPkB64,
        pairingToken = "tok_preauth",
        allowReplaceExistingOwner = true,
        protocolVersion = 2,
      )

      val pairRes = controller.pairWithValidatedData(data)
      assertTrue("Expected Approved, got $pairRes", pairRes is PreAuthPairingOutcome.Approved)
      assertEquals(8L, idStore.loadConfig().nextTxSequenceNumber)
      assertEquals(6L, idStore.loadConfig().pendingSaleSequences["sale_preauth_1"])
      assertEquals(7L, idStore.loadConfig().pendingSaleSequences["sale_preauth_2"])

      allowHandshake.set(false)
      val revRes = controller.checkApprovalAndVerifySession()
      assertTrue("Expected Revoked, got $revRes", revRes is PreAuthPairingOutcome.Revoked)
      val finalCfg = idStore.loadConfig()
      assertEquals(deviceId, finalCfg.deviceId)
      assertEquals(OwnerV2DeviceStatus.REVOKED, finalCfg.deviceStatus)
      assertEquals(9L, finalCfg.nextTxSequenceNumber)
      assertEquals(
        mapOf("sale_initial" to 5L, "sale_preauth_1" to 6L, "sale_preauth_2" to 7L, "sale_preauth_3" to 8L),
        finalCfg.pendingSaleSequences,
      )
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun p0_concurrentUpdateConfigAndSequenceReservationsNeverLoseEntries() {
    val store = InMemoryOwnerV2IdentityStore(
      initialConfig = OwnerV2ConnectionConfig(
        deviceId = deviceId,
        businessId = bizId,
        nextTxSequenceNumber = 1L,
      ),
    )
    val pool = Executors.newFixedThreadPool(8)
    val startLatch = CountDownLatch(1)
    val doneLatch = CountDownLatch(8)
    val expectedIds = LinkedHashSet<String>()

    try {
      for (t in 0 until 4) {
        val saleIds = (0 until 25).map { "s_${t}_$it" }
        synchronized(expectedIds) { expectedIds.addAll(saleIds) }
        pool.submit {
          startLatch.await()
          for (id in saleIds) {
            store.reserveSequenceForSales(listOf(id))
          }
          doneLatch.countDown()
        }
      }
      for (t in 0 until 4) {
        pool.submit {
          startLatch.await()
          repeat(25) { i ->
            store.updateConfig { cur ->
              // Intentionally pass stale seq=1 and empty pending map to verify safety invariant.
              cur.copy(
                deviceId = "",
                lastStatusMessage = "update_${t}_$i",
                nextTxSequenceNumber = 1L,
                pendingSaleSequences = emptyMap(),
              )
            }
          }
          doneLatch.countDown()
        }
      }
      startLatch.countDown()
      assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
      val cfg = store.loadConfig()
      assertEquals(deviceId, cfg.deviceId)
      assertEquals(expectedIds, cfg.pendingSaleSequences.keys)
      assertEquals(101L, cfg.nextTxSequenceNumber)
      assertEquals(100, cfg.pendingSaleSequences.values.toSet().size)
      // Verify helper invariant directly.
      val merged = OwnerV2IdentityStore.mergePreservingSequenceSafety(
        cfg,
        OwnerV2ConnectionConfig(deviceId = "", nextTxSequenceNumber = 1L, pendingSaleSequences = emptyMap()),
      )
      assertEquals(deviceId, merged.deviceId)
      assertEquals(101L, merged.nextTxSequenceNumber)
      assertEquals(cfg.pendingSaleSequences, merged.pendingSaleSequences)
    } finally {
      pool.shutdownNow()
    }
  }

  // ---- P1: IMAGE_REPLACED persistence & missing SHA-256 fail-closed regressions ----

  @Test
  fun p1_isLocalImageCurrentReturnsFalseWhenExpectedSha256Missing() {
    val bytes = makePngBytes(Color.GREEN)
    val saved = imageStorage.saveValidatedImage(
      businessId = bizId,
      productId = "p1",
      bytes = bytes,
      declaredMimeType = "image/png",
      expectedSha256 = sha256Hex(bytes),
      expectedSizeBytes = bytes.size.toLong(),
    ) as ProductImageSaveResult.Saved

    assertTrue(imageStorage.isLocalImageCurrent(saved.absolutePath, sha256Hex(bytes), bytes.size.toLong()))
    assertFalse(imageStorage.isLocalImageCurrent(saved.absolutePath, null, bytes.size.toLong()))
    assertFalse(imageStorage.isLocalImageCurrent(saved.absolutePath, "   ", bytes.size.toLong()))
  }

  @Test
  fun p1_imageReplacedPersistsRefreshedCatalogAndForcesRedownloadEvenWithoutSha256() = runBlocking {
    val oldBytes = makePngBytes(Color.RED)
    val newBytes = makePngBytes(Color.BLUE)
    val oldSaved = imageStorage.saveValidatedImage(
      businessId = bizId,
      productId = "p1",
      bytes = oldBytes,
      declaredMimeType = "image/png",
      expectedSha256 = sha256Hex(oldBytes),
      expectedSizeBytes = oldBytes.size.toLong(),
    ) as ProductImageSaveResult.Saved

    catalogRepo.saveFullCatalogSnapshot(
      businessId = bizId,
      categories = listOf(CatalogCategory("c1", bizId, "Drinks", 0, true)),
      products = listOf(
        CatalogProduct(
          id = "p1", businessId = bizId, categoryId = "c1", categoryName = "Drinks",
          name = "Old Buna", unitPriceMinor = 5_000L, currencyCode = "ETB",
          isAvailable = true, isActive = true, imageLocalPath = oldSaved.absolutePath,
        ),
      ),
      updatedAtEpochMs = fakeNowMs,
    )
    versionStore.saveImageUpdatedAtMs(bizId, "p1", fakeNowMs)

    val downloadCalls = AtomicInteger(0)
    val forceRefreshCalls = AtomicInteger(0)
    val transport = object : OwnerSyncTransport {
      override val isConfigured: Boolean = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck =
        SaleSyncAck.Accepted(acceptedAtEpochMs = fakeNowMs)

      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
        CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizId,
            categories = listOf(CatalogCategory("c1", bizId, "Drinks", 0, true)),
            products = listOf(
              CatalogProduct(
                id = "p1", businessId = bizId, categoryId = "c1", categoryName = "Drinks",
                name = "Old Buna", unitPriceMinor = 5_000L, currencyCode = "ETB",
                isAvailable = true, isActive = true,
              ),
            ),
            serverTimestampEpochMs = fakeNowMs + 1_000L,
            catalogVersion = 10L,
            productsVersion = 10L,
            categoriesVersion = 1L,
            imagesVersion = 2L,
            settingsVersion = 1L,
            productImageDescriptors = listOf(
              ProductImageDescriptor(
                productId = "p1", businessId = bizId, imageId = "img_v1",
                mimeType = "image/png", sizeBytes = oldBytes.size.toLong(),
                sha256 = sha256Hex(oldBytes), imageUpdatedAtMs = fakeNowMs + 500L,
              ),
            ),
          ),
        )

      override suspend fun forceRefreshCatalog(businessId: String, connectionToken: String?): CatalogSyncResult {
        forceRefreshCalls.incrementAndGet()
        return CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizId,
            categories = listOf(CatalogCategory("c1", bizId, "Hot Drinks", 0, true)),
            products = listOf(
              CatalogProduct(
                id = "p1", businessId = bizId, categoryId = "c1", categoryName = "Hot Drinks",
                name = "Fresh Buna", unitPriceMinor = 6_500L, currencyCode = "ETB",
                isAvailable = true, isActive = true,
              ),
            ),
            serverTimestampEpochMs = fakeNowMs + 2_000L,
            catalogVersion = 12L,
            productsVersion = 12L,
            categoriesVersion = 2L,
            imagesVersion = 5L,
            settingsVersion = 1L,
            // Intentionally omit sha256 and keep imageUpdatedAtMs unchanged to verify forced re-download.
            productImageDescriptors = listOf(
              ProductImageDescriptor(
                productId = "p1", businessId = bizId, imageId = "img_v2",
                mimeType = "image/png", sizeBytes = newBytes.size.toLong(),
                sha256 = null, imageUpdatedAtMs = fakeNowMs,
              ),
            ),
          ),
        )
      }

      override suspend fun downloadProductImage(businessId: String, descriptor: ProductImageDescriptor): ProductImageDownloadResult {
        val attempt = downloadCalls.incrementAndGet()
        return if (attempt == 1) {
          ProductImageDownloadResult.Replaced("Image replaced")
        } else {
          ProductImageDownloadResult.Success(
            bytes = newBytes,
            mimeType = "image/png",
            sha256 = sha256Hex(newBytes),
            version = "2",
          )
        }
      }
    }

    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok"))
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
    assertEquals(1, forceRefreshCalls.get())
    assertEquals(2, downloadCalls.get())

    // Refreshed catalog snapshot and version counters MUST be persisted.
    val products = catalogRepo.observeProducts(bizId).first()
    assertEquals("Fresh Buna", products.single().name)
    assertEquals(6_500L, products.single().unitPriceMinor)
    assertEquals(
      CatalogVersionSnapshot(12L, 12L, 2L, 5L, 1L, fakeNowMs + 2_000L),
      versionStore.load(bizId),
    )

    // Replaced image MUST be downloaded and saved locally.
    val savedPath = catalogRepo.getProductImagePaths(bizId)["p1"]
    assertNotNull(savedPath)
    assertEquals(sha256Hex(newBytes), sha256Hex(File(savedPath!!).readBytes()))
  }

  @Test
  fun p1_missingSha256ForcesRedownloadAndMismatchedReplacedCatalogFailsClosed() = runBlocking {
    val oldBytes = makePngBytes(Color.YELLOW)
    val freshBytes = makePngBytes(Color.CYAN)
    val oldSaved = imageStorage.saveValidatedImage(
      businessId = bizId,
      productId = "p1",
      bytes = oldBytes,
      declaredMimeType = "image/png",
      expectedSha256 = sha256Hex(oldBytes),
      expectedSizeBytes = oldBytes.size.toLong(),
    ) as ProductImageSaveResult.Saved

    catalogRepo.saveFullCatalogSnapshot(
      businessId = bizId,
      categories = listOf(CatalogCategory("c1", bizId, "Drinks", 0, true)),
      products = listOf(
        CatalogProduct(
          id = "p1", businessId = bizId, categoryId = "c1", categoryName = "Drinks",
          name = "Buna", unitPriceMinor = 5_000L, currencyCode = "ETB",
          isAvailable = true, isActive = true, imageLocalPath = oldSaved.absolutePath,
        ),
      ),
      updatedAtEpochMs = fakeNowMs,
    )
    versionStore.saveImageUpdatedAtMs(bizId, "p1", fakeNowMs)

    val downloadCalls = AtomicInteger(0)
    val transportMissingSha = object : OwnerSyncTransport {
      override val isConfigured: Boolean = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck =
        SaleSyncAck.Accepted(acceptedAtEpochMs = fakeNowMs)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
        CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizId,
            categories = listOf(CatalogCategory("c1", bizId, "Drinks", 0, true)),
            products = listOf(
              CatalogProduct(
                id = "p1", businessId = bizId, categoryId = "c1", categoryName = "Drinks",
                name = "Buna", unitPriceMinor = 5_000L, currencyCode = "ETB",
                isAvailable = true, isActive = true,
              ),
            ),
            serverTimestampEpochMs = fakeNowMs,
            catalogVersion = 3L,
            productImageDescriptors = listOf(
              ProductImageDescriptor(
                productId = "p1", businessId = bizId, imageId = "img_no_sha",
                mimeType = "image/png", sizeBytes = oldBytes.size.toLong(),
                sha256 = null, imageUpdatedAtMs = fakeNowMs,
              ),
            ),
          ),
        )
      override suspend fun downloadProductImage(businessId: String, descriptor: ProductImageDescriptor): ProductImageDownloadResult {
        downloadCalls.incrementAndGet()
        return ProductImageDownloadResult.Success(
          bytes = freshBytes,
          mimeType = "image/png",
          sha256 = sha256Hex(freshBytes),
          version = "2",
        )
      }
    }

    pairingStorage.save(OwnerPairingSnapshot(verifiedPairing(), "tok"))
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transportMissingSha,
      productImageStorage = imageStorage,
      catalogVersionStore = versionStore,
      clockMs = { fakeNowMs },
    )

    val res = coordinator.syncNow(ownerSession())
    assertTrue("Expected Completed, got $res", res is SyncRunResult.Completed)
    assertEquals("Missing expectedSha256 must force safe re-download", 1, downloadCalls.get())
    val updatedPath = catalogRepo.getProductImagePaths(bizId)["p1"]
    assertEquals(sha256Hex(freshBytes), sha256Hex(File(updatedPath!!).readBytes()))

    // Now verify mismatched businessId returned from forceRefreshCatalog() fails closed without overwriting catalog.
    val mismatchDownloads = AtomicInteger(0)
    val transportMismatch = object : OwnerSyncTransport {
      override val isConfigured: Boolean = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck =
        SaleSyncAck.Accepted(acceptedAtEpochMs = fakeNowMs)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
        CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = bizId,
            categories = listOf(CatalogCategory("c1", bizId, "Drinks", 0, true)),
            products = listOf(
              CatalogProduct(
                id = "p1", businessId = bizId, categoryId = "c1", categoryName = "Drinks",
                name = "Buna", unitPriceMinor = 5_000L, currencyCode = "ETB",
                isAvailable = true, isActive = true,
              ),
            ),
            serverTimestampEpochMs = fakeNowMs,
            catalogVersion = 4L,
            productImageDescriptors = listOf(
              ProductImageDescriptor(
                productId = "p1", businessId = bizId, imageId = "img_old",
                mimeType = "image/png", sizeBytes = freshBytes.size.toLong(),
                sha256 = null, imageUpdatedAtMs = fakeNowMs,
              ),
            ),
          ),
        )
      override suspend fun forceRefreshCatalog(businessId: String, connectionToken: String?): CatalogSyncResult =
        CatalogSyncResult.Updated(
          CatalogSyncPayload(
            businessId = "evil_other_biz",
            categories = listOf(CatalogCategory("c1", "evil_other_biz", "Bad", 0, true)),
            products = listOf(
              CatalogProduct(
                id = "p1", businessId = "evil_other_biz", categoryId = "c1", categoryName = "Bad",
                name = "Tampered", unitPriceMinor = 1L, currencyCode = "ETB",
                isAvailable = true, isActive = true,
              ),
            ),
            serverTimestampEpochMs = fakeNowMs + 5_000L,
            catalogVersion = 99L,
            productImageDescriptors = listOf(
              ProductImageDescriptor(productId = "p1", businessId = bizId, imageId = "img_evil"),
            ),
          ),
        )
      override suspend fun downloadProductImage(businessId: String, descriptor: ProductImageDescriptor): ProductImageDownloadResult {
        mismatchDownloads.incrementAndGet()
        return ProductImageDownloadResult.Replaced("Image replaced")
      }
    }

    val mismatchCoordinator = RoomOwnerSyncCoordinator(
      saleDao = db.saleDao(),
      saleFinalizer = saleRepo,
      catalogRepository = catalogRepo,
      pairingStorage = pairingStorage,
      pairingGateway = FailClosedOwnerPairingGateway,
      syncTransport = transportMismatch,
      productImageStorage = imageStorage,
      catalogVersionStore = versionStore,
      clockMs = { fakeNowMs },
    )
    mismatchCoordinator.syncNow(ownerSession())
    assertEquals("Mismatched refreshed catalog must NOT retry image download", 1, mismatchDownloads.get())
    assertEquals("Buna", catalogRepo.observeProducts(bizId).first().single().name)
    assertEquals(4L, versionStore.load(bizId).catalogVersion)
  }
}
