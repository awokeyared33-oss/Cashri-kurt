package com.example

import android.os.Looper
import android.util.Base64
import org.robolectric.Shadows.shadowOf
import com.example.data.auth.SessionManager
import com.example.data.security.InMemorySessionStorage
import com.example.data.sync.v2.CashierCredentialVerifyRequestDto
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.OwnerV2CallResult
import com.example.data.sync.v2.OwnerV2CashierAuthRepository
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.domain.auth.AuthResult
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.SessionSource
import com.example.ui.auth.LoginAuthError
import com.example.ui.auth.LoginViewModel
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJOwnerV2CashierAuthIntegrationTest {

  private val fixedNow = 1_735_480_000_000L

  private data class ServerSession(
    val sessionId: String,
    val deviceId: String,
    val businessId: String,
    val trafficKeys: LanV2SecureChannel.SessionKeys,
    var lastC2sSeq: Long = 0L,
    var nextS2cSeq: Long = 1L,
    val seenC2sNonces: MutableSet<String> = mutableSetOf(),
    var lastS2cNonce: String = "",
  )

  private class OwnerCredentialLoopbackServer(
    val businessId: String = "biz_kj_auth_01",
    val clockMs: () -> Long,
  ) : AutoCloseable {
    val keyPair = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val publicKeyB64: String = LanV2SecureChannel.encodePublicKey(keyPair.public)
    private val socket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val port: Int get() = socket.localPort
    private val running = AtomicBoolean(true)
    private val exec = Executors.newCachedThreadPool()

    private val challenges = ConcurrentHashMap<String, java.security.KeyPair>()
    private val sessions = ConcurrentHashMap<String, ServerSession>()

    val observedVerifyRequests = mutableListOf<JSONObject>()
    val observedC2sSeqByEndpoint = mutableListOf<Pair<String, Long>>()

    @Volatile var nextVerifyHandler: ((ServerSession, JSONObject) -> Pair<Int, String>)? = null
    @Volatile var forcePlaintextHttp400 = false
    @Volatile var forceAuthHttp401Once = false
    @Volatile var forceDeviceRevoked403 = false
    @Volatile var tamperReplyCiphertext = false
    @Volatile var replayLastReplyNonce = false
    @Volatile var overrideReplySeq: Long? = null
    @Volatile var overrideReplyEndpoint: String? = null
    @Volatile var overrideReplyDeviceId: String? = null
    @Volatile var overrideReplyBusinessId: String? = null

    fun start() {
      exec.execute {
        while (running.get()) {
          val s = try {
            socket.accept()
          } catch (_: Exception) {
            break
          }
          exec.execute { handle(s) }
        }
      }
    }

    private fun handle(sock: Socket) {
      sock.use { s ->
        runCatching {
          val rawIn = BufferedInputStream(s.getInputStream())
          val line = readLineCrLf(rawIn) ?: return
          val parts = line.split(" ")
          val method = parts.getOrNull(0) ?: return
          val path = parts.getOrNull(1) ?: return
          var len = 0
          while (true) {
            val h = readLineCrLf(rawIn) ?: break
            if (h.isEmpty()) break
            val idx = h.indexOf(':')
            if (idx > 0 && h.substring(0, idx).trim().equals("content-length", ignoreCase = true)) {
              len = h.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
          }
          val buf = ByteArray(len)
          var read = 0
          while (read < len) {
            val r = rawIn.read(buf, read, len - read)
            if (r == -1) break
            read += r
          }
          val body = String(buf, 0, read, Charsets.UTF_8)
          val (code, resp) = route(method, path, body)
          val outBytes = resp.toByteArray(Charsets.UTF_8)
          val header = "HTTP/1.1 $code OK\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${outBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
          s.getOutputStream().write(header.toByteArray(Charsets.UTF_8))
          s.getOutputStream().write(outBytes)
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
          val ephPub = LanV2SecureChannel.encodePublicKey(eph.public)
          val sig = LanV2SecureChannel.signWithKey(
            keyPair.private,
            LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, now, businessId, ephPub),
          )
          200 to JSONObject()
            .put("nonce", nonce)
            .put("serverTimestamp", now)
            .put("serverPublicKey", publicKeyB64)
            .put("businessId", businessId)
            .put("businessName", "Kurt & Jambo Main")
            .put("serverSignature", sig)
            .put("serverEphemeralPublicKey", ephPub)
            .toString()
        }

        method == "POST" && path == "/api/v2/handshake/complete" -> {
          val req = JSONObject(body)
          val nonce = req.getString("challengeNonce")
          val eph = challenges.remove(nonce) ?: return 400 to """{"error":"Invalid challenge"}"""
          val deviceId = req.getString("deviceId")
          val biz = req.getString("businessId")
          val clientEph = req.getString("clientEphemeralPublicKey")
          val shared = LanV2SecureChannel.computeEcdhSharedSecret(eph.private, clientEph)
          val salt = LanV2SecureChannel.computeChallengeSalt(
            nonce,
            LanV2SecureChannel.encodePublicKey(eph.public),
            clientEph,
          )
          val sid = "sess_v2_${UUID.randomUUID().toString().replace("-", "")}"
          val hsSid = "HS-$nonce"
          val hsKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "HANDSHAKE_REPLY", hsSid, deviceId, biz)
          // Derive TRAFFIC keys independently using exact 72-byte HKDF layout from handoff Section 2.
          val info = "KJ-LAN-v2|TRAFFIC|$sid|$deviceId|$biz".toByteArray(Charsets.UTF_8)
          val okm = LanV2SecureChannel.hkdfSha256(shared, salt, info, 72)
          val trafficKeys = LanV2SecureChannel.SessionKeys(
            c2sKeyBytes = okm.copyOfRange(0, 32),
            s2cKeyBytes = okm.copyOfRange(32, 64),
            c2sIvPrefix4 = okm.copyOfRange(64, 68),
            s2cIvPrefix4 = okm.copyOfRange(68, 72),
          )
          sessions[sid] = ServerSession(sid, deviceId, biz, trafficKeys)

          val replyPlain = JSONObject()
            .put("authorized", true)
            .put("authToken", sid)
            .put("message", "Authenticated")
            .toString()
          val reply = LanV2SecureChannel.encryptFrame(
            keys = hsKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = hsSid,
            deviceId = deviceId,
            businessId = biz,
            endpoint = "/api/v2/handshake/complete",
            seq = 1L,
            plaintextJson = replyPlain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(reply)
        }

        method == "POST" && path in setOf(
          "/api/v2/auth/cashier/verify",
          "/api/v2/catalog",
          "/api/v2/transactions/push",
        ) -> handleEncryptedSession(path, body, now)

        else -> 404 to """{"error":"Not found"}"""
      }
    }

    private fun handleEncryptedSession(path: String, body: String, now: Long): Pair<Int, String> {
      if (forcePlaintextHttp400) {
        return 400 to """{"error":"Plaintext requests are rejected"}"""
      }
      if (forceDeviceRevoked403) {
        return 403 to """{"error":"Device is revoked by Owner"}"""
      }
      if (forceAuthHttp401Once) {
        forceAuthHttp401Once = false
        return 401 to """{"error":"Unknown or expired session"}"""
      }
      val env = OwnerV2JsonCodec.decodeSecureFrame(body)
        ?: return 400 to """{"error":"Invalid encrypted frame envelope"}"""
      val sess = sessions[env.sessionId] ?: return 401 to """{"error":"Unknown or expired session"}"""
      if (env.endpoint != path) return 403 to """{"error":"Endpoint mismatch"}"""
      if (env.deviceId != sess.deviceId) return 403 to """{"error":"Device ID mismatch"}"""
      if (env.businessId != sess.businessId) return 403 to """{"error":"Business ID mismatch"}"""
      if (env.seq <= sess.lastC2sSeq) return 401 to """{"error":"Replayed or out-of-order seq"}"""
      if (env.frameNonce in sess.seenC2sNonces) return 401 to """{"error":"Replayed frameNonce"}"""

      // Decrypt manually using exact handoff IV and AAD construction to guarantee byte-for-byte parity.
      val cipherBytes = Base64.decode(env.ciphertextB64, Base64.NO_WRAP)
      val iv = ByteBuffer.allocate(12).put(sess.trafficKeys.c2sIvPrefix4).putLong(env.seq).array()
      val aad = "KJ-LAN-v2|C2S|${env.sessionId}|${env.deviceId}|${env.businessId}|$path|${env.seq}|${env.frameNonce}"
        .toByteArray(Charsets.UTF_8)
      val plainJson = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sess.trafficKeys.c2sKeyBytes, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
      } catch (_: Exception) {
        return 401 to """{"error":"GCM decryption or tag failure"}"""
      }

      sess.lastC2sSeq = env.seq
      sess.seenC2sNonces.add(env.frameNonce)
      synchronized(observedC2sSeqByEndpoint) {
        observedC2sSeqByEndpoint.add(path to env.seq)
      }

      val inner = JSONObject(plainJson)
      val (replyCode, replyPlain) = when (path) {
        "/api/v2/catalog" -> 200 to JSONObject()
          .put("businessId", sess.businessId)
          .put("businessNameEnglish", "Kurt & Jambo Main")
          .put("businessNameAmharic", "")
          .put("branch", "Main")
          .put("taxRate", 0.15)
          .put("currencyCode", "ETB")
          .put("currencySymbol", "ETB")
          .put("serverPublicKey", publicKeyB64)
          .put("products", JSONArray())
          .put("categories", JSONArray())
          .put("timestamp", now)
          .toString()

        "/api/v2/transactions/push" -> 200 to JSONObject()
          .put("success", true)
          .put("acknowledgedIds", JSONArray())
          .put("rejectedIds", JSONArray())
          .put("message", "OK")
          .put("serverTimestamp", now)
          .put("rejectedReasons", JSONArray())
          .toString()

        "/api/v2/auth/cashier/verify" -> {
          synchronized(observedVerifyRequests) {
            observedVerifyRequests.add(inner)
          }
          val custom = nextVerifyHandler
          if (custom != null) {
            custom(sess, inner)
          } else {
            val cid = inner.getString("cashierId")
            val pin = inner.getString("pin")
            when {
              cid == "CSH-001" && pin == "4829" -> 200 to JSONObject()
                .put("authorized", true)
                .put("status", "VERIFIED")
                .put("cashierId", "CSH-001")
                .put("cashierName", "Meron")
                .put("credentialVersion", 1)
                .put("businessId", sess.businessId)
                .put("deviceId", sess.deviceId)
                .put("verifiedAtMs", now + 123L)
                .put("retryAfterSeconds", 0)
                .put("message", "Cashier credentials verified")
                .toString()

              cid == "CSH-OLD" && pin == "9173" -> 200 to JSONObject()
                .put("authorized", false)
                .put("status", "ACCOUNT_INACTIVE")
                .put("cashierId", "CSH-OLD")
                .put("cashierName", "")
                .put("credentialVersion", 2)
                .put("businessId", sess.businessId)
                .put("deviceId", sess.deviceId)
                .put("verifiedAtMs", 0L)
                .put("retryAfterSeconds", 0)
                .put("message", "Cashier account is inactive")
                .toString()

              else -> 200 to JSONObject()
                .put("authorized", false)
                .put("status", "INVALID_CREDENTIALS")
                .put("cashierId", "")
                .put("cashierName", "")
                .put("credentialVersion", 0)
                .put("businessId", sess.businessId)
                .put("deviceId", sess.deviceId)
                .put("verifiedAtMs", 0L)
                .put("retryAfterSeconds", 0)
                .put("message", "Invalid Cashier ID or PIN")
                .toString()
            }
          }
        }

        else -> 404 to """{"error":"Not found"}"""
      }
      if (replyCode != 200) return replyCode to replyPlain

      val seqOut = overrideReplySeq ?: sess.nextS2cSeq++
      overrideReplySeq = null
      val nonceOut = if (replayLastReplyNonce && sess.lastS2cNonce.isNotEmpty()) {
        replayLastReplyNonce = false
        sess.lastS2cNonce
      } else {
        val n = LanV2SecureChannel.generateFrameNonce()
        sess.lastS2cNonce = n
        n
      }
      val epOut = overrideReplyEndpoint ?: path
      overrideReplyEndpoint = null
      val devOut = overrideReplyDeviceId ?: sess.deviceId
      overrideReplyDeviceId = null
      val bizOut = overrideReplyBusinessId ?: sess.businessId
      overrideReplyBusinessId = null

      val enc = LanV2SecureChannel.encryptFrame(
        keys = sess.trafficKeys,
        direction = LanV2SecureChannel.DIR_S2C,
        sessionId = sess.sessionId,
        deviceId = devOut,
        businessId = bizOut,
        endpoint = epOut,
        seq = seqOut,
        plaintextJson = replyPlain,
        frameNonce = nonceOut,
      )
      val finalEnv = if (tamperReplyCiphertext) {
        tamperReplyCiphertext = false
        val raw = Base64.decode(enc.ciphertextB64, Base64.NO_WRAP)
        raw[0] = (raw[0].toInt() xor 0xFF).toByte()
        enc.copy(ciphertextB64 = Base64.encodeToString(raw, Base64.NO_WRAP))
      } else {
        enc
      }
      return 200 to OwnerV2JsonCodec.encodeSecureFrame(finalEnv)
    }

    private fun readLineCrLf(input: InputStream): String? {
      val out = ByteArrayOutputStream(128)
      while (true) {
        val b = input.read()
        if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
        if (b == '\n'.code) {
          val arr = out.toByteArray()
          val len = if (arr.isNotEmpty() && arr.last() == '\r'.code.toByte()) arr.size - 1 else arr.size
          return String(arr, 0, len, Charsets.UTF_8)
        }
        out.write(b)
      }
    }

    override fun close() {
      running.set(false)
      runCatching { socket.close() }
      exec.shutdownNow()
    }
  }

  private fun approvedStore(server: OwnerCredentialLoopbackServer): InMemoryOwnerV2IdentityStore {
    val store = InMemoryOwnerV2IdentityStore()
    val devId = store.getOrCreateDeviceId()
    store.saveConfig(
      OwnerV2ConnectionConfig(
        deviceId = devId,
        ownerHost = "127.0.0.1",
        ownerPort = server.port,
        businessId = server.businessId,
        businessName = "Kurt & Jambo Main",
        trustedOwnerPublicKey = server.publicKeyB64,
        deviceStatus = OwnerV2DeviceStatus.APPROVED,
      ),
    )
    return store
  }

  @Test
  fun verifiedLogin_usesExactTrafficKeysIvAadAndPersistsNonSensitiveMetadataWithoutPin() = runBlocking {
    OwnerCredentialLoopbackServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val store = approvedStore(server)
      val client = OwnerV2LanClient(identityStore = store, clockMs = { fixedNow })
      val repo = OwnerV2CashierAuthRepository(
        identityStore = store,
        client = client,
        ioDispatcher = Dispatchers.IO,
        clockMs = { fixedNow },
      )
      val storage = InMemorySessionStorage()
      val sessionManager = SessionManager(
        authRepository = repo,
        sessionStorage = storage,
        isDebugBuild = false,
        clockMs = { fixedNow },
      )

      assertEquals(LoginConnectionState.CONNECTED, repo.currentConnectionState())

      val pinBuf = "4829".toCharArray()
      val result = sessionManager.signIn("  csh-001  ", pinBuf)
      assertTrue("PIN buffer must be wiped", pinBuf.all { it == '\u0000' })
      assertTrue("Expected Success, got $result", result is AuthResult.Success)
      val session = (result as AuthResult.Success).session
      assertEquals("CSH-001", session.cashierId)
      assertEquals("Meron", session.displayName)
      assertEquals(1, session.credentialVersion)
      assertEquals(fixedNow + 123L, session.verifiedAtMs)
      assertEquals(server.businessId, session.businessId)
      assertEquals(SessionSource.OWNER_AUTHENTICATED, session.source)
      assertTrue(session.sessionId.startsWith("sess_v2_"))
      assertFalse(session.toString().contains("4829"))

      // Verify exact inner request JSON sent over the wire
      val sent = server.observedVerifyRequests.single()
      assertEquals(store.getOrCreateDeviceId(), sent.getString("deviceId"))
      assertEquals(server.businessId, sent.getString("businessId"))
      assertEquals(fixedNow, sent.getLong("clientTimestamp"))
      assertEquals("CSH-001", sent.getString("cashierId"))
      assertEquals("4829", sent.getString("pin"))

      // Request DTO toString must redact PIN
      val reqDto = CashierCredentialVerifyRequestDto("dev_1", "biz_1", fixedNow, "CSH-001", "4829")
      assertFalse(reqDto.toString().contains("4829"))
      assertTrue(reqDto.toString().contains("[REDACTED]"))

      // Stored session preserves metadata and has no PIN
      val loaded = storage.load()
      assertNotNull(loaded)
      assertEquals(1, loaded!!.credentialVersion)
      assertEquals(fixedNow + 123L, loaded.verifiedAtMs)
      assertFalse(loaded.toString().contains("4829"))
    }
  }

  @Test
  fun monotonicSequenceCounters_sharedAcrossCatalogCredentialVerifyAndPush() = runBlocking {
    OwnerCredentialLoopbackServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val store = approvedStore(server)
      val client = OwnerV2LanClient(identityStore = store, clockMs = { fixedNow })
      val sessionRes = client.establishSession("127.0.0.1", server.port, server.businessId, server.publicKeyB64)
      assertTrue(sessionRes is OwnerV2CallResult.Success)
      val session = (sessionRes as OwnerV2CallResult.Success).value
      session.use {
        assertEquals(fixedNow + LanV2SecureChannel.SESSION_TTL_MS, it.expiresAtEpochMs)
        assertTrue(client.fetchCatalog(it) is OwnerV2CallResult.Success)
        val v1 = client.verifyCashierCredentials(it, "CSH-001", "4829".toCharArray())
        assertTrue(v1 is OwnerV2CallResult.Success)
        assertTrue(client.pushTransactions(it, "Meron", emptyList()) is OwnerV2CallResult.Success) // no-op when empty
        val v2 = client.verifyCashierCredentials(it, "CSH-001", "4829".toCharArray())
        assertTrue(v2 is OwnerV2CallResult.Success)

        assertEquals(
          listOf(
            "/api/v2/catalog" to 1L,
            "/api/v2/auth/cashier/verify" to 2L,
            "/api/v2/auth/cashier/verify" to 3L,
          ),
          server.observedC2sSeqByEndpoint,
        )
        assertEquals(4L, it.nextC2sSeq)
        assertEquals(4L, it.expectedS2cSeq)
      }
    }
  }

  @Test
  fun handlesInvalidCredentialsAccountInactiveRateLimitedAndLoginViewModel() = runBlocking {
    OwnerCredentialLoopbackServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val store = approvedStore(server)
      val client = OwnerV2LanClient(identityStore = store, clockMs = { fixedNow })
      val repo = OwnerV2CashierAuthRepository(store, client, Dispatchers.IO, clockMs = { fixedNow })

      // Wrong PIN
      val wrongPin = "1111".toCharArray()
      assertEquals(AuthResult.InvalidCredentials, repo.authenticate("CSH-001", wrongPin))
      assertTrue(wrongPin.all { it == '\u0000' })

      // Unknown Cashier ID (uniform INVALID_CREDENTIALS)
      assertEquals(AuthResult.InvalidCredentials, repo.authenticate("CSH-999", "4829".toCharArray()))

      // Wrong PIN for inactive account -> uniform INVALID_CREDENTIALS
      assertEquals(AuthResult.InvalidCredentials, repo.authenticate("CSH-OLD", "1111".toCharArray()))

      // Matching PIN for inactive account -> ACCOUNT_INACTIVE -> AccountUnavailable
      assertEquals(AuthResult.AccountUnavailable, repo.authenticate("CSH-OLD", "9173".toCharArray()))

      // RATE_LIMITED -> AuthResult.RateLimited(60)
      server.nextVerifyHandler = { sess, _ ->
        200 to JSONObject()
          .put("authorized", false)
          .put("status", "RATE_LIMITED")
          .put("cashierId", "")
          .put("cashierName", "")
          .put("credentialVersion", 0)
          .put("businessId", sess.businessId)
          .put("deviceId", sess.deviceId)
          .put("verifiedAtMs", 0L)
          .put("retryAfterSeconds", 60)
          .put("message", "Too many failed sign-in attempts; retry later")
          .toString()
      }
      val rateLimited = repo.authenticate("CSH-001", "4829".toCharArray())
      assertEquals(AuthResult.RateLimited(60), rateLimited)

      // Stale HTTP 401 session triggers single re-handshake & succeeds
      server.nextVerifyHandler = null
      server.forceAuthHttp401Once = true
      val recovered = repo.authenticate("CSH-001", "4829".toCharArray())
      assertTrue("Expected recovery after stale 401, got $recovered", recovered is AuthResult.Success)
      assertEquals(LoginAuthError.RATE_LIMITED, LoginAuthError.valueOf("RATE_LIMITED"))

      // Verify LoginViewModel clears PIN & maps rate limit retry seconds
      val sm = SessionManager(repo, InMemorySessionStorage(), isDebugBuild = false) { fixedNow }
      val vm = LoginViewModel(sm)
      server.nextVerifyHandler = { sess, _ ->
        200 to JSONObject()
          .put("authorized", false)
          .put("status", "RATE_LIMITED")
          .put("cashierId", "")
          .put("cashierName", "")
          .put("credentialVersion", 0)
          .put("businessId", sess.businessId)
          .put("deviceId", sess.deviceId)
          .put("verifiedAtMs", 0L)
          .put("retryAfterSeconds", 45)
          .put("message", "Rate limited")
          .toString()
      }
      vm.onCashierIdChange("CSH-001")
      vm.onPinChange("4829")
      vm.submitLogin()
      // Wait for viewModelScope coroutine (Main) + IO call to finish
      val deadline = System.currentTimeMillis() + 5_000L
      while (vm.uiState.value.isSubmitting && System.currentTimeMillis() < deadline) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(15L)
      }
      shadowOf(Looper.getMainLooper()).idle()
      assertEquals("", vm.uiState.value.pin)
      assertEquals(LoginAuthError.RATE_LIMITED, vm.uiState.value.authError)
      assertEquals(45, vm.uiState.value.rateLimitRetrySeconds)
    }
  }

  @Test
  fun rejectsUnpairedTamperedReplayedMismatchedInconsistentAndInvalidInputsFailClosed() = runBlocking {
    OwnerCredentialLoopbackServer(clockMs = { fixedNow }).use { server ->
      server.start()
      // 1. Unpaired & PENDING_APPROVAL fail closed without sending any request
      val unpairedStore = InMemoryOwnerV2IdentityStore()
      val unpairedClient = OwnerV2LanClient(identityStore = unpairedStore, clockMs = { fixedNow })
      val unpairedRepo = OwnerV2CashierAuthRepository(unpairedStore, unpairedClient, Dispatchers.IO, clockMs = { fixedNow })
      assertEquals(LoginConnectionState.AUTH_NOT_CONFIGURED, unpairedRepo.currentConnectionState())
      val pin1 = "4829".toCharArray()
      assertEquals(AuthResult.AuthUnavailable, unpairedRepo.authenticate("CSH-001", pin1))
      assertTrue(pin1.all { it == '\u0000' })
      assertTrue(server.observedVerifyRequests.isEmpty())

      // 2. Approved session envelope & inner validation checks
      val store = approvedStore(server)
      val client = OwnerV2LanClient(identityStore = store, clockMs = { fixedNow })
      val session = (client.establishSession("127.0.0.1", server.port, server.businessId, server.publicKeyB64)
        as OwnerV2CallResult.Success).value
      session.use { s ->
        // Invalid formats rejected locally before network call
        assertEquals(
          "INVALID_CREDENTIALS",
          (client.verifyCashierCredentials(s, "AB", "4829".toCharArray()) as OwnerV2CallResult.Success).value.status,
        )
        assertEquals(
          "INVALID_CREDENTIALS",
          (client.verifyCashierCredentials(s, "CSH-001", "123".toCharArray()) as OwnerV2CallResult.Success).value.status,
        )
        assertEquals(
          "INVALID_CREDENTIALS",
          (client.verifyCashierCredentials(s, "CSH-001", "12A4".toCharArray()) as OwnerV2CallResult.Success).value.status,
        )
        assertEquals(1L, s.nextC2sSeq)

        // Establish one clean response to record lastS2cNonce
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.Success)
        assertEquals(2L, s.expectedS2cSeq)

        // Replayed S2C frameNonce rejected & expectedS2cSeq NOT incremented
        server.replayLastReplyNonce = true
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)
        assertEquals(2L, s.expectedS2cSeq)

        // Out-of-order S2C seq rejected
        server.overrideReplySeq = 99L
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)

        // Endpoint mismatch rejected
        server.overrideReplyEndpoint = "/api/v2/catalog"
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)

        // Device/business mismatch in outer envelope rejected
        server.overrideReplyDeviceId = "other_device"
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)
        server.overrideReplyBusinessId = "other_biz"
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)

        // Tampered GCM ciphertext rejected
        server.tamperReplyCiphertext = true
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)

        // Plaintext HTTP 400 fails closed
        server.forcePlaintextHttp400 = true
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.NetworkError)
        server.forcePlaintextHttp400 = false
      }

      // 3. Inconsistent inner response payloads rejected fail-closed on fresh session
      val fresh = (client.establishSession("127.0.0.1", server.port, server.businessId, server.publicKeyB64)
        as OwnerV2CallResult.Success).value
      fresh.use { s ->
        // authorized=true with INVALID_CREDENTIALS
        server.nextVerifyHandler = { sess, _ ->
          200 to JSONObject()
            .put("authorized", true)
            .put("status", "INVALID_CREDENTIALS")
            .put("businessId", sess.businessId)
            .put("deviceId", sess.deviceId)
            .toString()
        }
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)

        // authorized=false with VERIFIED
        server.nextVerifyHandler = { sess, _ ->
          200 to JSONObject()
            .put("authorized", false)
            .put("status", "VERIFIED")
            .put("cashierId", "CSH-001")
            .put("businessId", sess.businessId)
            .put("deviceId", sess.deviceId)
            .toString()
        }
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)

        // Unknown status
        server.nextVerifyHandler = { sess, _ ->
          200 to JSONObject()
            .put("authorized", true)
            .put("status", "UNKNOWN_STATUS")
            .put("cashierId", "CSH-001")
            .put("businessId", sess.businessId)
            .put("deviceId", sess.deviceId)
            .toString()
        }
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)

        // Inner businessId mismatch
        server.nextVerifyHandler = { sess, _ ->
          200 to JSONObject()
            .put("authorized", true)
            .put("status", "VERIFIED")
            .put("cashierId", "CSH-001")
            .put("businessId", "wrong_biz")
            .put("deviceId", sess.deviceId)
            .toString()
        }
        assertTrue(client.verifyCashierCredentials(s, "CSH-001", "4829".toCharArray()) is OwnerV2CallResult.IdentityMismatch)
      }

      // 4. Device revoked HTTP 403 evicts session & marks REVOKED
      server.nextVerifyHandler = null
      server.forceDeviceRevoked403 = true
      val repo = OwnerV2CashierAuthRepository(store, client, Dispatchers.IO, clockMs = { fixedNow })
      assertEquals(AuthResult.AuthUnavailable, repo.authenticate("CSH-001", "4829".toCharArray()))
      assertEquals(OwnerV2DeviceStatus.REVOKED, store.loadConfig().deviceStatus)
    }
  }
}
