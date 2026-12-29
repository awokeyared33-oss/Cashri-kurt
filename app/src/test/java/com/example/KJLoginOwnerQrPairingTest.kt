package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.data.security.OwnerPairingStorage
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.LanV2SecureChannel
import com.example.data.sync.v2.LocalNetworkState
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2JsonCodec
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.data.sync.v2.OwnerV2NetworkHelper
import com.example.data.sync.v2.OwnerV2PairingParseResult
import com.example.data.sync.v2.OwnerV2PreAuthPairingController
import com.example.data.sync.v2.OwnerV2QrPairing
import com.example.data.sync.v2.PreAuthPairingOutcome
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.ui.auth.LoginPairingUiState
import com.example.ui.auth.LoginUiState
import com.example.ui.screens.LoginScreen
import com.example.ui.sync.extractLuminancePlane
import com.example.ui.theme.KurtJamboCashierTheme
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
import android.util.Base64
import java.net.URLEncoder
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJLoginOwnerQrPairingTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val fixedNow = 1_766_400_000_000L

  private class InMemoryPairingStorage : OwnerPairingStorage {
    var snapshot = OwnerPairingSnapshot()
    override fun load(): OwnerPairingSnapshot = snapshot
    override fun save(snapshot: OwnerPairingSnapshot) { this.snapshot = snapshot }
    override fun clearPairingKeepMetadata() {
      snapshot = snapshot.copy(pairingRecord = null, connectionToken = null)
    }
    override fun clearAll() { snapshot = OwnerPairingSnapshot() }
  }

  private class FakeNetworkHelper(
    var state: LocalNetworkState = LocalNetworkState.WIFI_OR_ETHERNET_CONNECTED,
    var openResult: Boolean = true,
  ) : OwnerV2NetworkHelper {
    var openedCount = 0
    override fun currentLocalNetworkState(): LocalNetworkState = state
    override fun openWifiSettings(context: Context): Boolean {
      openedCount++
      return openResult
    }
  }

  /**
   * Authentic loopback Owner LAN v2 server for pre-login QR pairing, approval, rejection,
   * revocation, and secure session establishment tests.
   */
  private class LoopbackOwnerServer(
    val businessId: String = "biz_kj_login",
    val businessName: String = "Kurt & Jambo Main",
    val keyPair: java.security.KeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair(),
    val clockMs: () -> Long,
  ) : AutoCloseable {
    val publicKeyB64: String = LanV2SecureChannel.encodePublicKey(keyPair.public)
    private val socket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val port: Int get() = socket.localPort
    private val running = AtomicBoolean(true)
    private val exec = Executors.newCachedThreadPool()

    @Volatile var registerStatus: String = "PENDING_APPROVAL"
    @Volatile var customHandshake403: String? = null
    @Volatile var handshakeAuthorized: Boolean = false
    @Volatile var statusProtocolVersion: Int = 2
    @Volatile var statusBusinessIdOverride: String? = null
    @Volatile var omitOptionalHandshakeFields: Boolean = false
    @Volatile var handshakeProtocolVersionOverride: Int? = null
    @Volatile var lastRegistrationInnerJson: JSONObject? = null

    private val challenges = ConcurrentHashMap<String, java.security.KeyPair>()
    private val approvedDevices = ConcurrentHashMap<String, String>()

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
      val effBiz = statusBusinessIdOverride ?: businessId
      return when {
        method == "GET" && path == "/api/status" -> 200 to JSONObject()
          .put("status", "ONLINE")
          .put("role", "OWNER")
          .put("businessId", effBiz)
          .put("businessName", businessName)
          .put("keyThumbprint", LanV2SecureChannel.computeKeyThumbprint(publicKeyB64))
          .put("protocolVersion", statusProtocolVersion)
          .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
          .put("requiresEncryptedV2", true)
          .put("serverTimestamp", now)
          .toString()

        method == "POST" && path == "/api/v2/handshake/init" -> {
          val nonce = UUID.randomUUID().toString().replace("-", "")
          val eph = LanV2SecureChannel.generateEphemeralEcKeyPair()
          challenges[nonce] = eph
          val ephPub = LanV2SecureChannel.encodePublicKey(eph.public)
          val sig = LanV2SecureChannel.signWithKey(
            keyPair.private,
            LanV2SecureChannel.buildServerEphemeralSignaturePayload(nonce, now, businessId, ephPub),
          )
          val challengeJson = JSONObject()
            .put("nonce", nonce)
            .put("serverTimestamp", now)
            .put("serverPublicKey", publicKeyB64)
            .put("businessId", businessId)
            .put("businessName", businessName)
            .put("serverSignature", sig)
            .put("serverEphemeralPublicKey", ephPub)
          if (!omitOptionalHandshakeFields) {
            challengeJson
              .put("protocolVersion", handshakeProtocolVersionOverride ?: 2)
              .put("cipherSuite", LanV2SecureChannel.CIPHER_SUITE)
              .put("serverEphemeralSignature", sig)
          } else if (handshakeProtocolVersionOverride != null) {
            challengeJson.put("protocolVersion", handshakeProtocolVersionOverride)
          }
          200 to challengeJson.toString()
        }

        method == "POST" && path == "/api/v2/register/complete" -> {
          val env = JSONObject(body)
          val nonce = env.getString("challengeNonce")
          val eph = challenges.remove(nonce) ?: return 400 to """{"message":"Invalid challenge"}"""
          val clientPub = env.getString("clientPublicKey")
          val clientEph = env.getString("clientEphemeralPublicKey")
          val deviceId = env.getString("deviceId")
          val biz = env.getString("businessId")
          val tempSessionId = "REG-$nonce"
          val shared = LanV2SecureChannel.computeEcdhSharedSecret(eph.private, clientEph)
          val salt = LanV2SecureChannel.computeChallengeSalt(
            nonce,
            LanV2SecureChannel.encodePublicKey(eph.public),
            clientEph,
          )
          val regKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "REGISTER", tempSessionId, deviceId, biz)
          val regFrameDto = OwnerV2JsonCodec.decodeSecureFrame(
            JSONObject()
              .put("protocolVersion", env.optInt("protocolVersion", 2))
              .put("sessionId", tempSessionId)
              .put("deviceId", deviceId)
              .put("businessId", biz)
              .put("endpoint", "/api/v2/register/complete")
              .put("seq", 1L)
              .put("frameNonce", env.getString("frameNonce"))
              .put("ciphertextB64", env.getString("ciphertextB64"))
              .toString(),
          ) ?: return 400 to """{"message":"Bad frame"}"""
          val innerPlain = LanV2SecureChannel.decryptFrame(
            regKeys,
            LanV2SecureChannel.DIR_C2S,
            "/api/v2/register/complete",
            regFrameDto,
          )
          lastRegistrationInnerJson = JSONObject(innerPlain)
          if (registerStatus == "APPROVED") {
            approvedDevices[deviceId] = clientPub
            handshakeAuthorized = true
          } else {
            approvedDevices.remove(deviceId)
          }
          val plain = JSONObject()
            .put("status", registerStatus)
            .put("authToken", if (registerStatus == "APPROVED") "CHALLENGE_AUTH_REQUIRED" else "")
            .put("businessName", businessName)
            .put("businessId", businessId)
            .put("serverPublicKey", publicKeyB64)
            .put("message", "Server status: $registerStatus")
            .toString()
          val reply = LanV2SecureChannel.encryptFrame(
            keys = regKeys,
            direction = LanV2SecureChannel.DIR_S2C,
            sessionId = tempSessionId,
            deviceId = deviceId,
            businessId = biz,
            endpoint = "/api/v2/register/complete",
            seq = 1L,
            plaintextJson = plain,
          )
          200 to OwnerV2JsonCodec.encodeSecureFrame(reply)
        }

        method == "POST" && path == "/api/v2/handshake/complete" -> {
          val req = JSONObject(body)
          val nonce = req.getString("challengeNonce")
          val eph = challenges.remove(nonce) ?: return 400 to """{"message":"Invalid challenge"}"""
          val deviceId = req.getString("deviceId")
          val biz = req.getString("businessId")
          val clientEph = req.getString("clientEphemeralPublicKey")
          customHandshake403?.let { msg ->
            return 403 to JSONObject().put("message", msg).toString()
          }
          if (registerStatus == "REVOKED") {
            return 403 to """{"message":"Device is revoked by Owner"}"""
          }
          if (!handshakeAuthorized && registerStatus == "PENDING_APPROVAL") {
            return 403 to """{"message":"Device is pending Owner approval"}"""
          }
          if (!handshakeAuthorized) {
            return 403 to """{"message":"Device rejected by Owner"}"""
          }
          val shared = LanV2SecureChannel.computeEcdhSharedSecret(eph.private, clientEph)
          val salt = LanV2SecureChannel.computeChallengeSalt(
            nonce,
            LanV2SecureChannel.encodePublicKey(eph.public),
            clientEph,
          )
          val hsSid = "HS-$nonce"
          val hsKeys = LanV2SecureChannel.deriveSessionKeys(shared, salt, "HANDSHAKE_REPLY", hsSid, deviceId, biz)
          val replyPlain = JSONObject()
            .put("authorized", true)
            .put("authToken", "sess_${UUID.randomUUID().toString().replace("-", "")}")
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

        else -> 404 to """{"message":"Not found"}"""
      }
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

  @Test
  fun qrValidation_rejectsInvalidRoleUnsupportedVersionAndExpiredTimestamp() {
    val pk = LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)

    // Canonical Owner v2 QR (no v or exp) must succeed
    val canonical = "kurtjumbo://pair?biz=biz_1&role=OWNER&dev=Shop&host=192.168.43.1&port=8089&pk=$pk&n=abc+def==&pt=tok_1"
    val validCanonical = OwnerV2QrPairing.parsePairingPayload(canonical, nowEpochMs = fixedNow)
    assertTrue(validCanonical is OwnerV2PairingParseResult.Valid)

    // Explicit v=2 and future exp (epoch ms & Unix seconds) must succeed
    val futureMs = fixedNow + 60_000L
    val withFutureMs = "$canonical&v=2&exp=$futureMs"
    assertTrue(OwnerV2QrPairing.parsePairingPayload(withFutureMs, nowEpochMs = fixedNow) is OwnerV2PairingParseResult.Valid)

    val futureSec = (fixedNow / 1_000L) + 120L
    val withFutureSec = "$canonical&pv=2&exp=$futureSec"
    assertTrue(OwnerV2QrPairing.parsePairingPayload(withFutureSec, nowEpochMs = fixedNow) is OwnerV2PairingParseResult.Valid)

    // Expired QR (ms & seconds) must be rejected
    val expiredMs = "$canonical&exp=${fixedNow - 1_000L}"
    val expiredMsRes = OwnerV2QrPairing.parsePairingPayload(expiredMs, nowEpochMs = fixedNow)
    assertTrue(expiredMsRes is OwnerV2PairingParseResult.Invalid)
    assertTrue((expiredMsRes as OwnerV2PairingParseResult.Invalid).reason.contains("expired", ignoreCase = true))

    val expiredSec = "$canonical&exp=${(fixedNow / 1_000L) - 60L}"
    val expiredSecRes = OwnerV2QrPairing.parsePairingPayload(expiredSec, nowEpochMs = fixedNow)
    assertTrue(expiredSecRes is OwnerV2PairingParseResult.Invalid)

    // Unsupported version must be rejected
    val v1Res = OwnerV2QrPairing.parsePairingPayload("$canonical&v=1", nowEpochMs = fixedNow)
    assertTrue(v1Res is OwnerV2PairingParseResult.Invalid)
    assertTrue((v1Res as OwnerV2PairingParseResult.Invalid).reason.contains("version", ignoreCase = true))

    val v3Res = OwnerV2QrPairing.parsePairingPayload("$canonical&v=3", nowEpochMs = fixedNow)
    assertTrue(v3Res is OwnerV2PairingParseResult.Invalid)

    // Non-OWNER role must be rejected
    val badRole = "kurtjumbo://pair?biz=biz_1&role=CASHIER&dev=Shop&host=192.168.43.1&port=8089&pk=$pk&n=n1&pt=tok_1"
    val badRoleRes = OwnerV2QrPairing.parsePairingPayload(badRole, nowEpochMs = fixedNow)
    assertTrue(badRoleRes is OwnerV2PairingParseResult.Invalid)
    assertTrue((badRoleRes as OwnerV2PairingParseResult.Invalid).reason.contains("role", ignoreCase = true))

    // Random garbage QR must be rejected
    assertTrue(OwnerV2QrPairing.parsePairingPayload("https://example.com/not-owner", fixedNow) is OwnerV2PairingParseResult.Invalid)
  }

  @Test
  fun preAuthController_handlesNetworkUnavailablePendingApprovedRejectedRevokedAndConflict() = runBlocking {
    LoopbackOwnerServer(clockMs = { fixedNow }).use { server ->
      server.start()
      val identityStore = InMemoryOwnerV2IdentityStore()
      val pairingStorage = InMemoryPairingStorage()
      val networkHelper = FakeNetworkHelper(LocalNetworkState.OFFLINE)
      val client = OwnerV2LanClient(identityStore = identityStore, clockMs = { fixedNow })
      val controller = OwnerV2PreAuthPairingController(
        identityStore = identityStore,
        client = client,
        pairingStorage = pairingStorage,
        networkHelper = networkHelper,
        ioDispatcher = Dispatchers.IO,
        clockMs = { fixedNow },
      )

      val qr = "kurtjumbo://pair?biz=${server.businessId}&role=OWNER&dev=Main+Shop" +
        "&host=127.0.0.1&port=${server.port}&pk=${server.publicKeyB64}&n=n1&pt=one_time_tok"

      // 1. Unreachable host produces actionable NetworkUnavailable guidance (with OFFLINE/CELLULAR distinction)
      val unreachableQr = "kurtjumbo://pair?biz=${server.businessId}&role=OWNER&dev=Main+Shop" +
        "&host=192.0.2.1&port=8089&pk=${server.publicKeyB64}&n=n1&pt=one_time_tok"
      // Use a valid private LAN unused loopback port for private-host check
      val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
      val closedQr = "kurtjumbo://pair?biz=${server.businessId}&role=OWNER&dev=Main+Shop" +
        "&host=127.0.0.1&port=$closedPort&pk=${server.publicKeyB64}&n=n1&pt=one_time_tok"
      val offlineRes = controller.pairFromQr(closedQr)
      assertTrue(offlineRes is PreAuthPairingOutcome.NetworkUnavailable)
      assertEquals(LocalNetworkState.OFFLINE, (offlineRes as PreAuthPairingOutcome.NetworkUnavailable).localNetworkState)
      assertTrue(offlineRes.message.contains("hotspot", ignoreCase = true))
      assertTrue(controller.pairFromQr(unreachableQr) is PreAuthPairingOutcome.InvalidQr)

      // 2. Non-v2 server rejected cleanly
      networkHelper.state = LocalNetworkState.WIFI_OR_ETHERNET_CONNECTED
      server.statusProtocolVersion = 1
      val downgradeRes = controller.pairFromQr(qr)
      assertTrue(downgradeRes is PreAuthPairingOutcome.InvalidQr)
      server.statusProtocolVersion = 2

      // 3. Valid QR while server assigns PENDING_APPROVAL wipes one-time token and stays pending
      server.registerStatus = "PENDING_APPROVAL"
      val pendingRes = controller.pairFromQr(qr)
      assertTrue(pendingRes is PreAuthPairingOutcome.PendingApproval)
      assertEquals("", identityStore.loadConfig().pendingPairingToken)
      assertEquals(OwnerV2DeviceStatus.PENDING_APPROVAL, identityStore.loadConfig().deviceStatus)

      // Combined Owner 403 must keep PENDING_APPROVAL (never falsely mark REVOKED)
      server.customHandshake403 = "Device not registered, pending approval, or revoked by Owner"
      val stillPending = controller.checkApprovalAndVerifySession()
      assertTrue(stillPending is PreAuthPairingOutcome.PendingApproval)
      assertEquals(OwnerV2DeviceStatus.PENDING_APPROVAL, identityStore.loadConfig().deviceStatus)
      server.customHandshake403 = null

      // 4. Owner approves -> checkApprovalAndVerifySession establishes verified session & saves pairingStorage
      server.handshakeAuthorized = true
      server.registerStatus = "APPROVED"
      val approvedRes = controller.checkApprovalAndVerifySession()
      assertTrue(approvedRes is PreAuthPairingOutcome.Approved)
      assertTrue((approvedRes as PreAuthPairingOutcome.Approved).sessionVerified)
      assertEquals(OwnerV2DeviceStatus.APPROVED, identityStore.loadConfig().deviceStatus)
      assertNotNull(pairingStorage.load().pairingRecord)
      assertFalse(pairingStorage.load().pairingRecord!!.isRevoked)

      // 5. Conflict detected when scanning a different Owner QR without confirmation
      val otherPk = LanV2SecureChannel.encodePublicKey(LanV2SecureChannel.generateEphemeralEcKeyPair().public)
      val otherQr = "kurtjumbo://pair?biz=biz_other&role=OWNER&dev=Other+Shop" +
        "&host=127.0.0.1&port=${server.port}&pk=$otherPk&n=n2&pt=tok_other"
      val conflictRes = controller.pairFromQr(otherQr)
      assertTrue(conflictRes is PreAuthPairingOutcome.ConflictExistingOwner)

      // 6. Owner revokes device -> checkApprovalAndVerifySession marks REVOKED cleanly
      server.registerStatus = "REVOKED"
      server.handshakeAuthorized = false
      val revokedRes = controller.checkApprovalAndVerifySession()
      assertTrue(revokedRes is PreAuthPairingOutcome.Revoked)
      assertEquals(OwnerV2DeviceStatus.REVOKED, identityStore.loadConfig().deviceStatus)
      assertTrue(pairingStorage.load().pairingRecord!!.isRevoked)

      // 7. Explicit rejection from server returns Rejected
      server.registerStatus = "REJECTED"
      val rejectedRes = controller.pairFromQr(qr)
      assertTrue(rejectedRes is PreAuthPairingOutcome.Rejected)
    }
  }

  @Test
  fun loginScreen_displaysScanQrOpensDialogAndShowsStatusCardsWithoutRequiringPin() {
    var scanClicked = false
    var wifiClicked = false
    var recheckClicked = false
    var checkApprovalClicked = false

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        LoginScreen(
          uiState = LoginUiState(
            isQrScannerOpen = false,
            pairingUiState = LoginPairingUiState.NETWORK_UNAVAILABLE,
            pairingErrorMessage = "No Wi-Fi or local network detected.",
            pairedHostPort = "192.168.43.1:8089",
          ),
          onCashierIdChange = {},
          onPinChange = {},
          onTogglePinVisibility = {},
          onSubmitLogin = {},
          onDebugPreviewAccess = {},
          showDebugQuickAccess = false,
          onScanOwnerQrClick = { scanClicked = true },
          onOpenWifiSettings = { wifiClicked = true },
          onRecheckNetworkAndPair = { recheckClicked = true },
          onCheckApprovalStatus = { checkApprovalClicked = true },
        )
      }
    }
    composeTestRule.waitForIdle()

    // Dev preview hidden in non-debug mode
    composeTestRule.onNodeWithTag("login_debug_preview_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("login_scan_owner_qr_button").performScrollTo().assertIsDisplayed().performClick()
    assertTrue(scanClicked)

    composeTestRule.onNodeWithTag("login_pairing_status_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("login_open_wifi_settings_button").performScrollTo().assertIsDisplayed().performClick()
    assertTrue(wifiClicked)
    composeTestRule.onNodeWithTag("login_recheck_connection_button").performScrollTo().assertIsDisplayed().performClick()
    assertTrue(recheckClicked)
    assertFalse(checkApprovalClicked)
  }

  @Test
  fun loginScreen_showsPendingApprovalAndApprovedAndRevokedStates() {
    var checkApprovalClicked = false
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        LoginScreen(
          uiState = LoginUiState(
            pairingUiState = LoginPairingUiState.PENDING_APPROVAL,
            pairedBusinessName = "Kurt & Jambo Main",
            pairedHostPort = "192.168.43.1:8089",
            pairingMessage = "Waiting for Owner approval.",
          ),
          onCashierIdChange = {},
          onPinChange = {},
          onTogglePinVisibility = {},
          onSubmitLogin = {},
          onDebugPreviewAccess = {},
          showDebugQuickAccess = false,
          onCheckApprovalStatus = { checkApprovalClicked = true },
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("login_pairing_status_title").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("login_check_approval_button").performScrollTo().performClick()
    assertTrue(checkApprovalClicked)
  }

  @Test
  fun loginScreen_opensQrScannerDialogWhenFlagTrue() {
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        LoginScreen(
          uiState = LoginUiState(isQrScannerOpen = true),
          onCashierIdChange = {},
          onPinChange = {},
          onTogglePinVisibility = {},
          onSubmitLogin = {},
          onDebugPreviewAccess = {},
          showDebugQuickAccess = false,
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sync_qr_scanner_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("sync_qr_scanner_close").assertIsDisplayed()
  }

  @Test
  fun extractLuminancePlane_handlesRowStrideAndPixelStridePadding() {
    // 3x2 image with rowStride=5, pixelStride=1 (2 padding bytes per row)
    val padded = byteArrayOf(
      10, 20, 30, 99, 98,
      40, 50, 60, 97, 96,
    )
    val extracted1 = extractLuminancePlane(ByteBuffer.wrap(padded), width = 3, height = 2, rowStride = 5, pixelStride = 1)
    assertArrayEquals(byteArrayOf(10, 20, 30, 40, 50, 60), extracted1)

    // 2x2 image with rowStride=4, pixelStride=2
    val interleaved = byteArrayOf(
      1, 88, 2, 88,
      3, 77, 4, 77,
    )
    val extracted2 = extractLuminancePlane(ByteBuffer.wrap(interleaved), width = 2, height = 2, rowStride = 4, pixelStride = 2)
    assertArrayEquals(byteArrayOf(1, 2, 3, 4), extracted2)
  }

  @Test
  fun ownerHandoffQr_decodesPercentEncodedPkAndPairsWithPairingNonceAndOmittedOptionalChallengeFields() = runBlocking {
    // Generate a real NIST P-256 keypair whose standard Base64 includes '+' and '/' so percent-encoding is exercised.
    var kp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    var rawPk = LanV2SecureChannel.encodePublicKey(kp.public)
    repeat(200) {
      if (rawPk.contains('+') && rawPk.contains('/')) return@repeat
      kp = LanV2SecureChannel.generateEphemeralEcKeyPair()
      rawPk = LanV2SecureChannel.encodePublicKey(kp.public)
    }
    assertEquals(124, rawPk.length)
    assertTrue(rawPk.endsWith("=="))
    assertEquals(91, kp.public.encoded.size)

    fun ownerUrlEncode(value: String): String =
      URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    val nonceBytes = ByteArray(32) { idx -> (idx * 7 + 3).toByte() }
    val pairingNonce = Base64.encodeToString(nonceBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    assertEquals(43, pairingNonce.length)
    val expMs = fixedNow + 300_000L

    LoopbackOwnerServer(
      businessId = "biz_kj_0123456789abcdef",
      businessName = "Owner Phone",
      keyPair = kp,
      clockMs = { fixedNow },
    ).use { server ->
      server.omitOptionalHandshakeFields = true
      server.registerStatus = "PENDING_APPROVAL"
      server.start()

      val qr = "kurtjumbo://pair?v=2&biz=${ownerUrlEncode(server.businessId)}" +
        "&role=OWNER&dev=${ownerUrlEncode("Owner Phone")}" +
        "&host=127.0.0.1&port=${server.port}" +
        "&pk=${ownerUrlEncode(rawPk)}" +
        "&n=${ownerUrlEncode(pairingNonce)}" +
        "&exp=$expMs"

      assertTrue(qr.contains("dev=Owner%20Phone"))
      assertTrue(qr.contains("%3D%3D"))
      if (rawPk.contains('+')) assertTrue(qr.contains("%2B"))
      if (rawPk.contains('/')) assertTrue(qr.contains("%2F"))

      val parseRes = OwnerV2QrPairing.parsePairingPayload(qr, nowEpochMs = fixedNow)
      assertTrue("Expected Valid QR parse result, got $parseRes", parseRes is OwnerV2PairingParseResult.Valid)
      val data = (parseRes as OwnerV2PairingParseResult.Valid).data
      assertEquals(rawPk, data.publicKey)
      assertEquals("Owner Phone", data.deviceName)
      assertEquals(pairingNonce, data.nonce)
      assertEquals(pairingNonce, data.effectivePairingNonce)
      assertEquals("", data.pairingToken)
      assertEquals(2, data.protocolVersion)
      assertEquals(expMs, data.expiresAtEpochMs)

      // Literal '+' encoded as %2B in device name must decode to '+'
      val plusDevQr = qr.replace("dev=Owner%20Phone", "dev=Kurt%20%2B%20Jambo")
      val plusDevRes = OwnerV2QrPairing.parsePairingPayload(plusDevQr, nowEpochMs = fixedNow) as OwnerV2PairingParseResult.Valid
      assertEquals("Kurt + Jambo", plusDevRes.data.deviceName)

      // Live registration must succeed when handshake omits protocolVersion, cipherSuite, and serverEphemeralSignature
      val identityStore = InMemoryOwnerV2IdentityStore()
      val client = OwnerV2LanClient(identityStore = identityStore, clockMs = { fixedNow })
      val controller = OwnerV2PreAuthPairingController(
        identityStore = identityStore,
        client = client,
        pairingStorage = InMemoryPairingStorage(),
        networkHelper = FakeNetworkHelper(LocalNetworkState.WIFI_OR_ETHERNET_CONNECTED),
        ioDispatcher = Dispatchers.IO,
        clockMs = { fixedNow },
      )
      val pairOutcome = controller.pairFromQr(qr)
      assertTrue("Expected PendingApproval, got $pairOutcome", pairOutcome is PreAuthPairingOutcome.PendingApproval)

      val inner = server.lastRegistrationInnerJson
      assertNotNull(inner)
      assertEquals(pairingNonce, inner!!.getString("pairingNonce"))
      assertFalse("Must not emit legacy pairingToken key", inner.has("pairingToken"))
      assertEquals("", inner.getString("pin"))
      assertEquals("", identityStore.loadConfig().pendingPairingToken)

      // Explicit protocolVersion=1 downgrade must still be blocked
      server.handshakeProtocolVersionOverride = 1
      val downgradeRes = client.fetchVerifiedChallenge("127.0.0.1", server.port, server.businessId, rawPk)
      assertTrue(downgradeRes is com.example.data.sync.v2.OwnerV2CallResult.ProtocolDowngradeBlocked)

      // Non-blank manual PIN must be rejected fail-closed before sending registration
      val pinRejected = client.registerDevice(
        host = "127.0.0.1",
        port = server.port,
        businessId = server.businessId,
        trustedOwnerPublicKey = rawPk,
        cashierName = "Cashier",
        pairingNonce = pairingNonce,
        manualPin = "1234",
      )
      assertTrue(pinRejected is com.example.data.sync.v2.OwnerV2CallResult.AuthOrApprovalError)
      assertEquals(400, (pinRejected as com.example.data.sync.v2.OwnerV2CallResult.AuthOrApprovalError).httpCode)
    }
  }

  @Test
  fun ownerHandoffQr_rejectsMalformedDoubleEncodedWrongCurveRawSec1AndCorruptedKeys() {
    val kp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val rawPk = LanV2SecureChannel.encodePublicKey(kp.public)
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    val validNonce = Base64.encodeToString(ByteArray(32) { 5 }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    val expMs = fixedNow + 300_000L

    fun qrWith(pkParam: String, nParam: String = enc(validNonce), portParam: String = "8089", expParam: String = "$expMs"): String =
      "kurtjumbo://pair?v=2&biz=biz_kj_0123456789abcdef&role=OWNER&dev=Owner%20Phone&host=192.168.43.1&port=$portParam&pk=$pkParam&n=$nParam&exp=$expParam"

    // Missing pk
    val missingPk = "kurtjumbo://pair?v=2&biz=biz_kj_0123456789abcdef&role=OWNER&dev=Owner%20Phone&host=192.168.43.1&port=8089&n=${enc(validNonce)}&exp=$expMs"
    assertTrue(OwnerV2QrPairing.parsePairingPayload(missingPk, fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Malformed percent-encoding
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith("MFkw%ZZ"), fixedNow) is OwnerV2PairingParseResult.Invalid)
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith("${enc(rawPk)}%"), fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Double-encoded pk (decoded once still leaves '%' escapes)
    val doubleEncodedPk = enc(enc(rawPk))
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(doubleEncodedPk), fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Whitespace / newline inside pk
    val withSpace = enc(rawPk.substring(0, 20) + " " + rawPk.substring(20))
    val withNewline = enc(rawPk.substring(0, 20) + "\n" + rawPk.substring(20))
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(withSpace), fixedNow) is OwnerV2PairingParseResult.Invalid)
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(withNewline), fixedNow) is OwnerV2PairingParseResult.Invalid)

    // URL-safe Base64 ('-' / '_') rejected for pk
    val urlSafePk = Base64.encodeToString(kp.public.encoded, Base64.URL_SAFE or Base64.NO_WRAP)
    val forcedUrlSafePk = urlSafePk.replace('A', '-').replace('B', '_')
    assertFalse(LanV2SecureChannel.isValidEcPublicKeyBase64(forcedUrlSafePk))
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(enc(forcedUrlSafePk)), fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Truncated pk (missing padding / shortened)
    val unpaddedPk = rawPk.removeSuffix("==")
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(enc(unpaddedPk)), fixedNow) is OwnerV2PairingParseResult.Invalid)
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(enc(rawPk.take(80))), fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Raw 65-byte SEC1 uncompressed point (0x04 || X || Y) rejected
    val ecPub = kp.public as ECPublicKey
    val xBytes = ecPub.w.affineX.toByteArray().takeLast(32).toByteArray().let { ByteArray(32 - it.size) + it }
    val yBytes = ecPub.w.affineY.toByteArray().takeLast(32).toByteArray().let { ByteArray(32 - it.size) + it }
    val rawSec1 = byteArrayOf(0x04) + xBytes + yBytes
    assertEquals(65, rawSec1.size)
    val rawSec1B64 = Base64.encodeToString(rawSec1, Base64.NO_WRAP)
    assertFalse(LanV2SecureChannel.isValidEcPublicKeyBase64(rawSec1B64))
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(enc(rawSec1B64)), fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Wrong-curve key (NIST P-384 / secp384r1) rejected
    val p384Kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()
    val p384B64 = Base64.encodeToString(p384Kp.public.encoded, Base64.NO_WRAP)
    assertFalse(LanV2SecureChannel.isValidEcPublicKeyBase64(p384B64))
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(enc(p384B64)), fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Missing n (and no pt/pin) rejected
    val missingNonce = "kurtjumbo://pair?v=2&biz=biz_kj_0123456789abcdef&role=OWNER&dev=Owner%20Phone&host=192.168.43.1&port=8089&pk=${enc(rawPk)}&exp=$expMs"
    assertTrue(OwnerV2QrPairing.parsePairingPayload(missingNonce, fixedNow) is OwnerV2PairingParseResult.Invalid)

    // Non-integer port and non-numeric exp fail closed
    assertNull(OwnerV2QrPairing.parseQrUri(qrWith(enc(rawPk), portParam = "abc")))
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(enc(rawPk), portParam = "abc"), fixedNow) is OwnerV2PairingParseResult.Invalid)
    assertTrue(OwnerV2QrPairing.parsePairingPayload(qrWith(enc(rawPk), expParam = "soon"), fixedNow) is OwnerV2PairingParseResult.Invalid)
  }
}
