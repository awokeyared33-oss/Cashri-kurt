package com.example

import com.example.data.sync.v2.InMemoryOwnerV2CatalogVersionStore
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2OwnerSyncTransport
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2CallResult
import com.example.data.sync.v2.OwnerV2CashierAuthRepository
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2ErrorCodes
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2Session
import com.example.data.sync.v2.SecureFrameEnvelopeDto
import com.example.data.sync.v2.SessionRefreshRequestWireDto
import com.example.data.sync.v2.SessionRefreshResponseWireDto
import com.example.domain.auth.AuthResult
import com.example.domain.payment.PaymentMethod
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncLineItemPayload
import com.example.domain.sync.SaleSyncPayload
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJOwnerV10RefreshSecurityTest {

  private val bizId = "biz_v10_sec"
  private val deviceId = "dev_v10_sec"
  private val fakeNowMs = 1_760_000_000_000L

  private fun buildIdentityStore(
    port: Int,
    ownerPkB64: String,
    pendingSequences: Map<String, Long> = emptyMap(),
    nextSeq: Long = 1L,
  ): InMemoryOwnerV2IdentityStore = InMemoryOwnerV2IdentityStore(
    initialConfig = OwnerV2ConnectionConfig(
      deviceId = deviceId,
      ownerHost = "127.0.0.1",
      ownerPort = port,
      businessId = bizId,
      trustedOwnerPublicKey = ownerPkB64,
      deviceStatus = OwnerV2DeviceStatus.APPROVED,
      nextTxSequenceNumber = nextSeq,
      pendingSaleSequences = pendingSequences,
    ),
  )

  private fun makeSession(
    port: Int,
    ownerPkB64: String,
    sessionId: String = "sess_old_1",
    refreshRecommended: Boolean = true,
  ): Pair<OwnerV2Session, LanV2SecureChannel.SessionKeys> {
    val serverKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val clientKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val secret = LanV2SecureChannel.computeEcdhSharedSecret(
      clientKp.private,
      LanV2SecureChannel.encodePublicKey(serverKp.public),
    )
    val salt = LanV2SecureChannel.computeChallengeSalt(
      challengeNonce = "n_v10",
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
      host = "127.0.0.1",
      port = port,
      trustedOwnerPublicKey = ownerPkB64,
      trafficKeys = clientKeys,
      expiresAtEpochMs = fakeNowMs + 600_000L,
      refreshRecommended = refreshRecommended,
    )
    return session to serverKeys
  }

  private fun buildSignedV10RefreshReply(
    ownerKp: KeyPair,
    oldSessionId: String,
    newSessionId: String,
    refreshNonce: String,
    serverNonce: String,
    reqDeviceId: String,
    reqBizId: String,
    clientTimestamp: Long,
    serverTimestamp: Long = fakeNowMs,
    expiresAtMs: Long = fakeNowMs + LanV2SecureChannel.SESSION_TTL_MS,
    clientEphB64: String,
    serverEphB64: String,
    signingKp: KeyPair = ownerKp,
    authorized: Boolean = true,
  ): String {
    val sigPayload = LanV2SecureChannel.buildServerRefreshSignaturePayload(
      oldSessionId = oldSessionId,
      newSessionId = newSessionId,
      refreshNonce = refreshNonce,
      serverNonce = serverNonce,
      deviceId = reqDeviceId,
      businessId = reqBizId,
      serverTimestamp = serverTimestamp,
      sessionExpiresAtMs = expiresAtMs,
      clientEphemeralPublicKey = clientEphB64,
      serverEphemeralPublicKey = serverEphB64,
    )
    val sig = LanV2SecureChannel.signWithKey(signingKp.private, sigPayload)
    return JSONObject().apply {
      put("authorized", authorized)
      put("authToken", newSessionId)
      put("message", "Encrypted LAN v2 session refreshed with fresh ECDH traffic keys")
      put("serverTimestamp", serverTimestamp)
      put("sessionExpiresAtMs", expiresAtMs)
      put("clockOffsetMs", serverTimestamp - clientTimestamp)
      put("refreshNonce", refreshNonce)
      put("serverNonce", serverNonce)
      put("serverEphemeralPublicKey", serverEphB64)
      put("serverSignature", sig)
    }.toString()
  }

  private fun startMockServer(
    handler: (path: String, body: String, sock: Socket) -> Unit,
  ): Pair<ServerSocket, Thread> {
    val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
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
    refreshRecommended: Boolean = false,
    serverNowMs: Long = fakeNowMs,
  ): Boolean {
    if (path == "/api/v2/handshake/init") {
      val nonce = "hc_${System.nanoTime()}"
      val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
      val ephPkB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
      lastServerEphKp.set(ephKp)
      val sig = LanV2SecureChannel.signWithKey(
        ownerKp.private,
        LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, serverNowMs, bizId, ephPkB64),
      )
      writeJsonResponse(
        sock,
        200,
        """{"nonce":"$nonce","serverTimestamp":$serverNowMs,"businessId":"$bizId","serverPublicKey":"$ownerPkB64","serverEphemeralPublicKey":"$ephPkB64","serverEphemeralSignature":"$sig","protocolVersion":2}""",
      )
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
      val newSessionId = "sess_v2_${System.nanoTime()}"
      val trafficKeys = LanV2SecureChannel.deriveSessionKeys(secret, salt, "TRAFFIC", newSessionId, reqDevId, bizId)
      secret.fill(0)
      activeSessionId.set(newSessionId)
      activeKeys.set(trafficKeys)
      val plain = JSONObject().apply {
        put("authorized", true)
        put("authToken", newSessionId)
        put("businessId", bizId)
        put("sessionExpiresAtMs", serverNowMs + LanV2SecureChannel.SESSION_TTL_MS)
        put("refreshRecommended", refreshRecommended)
      }.toString()
      writeEncryptedReply(sock, hsKeys, "HS-$nonce", reqDevId, bizId, path, 1L, plain)
      hsKeys.wipe()
      return true
    }
    return false
  }

  private fun sampleSale(saleId: String): SaleSyncPayload = SaleSyncPayload(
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
    taxAmountMinor = 0L,
    taxMode = null,
    taxRateBasisPoints = null,
    grandTotalMinor = 10_000L,
    roundingMode = "HALF_UP",
    paymentMethodCode = PaymentMethod.CASH.code,
    paymentAmountDueMinor = 10_000L,
    paymentAmountReceivedMinor = 10_000L,
    paymentChangeDueMinor = 0L,
    localPaymentReference = "",
    items = listOf(
      SaleSyncLineItemPayload(
        saleItemId = "li_$saleId",
        productId = "p_1",
        productNameSnapshot = "Buna",
        productCodeSnapshot = "SKU1",
        categoryNameSnapshot = "Drinks",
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
    cashierDisplayName = "Hana",
  )

  private fun independentHkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
    val prkMac = Mac.getInstance("HmacSHA256")
    prkMac.init(SecretKeySpec(salt, "HmacSHA256"))
    val prk = prkMac.doFinal(ikm)
    val out = ByteArray(length)
    var prev = ByteArray(0)
    var offset = 0
    var counter: Byte = 1
    while (offset < length) {
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(SecretKeySpec(prk, "HmacSHA256"))
      mac.update(prev)
      mac.update(info)
      mac.update(counter)
      prev = mac.doFinal()
      val n = minOf(prev.size, length - offset)
      System.arraycopy(prev, 0, out, offset, n)
      offset += n
      counter++
    }
    return out
  }

  // ---- 1-3: Exact DTOs, Defaults, Signature Payloads, and ECDSA ----

  @Test
  fun dtoSerializationAndDefaultsMatchOwnerV10ContractExactly() {
    val req = SessionRefreshRequestWireDto(
      deviceId = "dev1",
      businessId = "biz1",
      clientTimestamp = 123456L,
    )
    assertEquals("", req.oldSessionId)
    assertEquals("", req.refreshNonce)
    assertEquals("", req.clientEphemeralPublicKey)
    assertEquals("", req.clientSignature)

    val encoded = JSONObject(OwnerV2JsonCodec.encodeSessionRefreshRequest(req))
    assertEquals(
      setOf(
        "deviceId",
        "businessId",
        "clientTimestamp",
        "oldSessionId",
        "refreshNonce",
        "clientEphemeralPublicKey",
        "clientSignature",
      ),
      encoded.keys().asSequence().toSet(),
    )
    assertEquals("dev1", encoded.getString("deviceId"))
    assertEquals("biz1", encoded.getString("businessId"))
    assertEquals(123456L, encoded.getLong("clientTimestamp"))

    val minimalRespJson = """{"authorized":true,"message":"ok"}"""
    val decoded = OwnerV2JsonCodec.decodeSessionRefreshResponse(minimalRespJson)
    assertNotNull(decoded)
    assertEquals(
      SessionRefreshResponseWireDto(authorized = true, message = "ok"),
      decoded,
    )
    // Negative clockOffsetMs must be preserved verbatim.
    val negOffset = OwnerV2JsonCodec.decodeSessionRefreshResponse(
      """{"authorized":true,"message":"ok","clockOffsetMs":-4200}""",
    )
    assertEquals(-4200L, negOffset!!.clockOffsetMs)
    // Missing required fields must fail closed.
    assertNull(OwnerV2JsonCodec.decodeSessionRefreshResponse("""{"message":"ok"}"""))
    assertNull(OwnerV2JsonCodec.decodeSessionRefreshResponse("""{"authorized":true}"""))
    assertNull(OwnerV2JsonCodec.decodeSessionRefreshResponse("""{"authorized":"yes","message":"ok"}"""))
  }

  @Test
  fun signaturePayloadsRefreshSaltAndHkdf72ByteLayoutMatchOwnerDeterministically() {
    val reqPayload = LanV2SecureChannel.buildClientRefreshSignaturePayload(
      oldSessionId = "old_s",
      refreshNonce = "r_nonce_1234567890",
      deviceId = "d1",
      businessId = "b1",
      clientTimestamp = 1760000000000L,
      clientEphemeralPublicKey = "CEPH",
    )
    assertEquals(
      "V2_REFRESH_REQ|old_s|r_nonce_1234567890|d1|b1|1760000000000|CEPH",
      String(reqPayload, Charsets.UTF_8),
    )

    val resPayload = LanV2SecureChannel.buildServerRefreshSignaturePayload(
      oldSessionId = "old_s",
      newSessionId = "new_s",
      refreshNonce = "r_nonce_1234567890",
      serverNonce = "s_nonce_0987654321",
      deviceId = "d1",
      businessId = "b1",
      serverTimestamp = 1760000001000L,
      sessionExpiresAtMs = 1760000901000L,
      clientEphemeralPublicKey = "CEPH",
      serverEphemeralPublicKey = "SEPH",
    )
    assertEquals(
      "V2_REFRESH_RES|old_s|new_s|r_nonce_1234567890|s_nonce_0987654321|d1|b1|1760000001000|1760000901000|CEPH|SEPH",
      String(resPayload, Charsets.UTF_8),
    )

    // Owner ephemeral key MUST precede Cashier ephemeral key in refresh salt.
    val salt = LanV2SecureChannel.computeRefreshSalt(
      oldSessionId = "old_s",
      refreshNonce = "rn",
      serverNonce = "sn",
      ownerEphemeralPublicKeyB64 = "OWNER_FIRST",
      cashierEphemeralPublicKeyB64 = "CASHIER_SECOND",
    )
    val expectedSalt = MessageDigest.getInstance("SHA-256").digest(
      "V2_REFRESH|old_s|rn|sn|OWNER_FIRST|CASHIER_SECOND".toByteArray(Charsets.UTF_8),
    )
    val swappedSalt = LanV2SecureChannel.computeRefreshSalt(
      oldSessionId = "old_s",
      refreshNonce = "rn",
      serverNonce = "sn",
      ownerEphemeralPublicKeyB64 = "CASHIER_SECOND",
      cashierEphemeralPublicKeyB64 = "OWNER_FIRST",
    )
    assertArrayEquals(expectedSalt, salt)
    assertFalse("Owner-first ordering must affect salt", salt.contentEquals(swappedSalt))

    // Verify exact 72-byte HKDF-SHA256 output & slice extraction.
    val ikm = ByteArray(32) { (it + 7).toByte() }
    val info = "KJ-LAN-v2|TRAFFIC|new_s|d1|b1".toByteArray(Charsets.UTF_8)
    val expectedOkm = independentHkdfSha256(ikm, expectedSalt, info, 72)
    val keys = LanV2SecureChannel.deriveSessionKeys(ikm, salt, "TRAFFIC", "new_s", "d1", "b1")
    assertArrayEquals(expectedOkm.copyOfRange(0, 32), keys.c2sKeyBytes)
    assertArrayEquals(expectedOkm.copyOfRange(32, 64), keys.s2cKeyBytes)
    assertArrayEquals(expectedOkm.copyOfRange(64, 68), keys.c2sIvPrefix4)
    assertArrayEquals(expectedOkm.copyOfRange(68, 72), keys.s2cIvPrefix4)
    assertFalse(LanV2SecureChannel.areTrafficKeysDisjoint(keys, keys))

    // Nonce format rules: len 16..128, ASCII 0x21..0x7E, no '|'.
    val generated = LanV2SecureChannel.generateRefreshNonce()
    assertTrue(LanV2SecureChannel.isValidRefreshNonce(generated))
    assertFalse(LanV2SecureChannel.isValidRefreshNonce("short"))
    assertFalse(LanV2SecureChannel.isValidRefreshNonce("has|pipe_1234567890"))
    assertFalse(LanV2SecureChannel.isValidRefreshNonce("has space_1234567890"))
    assertFalse(LanV2SecureChannel.isValidRefreshNonce("a".repeat(129)))
    keys.wipe()
  }

  // ---- 4-13: End-to-End V10 Interop & Negative Security Tests ----

  @Test
  fun endToEndV10RefreshMutualSignaturesKeyDerivationAndPostRefreshFrameExchange() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val serverOldKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val serverNewKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val serverNewSidRef = AtomicReference<String>()
    val idStoreRef = AtomicReference<InMemoryOwnerV2IdentityStore>()
    val newServerEphKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val newServerEphB64 = LanV2SecureChannel.encodePublicKey(newServerEphKp.public)
    val sNonce = LanV2SecureChannel.generateRefreshNonce()

    val (server, thread) = startMockServer { path, body, sock ->
      when (path) {
        OwnerV2LanClient.ENDPOINT_HANDSHAKE_REFRESH -> {
          val (env, plain) = decryptIncoming(body, serverOldKeysRef.get(), path)
          val req = JSONObject(plain)
          val oldSid = req.getString("oldSessionId")
          val rNonce = req.getString("refreshNonce")
          val reqDevId = req.getString("deviceId")
          val reqBizId = req.getString("businessId")
          val reqTs = req.getLong("clientTimestamp")
          val clientEph = req.getString("clientEphemeralPublicKey")
          val clientSig = req.getString("clientSignature")
          assertEquals(env.sessionId, oldSid)
          assertTrue(LanV2SecureChannel.isValidRefreshNonce(rNonce))
          assertTrue(
            "Owner must verify Cashier V2_REFRESH_REQ ECDSA signature",
            LanV2SecureChannel.verifySignature(
              LanV2SecureChannel.buildClientRefreshSignaturePayload(oldSid, rNonce, reqDevId, reqBizId, reqTs, clientEph),
              clientSig,
              idStoreRef.get().getDevicePublicKeyBase64(),
            ),
          )

          val newSid = "sess_v2_interoperable_1"
          val salt = LanV2SecureChannel.computeRefreshSalt(
            oldSessionId = oldSid,
            refreshNonce = rNonce,
            serverNonce = sNonce,
            ownerEphemeralPublicKeyB64 = newServerEphB64,
            cashierEphemeralPublicKeyB64 = clientEph,
          )
          val secret = LanV2SecureChannel.computeEcdhSharedSecret(newServerEphKp.private, clientEph)
          val derived = LanV2SecureChannel.deriveSessionKeys(secret, salt, "TRAFFIC", newSid, reqDevId, reqBizId)
          secret.fill(0)
          salt.fill(0)
          assertTrue(LanV2SecureChannel.areTrafficKeysDisjoint(serverOldKeysRef.get(), derived))
          serverNewKeysRef.set(derived)
          serverNewSidRef.set(newSid)

          val replyPlain = buildSignedV10RefreshReply(
            ownerKp = ownerKp,
            oldSessionId = oldSid,
            newSessionId = newSid,
            refreshNonce = rNonce,
            serverNonce = sNonce,
            reqDeviceId = reqDevId,
            reqBizId = reqBizId,
            clientTimestamp = reqTs,
            clientEphB64 = clientEph,
            serverEphB64 = newServerEphB64,
          )
          // Encrypt response under OLD session keys before swap!
          writeEncryptedReply(sock, serverOldKeysRef.get(), env.sessionId, env.deviceId, bizId, path, 1L, replyPlain)
        }
        OwnerV2LanClient.ENDPOINT_SYNC_STATE -> {
          // Verify Cashier's post-refresh request uses seq=1 and new HKDF traffic keys.
          val (env, _) = decryptIncoming(body, serverNewKeysRef.get(), path)
          assertEquals(serverNewSidRef.get(), env.sessionId)
          assertEquals(1L, env.seq)
          val stateJson = JSONObject().apply {
            put("businessId", bizId)
            put("catalogVersion", 7L)
            put("productsVersion", 7L)
            put("categoriesVersion", 2L)
            put("imagesVersion", 1L)
            put("settingsVersion", 1L)
            put("recoveryInProgress", false)
            put("serverTimestamp", fakeNowMs)
          }.toString()
          writeEncryptedReply(sock, serverNewKeysRef.get(), env.sessionId, env.deviceId, bizId, path, 1L, stateJson)
        }
      }
    }

    try {
      val idStore = buildIdentityStore(server.localPort, ownerPkB64)
      idStoreRef.set(idStore)
      val (oldSession, oldServerKeys) = makeSession(server.localPort, ownerPkB64, sessionId = "sess_old_v10")
      val oldC2sKeyCopy = oldSession.trafficKeys.c2sKeyBytes.copyOf()
      serverOldKeysRef.set(oldServerKeys)
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })

      val refreshedRes = client.refreshSession(oldSession)
      assertTrue("Expected Success, got $refreshedRes", refreshedRes is OwnerV2CallResult.Success)
      val newSession = (refreshedRes as OwnerV2CallResult.Success).value
      assertTrue("Old session must be closed", oldSession.isClosed)
      assertTrue("Old session keys must be zeroized", oldSession.trafficKeys.c2sKeyBytes.all { it == 0.toByte() })
      assertFalse(newSession.trafficKeys.c2sKeyBytes.contentEquals(oldC2sKeyCopy))
      assertEquals(1L, newSession.nextC2sSeq)
      assertEquals(1L, newSession.expectedS2cSeq)
      assertEquals("sess_v2_interoperable_1", newSession.sessionId)

      // Prove full end-to-end AES-256-GCM frame interop on the new session!
      val stateRes = client.fetchSyncState(newSession)
      assertTrue("Expected post-refresh sync/state Success, got $stateRes", stateRes is OwnerV2CallResult.Success)
      assertEquals(7L, (stateRes as OwnerV2CallResult.Success).value.catalogVersion)
      newSession.close()
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun refreshRejectsBadNonceBadSignatureExpiredTimestampUnrotatedTokenAndReflectedKey() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val rogueOwnerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val sKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val modeRef = AtomicReference("BAD_NONCE")

    val (server, thread) = startMockServer { path, body, sock ->
      val (env, plain) = decryptIncoming(body, sKeysRef.get(), path)
      val req = JSONObject(plain)
      val oldSid = req.getString("oldSessionId")
      val rNonce = req.getString("refreshNonce")
      val clientEph = req.getString("clientEphemeralPublicKey")
      val reqTs = req.getLong("clientTimestamp")
      val serverEph = LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)
      val sNonce = LanV2SecureChannel.generateRefreshNonce()

      val reply = when (modeRef.get()) {
        "BAD_NONCE" -> buildSignedV10RefreshReply(
          ownerKp, oldSid, "sess_new_a", "wrong_nonce_12345678", sNonce, deviceId, bizId, reqTs,
          clientEphB64 = clientEph, serverEphB64 = serverEph,
        )
        "BAD_SIG" -> buildSignedV10RefreshReply(
          ownerKp, oldSid, "sess_new_b", rNonce, sNonce, deviceId, bizId, reqTs,
          clientEphB64 = clientEph, serverEphB64 = serverEph, signingKp = rogueOwnerKp,
        )
        "UNAUTHORIZED" -> buildSignedV10RefreshReply(
          ownerKp, oldSid, "sess_new_c", rNonce, sNonce, deviceId, bizId, reqTs,
          clientEphB64 = clientEph, serverEphB64 = serverEph, authorized = false,
        )
        "UNROTATED" -> buildSignedV10RefreshReply(
          ownerKp, oldSid, oldSid, rNonce, sNonce, deviceId, bizId, reqTs,
          clientEphB64 = clientEph, serverEphB64 = serverEph,
        )
        "EXPIRED" -> buildSignedV10RefreshReply(
          ownerKp, oldSid, "sess_new_d", rNonce, sNonce, deviceId, bizId, reqTs,
          serverTimestamp = fakeNowMs, expiresAtMs = fakeNowMs - 1_000L,
          clientEphB64 = clientEph, serverEphB64 = serverEph,
        )
        "SKEW_TS" -> buildSignedV10RefreshReply(
          ownerKp, oldSid, "sess_new_e", rNonce, sNonce, deviceId, bizId, reqTs,
          serverTimestamp = fakeNowMs + 600_000L, expiresAtMs = fakeNowMs + 1_500_000L,
          clientEphB64 = clientEph, serverEphB64 = serverEph,
        )
        "REFLECTED_KEY" -> buildSignedV10RefreshReply(
          ownerKp, oldSid, "sess_new_f", rNonce, sNonce, deviceId, bizId, reqTs,
          clientEphB64 = clientEph, serverEphB64 = clientEph,
        )
        else -> "{malformed"
      }
      writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, bizId, path, 1L, reply)
    }

    try {
      val client = OwnerV2LanClient(buildIdentityStore(server.localPort, ownerPkB64), clockMs = { fakeNowMs })
      for (mode in listOf("BAD_NONCE", "BAD_SIG", "UNAUTHORIZED", "UNROTATED", "EXPIRED", "SKEW_TS", "REFLECTED_KEY", "MALFORMED")) {
        modeRef.set(mode)
        val (oldSession, sKeys) = makeSession(server.localPort, ownerPkB64, sessionId = "sess_old_$mode")
        sKeysRef.set(sKeys)
        val res = client.refreshSession(oldSession)
        assertFalse("Mode $mode must fail closed", res is OwnerV2CallResult.Success)
        assertTrue("Old session must be closed on $mode", oldSession.isClosed)
      }
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun clientRejectsReplayedServerNonceAndServerEphemeralKeyAcrossRefreshes() {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val sKeysRef = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val fixedServerNonce = LanV2SecureChannel.generateRefreshNonce()
    val fixedServerEph = LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)
    val counter = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      val (env, plain) = decryptIncoming(body, sKeysRef.get(), path)
      val req = JSONObject(plain)
      val reply = buildSignedV10RefreshReply(
        ownerKp = ownerKp,
        oldSessionId = req.getString("oldSessionId"),
        newSessionId = "sess_v2_replay_${counter.incrementAndGet()}",
        refreshNonce = req.getString("refreshNonce"),
        serverNonce = fixedServerNonce,
        reqDeviceId = deviceId,
        reqBizId = bizId,
        clientTimestamp = req.getLong("clientTimestamp"),
        clientEphB64 = req.getString("clientEphemeralPublicKey"),
        serverEphB64 = fixedServerEph,
      )
      writeEncryptedReply(sock, sKeysRef.get(), env.sessionId, env.deviceId, bizId, path, 1L, reply)
    }
    try {
      val client = OwnerV2LanClient(buildIdentityStore(server.localPort, ownerPkB64), clockMs = { fakeNowMs })
      val (s1, k1) = makeSession(server.localPort, ownerPkB64, sessionId = "sess_r1")
      sKeysRef.set(k1)
      val res1 = client.refreshSession(s1)
      assertTrue(res1 is OwnerV2CallResult.Success)
      (res1 as OwnerV2CallResult.Success).value.close()

      val (s2, k2) = makeSession(server.localPort, ownerPkB64, sessionId = "sess_r2")
      sKeysRef.set(k2)
      val res2 = client.refreshSession(s2)
      assertTrue("Expected REFRESH_REPLAY_DETECTED, got $res2", res2 is OwnerV2CallResult.AuthOrApprovalError)
      val err = res2 as OwnerV2CallResult.AuthOrApprovalError
      assertEquals(OwnerV2ErrorCodes.REFRESH_REPLAY_DETECTED, err.errorCode)
      assertTrue(err.rehandshakeRequired)
      assertTrue(s2.isClosed)
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  // ---- 14-18: Plaintext Error Handling, Clock Skew, Replay, Full Re-Handshake, Preserved Pairing & Sales ----

  @Test
  fun plaintextReauthRequiredClockSkewAndReplayErrorsTriggerFullRehandshakeAndPreservePairing() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val handshakes = AtomicInteger(0)
    val s2cSeq = AtomicInteger(0)
    val errorMode = AtomicReference("REAUTH_400")
    val firstAttempt = AtomicInteger(0)
    val serverAuthNowMs = fakeNowMs + 600_000L // +10 min ahead for CLOCK_SKEW_EXCEEDED test

    val (server, thread) = startMockServer { path, body, sock ->
      val effServerNow = if (errorMode.get() == "CLOCK_SKEW" && firstAttempt.get() > 0) serverAuthNowMs else fakeNowMs
      if (handleHandshake(path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastEph, serverNowMs = effServerNow)) {
        if (path == "/api/v2/handshake/complete") {
          handshakes.incrementAndGet()
          s2cSeq.set(0)
        }
        return@startMockServer
      }
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      when (path) {
        OwnerV2LanClient.ENDPOINT_SYNC_STATE -> {
          if (firstAttempt.getAndIncrement() == 0) {
            val json = when (errorMode.get()) {
              "REAUTH_400" -> """{"error":"Invalid refresh payload","code":"REAUTH_REQUIRED","rehandshakeRequired":true,"retryable":true,"pairingPreserved":true}"""
              "REAUTH_500" -> """{"error":"Keys not distinct","code":"REAUTH_REQUIRED","rehandshakeRequired":true,"retryable":true,"pairingPreserved":true}"""
              "REPLAY_401" -> """{"error":"Replayed refresh nonce","code":"REFRESH_REPLAY_DETECTED","rehandshakeRequired":true,"retryable":true,"pairingPreserved":true}"""
              else -> """{"error":"Clock skew","code":"CLOCK_SKEW_EXCEEDED","rehandshakeRequired":true,"retryable":true,"pairingPreserved":true,"serverTimestamp":$serverAuthNowMs}"""
            }
            val code = when (errorMode.get()) {
              "REAUTH_400" -> 400
              "REAUTH_500" -> 500
              else -> 401
            }
            writeJsonResponse(sock, code, json)
            return@startMockServer
          }
          val stateJson = JSONObject().apply {
            put("businessId", bizId)
            put("catalogVersion", 3L)
            put("productsVersion", 3L)
            put("categoriesVersion", 1L)
            put("imagesVersion", 0L)
            put("settingsVersion", 1L)
            put("recoveryInProgress", false)
            put("serverTimestamp", fakeNowMs)
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), stateJson)
        }
        "/api/v2/catalog" -> {
          val catJson = JSONObject().apply {
            put("businessId", bizId)
            put("serverPublicKey", ownerPkB64)
            put("serverTimestamp", fakeNowMs)
            put("catalogVersion", 3L)
            put("productsVersion", 3L)
            put("categoriesVersion", 1L)
            put("imagesVersion", 0L)
            put("settingsVersion", 1L)
            put("categories", JSONArray())
            put("products", JSONArray())
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), catJson)
        }
        "/api/v2/transactions/push" -> {
          val txId = JSONObject(plain).getJSONArray("transactions").getJSONObject(0).getString("id")
          val resp = JSONObject().apply {
            put("success", true)
            put("acknowledgedIds", JSONArray().put(txId))
            put("rejectedIds", JSONArray())
            put("message", "ok")
            put("serverTimestamp", fakeNowMs)
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), resp)
        }
      }
    }

    try {
      for (mode in listOf("REAUTH_400", "REAUTH_500", "REPLAY_401", "CLOCK_SKEW")) {
        errorMode.set(mode)
        firstAttempt.set(0)
        handshakes.set(0)
        val idStore = buildIdentityStore(
          port = server.localPort,
          ownerPkB64 = ownerPkB64,
          pendingSequences = mapOf("sale_keep_v10" to 42L),
          nextSeq = 43L,
        )
        val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
        val transport = LanV2OwnerSyncTransport(
          idStore,
          client,
          clockMs = { fakeNowMs },
          catalogVersionStore = InMemoryOwnerV2CatalogVersionStore(),
        )
        val catRes = transport.fetchCatalog(bizId, connectionToken = "tok", sinceEpochMs = null)
        assertTrue("Mode $mode expected Updated, got $catRes", catRes is CatalogSyncResult.Updated)
        assertEquals("Mode $mode must perform full second handshake", 2, handshakes.get())
        assertEquals(OwnerV2DeviceStatus.APPROVED, idStore.loadConfig().deviceStatus)
        assertEquals(42L, idStore.loadConfig().pendingSaleSequences["sale_keep_v10"])
        if (mode == "CLOCK_SKEW") {
          assertEquals(600_000L, client.currentClockOffsetMs())
        }
      }
    } finally {
      server.close()
      thread.join(2000)
    }
  }

  @Test
  fun reauthRequiredInCashierAuthRepositoryAndConcurrentRefreshSyncSafety() = runBlocking {
    val ownerKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ownerPkB64 = LanV2SecureChannel.encodePublicKey(ownerKp.public)
    val activeSid = AtomicReference<String>()
    val activeKeys = AtomicReference<LanV2SecureChannel.SessionKeys>()
    val lastEph = AtomicReference<KeyPair>()
    val handshakes = AtomicInteger(0)
    val verifyHits = AtomicInteger(0)
    val s2cSeq = AtomicInteger(0)
    val refreshHits = AtomicInteger(0)

    val (server, thread) = startMockServer { path, body, sock ->
      if (handleHandshake(
          path, body, sock, ownerKp, ownerPkB64, activeSid, activeKeys, lastEph,
          refreshRecommended = handshakes.get() == 0,
        )
      ) {
        if (path == "/api/v2/handshake/complete") {
          handshakes.incrementAndGet()
          s2cSeq.set(0)
        }
        return@startMockServer
      }
      val (env, plain) = decryptIncoming(body, activeKeys.get(), path)
      when (path) {
        OwnerV2LanClient.ENDPOINT_HANDSHAKE_REFRESH -> {
          refreshHits.incrementAndGet()
          val req = JSONObject(plain)
          val serverEph = LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)
          writeEncryptedReply(
            sock,
            activeKeys.get(),
            env.sessionId,
            env.deviceId,
            bizId,
            path,
            s2cSeq.incrementAndGet().toLong(),
            buildSignedV10RefreshReply(
              ownerKp, req.getString("oldSessionId"), "sess_v2_auth_rot_${refreshHits.get()}",
              req.getString("refreshNonce"), LanV2SecureChannel.generateRefreshNonce(),
              deviceId, bizId, req.getLong("clientTimestamp"),
              clientEphB64 = req.getString("clientEphemeralPublicKey"), serverEphB64 = serverEph,
            ),
          )
        }
        OwnerV2LanClient.ENDPOINT_CASHIER_AUTH_VERIFY -> {
          if (verifyHits.incrementAndGet() == 1) {
            writeJsonResponse(
              sock,
              403,
              """{"error":"Re-authentication required","code":"REAUTH_REQUIRED","rehandshakeRequired":true,"retryable":true,"pairingPreserved":true}""",
            )
            return@startMockServer
          }
          val resp = JSONObject().apply {
            put("authorized", true)
            put("status", "VERIFIED")
            put("cashierId", "CSH-001")
            put("cashierName", "Hana")
            put("credentialVersion", 1)
            put("businessId", bizId)
            put("deviceId", deviceId)
            put("verifiedAtMs", fakeNowMs)
            put("retryAfterSeconds", 0)
            put("message", "ok")
          }.toString()
          writeEncryptedReply(sock, activeKeys.get(), env.sessionId, env.deviceId, bizId, path, s2cSeq.incrementAndGet().toLong(), resp)
        }
      }
    }

    try {
      val idStore = buildIdentityStore(
        port = server.localPort,
        ownerPkB64 = ownerPkB64,
        pendingSequences = mapOf("sale_auth_1" to 9L),
        nextSeq = 10L,
      )
      val client = OwnerV2LanClient(idStore, clockMs = { fakeNowMs })
      val repo = OwnerV2CashierAuthRepository(idStore, client, clockMs = { fakeNowMs })
      val res = repo.authenticate("CSH-001", "1234".toCharArray())
      assertTrue("Expected Success after REAUTH_REQUIRED, got $res", res is AuthResult.Success)
      assertEquals(2, handshakes.get())
      assertEquals(OwnerV2DeviceStatus.APPROVED, idStore.loadConfig().deviceStatus)
      assertEquals(9L, idStore.loadConfig().pendingSaleSequences["sale_auth_1"])
      assertEquals(10L, idStore.loadConfig().nextTxSequenceNumber)

      // Concurrent refreshes on separate calls must never lose pending sequences or fail pairing.
      val jobs = (1..4).map {
        async(Dispatchers.IO) {
          repo.authenticate("CSH-001", "1234".toCharArray())
        }
      }
      val results = jobs.awaitAll()
      assertTrue(results.all { it is AuthResult.Success || it is AuthResult.ConnectionUnavailable })
      assertEquals(OwnerV2DeviceStatus.APPROVED, idStore.loadConfig().deviceStatus)
      assertEquals(9L, idStore.loadConfig().pendingSaleSequences["sale_auth_1"])
    } finally {
      server.close()
      thread.join(2000)
    }
  }
}
