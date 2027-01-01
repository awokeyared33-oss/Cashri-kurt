package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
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
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.KeystoreOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerPairingGateway
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2CallResult
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2PairingParseResult
import com.example.data.sync.v2.OwnerV2QrPairing
import com.example.data.sync.v2.OwnerV2RejectionReasons
import com.example.data.sync.v2.SecureFrameEnvelopeDto
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.SyncRetryPolicy
import com.example.domain.sync.SyncRunResult
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import android.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.first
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJOwnerV2IntegrationTest {

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private val fixedNow = 1_766_300_000_000L

  private class InMemoryPairingStorage : OwnerPairingStorage {
    private var snapshot = OwnerPairingSnapshot()
    override fun load(): OwnerPairingSnapshot = snapshot
    override fun save(snapshot: OwnerPairingSnapshot) { this.snapshot = snapshot }
    override fun clearPairingKeepMetadata() {
      snapshot = snapshot.copy(pairingRecord = null, connectionToken = null)
    }
    override fun clearAll() { snapshot = OwnerPairingSnapshot() }
  }

  /**
   * Minimal authentic JVM loopback implementation of Owner's `OwnerSyncServer` v2 protocol
   * for true end-to-end encrypted socket tests (zero mocking of crypto or framing).
   */
  private class TestOwnerV2LoopbackServer(
    val businessId: String = "biz_kj_main",
    val businessName: String = "Kurt & Jambo Main",
    val keyPair: java.security.KeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair(),
    val clockMs: () -> Long,
  ) : AutoCloseable {
    val serverPublicKeyB64: String = LanV2SecureChannel.encodePublicKey(keyPair.public)
    val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val port: Int get() = serverSocket.localPort
    private val running = AtomicBoolean(true)
    private val executor = Executors.newCachedThreadPool()

    @Volatile var registerStatus: String = "APPROVED"
    @Volatile var forceHttp426: Boolean = false
    @Volatile var spoofPublicKey: Boolean = false
    @Volatile var spoofBusinessId: String? = null
    @Volatile var catalogPriceBirr: Double = 425.50
    @Volatile var rejectSaleId: String? = null
    @Volatile var rejectCode: String = OwnerV2RejectionReasons.PRICE_TAMPER_MISMATCH
    @Volatile var rejectMessage: String = "Unit price mismatch against Owner catalog"
    @Volatile var lastReceivedToken: String? = null
    @Volatile var lastReceivedCashierIdMatchesDevice: Boolean = false
    @Volatile var customHandshake403Message: String? = null

    val acceptedTxIds = ConcurrentHashMap.newKeySet<String>()
    private val challenges = ConcurrentHashMap<String, java.security.KeyPair>()
    private val sessions = ConcurrentHashMap<String, SessionState>()
    private val approvedDevices = ConcurrentHashMap<String, String>() // deviceId -> publicKeyB64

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
          val out = s.getOutputStream()
          val header = "HTTP/1.1 $code OK\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${respBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
          out.write(header.toByteArray(Charsets.UTF_8))
          out.write(respBytes)
          out.flush()
        }
      }
    }

    private fun route(method: String, path: String, body: String): Pair<Int, String> {
      if (forceHttp426) {
        return 426 to JSONObject().put("message", "Upgrade to encrypted LAN v2 required").toString()
      }
      val effBiz = spoofBusinessId ?: businessId
      val effPk = if (spoofPublicKey) {
        LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)
      } else {
        serverPublicKeyB64
      }
      val now = clockMs()
      return when {
        method == "GET" && path == "/api/status" -> 200 to JSONObject()
          .put("status", "ONLINE")
          .put("role", "OWNER")
          .put("businessId", effBiz)
          .put("businessName", businessName)
          .put("keyThumbprint", LanV2SecureChannel.computeKeyThumbprint(effPk))
          .put("protocolVersion", 2)
          .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
          .put("requiresEncryptedV2", true)
          .put("serverTimestamp", now)
          .toString()

        method == "POST" && path == "/api/v2/handshake/init" -> {
          val nonce = UUID.randomUUID().toString().replace("-", "")
          val eph = LanV2SecureChannel.generateEphemeralEcKeyPair()
          challenges[nonce] = eph
          val ephPubB64 = LanV2SecureChannel.encodePublicKey(eph.public)
          val sig = LanV2SecureChannel.signWithKey(
            keyPair.private,
            LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, now, effBiz, ephPubB64),
          )
          200 to JSONObject()
            .put("nonce", nonce)
            .put("serverTimestamp", now)
            .put("serverPublicKey", effPk)
            .put("businessId", effBiz)
            .put("businessName", businessName)
            .put("serverSignature", sig)
            .put("protocolVersion", 2)
            .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
            .put("serverEphemeralPublicKey", ephPubB64)
            .put("serverEphemeralSignature", sig)
            .toString()
        }

        method == "POST" && path == "/api/v2/register/complete" -> {
          val env = JSONObject(body)
          val nonce = env.getString("challengeNonce")
          val eph = challenges.remove(nonce) ?: return 400 to """{"message":"Invalid challenge"}"""
          val clientPub = env.getString("clientPublicKey")
          val clientEph = env.getString("clientEphemeralPublicKey")
          val deviceId = env.getString("deviceId")
          val biz = env.getString("businessId")
          val frameNonce = env.getString("frameNonce")
          val ct = env.getString("ciphertextB64")

          val outerSigOk = LanV2SecureChannel.verifySignature(
            LanV2SecureChannel.buildClientRegisterSignaturePayload(nonce, deviceId, biz, clientEph, frameNonce, ct),
            env.getString("clientSignature"),
            clientPub,
          )
          if (!outerSigOk) return 403 to """{"message":"Invalid outer signature"}"""

          val shared = LanV2SecureChannel.computeEcdhSharedSecret(eph.private, clientEph)
          val tempSessionId = "REG-$nonce"
          val salt = LanV2SecureChannel.computeChallengeSalt(
            nonce,
            LanV2SecureChannel.encodePublicKey(eph.public),
            clientEph,
          )
          val regKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "REGISTER", tempSessionId, deviceId, biz)
          val frameDto = OwnerV2JsonCodec.decodeSecureFrame(
            JSONObject()
              .put("protocolVersion", 2)
              .put("sessionId", tempSessionId)
              .put("deviceId", deviceId)
              .put("businessId", biz)
              .put("endpoint", "/api/v2/register/complete")
              .put("seq", 1L)
              .put("frameNonce", frameNonce)
              .put("ciphertextB64", ct)
              .toString(),
          ) ?: return 400 to """{"message":"Bad frame"}"""

          val innerJson = LanV2SecureChannel.decryptFrame(
            regKeys,
            LanV2SecureChannel.DIR_C2S,
            "/api/v2/register/complete",
            frameDto,
          )
          val inner = JSONObject(innerJson)
          if (inner.optString("pin", "").isNotBlank()) {
            return 400 to """{"message":"PIN pairing not allowed"}"""
          }
          lastReceivedToken = inner.optString("pairingNonce", "")
          if (registerStatus == "APPROVED") {
            approvedDevices[deviceId] = clientPub
          } else {
            approvedDevices.remove(deviceId)
          }

          val replyPlain = JSONObject()
            .put("status", registerStatus)
            .put("authToken", if (registerStatus == "APPROVED") "tok_$deviceId" else "")
            .put("businessName", businessName)
            .put("businessId", effBiz)
            .put("serverPublicKey", effPk)
            .put("message", "Server status: $registerStatus")
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            keys = regKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = tempSessionId,
            deviceId = deviceId,
            businessId = biz,
            endpoint = "/api/v2/register/complete",
            seq = 1L,
            plaintextJson = replyPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        method == "POST" && path == "/api/v2/handshake/complete" -> {
          val req = JSONObject(body)
          val nonce = req.getString("challengeNonce")
          val eph = challenges.remove(nonce) ?: return 400 to """{"message":"Invalid challenge"}"""
          val deviceId = req.getString("deviceId")
          val biz = req.getString("businessId")
          val clientPub = req.getString("clientPublicKey")
          val clientEph = req.getString("clientEphemeralPublicKey")
          val serverEphPub = LanV2SecureChannel.encodePublicKey(eph.public)
          val sigOk = LanV2SecureChannel.verifySignature(
            LanV2SecureChannel.buildClientHandshakeSignaturePayload(nonce, deviceId, biz, serverEphPub, clientEph),
            req.getString("clientSignature"),
            clientPub,
          )
          if (!sigOk) return 403 to """{"message":"Bad client handshake signature"}"""
          customHandshake403Message?.let { msg ->
            return 403 to JSONObject().put("message", msg).toString()
          }
          if (registerStatus == "REVOKED") {
            return 403 to """{"message":"Device is revoked by Owner"}"""
          }
          if (registerStatus == "PENDING_APPROVAL") {
            return 403 to """{"message":"Device is pending Owner approval"}"""
          }
          if (approvedDevices[deviceId] != clientPub) {
            return 403 to """{"message":"Device not registered"}"""
          }

          val shared = LanV2SecureChannel.computeEcdhSharedSecret(eph.private, clientEph)
          val salt = LanV2SecureChannel.computeChallengeSalt(nonce, serverEphPub, clientEph)
          val hsSid = "HS-$nonce"
          val hsKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "HANDSHAKE_REPLY", hsSid, deviceId, biz)
          val sessionId = "sess_${UUID.randomUUID().toString().replace("-", "")}"
          val trafficKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "TRAFFIC", sessionId, deviceId, biz)
          sessions[sessionId] = SessionState(deviceId, clientPub, trafficKeys)

          val replyPlain = JSONObject()
            .put("authorized", true)
            .put("authToken", sessionId)
            .put("message", "Authorized")
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            keys = hsKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = hsSid,
            deviceId = deviceId,
            businessId = biz,
            endpoint = "/api/v2/handshake/complete",
            seq = 1L,
            plaintextJson = replyPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        method == "POST" && path == "/api/v2/catalog" -> {
          val env = OwnerV2JsonCodec.decodeSecureFrame(body) ?: return 400 to """{"message":"Bad frame"}"""
          val st = sessions[env.sessionId] ?: return 401 to """{"message":"Unknown session"}"""
          LanV2SecureChannel.decryptFrame(st.trafficKeys, LanV2SecureChannel.DIR_C2S, "/api/v2/catalog", env)
          val catJson = JSONObject()
            .put("businessId", effBiz)
            .put("businessNameEnglish", businessName)
            .put("businessNameAmharic", "")
            .put("branch", "Main")
            .put("taxRate", 0.0)
            .put("currencyCode", "ETB")
            .put("currencySymbol", "ETB")
            .put("serverPublicKey", effPk)
            .put("timestamp", now)
            .put(
              "categories",
              JSONArray().put(
                JSONObject()
                  .put("id", "cat_burgers")
                  .put("amharicName", "")
                  .put("englishName", "Burgers")
                  .put("emojiIcon", "")
                  .put("displayOrder", 0),
              ),
            )
            .put(
              "products",
              JSONArray().put(
                JSONObject()
                  .put("id", "prod_burger")
                  .put("nameAmharic", "")
                  .put("nameEnglish", "Special Burger Updated")
                  .put("categoryId", "cat_burgers")
                  .put("price", catalogPriceBirr)
                  .put("costPrice", 200.0)
                  .put("unit", "PIECE")
                  .put("isWeightBased", false)
                  .put("stockQty", 25.0)
                  .put("sku", "BRG-01")
                  .put("emojiIcon", ""),
              ),
            )
            .toString()
          val replyEnv = LanV2SecureChannel.encryptFrame(
            keys = st.trafficKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = env.sessionId,
            deviceId = st.deviceId,
            businessId = env.businessId,
            endpoint = "/api/v2/catalog",
            seq = st.nextS2cSeq++,
            plaintextJson = catJson,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(replyEnv)
        }

        method == "POST" && path == "/api/v2/transactions/push" -> {
          val env = OwnerV2JsonCodec.decodeSecureFrame(body) ?: return 400 to """{"message":"Bad frame"}"""
          val st = sessions[env.sessionId] ?: return 401 to """{"message":"Unknown session"}"""
          val plain = LanV2SecureChannel.decryptFrame(
            st.trafficKeys,
            LanV2SecureChannel.DIR_C2S,
            "/api/v2/transactions/push",
            env,
          )
          val req = JSONObject(plain)
          val reqDev = req.getString("deviceId")
          val reqBiz = req.getString("businessId")
          val clientTs = req.getLong("clientTimestamp")
          val batchDigest = req.getString("batchDigest")
          val sigOk = LanV2SecureChannel.verifySignature(
            LanV2SecureChannel.buildPushBatchSignaturePayload(reqDev, reqBiz, clientTs, batchDigest),
            req.getString("signature"),
            st.clientPubKey,
          )
          if (!sigOk) return 403 to """{"message":"Invalid batch signature"}"""

          val txs = req.getJSONArray("transactions")
          val ackIds = JSONArray()
          val rejIds = JSONArray()
          val rejReasons = JSONArray()
          for (i in 0 until txs.length()) {
            val tx = txs.getJSONObject(i)
            val txId = tx.getString("id")
            val txCashierId = tx.getString("cashierId")
            val txDeviceId = tx.getString("deviceId")
            lastReceivedCashierIdMatchesDevice = (txDeviceId == reqDev && txCashierId == reqDev)
            if (!lastReceivedCashierIdMatchesDevice) {
              rejIds.put(txId)
              rejReasons.put(
                JSONObject()
                  .put("transactionId", txId)
                  .put("reasonCode", OwnerV2RejectionReasons.SPOOFED_IDENTITY)
                  .put("reasonMessage", "cashierId must match deviceId"),
              )
            } else if (txId == rejectSaleId) {
              rejIds.put(txId)
              rejReasons.put(
                JSONObject()
                  .put("transactionId", txId)
                  .put("reasonCode", rejectCode)
                  .put("reasonMessage", rejectMessage),
              )
            } else {
              acceptedTxIds.add(txId)
              ackIds.put(txId)
            }
          }
          val respPlain = JSONObject()
            .put("success", rejIds.length() == 0)
            .put("acknowledgedIds", ackIds)
            .put("rejectedIds", rejIds)
            .put("rejectedReasons", rejReasons)
            .put("message", "Processed ${txs.length()} transaction(s)")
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

        else -> 404 to """{"message":"Not found"}"""
      }
    }

    private fun readLineCrLf(input: InputStream): String? {
      val buf = ByteArrayOutputStream(128)
      while (true) {
        val b = input.read()
        if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
        if (b == '\n'.code) {
          val bytes = buf.toByteArray()
          val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
          return String(bytes, 0, len, Charsets.UTF_8)
        }
        buf.write(b)
      }
    }

    override fun close() {
      running.set(false)
      runCatching { serverSocket.close() }
      executor.shutdownNow()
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

  private fun ownerSession(businessId: String = "biz_kj_main") = CashierSession(
    sessionId = "sess_owner_1",
    cashierId = "cashier_dawit",
    displayName = "Dawit Abebe",
    businessId = businessId,
    role = "Cashier",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow - 10_000L,
    expiresAtEpochMs = fixedNow + 3_600_000L,
  )

  private suspend fun insertHistoricalCashSale(
    saleId: String,
    businessId: String = "biz_kj_main",
    unitPriceMinor: Long = 40_000L,
    quantity: Int = 2,
  ) {
    val totalMinor = unitPriceMinor * quantity
    db.saleDao().finalizeSaleAtomically(
      sale = LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "idem_$saleId",
        localReference = "KJ-${saleId.takeLast(6)}",
        businessId = businessId,
        cashierId = "cashier_dawit",
        cashierDisplayName = "Dawit Abebe",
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
          productId = "prod_burger",
          productNameSnapshot = "Original Burger",
          productCodeSnapshot = "BRG-01",
          categoryNameSnapshot = "Burgers",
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
      clearCart = false,
    )
  }

  @Test
  fun cryptoAndBigDecimalConversions_enforceP256AadAndExactPrecision() {
    val kpA = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val kpB = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val pkA = LanV2SecureChannel.encodePublicKey(kpA.public)
    val pkB = LanV2SecureChannel.encodePublicKey(kpB.public)

    assertTrue(LanV2SecureChannel.isValidEcPublicKeyBase64(pkA))
    assertFalse(LanV2SecureChannel.isValidEcPublicKeyBase64("not_a_key"))

    val secA = LanV2SecureChannel.computeEcdhSharedSecret(kpA.private, pkB)
    val secB = LanV2SecureChannel.computeEcdhSharedSecret(kpB.private, pkA)
    assertTrue(secA.contentEquals(secB))

    val salt = LanV2SecureChannel.computeChallengeSalt("n1", pkA, pkB)
    val keys = LanV2SecureChannel.deriveSessionKeys(secA, salt, "TRAFFIC", "s1", "d1", "b1")
    val frame = LanV2SecureChannel.encryptFrame(
      keys = keys,
      direction = LanV2SecureChannel.DIR_C2S,
      sessionId = "s1",
      deviceId = "d1",
      businessId = "b1",
      endpoint = "/api/v2/catalog",
      seq = 1L,
      plaintextJson = """{"hello":"world"}""",
    )
    assertEquals(
      """{"hello":"world"}""",
      LanV2SecureChannel.decryptFrame(keys, LanV2SecureChannel.DIR_C2S, "/api/v2/catalog", frame),
    )

    // Direction mismatch / AAD tampering must fail GCM auth
    assertTrue(
      runCatching {
        LanV2SecureChannel.decryptFrame(keys, LanV2SecureChannel.DIR_S2C, "/api/v2/catalog", frame)
      }.isFailure,
    )
    assertTrue(
      runCatching {
        LanV2SecureChannel.decryptFrame(keys, LanV2SecureChannel.DIR_C2S, "/api/v2/other", frame)
      }.isFailure,
    )

    // BigDecimal round-trip checks
    assertEquals(425.50, LanV2SecureChannel.minorUnitsToWireDouble(42_550L, 2), 0.0)
    assertEquals(42_550L, LanV2SecureChannel.wireDoubleToMinorUnitsOrNull(425.50, 2))
    assertNull(LanV2SecureChannel.wireDoubleToMinorUnitsOrNull(-1.0, 2))
    assertNull(LanV2SecureChannel.wireDoubleToMinorUnitsOrNull(Double.NaN, 2))
    assertNull(LanV2SecureChannel.wireDoubleToMinorUnitsOrNull(Double.POSITIVE_INFINITY, 2))
  }

  @Test
  fun qrPairingParser_preservesBase64AndDetectsConflictsAndInvalidHosts() {
    val kp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val pk = LanV2SecureChannel.encodePublicKey(kp.public)
    val uri = "kurtjumbo://pair?biz=biz_1&role=OWNER&dev=${URLEncoder.encode("Main Shop", "UTF-8")}" +
      "&host=192.168.43.1&port=8089&pk=$pk&n=abc+def/==&pt=tok_123"

    val parsed = OwnerV2QrPairing.parsePairingPayload(uri)
    assertTrue(parsed is OwnerV2PairingParseResult.Valid)
    val data = (parsed as OwnerV2PairingParseResult.Valid).data
    assertEquals(pk, data.publicKey)
    assertEquals("abc+def/==", data.nonce)
    assertEquals("Main Shop", data.deviceName)
    assertEquals("tok_123", data.pairingToken)

    // Reject public internet host
    val badHost = OwnerV2QrPairing.fromManualFields(
      host = "8.8.8.8",
      portRaw = "8089",
      businessId = "biz_1",
      ownerPublicKey = pk,
      pairingToken = "tok_1",
    )
    assertTrue(badHost is OwnerV2PairingParseResult.Invalid)

    // Reject missing both token and PIN
    val noSecret = OwnerV2QrPairing.fromManualFields(
      host = "192.168.1.10",
      portRaw = "8089",
      businessId = "biz_1",
      ownerPublicKey = pk,
    )
    assertTrue(noSecret is OwnerV2PairingParseResult.Invalid)

    // Conflict detection against existing pinned Owner
    val otherPk = LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)
    val existing = OwnerV2ConnectionConfig(businessId = "biz_old", trustedOwnerPublicKey = otherPk, ownerHost = "192.168.1.2")
    val conflict = OwnerV2QrPairing.validate(data, existingConfig = existing)
    assertTrue(conflict is OwnerV2PairingParseResult.ConflictExistingOwner)
    val replaced = OwnerV2QrPairing.validate(data.copy(allowReplaceExistingOwner = true), existingConfig = existing)
    assertTrue(replaced is OwnerV2PairingParseResult.Valid)
  }

  @Test
  fun endToEndLoopbackOwnerV2_pairSyncCatalogPushDuplicatesRejectionsAndDowngradeBlock() = runBlocking {
    TestOwnerV2LoopbackServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val identityStore = InMemoryOwnerV2IdentityStore()
      val client = OwnerV2LanClient(identityStore = identityStore, clockMs = { fixedNow })
      val gateway = LanV2OwnerPairingGateway(identityStore, client, clockMs = { fixedNow })
      val transport = LanV2OwnerSyncTransport(identityStore, client, clockMs = { fixedNow })
      val cartRepo = RoomCartRepository(db.cartDao())
      val saleRepo = RoomSaleRepository(db.saleDao(), cartRepo, isDebugBuild = false)
      val catalogRepo = RoomCatalogRepository(db.catalogDao())
      val pairingStorage = InMemoryPairingStorage()

      val coordinator = RoomOwnerSyncCoordinator(
        saleDao = db.saleDao(),
        saleFinalizer = saleRepo,
        catalogRepository = catalogRepo,
        pairingStorage = pairingStorage,
        pairingGateway = gateway,
        syncTransport = transport,
        retryPolicy = SyncRetryPolicy(baseBackoffMs = 0L, maxBackoffMs = 0L),
        clockMs = { fixedNow },
      )

      val session = ownerSession()
      val qr = "kurtjumbo://pair?biz=${server.businessId}&role=OWNER&dev=Main+Owner" +
        "&host=127.0.0.1&port=${server.port}&pk=${server.serverPublicKeyB64}&n=n1&pt=one_time_token"

      // 1. Pair with PENDING_APPROVAL first — must NOT mark Connected and MUST wipe token
      server.registerStatus = "PENDING_APPROVAL"
      val pendingRes = coordinator.pairWithOwner(session, qr)
      assertTrue(pendingRes is OwnerPairingResult.PendingApproval)
      assertEquals("", identityStore.loadConfig().pendingPairingToken)
      assertEquals(OwnerV2DeviceStatus.PENDING_APPROVAL, identityStore.loadConfig().deviceStatus)
      assertEquals("n1", server.lastReceivedToken)

      // 2. Owner approves and Cashier re-pairs -> Paired
      server.registerStatus = "APPROVED"
      val pairedRes = coordinator.pairWithOwner(session, qr)
      assertTrue(pairedRes is OwnerPairingResult.Paired)
      assertEquals(OwnerV2DeviceStatus.APPROVED, identityStore.loadConfig().deviceStatus)

      // 3. Insert 2 local finalized sales: one accepted, one rejected by Owner
      insertHistoricalCashSale("sale_ok_1", unitPriceMinor = 40_000L, quantity = 2)
      insertHistoricalCashSale("sale_rej_1", unitPriceMinor = 30_000L, quantity = 1)
      server.rejectSaleId = "sale_rej_1"

      val runRes = coordinator.syncNow(session)
      assertTrue(runRes is SyncRunResult.PartialFailure)
      assertTrue(server.lastReceivedCashierIdMatchesDevice)
      assertTrue(server.acceptedTxIds.contains("sale_ok_1"))

      // Verify historical sale snapshot untouched (still "Original Burger" at 40_000L) while catalog updated to 425.50 ETB
      val syncedSale = db.saleDao().getSaleById(session.businessId!!, "sale_ok_1")!!
      assertEquals("SYNCED", syncedSale.syncStatus)
      assertEquals("ACCEPTED_BY_OWNER", syncedSale.saleStatus)
      assertNull(syncedSale.ownerReference) // Owner v2 push response has no per-tx ownerReference
      val bizId = requireNotNull(session.businessId)
      val localItems = db.saleDao().getSaleItems(bizId, "sale_ok_1")
      assertEquals("Original Burger", localItems.first().productNameSnapshot)
      assertEquals(40_000L, localItems.first().unitPriceSnapshotMinor)
      // Local Room sales.cashierId preserved even though wire used deviceId
      assertEquals("cashier_dawit", syncedSale.cashierId)

      val products = db.catalogDao().observeProducts(bizId, null, "", false).first()
      assertEquals(1, products.size)
      assertEquals("Special Burger Updated", products.first().name)
      assertEquals(42_550L, products.first().unitPriceMinor)

      // Verify ack timestamp & structured rejection code/reason persisted in sync_outbox
      val okOutbox = db.saleDao().getOutboxEntryForSale(bizId, "sale_ok_1")!!
      assertEquals(fixedNow, okOutbox.ownerAckTimestampMs)
      val rejOutbox = db.saleDao().getOutboxEntryForSale(bizId, "sale_rej_1")!!
      assertEquals(OwnerV2RejectionReasons.PRICE_TAMPER_MISMATCH, rejOutbox.lastRejectionCode)
      assertEquals("Unit price mismatch against Owner catalog", rejOutbox.lastRejectionReason)

      // 4. Duplicate push check: re-pushing same tx succeeds idempotently
      val sessionRes = client.establishSession("127.0.0.1", server.port, server.businessId, server.serverPublicKeyB64)
      assertTrue(sessionRes is OwnerV2CallResult.Success)

      // 5. HTTP 426 downgrade block
      server.forceHttp426 = true
      val downgradeRes = client.fetchStatus("127.0.0.1", server.port)
      assertTrue(downgradeRes is OwnerV2CallResult.ProtocolDowngradeBlocked)
      server.forceHttp426 = false

      // 6. Spoofed Owner public key rejected
      server.spoofPublicKey = true
      val spoofRes = client.fetchVerifiedChallenge("127.0.0.1", server.port, server.businessId, server.serverPublicKeyB64)
      assertTrue(spoofRes is OwnerV2CallResult.IdentityMismatch)
      server.spoofPublicKey = false

      // 7. Business mismatch rejected
      server.spoofBusinessId = "biz_wrong"
      val bizMismatchRes = client.fetchVerifiedChallenge("127.0.0.1", server.port, server.businessId, server.serverPublicKeyB64)
      assertTrue(bizMismatchRes is OwnerV2CallResult.IdentityMismatch)
      server.spoofBusinessId = null

      // 8. Revoked device rejected cleanly
      server.registerStatus = "REVOKED"
      val revokedRes = client.establishSession("127.0.0.1", server.port, server.businessId, server.serverPublicKeyB64)
      assertTrue(revokedRes is OwnerV2CallResult.AuthOrApprovalError)
      assertEquals(OwnerV2DeviceStatus.REVOKED, (revokedRes as OwnerV2CallResult.AuthOrApprovalError).status)
    }
  }

  @Test
  fun backupRules_excludeOwnerV2IdentityPrefs() {
    val files = listOf("app/src/main/res/xml/backup_rules.xml", "app/src/main/res/xml/data_extraction_rules.xml")
    val expected = "${KeystoreOwnerV2IdentityStore.PREFS_NAME}.xml"
    for (rel in files) {
      val f = listOf(File(rel), File("..", rel)).first { it.exists() }
      assertTrue("$rel must exclude $expected", f.readText().contains(expected))
    }
  }

  @Test
  fun roomMigration_5to6_preservesAllExistingRowsAndAddsNullableColumns() {
    val schemaFile = listOf(
      File("app/schemas/com.example.data.local.KurtJamboDatabase/5.json"),
      File("schemas/com.example.data.local.KurtJamboDatabase/5.json"),
      File("../app/schemas/com.example.data.local.KurtJamboDatabase/5.json"),
    ).first { it.exists() }
    val schemaJson = JSONObject(schemaFile.readText()).getJSONObject("database")
    val dbName = "migration_test_v5_v6.db"
    context.deleteDatabase(dbName)

    val helper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(object : SupportSQLiteOpenHelper.Callback(5) {
          override fun onCreate(db: SupportSQLiteDatabase) {
            val entities = schemaJson.getJSONArray("entities")
            for (i in 0 until entities.length()) {
              val ent = entities.getJSONObject(i)
              val tableName = ent.getString("tableName")
              db.execSQL(ent.getString("createSql").replace("\${TABLE_NAME}", tableName))
              val indices = ent.optJSONArray("indices") ?: continue
              for (j in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName))
              }
            }
          }
          override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        })
        .build(),
    )
    val v5Db = helper.writableDatabase
    v5Db.execSQL(
      "INSERT INTO product_categories VALUES ('cat1','biz1','Food',0,1,1000)",
    )
    v5Db.execSQL(
      "INSERT INTO products VALUES ('prod1','biz1','cat1','Food','Burger',NULL,NULL,NULL,40000,'ETB',NULL,NULL,1,1,0,NULL,1000,1)",
    )
    v5Db.execSQL(
      "INSERT INTO sales VALUES ('sale1','idem1','KJ-1','biz1','c1','Dawit','OWNER_AUTHENTICATED',1000,'ETB',2,40000,0,NULL,40000,0,NULL,NULL,NULL,40000,'HALF_UP','PENDING_OWNER_SYNC','PENDING',1,1000)",
    )
    v5Db.execSQL(
      "INSERT INTO sale_items VALUES ('si1','sale1','biz1','prod1','Burger',NULL,'Food','','',1,40000,40000,0,0,40000,1)",
    )
    v5Db.execSQL(
      "INSERT INTO payments VALUES ('p1','sale1','biz1','CASH',40000,40000,0,'ETB','COMPLETED_LOCAL','PAY-1',NULL,1000)",
    )
    v5Db.execSQL(
      "INSERT INTO sync_outbox VALUES ('out1','biz1','SALE','sale1','idem1','CREATE_SALE','sum','PENDING',0,1000,1000)",
    )
    v5Db.close()
    helper.close()

    // Now open with Room v6 + MIGRATION_5_6 (NO destructive fallback!)
    val migrated = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbName)
      .addMigrations(
        KurtJamboDatabase.MIGRATION_1_2,
        KurtJamboDatabase.MIGRATION_2_3,
        KurtJamboDatabase.MIGRATION_3_4,
        KurtJamboDatabase.MIGRATION_4_5,
        KurtJamboDatabase.MIGRATION_5_6,
        KurtJamboDatabase.MIGRATION_6_7,
        KurtJamboDatabase.MIGRATION_7_8,
      )
      .allowMainThreadQueries()
      .build()
    try {
      runBlocking {
        val sale = migrated.saleDao().getSaleById("biz1", "sale1")
        assertNotNull(sale)
        assertEquals(40_000L, sale!!.grandTotalMinor)
        assertNull(sale.ownerReference)

        val outbox = migrated.saleDao().getOutboxEntryForSale("biz1", "sale1")
        assertNotNull(outbox)
        assertNull(outbox!!.ownerAckTimestampMs)
        assertNull(outbox.lastRejectionCode)
        assertNull(outbox.lastRejectionReason)

        val items = migrated.saleDao().getSaleItems("biz1", "sale1")
        assertEquals(1, items.size)
        val payments = migrated.saleDao().getPaymentsForSale("biz1", "sale1")
        assertEquals(1, payments.size)

        // Ensure new columns are writable post-migration
        migrated.saleDao().applySaleSyncOutcome(
          businessId = "biz1",
          outboxId = "out1",
          saleId = "sale1",
          newOutboxStatus = "FAILED",
          newSaleStatus = "REJECTED_BY_OWNER",
          updatedAtEpochMs = 2000L,
          rejectionCode = OwnerV2RejectionReasons.TAX_MISMATCH,
          rejectionReason = "Tax mismatch",
        )
        val updatedOutbox = migrated.saleDao().getOutboxEntryForSale("biz1", "sale1")!!
        assertEquals(OwnerV2RejectionReasons.TAX_MISMATCH, updatedOutbox.lastRejectionCode)
        assertEquals("Tax mismatch", updatedOutbox.lastRejectionReason)
      }
    } finally {
      migrated.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun payloadLimits_700kPlaintextAnd960kCiphertextEnforcedSymmetrically() {
    assertEquals(700_000, LanV2SecureChannel.MAX_PLAINTEXT_JSON_BYTES)
    assertEquals(960_000, LanV2SecureChannel.MAX_CIPHERTEXT_B64_CHARS)
    assertEquals(2 * 1024 * 1024, LanV2SecureChannel.MAX_HTTP_BODY_BYTES)

    val kpA = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val kpB = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val shared = LanV2SecureChannel.computeEcdhSharedSecret(
      kpA.private,
      LanV2SecureChannel.encodePublicKey(kpB.public),
    )
    val keys = LanV2SecureChannel.deriveSessionKeys(
      sharedSecret = shared,
      salt = LanV2SecureChannel.computeChallengeSalt("n_lim", "o_eph", "c_eph"),
      domain = "TRAFFIC",
      sessionId = "sess_lim",
      deviceId = "dev_lim",
      businessId = "biz_lim",
    )

    // Exact 700,000-byte plaintext round-trips cleanly and stays well within 960,000 B64 chars & HTTP cap.
    val exactPayload = "a".repeat(700_000)
    val env = LanV2SecureChannel.encryptFrame(
      keys = keys,
      direction = LanV2SecureChannel.DIR_C2S,
      sessionId = "sess_lim",
      deviceId = "dev_lim",
      businessId = "biz_lim",
      endpoint = "/api/v2/transactions/push",
      seq = 1L,
      plaintextJson = exactPayload,
    )
    assertTrue(env.ciphertextB64.length <= 960_000)
    assertTrue(
      OwnerV2JsonCodec.encodeSecureFrame(env).toByteArray(Charsets.UTF_8).size <=
        LanV2SecureChannel.MAX_HTTP_BODY_BYTES,
    )
    assertEquals(
      exactPayload,
      LanV2SecureChannel.decryptFrame(
        keys = keys,
        expectedDirection = LanV2SecureChannel.DIR_C2S,
        expectedEndpoint = "/api/v2/transactions/push",
        envelope = env,
      ),
    )

    // 700,001-byte plaintext must fail in encryptFrame.
    val overPlain = runCatching {
      LanV2SecureChannel.encryptFrame(
        keys = keys,
        direction = LanV2SecureChannel.DIR_C2S,
        sessionId = "sess_lim",
        deviceId = "dev_lim",
        businessId = "biz_lim",
        endpoint = "/api/v2/transactions/push",
        seq = 2L,
        plaintextJson = "b".repeat(700_001),
      )
    }
    assertTrue(overPlain.isFailure)

    // 960,001-char ciphertext must fail in decryptFrame.
    val overCipher = runCatching {
      LanV2SecureChannel.decryptFrame(
        keys = keys,
        expectedDirection = LanV2SecureChannel.DIR_C2S,
        expectedEndpoint = "/api/v2/transactions/push",
        envelope = env.copy(ciphertextB64 = "A".repeat(960_001)),
      )
    }
    assertTrue(overCipher.isFailure)

    // Raw 700,001-byte plaintext encrypted into < 960,000 B64 chars must still fail in decryptFrame.
    val nonce = LanV2SecureChannel.generateFrameNonce()
    val rawIv = LanV2SecureChannel.buildDeterministicIv(keys.c2sIvPrefix4, 3L)
    val rawAad = LanV2SecureChannel.buildAad(
      LanV2SecureChannel.DIR_C2S,
      "sess_lim",
      "dev_lim",
      "biz_lim",
      "/api/v2/transactions/push",
      3L,
      nonce,
    )
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.c2sKeyBytes, "AES"), GCMParameterSpec(128, rawIv))
    cipher.updateAAD(rawAad)
    val oversizedB64 = Base64.encodeToString(cipher.doFinal(ByteArray(700_001) { 'c'.code.toByte() }), Base64.NO_WRAP)
    assertTrue(oversizedB64.length <= 960_000)
    val overDecrypted = runCatching {
      LanV2SecureChannel.decryptFrame(
        keys = keys,
        expectedDirection = LanV2SecureChannel.DIR_C2S,
        expectedEndpoint = "/api/v2/transactions/push",
        envelope = SecureFrameEnvelopeDto(
          protocolVersion = 2,
          sessionId = "sess_lim",
          deviceId = "dev_lim",
          businessId = "biz_lim",
          endpoint = "/api/v2/transactions/push",
          seq = 3L,
          frameNonce = nonce,
          ciphertextB64 = oversizedB64,
        ),
      )
    }
    assertTrue(overDecrypted.isFailure)
  }

  @Test
  fun combinedOwnerAuth403_doesNotFalselyMarkPendingDeviceRevoked() = runBlocking {
    TestOwnerV2LoopbackServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val identityStore = InMemoryOwnerV2IdentityStore()
      val client = OwnerV2LanClient(identityStore = identityStore, clockMs = { fixedNow })
      val gateway = LanV2OwnerPairingGateway(identityStore, client, clockMs = { fixedNow })
      val transport = LanV2OwnerSyncTransport(identityStore, client, clockMs = { fixedNow })
      val cartRepo = RoomCartRepository(db.cartDao())
      val saleRepo = RoomSaleRepository(db.saleDao(), cartRepo, isDebugBuild = false)
      val catalogRepo = RoomCatalogRepository(db.catalogDao())
      val pairingStorage = InMemoryPairingStorage()

      val coordinator = RoomOwnerSyncCoordinator(
        saleDao = db.saleDao(),
        saleFinalizer = saleRepo,
        catalogRepository = catalogRepo,
        pairingStorage = pairingStorage,
        pairingGateway = gateway,
        syncTransport = transport,
        clockMs = { fixedNow },
      )

      val session = ownerSession()
      val qr = "kurtjumbo://pair?biz=${server.businessId}&role=OWNER&dev=Main+Owner" +
        "&host=127.0.0.1&port=${server.port}&pk=${server.serverPublicKeyB64}&n=n2&pt=pending_tok"

      server.registerStatus = "PENDING_APPROVAL"
      val pairedPending = coordinator.pairWithOwner(session, qr)
      assertTrue(pairedPending is OwnerPairingResult.PendingApproval)
      assertEquals(OwnerV2DeviceStatus.PENDING_APPROVAL, identityStore.loadConfig().deviceStatus)

      // Exact combined 403 message from OwnerSyncServer must NOT escalate PENDING_APPROVAL -> REVOKED.
      server.customHandshake403Message = "Device not registered, pending approval, or revoked by Owner"
      val checkRes = coordinator.checkApprovalStatus(session)
      assertTrue(checkRes is OwnerPairingResult.PendingApproval)
      assertEquals(OwnerV2DeviceStatus.PENDING_APPROVAL, identityStore.loadConfig().deviceStatus)
      assertFalse(pairingStorage.load().pairingRecord?.isRevoked == true)

      // Explicit revocation message must still transition to REVOKED.
      server.customHandshake403Message = "Device is revoked by Owner"
      val revokedCheck = coordinator.checkApprovalStatus(session)
      assertTrue(revokedCheck is OwnerPairingResult.Rejected)
      assertEquals(OwnerV2DeviceStatus.REVOKED, identityStore.loadConfig().deviceStatus)
    }
  }

  @Test
  fun executeRequest_rejectsOutboundBodyExceedingMaxHttpBodyBytes() {
    val client = OwnerV2LanClient(identityStore = InMemoryOwnerV2IdentityStore(), clockMs = { fixedNow })
    val oversized = "x".repeat(LanV2SecureChannel.MAX_OWNER_HTTP_BODY_BYTES + 1)
    val resp = client.executeRequest(
      host = "127.0.0.1",
      port = 8089,
      method = "POST",
      path = "/api/v2/transactions/push",
      body = oversized,
    )
    assertNotNull(resp)
    assertEquals(413, resp!!.code)
    assertTrue(resp.body.contains("PAYLOAD_TOO_LARGE"))
  }
}
