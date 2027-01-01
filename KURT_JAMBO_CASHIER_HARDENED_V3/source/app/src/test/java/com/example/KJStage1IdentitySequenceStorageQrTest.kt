package com.example

import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.local.InsufficientStorageException
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.local.StorageGuard
import com.example.data.payment.RoomSaleRepository
import com.example.data.sync.v2.IdentityCryptoBackend
import com.example.data.sync.v2.IdentityLoadState
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.KeystoreOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2IdentityUnavailableException
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.LocalTransactionReference
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncLineItemPayload
import com.example.domain.sync.SaleSyncPayload
import com.example.ui.sync.QrLuminanceBuffer
import com.example.ui.sync.QrScannerResources
import com.example.ui.sync.computeQrSampleSize
import com.example.ui.sync.extractLuminancePlaneInto
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyStoreException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJStage1IdentitySequenceStorageQrTest {

  private val fixedNow = 1_735_010_000_000L

  // --- Item 4: Identity preservation & Keystore error classification ---

  @Test
  fun identityStore_transientKeystoreFailure_preservesCiphertextAndBlocksReset() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = context.getSharedPreferences("kj_stage1_id_transient", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()

    val backend = FakeAesCryptoBackend()
    val store = KeystoreOwnerV2IdentityStore(prefs, backend)

    val original = OwnerV2ConnectionConfig(
      deviceId = "kj_cashier_stable_01",
      ownerHost = "192.168.1.25",
      ownerPort = 8080,
      businessId = "biz_stage1",
      businessName = "Stage 1 Store",
      trustedOwnerPublicKey = LanV2SecureChannel.encodePublicKey(
        LanV2SecureChannel.generateEphemeralEcKeyPair().public,
      ),
      deviceStatus = OwnerV2DeviceStatus.APPROVED,
      nextTxSequenceNumber = 42L,
      pendingSaleSequences = mapOf("sale_pending_41" to 41L),
    )
    store.saveConfig(original)
    val savedIv = prefs.getString("v2_iv", null)
    val savedPayload = prefs.getString("v2_payload", null)
    assertNotNull(savedIv)
    assertNotNull(savedPayload)

    // Inject temporary Keystore failure
    backend.decryptFailure = KeyStoreException("Keystore service restarting")
    val state = store.loadConfigResult()
    assertTrue("Expected TemporarilyUnavailable, got $state", state is IdentityLoadState.TemporarilyUnavailable)

    // Ciphertext MUST remain intact — never silently wiped!
    assertEquals(savedIv, prefs.getString("v2_iv", null))
    assertEquals(savedPayload, prefs.getString("v2_payload", null))

    // Operations that could reset deviceId or sequence number MUST refuse to overwrite!
    assertThrowsUnavailable { store.getOrCreateDeviceId() }
    assertThrowsUnavailable { store.nextTransactionSequenceNumber() }
    assertThrowsUnavailable { store.saveConfig(original.copy(nextTxSequenceNumber = 1L)) }
    assertThrowsUnavailable { store.reserveSequenceForSales(listOf("sale_new")) }
    assertThrowsUnavailable { store.clearPairing() }

    // After transient error clears, exact original identity & sequence come right back.
    backend.decryptFailure = null
    val recovered = store.loadConfigResult()
    assertTrue("Expected Ready, got $recovered", recovered is IdentityLoadState.Ready)
    val cfg = (recovered as IdentityLoadState.Ready).config
    assertEquals("kj_cashier_stable_01", cfg.deviceId)
    assertEquals(42L, cfg.nextTxSequenceNumber)
    assertEquals(mapOf("sale_pending_41" to 41L), cfg.pendingSaleSequences)
  }

  @Test
  fun identityStore_permanentInvalidation_preservesDataUntilExplicitReset() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = context.getSharedPreferences("kj_stage1_id_perm", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()

    val backend = FakeAesCryptoBackend()
    val store = KeystoreOwnerV2IdentityStore(prefs, backend)
    store.saveConfig(
      OwnerV2ConnectionConfig(
        deviceId = "kj_cashier_perm_01",
        ownerHost = "192.168.1.40",
        businessId = "biz_stage1",
        trustedOwnerPublicKey = LanV2SecureChannel.encodePublicKey(
          LanV2SecureChannel.generateEphemeralEcKeyPair().public,
        ),
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
        nextTxSequenceNumber = 15L,
      ),
    )

    backend.decryptFailure = KeyPermanentlyInvalidatedException("Lock screen changed")
    assertTrue(store.loadConfigResult() is IdentityLoadState.PermanentlyInvalidated)
    assertNotNull(prefs.getString("v2_payload", null))

    backend.decryptFailure = AEADBadTagException("Tag mismatch")
    assertTrue(store.loadConfigResult() is IdentityLoadState.PermanentlyInvalidated)
    assertNotNull(prefs.getString("v2_payload", null))

    // saveConfig failure must NOT wipe existing ciphertext either
    backend.decryptFailure = null
    backend.encryptFailure = IOException("Hardware vault busy")
    val beforePayload = prefs.getString("v2_payload", null)
    assertThrowsUnavailable {
      store.saveConfig(store.loadConfig().copy(lastStatusMessage = "update"))
    }
    assertEquals(beforePayload, prefs.getString("v2_payload", null))

    // Explicit user-initiated reset clears unreadable identity cleanly
    backend.encryptFailure = null
    assertTrue(store.resetCorruptedIdentity())
    assertEquals(IdentityLoadState.Empty, store.loadConfigResult())
  }

  // --- Item 4: Sequence reservation, no pre-session consumption, reuse on retry/process death ---

  @Test
  fun syncTransport_preservesMonotonicSequencesAndReusesAcrossRetryAndProcessDeath() = runBlocking {
    val server = SequenceTrackingOwnerServer(clockMs = { fixedNow }).apply { start() }
    server.use { srv ->
      val context = ApplicationProvider.getApplicationContext<Context>()
      val prefs = context.getSharedPreferences("kj_stage1_seq_persist", Context.MODE_PRIVATE)
      prefs.edit().clear().commit()
      val backend = FakeAesCryptoBackend()

      val store = KeystoreOwnerV2IdentityStore(prefs, backend)
      val deviceId = "kj_cashier_seq_01"
      store.saveConfig(
        OwnerV2ConnectionConfig(
          deviceId = deviceId,
          ownerHost = "127.0.0.1",
          ownerPort = srv.port,
          businessId = srv.businessId,
          businessName = "Seq Biz",
          trustedOwnerPublicKey = srv.serverPublicKeyB64,
          deviceStatus = OwnerV2DeviceStatus.APPROVED,
          nextTxSequenceNumber = 1L,
        ),
      )
      srv.approvedDevices[deviceId] = store.getDevicePublicKeyBase64()

      val transport = LanV2OwnerSyncTransport(
        identityStore = store,
        client = OwnerV2LanClient(identityStore = store, clockMs = { fixedNow }),
        clockMs = { fixedNow },
      )

      // 1) Invalid payload (no items) must NOT consume sequence
      val invalidAck = transport.uploadSale(srv.businessId, null, sampleSalePayload("sale_invalid", srv.businessId, emptyList()))
      assertTrue(invalidAck is SaleSyncAck.Rejected)
      assertEquals(1L, store.loadConfig().nextTxSequenceNumber)
      assertTrue(store.loadConfig().pendingSaleSequences.isEmpty())

      // 2) Offline / unreachable Owner must NOT consume sequence
      val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
      val offlineStore = InMemoryOwnerV2IdentityStore(
        initialConfig = store.loadConfig().copy(ownerPort = closedPort),
        keyPair = store.getOrCreateDeviceKeyPair(),
      )
      val offlineTransport = LanV2OwnerSyncTransport(
        identityStore = offlineStore,
        client = OwnerV2LanClient(identityStore = offlineStore, clockMs = { fixedNow }, connectTimeoutMs = 400),
        clockMs = { fixedNow },
      )
      val offlineAck = offlineTransport.uploadSale(srv.businessId, null, sampleSalePayload("sale_offline", srv.businessId))
      assertTrue(offlineAck is SaleSyncAck.TransientFailure)
      assertEquals(1L, offlineStore.loadConfig().nextTxSequenceNumber)
      assertTrue(offlineStore.loadConfig().pendingSaleSequences.isEmpty())

      // 3) Transient server non-acknowledgement reserves seq=1 and retains it for retry
      srv.omitAckForIds.add("sale_retry_1")
      val firstAttempt = transport.uploadSale(srv.businessId, null, sampleSalePayload("sale_retry_1", srv.businessId))
      assertTrue(firstAttempt is SaleSyncAck.TransientFailure)
      assertEquals(1L, srv.receivedSequences.last().second)
      assertEquals(2L, store.loadConfig().nextTxSequenceNumber)
      assertEquals(mapOf("sale_retry_1" to 1L), store.loadConfig().pendingSaleSequences)

      // 4) Simulate process death: construct brand-new store instance over same encrypted prefs
      val restartedStore = KeystoreOwnerV2IdentityStore(prefs, backend)
      val restartedTransport = LanV2OwnerSyncTransport(
        identityStore = restartedStore,
        client = OwnerV2LanClient(identityStore = restartedStore, clockMs = { fixedNow }),
        clockMs = { fixedNow },
      )
      srv.omitAckForIds.clear()

      val batchAcks = restartedTransport.uploadSalesBatch(
        businessId = srv.businessId,
        connectionToken = null,
        payloads = listOf(
          sampleSalePayload("sale_retry_1", srv.businessId),
          sampleSalePayload("sale_new_2", srv.businessId),
        ),
      )
      assertTrue(batchAcks["sale_retry_1"] is SaleSyncAck.Accepted)
      assertTrue(batchAcks["sale_new_2"] is SaleSyncAck.Accepted)

      val latestById = srv.receivedSequences.associate { it.first to it.second }
      assertEquals("Retry after process death MUST reuse seq 1", 1L, latestById["sale_retry_1"])
      assertEquals("Next sale MUST get monotonic seq 2", 2L, latestById["sale_new_2"])
      assertTrue("Terminal sales released from pending map", restartedStore.loadConfig().pendingSaleSequences.isEmpty())
      assertEquals(3L, restartedStore.loadConfig().nextTxSequenceNumber)
    }
  }

  // --- Item 5: Storage exhaustion guards ---

  @Test
  fun storageGuard_lowSpaceBlocksSaleAndCatalogWhilePreservingCartAndHistory() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val tempDir = Files.createTempDirectory("kj_stage1_storage_test").toFile()
    val db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val lowGuard = StorageGuard(availableBytesProvider = { 128L * 1024L }) // 128 KB free
      val cartRepo = RoomCartRepository(db.cartDao())
      val catalogRepo = RoomCatalogRepository(
        dao = db.catalogDao(),
        storageGuard = lowGuard,
        storageDir = tempDir,
      )
      val saleRepo = RoomSaleRepository(
        saleDao = db.saleDao(),
        cartRepository = cartRepo,
        isDebugBuild = false,
        storageGuard = lowGuard,
        storageDir = tempDir,
        clockMs = { fixedNow },
      )

      val biz = "biz_storage"
      val cat = CatalogCategory("cat_1", biz, "Food", 0, true)
      val prod = CatalogProduct(
        id = "prod_1",
        businessId = biz,
        categoryId = "cat_1",
        categoryName = "Food",
        name = "Tibs",
        code = "TBS-1",
        unitPriceMinor = 25_000L,
        currencyCode = "ETB",
        isAvailable = true,
        isActive = true,
        trackStock = false,
        stockQuantity = null,
        isTaxable = false,
      )

      // Catalog write rejected before touching DB
      var catalogRejected = false
      try {
        catalogRepo.saveFullCatalogSnapshot(biz, listOf(cat), listOf(prod), fixedNow)
      } catch (e: InsufficientStorageException) {
        catalogRejected = e.message?.contains("No saved sales were deleted") == true
      }
      assertTrue(catalogRejected)

      // Cart has 1 item; low storage MUST reject sale, NOT record it, and keep cart intact
      cartRepo.bindBusiness(biz)
      cartRepo.addConfiguredProduct(prod, biz, quantity = 1)
      val session = CashierSession(
        sessionId = "sess_stage1_storage",
        cashierId = "cash_1",
        displayName = "Cashier",
        businessId = biz,
        role = "CASHIER",
        source = SessionSource.OWNER_AUTHENTICATED,
        authenticatedAtEpochMs = fixedNow - 10_000L,
        expiresAtEpochMs = fixedNow + 3_600_000L,
      )
      val saleResult = saleRepo.finalizeCashSale(
        SaleFinalizationRequest(
          idempotencyKey = LocalTransactionReference.newIdempotencyKey(),
          activeSession = session,
          activeBusinessId = biz,
          cartItems = cartRepo.snapshot.value.items,
          currencyConfig = CurrencyConfig.ETB,
          taxConfiguration = TaxConfiguration.ZeroTax,
          paymentMethod = PaymentMethod.CASH,
          cashReceivedMinor = 30_000L,
        ),
      )
      assertTrue(saleResult is SaleFinalizationResult.Failure)
      val failure = saleResult as SaleFinalizationResult.Failure
      assertEquals(SaleFinalizationFailureReason.PERSISTENCE_FAILED, failure.reason)
      assertTrue(failure.message.contains("storage", ignoreCase = true))
      assertEquals("Cart must remain intact on low storage failure", 1, cartRepo.totalItemCount.value)
      assertEquals(0, saleRepo.getRecentSales(biz).size)

      // Verify cause-chain classification for SQLiteFullException and ENOSPC
      assertTrue(StorageGuard.isStorageFullError(SQLiteFullException("database or disk is full")))
      assertTrue(StorageGuard.isStorageFullError(RuntimeException(IOException("write failed: ENOSPC"))))
      val msg = StorageGuard.toOfflineErrorMessage(IOException("No space left on device"), "fallback")
      assertTrue(msg.contains("No saved sales were deleted"))
    } finally {
      db.close()
      tempDir.deleteRecursively()
    }
  }

  // --- Item 6: QR scanner resource cleanup, buffer reuse & image bounds safety ---

  @Test
  fun qrScannerResources_releasesAllResourcesOnDisposeErrorAndReplacement() {
    val events = ArrayList<String>()
    val resources = QrScannerResources()

    resources.setThread(handler = null) { events.add("thread_quit") }
    resources.setImageReader { events.add("reader_1_close") }
    resources.setImageReader { events.add("reader_2_close") } // replaces old reader cleanly
    resources.setCamera { events.add("camera_close") }
    resources.setPreviewSurface { events.add("surface_1_release") }
    resources.setPreviewSurface { events.add("surface_2_release") }
    resources.setSession { events.add("session_close") }

    assertTrue(resources.hasActiveCamera)
    assertFalse(resources.isDisposed)

    // First closeAll releases every resource in reverse-dependency order
    resources.closeAll()
    assertTrue(resources.isDisposed)
    assertFalse(resources.hasActiveCamera)
    assertEquals(
      listOf(
        "reader_1_close",
        "surface_1_release",
        "session_close",
        "camera_close",
        "surface_2_release",
        "reader_2_close",
        "thread_quit",
      ),
      events,
    )

    // Second closeAll is a safe idempotent no-op
    val countAfterClose = events.size
    resources.closeAll()
    assertEquals(countAfterClose, events.size)

    // Late registration after disposal immediately closes the new resource
    resources.setCamera { events.add("late_camera_close") }
    resources.setPreviewSurface { events.add("late_surface_release") }
    assertTrue(events.contains("late_camera_close"))
    assertTrue(events.contains("late_surface_release"))
  }

  @Test
  fun qrLuminanceBuffer_reusesBackingArrayAcrossFramesAndHandlesStrides() {
    val scratch = QrLuminanceBuffer()
    val w = 4
    val h = 3

    // Frame 1: tight plane (rowStride = width, pixelStride = 1)
    val tightBytes = ByteArray(w * h) { (it + 1).toByte() }
    val out1 = extractLuminancePlaneInto(
      buffer = ByteBuffer.wrap(tightBytes),
      width = w,
      height = h,
      rowStride = w,
      pixelStride = 1,
      scratch = scratch,
    )
    assertArrayEquals(tightBytes, out1)

    // Frame 2: padded rowStride & pixelStride=2 reuses EXACT same ByteArray instance
    val rowStride = 10
    val pixelStride = 2
    val padded = ByteArray(rowStride * h) { 0x7F.toByte() }
    for (r in 0 until h) {
      for (c in 0 until w) {
        padded[r * rowStride + c * pixelStride] = (r * w + c + 10).toByte()
      }
    }
    val out2 = extractLuminancePlaneInto(
      buffer = ByteBuffer.wrap(padded),
      width = w,
      height = h,
      rowStride = rowStride,
      pixelStride = pixelStride,
      scratch = scratch,
    )
    assertSame("Luminance buffer must be reused across frames", out1, out2)
    assertArrayEquals(ByteArray(w * h) { (it + 10).toByte() }, out2)
  }

  @Test
  fun qrSampleSize_rejectsMalformedAndExtremeDimensions() {
    assertNull(computeQrSampleSize(0, 100))
    assertNull(computeQrSampleSize(100, 0))
    assertNull(computeQrSampleSize(-640, 480))
    assertNull(computeQrSampleSize(20_000, 1_000))
    assertNull(computeQrSampleSize(1_000, 20_000))
    assertEquals(1, computeQrSampleSize(640, 480))
    assertEquals(2, computeQrSampleSize(2_000, 1_500))
    assertEquals(4, computeQrSampleSize(4_000, 3_000))
    assertEquals(16, computeQrSampleSize(16_384, 16_384))
  }

  private fun assertThrowsUnavailable(block: () -> Unit) {
    val thrown = try {
      block()
      false
    } catch (_: OwnerV2IdentityUnavailableException) {
      true
    }
    assertTrue("Expected OwnerV2IdentityUnavailableException", thrown)
  }

  private fun sampleSalePayload(
    saleId: String,
    businessId: String,
    items: List<SaleSyncLineItemPayload> = listOf(
      SaleSyncLineItemPayload(
        saleItemId = "item_$saleId",
        productId = "prod_1",
        productNameSnapshot = "Burger",
        productCodeSnapshot = "BRG-1",
        categoryNameSnapshot = "Main",
        configurationSummary = "",
        quantity = 1,
        unitPriceSnapshotMinor = 10_000L,
        lineSubtotalMinor = 10_000L,
        discountAllocationMinor = 0L,
        taxAllocationMinor = 0L,
        finalLineTotalMinor = 10_000L,
        isTaxable = false,
      ),
    ),
  ) = SaleSyncPayload(
    outboxId = "out_$saleId",
    saleId = saleId,
    idempotencyKey = "idem_$saleId",
    businessId = businessId,
    localReference = "REF-$saleId",
    cashierId = "cash_1",
    createdAtEpochMs = fixedNow,
    currencyCode = "ETB",
    currencyFractionDigits = 2,
    subtotalMinor = 10_000L,
    discountAmountMinor = 0L,
    taxableBaseMinor = 10_000L,
    taxAmountMinor = 0L,
    taxMode = "ZERO",
    taxRateBasisPoints = 0,
    grandTotalMinor = 10_000L,
    roundingMode = "HALF_UP",
    paymentMethodCode = "CASH",
    paymentAmountDueMinor = 10_000L,
    paymentAmountReceivedMinor = 10_000L,
    paymentChangeDueMinor = 0L,
    localPaymentReference = "PAY-$saleId",
    items = items,
    cashierDisplayName = "Stage 1 Cashier",
  )

  private class FakeAesCryptoBackend : IdentityCryptoBackend {
    private val ecKeyPair: KeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair()
    private val aesKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    var decryptFailure: Throwable? = null
    var encryptFailure: Throwable? = null

    override fun getOrCreateDeviceKeyPair(): KeyPair = ecKeyPair

    override fun decrypt(iv: ByteArray, cipherBytes: ByteArray, aad: ByteArray): ByteArray {
      decryptFailure?.let { throw it }
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
      cipher.updateAAD(aad)
      return cipher.doFinal(cipherBytes)
    }

    override fun encrypt(plainBytes: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
      encryptFailure?.let { throw it }
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, aesKey)
      cipher.updateAAD(aad)
      return cipher.iv to cipher.doFinal(plainBytes)
    }
  }

  private class SequenceTrackingOwnerServer(
    val businessId: String = "biz_seq_test",
    val businessName: String = "Seq Test Biz",
    val keyPair: KeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair(),
    val clockMs: () -> Long,
  ) : AutoCloseable {
    val serverPublicKeyB64: String = LanV2SecureChannel.encodePublicKey(keyPair.public)
    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val port: Int get() = serverSocket.localPort
    private val running = AtomicBoolean(true)
    private val executor = Executors.newCachedThreadPool()

    val approvedDevices = ConcurrentHashMap<String, String>()
    val omitAckForIds = ConcurrentHashMap.newKeySet<String>()
    val receivedSequences = CopyOnWriteArrayList<Pair<String, Long>>()
    private val challenges = ConcurrentHashMap<String, KeyPair>()
    private val sessions = ConcurrentHashMap<String, SessionState>()

    private data class SessionState(
      val deviceId: String,
      val clientPubKey: String,
      val trafficKeys: LanV2SecureChannel.SessionKeys,
      var nextS2cSeq: Long = 1L,
    )

    fun start() {
      executor.execute {
        while (running.get()) {
          val sock = try {
            serverSocket.accept()
          } catch (_: Exception) {
            break
          }
          executor.execute { handleSocket(sock) }
        }
      }
    }

    private fun handleSocket(socket: Socket) {
      socket.use { s ->
        runCatching {
          val rawIn = BufferedInputStream(s.getInputStream())
          val requestLine = readLineCrLf(rawIn) ?: return
          val parts = requestLine.split(" ")
          val method = parts.getOrNull(0) ?: return
          val path = parts.getOrNull(1) ?: return
          var contentLength = 0
          while (true) {
            val line = readLineCrLf(rawIn) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("content-length", ignoreCase = true)) {
              contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: 0
            }
          }
          val bodyBytes = ByteArray(contentLength)
          var read = 0
          while (read < contentLength) {
            val r = rawIn.read(bodyBytes, read, contentLength - read)
            if (r == -1) break
            read += r
          }
          val body = String(bodyBytes, 0, read, Charsets.UTF_8)
          val (code, respBody) = route(method, path, body)
          val respBytes = respBody.toByteArray(Charsets.UTF_8)
          val header = "HTTP/1.1 $code OK\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${respBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
          s.getOutputStream().write(header.toByteArray(Charsets.UTF_8))
          s.getOutputStream().write(respBytes)
          s.getOutputStream().flush()
        }
      }
    }

    private fun route(method: String, path: String, body: String): Pair<Int, String> {
      val now = clockMs()
      return when {
        method == "POST" && path == "/api/v2/handshake/init" -> {
          val nonce = UUID.randomUUID().toString().replace("-", "")
          val eph = LanV2SecureChannel.generateEphemeralEcKeyPair()
          challenges[nonce] = eph
          val ephPubB64 = LanV2SecureChannel.encodePublicKey(eph.public)
          val sig = LanV2SecureChannel.signWithKey(
            keyPair.private,
            LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, now, businessId, ephPubB64),
          )
          200 to JSONObject()
            .put("nonce", nonce)
            .put("serverTimestamp", now)
            .put("serverPublicKey", serverPublicKeyB64)
            .put("businessId", businessId)
            .put("businessName", businessName)
            .put("serverSignature", sig)
            .put("protocolVersion", 2)
            .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
            .put("serverEphemeralPublicKey", ephPubB64)
            .put("serverEphemeralSignature", sig)
            .toString()
        }

        method == "POST" && path == "/api/v2/handshake/complete" -> {
          val req = JSONObject(body)
          val nonce = req.getString("challengeNonce")
          val eph = challenges.remove(nonce) ?: return 400 to """{"message":"Invalid challenge"}"""
          val deviceId = req.getString("deviceId")
          val biz = req.getString("businessId")
          val clientPub = req.getString("clientPublicKey")
          val clientEph = req.getString("clientEphemeralPublicKey")
          if (approvedDevices[deviceId] != clientPub) return 403 to """{"message":"Not approved"}"""
          val serverEphPub = LanV2SecureChannel.encodePublicKey(eph.public)
          val shared = LanV2SecureChannel.computeEcdhSharedSecret(eph.private, clientEph)
          val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphPub, clientEph)
          val hsSid = "HS-$nonce"
          val hsKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "HANDSHAKE_REPLY", hsSid, deviceId, biz)
          val sessionId = "sess_${UUID.randomUUID().toString().replace("-", "")}"
          val trafficKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "TRAFFIC", sessionId, deviceId, biz)
          sessions[sessionId] = SessionState(deviceId, clientPub, trafficKeys)
          val replyPlain = JSONObject().put("authorized", true).put("authToken", sessionId).put("message", "OK").toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            hsKeys, LanV2SecureChannel.DIR_S2C, hsSid, deviceId, biz, "/api/v2/handshake/complete", 1L, replyPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        method == "POST" && path == "/api/v2/transactions/push" -> {
          val env = OwnerV2JsonCodec.decodeSecureFrame(body) ?: return 400 to """{"message":"Bad frame"}"""
          val st = sessions[env.sessionId] ?: return 401 to """{"message":"Unknown session"}"""
          val plain = LanV2SecureChannel.decryptFrame(
            st.trafficKeys, LanV2SecureChannel.DIR_C2S, "/api/v2/transactions/push", env,
          )
          val req = JSONObject(plain)
          val txs = req.getJSONArray("transactions")
          val ackIds = JSONArray()
          for (i in 0 until txs.length()) {
            val tx = txs.getJSONObject(i)
            val id = tx.getString("id")
            val seq = tx.getLong("sequenceNumber")
            receivedSequences.add(id to seq)
            if (id !in omitAckForIds) {
              ackIds.put(id)
            }
          }
          val respPlain = JSONObject()
            .put("success", true)
            .put("acknowledgedIds", ackIds)
            .put("rejectedIds", JSONArray())
            .put("rejectedReasons", JSONArray())
            .put("message", "Processed")
            .put("serverTimestamp", now)
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            st.trafficKeys, LanV2SecureChannel.DIR_S2C, env.sessionId, st.deviceId,
            env.businessId, "/api/v2/transactions/push", st.nextS2cSeq++, respPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        else -> 404 to """{"message":"Not found"}"""
      }
    }

    private fun readLineCrLf(input: InputStream): String? {
      val buf = ByteArrayOutputStream(128)
      while (true) {
        val b = input.read()
        if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
        if (b == '\n'.code) return buf.toString(Charsets.UTF_8.name()).trimEnd('\r')
        buf.write(b)
      }
    }

    override fun close() {
      running.set(false)
      runCatching { serverSocket.close() }
      executor.shutdownNow()
    }
  }
}
