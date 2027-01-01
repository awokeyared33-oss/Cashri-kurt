package com.example.data.sync.v2

import android.os.Build
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import kotlin.math.abs

/**
 * Established authenticated encrypted LAN v2 session bound to a single Owner server challenge.
 * Tracks monotonic C2S and S2C sequence counters and wipes derived keys on close().
 */
class OwnerV2Session internal constructor(
  val sessionId: String,
  val deviceId: String,
  val businessId: String,
  val host: String,
  val port: Int,
  val trustedOwnerPublicKey: String,
  internal val trafficKeys: LanV2SecureChannel.SessionKeys,
  var nextC2sSeq: Long = 1L,
  var expectedS2cSeq: Long = 1L,
  @Volatile var expiresAtEpochMs: Long? = null,
  @Volatile var refreshRecommended: Boolean = false,
) : AutoCloseable {
  @Volatile
  var isClosed: Boolean = false
    private set

  // Serializes outbound encrypted HTTP frame exchanges per session so concurrent callers
  // never invert C2S/S2C sequence numbers on the wire. Lock order: frameIoLock -> this.
  internal val frameIoLock = Any()

  private val seenS2cFrameNonces = object : LinkedHashMap<String, Boolean>(64, 0.75f, false) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
      size > MAX_TRACKED_NONCES
  }

  internal fun hasSeenS2cFrameNonce(nonce: String): Boolean =
    synchronized(this) { seenS2cFrameNonces.containsKey(nonce) }

  internal fun recordS2cFrameNonce(nonce: String) {
    synchronized(this) { seenS2cFrameNonces[nonce] = true }
  }

  fun isExpired(nowEpochMs: Long): Boolean =
    expiresAtEpochMs?.let { nowEpochMs >= it } ?: false

  fun shouldRefresh(
    nowEpochMs: Long,
    bufferMs: Long = LanV2SecureChannel.SESSION_REFRESH_BUFFER_MS,
  ): Boolean {
    if (refreshRecommended) return true
    val exp = expiresAtEpochMs ?: return false
    return nowEpochMs + bufferMs >= exp
  }

  fun updateExpiryMetadata(
    sessionExpiresAtMs: Long?,
    refreshRecommended: Boolean,
  ) {
    if (sessionExpiresAtMs != null && sessionExpiresAtMs > 0L) {
      this.expiresAtEpochMs = sessionExpiresAtMs
    }
    if (refreshRecommended) {
      this.refreshRecommended = true
    }
  }

  override fun close() {
    synchronized(this) {
      isClosed = true
      trafficKeys.wipe()
      seenS2cFrameNonces.clear()
    }
  }

  private companion object {
    const val MAX_TRACKED_NONCES = 512
  }
}

sealed class OwnerV2CallResult<out T> {
  data class Success<T>(val value: T) : OwnerV2CallResult<T>()
  data class AuthOrApprovalError(
    val status: OwnerV2DeviceStatus?,
    val httpCode: Int,
    val message: String,
    val errorCode: String? = null,
    val retryAfterSeconds: Int? = null,
    val serverTimestamp: Long? = null,
    val rehandshakeRequired: Boolean = false,
    val retryable: Boolean = false,
    val pairingPreserved: Boolean = false,
  ) : OwnerV2CallResult<Nothing>()
  data class HttpApiError(
    val httpCode: Int,
    val errorCode: String?,
    val message: String,
    val retryAfterSeconds: Int? = null,
    val serverTimestamp: Long? = null,
  ) : OwnerV2CallResult<Nothing>()
  data class IdentityMismatch(val message: String) : OwnerV2CallResult<Nothing>()
  data class ProtocolDowngradeBlocked(val message: String) : OwnerV2CallResult<Nothing>()
  data class NetworkError(
    val message: String,
    val retryAfterSeconds: Int? = null,
  ) : OwnerV2CallResult<Nothing>()
}

data class OwnerV2RegistrationOutcome(
  val deviceStatus: OwnerV2DeviceStatus,
  val businessId: String,
  val businessName: String,
  val message: String,
)

/**
 * Production raw-Socket HTTP/1.1 client for Kurt & Jambo Owner LAN Sync Protocol v2.
 *
 * Security guarantees:
 * - Private/hotspot/LAN IPv4 addresses only (loopback permitted for local tests).
 * - Zero cloud/internet dependencies; zero Retrofit/OkHttp/Moshi overhead.
 * - Strict HTTP 2 MiB response ceiling & 16 KiB header line ceiling.
 * - Strict v2-only enforcement: HTTP 426 or non-v2 handshake is rejected; never downgrades to v1.
 * - Verifies Owner static key pinning, businessId, timestamp skew (<= 5 min), and ECDSA
 *   ephemeral signature on every handshake.
 * - Clears one-time `pairingToken` immediately after registration response.
 * - Never logs PINs, tokens, private keys, or plaintext frame contents.
 */
class OwnerV2LanClient(
  private val identityStore: OwnerV2IdentityStore,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
  private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
  private val deviceNameProvider: () -> String = { Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android Cashier" },
  private val diagnostics: OwnerV2SyncDiagnostics = OwnerV2SyncDiagnostics.default,
) {

  @Volatile
  private var clockOffsetMs: Long = 0L

  // Bounded client-side replay caches (64 items/device, 1-hour TTL) mirroring Owner's rules
  // to reject replayed server nonces or ephemeral keys across session refreshes.
  private val replayLock = Any()
  private val seenServerRefreshNonces = BoundedReplayCache(MAX_SEEN_REFRESH_ITEMS, REFRESH_REPLAY_TTL_MS)
  private val seenRefreshEphemeralKeys = BoundedReplayCache(MAX_SEEN_REFRESH_ITEMS, REFRESH_REPLAY_TTL_MS)

  fun adjustedClockMs(): Long = clockMs() + clockOffsetMs

  fun currentClockOffsetMs(): Long = clockOffsetMs

  fun resetClockOffset() {
    clockOffsetMs = 0L
  }

  /**
   * Computes and applies a bounded clock offset from an authoritative Owner `serverTimestamp`.
   * Returns `true` when the offset is valid and applied, `false` if rejected as out of bounds.
   */
  fun applyClockOffsetFromServerTimestamp(serverTimestamp: Long?): Boolean {
    if (serverTimestamp == null || serverTimestamp <= 0L) return false
    val delta = serverTimestamp - clockMs()
    if (abs(delta) > LanV2SecureChannel.MAX_CLOCK_OFFSET_MS) return false
    clockOffsetMs = delta
    return true
  }

  data class RawHttpResponse(
    val code: Int,
    val body: String,
    val retryAfterSeconds: Int? = null,
  ) {
    val isSuccessful: Boolean get() = code in 200..299
  }

  /**
   * Queries `GET /api/status` and validates protocol v2 support and optional pinned identity.
   */
  fun fetchStatus(host: String, port: Int): OwnerV2CallResult<OwnerStatusDto> {
    val res = executeRequest(host, port, "GET", "/api/status", null)
      ?: return OwnerV2CallResult.NetworkError("Cannot reach Owner at $host:$port.")
    if (res.code == 426) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked("Owner requires encrypted LAN v2.")
    }
    if (!res.isSuccessful) {
      val msg = OwnerV2JsonCodec.decodeErrorMessage(res.body) ?: "Owner status unavailable (${res.code})."
      return OwnerV2CallResult.NetworkError(msg)
    }
    val dto = OwnerV2JsonCodec.decodeStatus(res.body)
      ?: return OwnerV2CallResult.NetworkError("Malformed Owner status response.")
    if (dto.protocolVersion != LanV2SecureChannel.PROTOCOL_VERSION) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked(
        "Unsupported Owner protocol version (${dto.protocolVersion}); LAN v2 is required.",
      )
    }
    return OwnerV2CallResult.Success(dto)
  }

  /**
   * Performs `POST /api/v2/handshake/init` and verifies pinned Owner key, businessId,
   * timestamp skew, protocol version, and ECDSA ephemeral signature.
   */
  fun fetchVerifiedChallenge(
    host: String,
    port: Int,
    expectedBusinessId: String,
    trustedOwnerPublicKey: String,
  ): OwnerV2CallResult<AuthChallengeResponseDto> {
    val res = executeRequest(host, port, "POST", "/api/v2/handshake/init", "{}")
      ?: return OwnerV2CallResult.NetworkError("Cannot reach Owner at $host:$port.")
    if (res.code == 426) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked("Protocol downgrade blocked: Owner requires LAN v2.")
    }
    if (!res.isSuccessful) {
      val msg = OwnerV2JsonCodec.decodeErrorMessage(res.body) ?: "Owner handshake unavailable (${res.code})."
      return OwnerV2CallResult.NetworkError(msg)
    }
    val dto = OwnerV2JsonCodec.decodeAuthChallenge(res.body)
      ?: return OwnerV2CallResult.NetworkError("Malformed Owner handshake challenge response.")

    if ((dto.protocolVersion != 0 && dto.protocolVersion != LanV2SecureChannel.PROTOCOL_VERSION) ||
      dto.nonce.isBlank() ||
      dto.serverEphemeralPublicKey.isBlank() ||
      !LanV2SecureChannel.isValidEcPublicKeyBase64(dto.serverEphemeralPublicKey)
    ) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked(
        "Protocol downgrade blocked: Owner did not provide a valid v2 ECDH challenge.",
      )
    }
    if (!LanV2SecureChannel.arePublicKeysEqual(trustedOwnerPublicKey, dto.serverPublicKey)) {
      return OwnerV2CallResult.IdentityMismatch(
        "Untrusted Owner server: public key does not match the paired Owner.",
      )
    }
    if (!LanV2SecureChannel.areBusinessIdsEqual(expectedBusinessId, dto.businessId)) {
      return OwnerV2CallResult.IdentityMismatch(
        "Owner business ID (${dto.businessId}) does not match expected business ($expectedBusinessId).",
      )
    }
    val skewMs = abs(adjustedClockMs() - dto.serverTimestamp)
    if (skewMs > LanV2SecureChannel.MAX_TIMESTAMP_SKEW_MS) {
      val skewMinutes = (skewMs / 60_000L).coerceAtLeast(5L)
      diagnostics.record(
        SyncDiagnosticStage.IDENTITY_VERIFICATION,
        false,
        "Handshake deferred: clock skew is ~${skewMinutes}m (max 5m). Persistent pairing preserved.",
      )
      return OwnerV2CallResult.AuthOrApprovalError(
        status = null,
        httpCode = 401,
        message = "Device clock differs from Owner clock by ~${skewMinutes} min (limit: 5 min). Sync date & time on both phones.",
        errorCode = OwnerV2ErrorCodes.CLOCK_SKEW_EXCEEDED,
        serverTimestamp = dto.serverTimestamp,
      )
    }
    val sigToVerify = dto.serverEphemeralSignature.ifBlank { dto.serverSignature }
    if (sigToVerify.isBlank()) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked(
        "Protocol downgrade blocked: Owner challenge is missing its ECDSA signature.",
      )
    }
    val sigPayload = LanV2SecureChannel.buildServerEphemeralSignaturePayload(
      nonce = dto.nonce,
      timestamp = dto.serverTimestamp,
      businessId = dto.businessId,
      serverEphemeralPublicKey = dto.serverEphemeralPublicKey,
    )
    if (!LanV2SecureChannel.verifySignature(sigPayload, sigToVerify, trustedOwnerPublicKey)) {
      return OwnerV2CallResult.IdentityMismatch(
        "Owner ephemeral signature verification failed. Connection aborted.",
      )
    }
    return OwnerV2CallResult.Success(dto)
  }

  /**
   * Registers this Cashier device using an encrypted `POST /api/v2/register/complete` frame
   * carrying the one-time QR `pairingNonce` and a blank `pin` per the Owner LAN v2 contract.
   */
  fun registerDevice(
    host: String,
    port: Int,
    businessId: String,
    trustedOwnerPublicKey: String,
    cashierName: String,
    pairingNonce: String,
    manualPin: String = "",
  ): OwnerV2CallResult<OwnerV2RegistrationOutcome> {
    if (manualPin.isNotBlank()) {
      return OwnerV2CallResult.AuthOrApprovalError(
        status = null,
        httpCode = 400,
        message = "PIN-based pairing is not supported by Owner LAN v2. Scan the Owner QR code to pair.",
      )
    }
    val challengeRes = fetchVerifiedChallenge(host, port, businessId, trustedOwnerPublicKey)
    val challenge = when (challengeRes) {
      is OwnerV2CallResult.Success -> challengeRes.value
      is OwnerV2CallResult.AuthOrApprovalError -> return challengeRes
      is OwnerV2CallResult.HttpApiError -> return challengeRes
      is OwnerV2CallResult.IdentityMismatch -> return challengeRes
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return challengeRes
      is OwnerV2CallResult.NetworkError -> return challengeRes
    }

    val deviceId = identityStore.getOrCreateDeviceId()
    val clientPubKey = identityStore.getDevicePublicKeyBase64()
    val cleanCashierName = cashierName.trim().ifBlank { "Cashier" }
    val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ephPubB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
    val tempSessionId = "REG-${challenge.nonce}"

    val sharedSecret = try {
      LanV2SecureChannel.computeEcdhSharedSecret(ephKp.private, challenge.serverEphemeralPublicKey)
    } catch (e: Exception) {
      return OwnerV2CallResult.IdentityMismatch("Invalid Owner ephemeral key: ${e.message ?: "ECDH failed"}")
    }

    val regKeys = LanV2SecureChannel.deriveSessionKeys(
      sharedSecret = sharedSecret,
      salt = LanV2SecureChannel.computeChallengeSalt(
        challengeNonce = challenge.nonce,
        ownerEphemeralPublicKeyB64 = challenge.serverEphemeralPublicKey,
        cashierEphemeralPublicKeyB64 = ephPubB64,
      ),
      domain = "REGISTER",
      sessionId = tempSessionId,
      deviceId = deviceId,
      businessId = businessId,
    )

    return try {
      val identitySig = identityStore.sign(
        LanV2SecureChannel.buildClientRegistrationIdentityPayload(
          deviceId = deviceId,
          businessId = businessId,
          cashierName = cleanCashierName,
        ),
      )
      val innerReq = DeviceRegistrationRequestDto(
        deviceId = deviceId,
        deviceName = deviceNameProvider(),
        cashierName = cleanCashierName,
        pin = "",
        businessId = businessId,
        publicKey = clientPubKey,
        signature = identitySig,
        pairingNonce = pairingNonce,
      )
      val encFrame = LanV2SecureChannel.encryptFrame(
        keys = regKeys,
        direction = LanV2SecureChannel.DIR_C2S,
        sessionId = tempSessionId,
        deviceId = deviceId,
        businessId = businessId,
        endpoint = "/api/v2/register/complete",
        seq = 1L,
        plaintextJson = OwnerV2JsonCodec.encodeRegistrationRequest(innerReq),
      )
      val outerSig = identityStore.sign(
        LanV2SecureChannel.buildClientRegisterSignaturePayload(
          challengeNonce = challenge.nonce,
          deviceId = deviceId,
          businessId = businessId,
          clientEphemeralPublicKey = ephPubB64,
          frameNonce = encFrame.frameNonce,
          ciphertextB64 = encFrame.ciphertextB64,
        ),
      )
      val envelope = EncryptedRegisterEnvelopeDto(
        protocolVersion = LanV2SecureChannel.PROTOCOL_VERSION,
        challengeNonce = challenge.nonce,
        deviceId = deviceId,
        businessId = businessId,
        clientPublicKey = clientPubKey,
        clientEphemeralPublicKey = ephPubB64,
        clientSignature = outerSig,
        frameNonce = encFrame.frameNonce,
        ciphertextB64 = encFrame.ciphertextB64,
      )
      val httpRes = executeRequest(
        host = host,
        port = port,
        method = "POST",
        path = "/api/v2/register/complete",
        body = OwnerV2JsonCodec.encodeRegisterEnvelope(envelope),
      ) ?: return OwnerV2CallResult.NetworkError("Connection lost during Owner registration.")

      // One-time pairing token is always wiped once the server processes registration.
      identityStore.clearPendingPairingToken()

      if (httpRes.code == 426) {
        return OwnerV2CallResult.ProtocolDowngradeBlocked("Protocol downgrade blocked during registration.")
      }
      if (!httpRes.isSuccessful) {
        val msg = OwnerV2JsonCodec.decodeErrorMessage(httpRes.body)
          ?: "Owner rejected device registration (${httpRes.code})."
        val status = when {
          msg.contains("revoked", ignoreCase = true) -> OwnerV2DeviceStatus.REVOKED
          httpRes.code == 403 || httpRes.code == 401 -> OwnerV2DeviceStatus.REJECTED
          else -> null
        }
        return OwnerV2CallResult.AuthOrApprovalError(status, httpRes.code, msg)
      }

      val replyEnv = OwnerV2JsonCodec.decodeSecureFrame(httpRes.body)
        ?: return OwnerV2CallResult.NetworkError("Malformed encrypted registration reply.")
      if (replyEnv.sessionId != tempSessionId || replyEnv.seq != 1L) {
        return OwnerV2CallResult.IdentityMismatch("Registration reply session or sequence mismatch.")
      }
      val replyPlain = try {
        LanV2SecureChannel.decryptFrame(
          keys = regKeys,
          expectedDirection = LanV2SecureChannel.DIR_S2C,
          expectedEndpoint = "/api/v2/register/complete",
          envelope = replyEnv,
        )
      } catch (_: Exception) {
        return OwnerV2CallResult.IdentityMismatch("Encrypted registration reply failed authentication.")
      }
      val dto = OwnerV2JsonCodec.decodeRegistrationResponse(replyPlain)
        ?: return OwnerV2CallResult.NetworkError("Malformed decrypted registration response.")

      if (!LanV2SecureChannel.areBusinessIdsEqual(businessId, dto.businessId) ||
        dto.serverPublicKey.isBlank() ||
        !LanV2SecureChannel.arePublicKeysEqual(trustedOwnerPublicKey, dto.serverPublicKey)
      ) {
        return OwnerV2CallResult.IdentityMismatch(
          "Registration response identity mismatch with pinned Owner.",
        )
      }

      val mappedStatus = when (dto.status.uppercase(Locale.US)) {
        "APPROVED", "ACTIVE" -> OwnerV2DeviceStatus.APPROVED
        "PENDING_APPROVAL" -> OwnerV2DeviceStatus.PENDING_APPROVAL
        "REVOKED" -> OwnerV2DeviceStatus.REVOKED
        else -> OwnerV2DeviceStatus.REJECTED
      }
      val message = dto.message.ifBlank {
        when (mappedStatus) {
          OwnerV2DeviceStatus.APPROVED -> "Device approved by Owner."
          OwnerV2DeviceStatus.PENDING_APPROVAL -> "Awaiting Owner approval on Owner device."
          OwnerV2DeviceStatus.REVOKED -> "Device is revoked by Owner."
          else -> "Owner rejected device registration."
        }
      }
      OwnerV2CallResult.Success(
        OwnerV2RegistrationOutcome(
          deviceStatus = mappedStatus,
          businessId = dto.businessId,
          businessName = dto.businessName.ifBlank { challenge.businessName },
          message = message,
        ),
      )
    } finally {
      sharedSecret.fill(0)
      regKeys.wipe()
    }
  }

  /**
   * Establishes a fresh forward-secret AES-256-GCM session via
   * `/api/v2/handshake/init` -> `/api/v2/handshake/complete`.
   */
  fun establishSession(
    host: String,
    port: Int,
    businessId: String,
    trustedOwnerPublicKey: String,
  ): OwnerV2CallResult<OwnerV2Session> {
    val challengeRes = fetchVerifiedChallenge(host, port, businessId, trustedOwnerPublicKey)
    val challenge = when (challengeRes) {
      is OwnerV2CallResult.Success -> challengeRes.value
      is OwnerV2CallResult.AuthOrApprovalError -> return challengeRes
      is OwnerV2CallResult.HttpApiError -> return challengeRes
      is OwnerV2CallResult.IdentityMismatch -> return challengeRes
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return challengeRes
      is OwnerV2CallResult.NetworkError -> return challengeRes
    }
    val res = completeHandshake(host, port, businessId, trustedOwnerPublicKey, challenge)
    if (res is OwnerV2CallResult.AuthOrApprovalError &&
      res.errorCode == OwnerV2ErrorCodes.CLOCK_SKEW_EXCEEDED &&
      applyClockOffsetFromServerTimestamp(res.serverTimestamp)
    ) {
      val retryChallenge = fetchVerifiedChallenge(host, port, businessId, trustedOwnerPublicKey)
      if (retryChallenge is OwnerV2CallResult.Success) {
        return completeHandshake(host, port, businessId, trustedOwnerPublicKey, retryChallenge.value)
      }
    }
    return res
  }

  private fun completeHandshake(
    host: String,
    port: Int,
    businessId: String,
    trustedOwnerPublicKey: String,
    challenge: AuthChallengeResponseDto,
  ): OwnerV2CallResult<OwnerV2Session> {
    val deviceId = identityStore.getOrCreateDeviceId()
    val clientPubKey = identityStore.getDevicePublicKeyBase64()
    val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
    val ephPubB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)

    val sig = identityStore.sign(
      LanV2SecureChannel.buildClientHandshakeSignaturePayload(
        challengeNonce = challenge.nonce,
        deviceId = deviceId,
        businessId = businessId,
        serverEphemeralPublicKey = challenge.serverEphemeralPublicKey,
        clientEphemeralPublicKey = ephPubB64,
      ),
    )
    val req = EncryptedHandshakeCompleteRequestDto(
      protocolVersion = LanV2SecureChannel.PROTOCOL_VERSION,
      challengeNonce = challenge.nonce,
      deviceId = deviceId,
      businessId = businessId,
      clientPublicKey = clientPubKey,
      clientEphemeralPublicKey = ephPubB64,
      clientSignature = sig,
      clientTimestamp = adjustedClockMs(),
    )
    val httpRes = executeRequest(
      host = host,
      port = port,
      method = "POST",
      path = "/api/v2/handshake/complete",
      body = OwnerV2JsonCodec.encodeHandshakeComplete(req),
    ) ?: return OwnerV2CallResult.NetworkError("Connection lost during Owner handshake.")

    if (httpRes.code == 426) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked("Protocol downgrade blocked during handshake.")
    }
    if (!httpRes.isSuccessful) {
      val apiErr = OwnerV2JsonCodec.decodeApiError(httpRes.body)
      val msg = apiErr?.message ?: "Handshake denied (${httpRes.code})."
      val status = classifyHandshakeOrSessionAuthStatus(msg)
      if (httpRes.code == 403 && msg.contains("business", ignoreCase = true)) {
        return OwnerV2CallResult.IdentityMismatch(msg)
      }
      if (httpRes.code == 429 || httpRes.code == 503) {
        val retryAfter = httpRes.retryAfterSeconds ?: apiErr?.retryAfterSeconds
          ?: if (httpRes.code == 503) DEFAULT_RECOVERY_RETRY_SECONDS else null
        return OwnerV2CallResult.HttpApiError(
          httpCode = httpRes.code,
          errorCode = apiErr?.code ?: if (httpRes.code == 503) OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS else OwnerV2ErrorCodes.RATE_LIMITED,
          message = msg,
          retryAfterSeconds = retryAfter,
          serverTimestamp = apiErr?.serverTimestamp,
        )
      }
      return OwnerV2CallResult.AuthOrApprovalError(
        status = status,
        httpCode = httpRes.code,
        message = msg,
        errorCode = apiErr?.code,
        retryAfterSeconds = httpRes.retryAfterSeconds ?: apiErr?.retryAfterSeconds,
        serverTimestamp = apiErr?.serverTimestamp,
      )
    }

    val replyEnv = OwnerV2JsonCodec.decodeSecureFrame(httpRes.body)
      ?: return OwnerV2CallResult.NetworkError("Malformed encrypted handshake reply.")
    val expectedReplySessionId = "HS-${challenge.nonce}"
    if (replyEnv.sessionId != expectedReplySessionId || replyEnv.seq != 1L) {
      return OwnerV2CallResult.IdentityMismatch("Handshake reply session or sequence mismatch.")
    }

    val sharedSecret = try {
      LanV2SecureChannel.computeEcdhSharedSecret(ephKp.private, challenge.serverEphemeralPublicKey)
    } catch (e: Exception) {
      return OwnerV2CallResult.IdentityMismatch("Invalid Owner ephemeral key: ${e.message ?: "ECDH failed"}")
    }
    val salt = LanV2SecureChannel.computeChallengeSalt(
      challengeNonce = challenge.nonce,
      ownerEphemeralPublicKeyB64 = challenge.serverEphemeralPublicKey,
      cashierEphemeralPublicKeyB64 = ephPubB64,
    )
    val handshakeReplyKeys = LanV2SecureChannel.deriveSessionKeys(
      sharedSecret = sharedSecret,
      salt = salt,
      domain = "HANDSHAKE_REPLY",
      sessionId = expectedReplySessionId,
      deviceId = deviceId,
      businessId = businessId,
    )
    return try {
      val plainReply = LanV2SecureChannel.decryptFrame(
        keys = handshakeReplyKeys,
        expectedDirection = LanV2SecureChannel.DIR_S2C,
        expectedEndpoint = "/api/v2/handshake/complete",
        envelope = replyEnv,
      )
      val verifyDto = OwnerV2JsonCodec.decodeHandshakeVerifyResponse(plainReply)
        ?: return OwnerV2CallResult.NetworkError("Malformed handshake verification reply.")
      if (!verifyDto.authorized || verifyDto.authToken.isBlank()) {
        return OwnerV2CallResult.AuthOrApprovalError(
          status = OwnerV2DeviceStatus.PENDING_APPROVAL,
          httpCode = 403,
          message = verifyDto.message.ifBlank { "Owner denied handshake authorization." },
        )
      }
      val trafficKeys = LanV2SecureChannel.deriveSessionKeys(
        sharedSecret = sharedSecret,
        salt = salt,
        domain = "TRAFFIC",
        sessionId = verifyDto.authToken,
        deviceId = deviceId,
        businessId = businessId,
      )
      OwnerV2CallResult.Success(
        OwnerV2Session(
          sessionId = verifyDto.authToken,
          deviceId = deviceId,
          businessId = businessId,
          host = host,
          port = port,
          trustedOwnerPublicKey = trustedOwnerPublicKey,
          trafficKeys = trafficKeys,
          expiresAtEpochMs = verifyDto.sessionExpiresAtMs ?: (adjustedClockMs() + LanV2SecureChannel.SESSION_TTL_MS),
          refreshRecommended = verifyDto.refreshRecommended,
        ),
      )
    } catch (_: Exception) {
      OwnerV2CallResult.IdentityMismatch("Handshake reply decryption/authentication failed.")
    } finally {
      sharedSecret.fill(0)
      handshakeReplyKeys.wipe()
    }
  }

  /**
   * Implements Owner V10 authenticated session refresh (`POST /api/v2/handshake/refresh`).
   *
   * Security guarantees:
   * - Sends fresh P-256 ephemeral public key (canonical Base64.NO_WRAP X.509 DER), fresh printable-ASCII
   *   refreshNonce, exact oldSessionId, and SHA256withECDSA signature over `V2_REFRESH_REQ|...`.
   * - Encrypts request and decrypts response under the OLD session keys BEFORE installing the new session.
   * - Verifies Owner's `V2_REFRESH_RES|...` SHA256withECDSA signature against the pinned Owner identity key.
   * - Checks authorized == true, non-blank rotated authToken, matching refreshNonce, fresh serverNonce,
   *   timestamp/expiry bounds, valid NIST P-256 server ephemeral key, non-reflection, and replay history.
   * - Derives traffic keys with `SHA256("V2_REFRESH|oldSid|refreshNonce|serverNonce|ownerEph|cashierEph")`
   *   and `KJ-LAN-v2|TRAFFIC|newSid|deviceId|businessId` (72 bytes OKM), requiring all 4 slices disjoint.
   * - Zeroizes temporary sharedSecret, salt, and rejected keys in `finally`; closes old session fail-closed
   *   on any failure while preserving pairing and pending sales.
   */
  fun refreshSession(session: OwnerV2Session): OwnerV2CallResult<OwnerV2Session> {
    if (session.isClosed) {
      return OwnerV2CallResult.AuthOrApprovalError(
        status = null,
        httpCode = 401,
        message = "LAN v2 session is closed.",
        errorCode = OwnerV2ErrorCodes.SESSION_EXPIRED,
        rehandshakeRequired = true,
        retryable = true,
        pairingPreserved = true,
      )
    }

    val oldSessionId = session.sessionId
    val deviceId = session.deviceId
    val businessId = session.businessId
    var sharedSecret: ByteArray? = null
    var refreshSalt: ByteArray? = null
    var newKeys: LanV2SecureChannel.SessionKeys? = null
    var installed = false

    try {
      val ephKp = LanV2SecureChannel.generateEphemeralEcKeyPair()
      val ephPubB64 = LanV2SecureChannel.encodePublicKey(ephKp.public)
      val refreshNonce = LanV2SecureChannel.generateRefreshNonce()
      if (!LanV2SecureChannel.isValidRefreshNonce(refreshNonce)) {
        session.close()
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "Failed to generate valid refresh nonce.",
          errorCode = OwnerV2ErrorCodes.REAUTH_REQUIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }
      val clientTimestamp = adjustedClockMs()
      val clientSigPayload = LanV2SecureChannel.buildClientRefreshSignaturePayload(
        oldSessionId = oldSessionId,
        refreshNonce = refreshNonce,
        deviceId = deviceId,
        businessId = businessId,
        clientTimestamp = clientTimestamp,
        clientEphemeralPublicKey = ephPubB64,
      )
      val clientSignature = try {
        identityStore.sign(clientSigPayload)
      } catch (_: Exception) {
        session.close()
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "Unable to sign session refresh request with device identity key.",
          errorCode = OwnerV2ErrorCodes.REAUTH_REQUIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }

      val requestDto = SessionRefreshRequestWireDto(
        deviceId = deviceId,
        businessId = businessId,
        clientTimestamp = clientTimestamp,
        oldSessionId = oldSessionId,
        refreshNonce = refreshNonce,
        clientEphemeralPublicKey = ephPubB64,
        clientSignature = clientSignature,
      )

      // Send once under OLD session keys (do NOT retry on closed session after CLOCK_SKEW_EXCEEDED).
      val replyPlain = sendEncryptedFrame(
        session = session,
        endpoint = ENDPOINT_HANDSHAKE_REFRESH,
        plaintextJson = OwnerV2JsonCodec.encodeSessionRefreshRequest(requestDto),
      )
      val plain = when (replyPlain) {
        is OwnerV2CallResult.Success -> replyPlain.value
        is OwnerV2CallResult.AuthOrApprovalError -> {
          if (replyPlain.errorCode == OwnerV2ErrorCodes.CLOCK_SKEW_EXCEEDED) {
            applyClockOffsetFromServerTimestamp(replyPlain.serverTimestamp)
          }
          session.close()
          return replyPlain
        }
        is OwnerV2CallResult.HttpApiError -> {
          session.close()
          return replyPlain
        }
        is OwnerV2CallResult.IdentityMismatch -> {
          session.close()
          return replyPlain
        }
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          session.close()
          return replyPlain
        }
        is OwnerV2CallResult.NetworkError -> {
          session.close()
          return replyPlain
        }
      }

      val dto = OwnerV2JsonCodec.decodeSessionRefreshResponse(plain)
        ?: return OwnerV2CallResult.NetworkError("Malformed decrypted session refresh response.")

      if (!dto.authorized) {
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = dto.message.ifBlank { "Owner denied session refresh; full handshake required." },
          errorCode = OwnerV2ErrorCodes.REAUTH_REQUIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }

      val newSessionId = dto.authToken.trim()
      if (newSessionId.isEmpty() || newSessionId == oldSessionId) {
        diagnostics.record(
          SyncDiagnosticStage.DEVICE_SESSION_STATE,
          false,
          "Session refresh rejected: missing or unrotated authToken; fresh ECDH handshake required.",
        )
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "Owner session refresh did not provide a rotated authToken. Re-establishing session required.",
          errorCode = OwnerV2ErrorCodes.REAUTH_REQUIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }

      val echoedRefreshNonce = dto.refreshNonce.trim()
      if (!LanV2SecureChannel.isValidRefreshNonce(echoedRefreshNonce) || echoedRefreshNonce != refreshNonce) {
        return OwnerV2CallResult.IdentityMismatch(
          "Session refresh response refreshNonce mismatch.",
        )
      }

      val serverNonce = dto.serverNonce.trim()
      if (!LanV2SecureChannel.isValidRefreshNonce(serverNonce) || serverNonce == refreshNonce) {
        return OwnerV2CallResult.IdentityMismatch(
          "Session refresh response missing or invalid serverNonce.",
        )
      }

      val nowForCheck = adjustedClockMs()
      if (dto.serverTimestamp <= 0L || abs(nowForCheck - dto.serverTimestamp) > LanV2SecureChannel.MAX_TIMESTAMP_SKEW_MS) {
        return OwnerV2CallResult.IdentityMismatch(
          "Session refresh response serverTimestamp invalid or outside ±5 minute skew window.",
        )
      }
      if (dto.sessionExpiresAtMs <= dto.serverTimestamp || dto.sessionExpiresAtMs <= nowForCheck) {
        return OwnerV2CallResult.IdentityMismatch(
          "Session refresh response expiry timestamp is invalid or already expired.",
        )
      }

      val rawServerEph = dto.serverEphemeralPublicKey.trim()
      val canonicalServerEph = try {
        val decoded = LanV2SecureChannel.decodeEcPublicKey(rawServerEph)
        LanV2SecureChannel.encodePublicKey(decoded)
      } catch (_: Exception) {
        diagnostics.record(
          SyncDiagnosticStage.DEVICE_SESSION_STATE,
          false,
          "Session refresh rejected: missing or invalid server ephemeral P-256 key; fresh ECDH handshake required.",
        )
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "Owner session refresh did not provide a valid fresh P-256 ephemeral key. Re-establishing session required.",
          errorCode = OwnerV2ErrorCodes.SESSION_EXPIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }

      if (LanV2SecureChannel.arePublicKeysEqual(canonicalServerEph, ephPubB64)) {
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "Owner session refresh reflected the client ephemeral key. Re-establishing session required.",
          errorCode = OwnerV2ErrorCodes.SESSION_EXPIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }

      if (dto.serverSignature.isBlank()) {
        return OwnerV2CallResult.IdentityMismatch(
          "Session refresh response missing Owner ECDSA signature.",
        )
      }
      val serverSigPayload = LanV2SecureChannel.buildServerRefreshSignaturePayload(
        oldSessionId = oldSessionId,
        newSessionId = newSessionId,
        refreshNonce = refreshNonce,
        serverNonce = serverNonce,
        deviceId = deviceId,
        businessId = businessId,
        serverTimestamp = dto.serverTimestamp,
        sessionExpiresAtMs = dto.sessionExpiresAtMs,
        clientEphemeralPublicKey = ephPubB64,
        serverEphemeralPublicKey = rawServerEph,
      )
      if (!LanV2SecureChannel.verifySignature(serverSigPayload, dto.serverSignature, session.trustedOwnerPublicKey)) {
        return OwnerV2CallResult.IdentityMismatch(
          "Session refresh Owner ECDSA signature verification failed.",
        )
      }

      synchronized(replayLock) {
        val replayCheckNow = clockMs()
        if (seenServerRefreshNonces.contains(serverNonce, replayCheckNow) ||
          seenRefreshEphemeralKeys.contains(canonicalServerEph, replayCheckNow)
        ) {
          return OwnerV2CallResult.AuthOrApprovalError(
            status = null,
            httpCode = 401,
            message = "Replayed server refresh nonce or ephemeral key detected; full handshake required.",
            errorCode = OwnerV2ErrorCodes.REFRESH_REPLAY_DETECTED,
            rehandshakeRequired = true,
            retryable = true,
            pairingPreserved = true,
          )
        }
      }

      sharedSecret = try {
        LanV2SecureChannel.computeEcdhSharedSecret(ephKp.private, canonicalServerEph)
      } catch (_: Exception) {
        return OwnerV2CallResult.IdentityMismatch("Invalid Owner ephemeral key in session refresh.")
      }
      refreshSalt = LanV2SecureChannel.computeRefreshSalt(
        oldSessionId = oldSessionId,
        refreshNonce = refreshNonce,
        serverNonce = serverNonce,
        ownerEphemeralPublicKeyB64 = canonicalServerEph,
        cashierEphemeralPublicKeyB64 = ephPubB64,
      )
      val derivedKeys = LanV2SecureChannel.deriveSessionKeys(
        sharedSecret = sharedSecret,
        salt = refreshSalt,
        domain = "TRAFFIC",
        sessionId = newSessionId,
        deviceId = deviceId,
        businessId = businessId,
      )
      newKeys = derivedKeys

      // Exact Owner disjointness check: ALL four slices must differ from obsolete session.
      if (!LanV2SecureChannel.areTrafficKeysDisjoint(session.trafficKeys, derivedKeys)) {
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "Session refresh failed to rotate all traffic keys and IV prefixes. Re-establishing session required.",
          errorCode = OwnerV2ErrorCodes.REAUTH_REQUIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }

      synchronized(replayLock) {
        val recordNow = clockMs()
        seenServerRefreshNonces.record(serverNonce, recordNow)
        seenRefreshEphemeralKeys.record(canonicalServerEph, recordNow)
        seenRefreshEphemeralKeys.record(ephPubB64, recordNow)
      }
      applyClockOffsetFromServerTimestamp(dto.serverTimestamp)

      val refreshedSession = OwnerV2Session(
        sessionId = newSessionId,
        deviceId = deviceId,
        businessId = businessId,
        host = session.host,
        port = session.port,
        trustedOwnerPublicKey = session.trustedOwnerPublicKey,
        trafficKeys = derivedKeys,
        nextC2sSeq = 1L, // corresponds to lastC2sSeq = 0L
        expectedS2cSeq = 1L, // corresponds to nextS2cSeq = 1L
        expiresAtEpochMs = dto.sessionExpiresAtMs,
        refreshRecommended = false,
      )
      installed = true
      // Wipe obsolete session only after new session is fully authenticated and built.
      session.close()
      return OwnerV2CallResult.Success(refreshedSession)
    } finally {
      sharedSecret?.fill(0)
      refreshSalt?.fill(0)
      if (!installed) {
        newKeys?.wipe()
        session.close()
      }
    }
  }

  /**
   * Polls `POST /api/v2/sync/state` to obtain authoritative catalog and Menu CMS version counters,
   * recovery status, and session refresh hints without pulling unchanged payloads.
   */
  fun fetchSyncState(
    session: OwnerV2Session,
    lastKnown: CatalogVersionSnapshot = CatalogVersionSnapshot(),
  ): OwnerV2CallResult<SyncStateResponseWireDto> {
    val replyPlain = sendEncryptedFrameWithClockSkewRetry(session, ENDPOINT_SYNC_STATE) {
      OwnerV2JsonCodec.encodeSyncStateRequest(
        SyncStateRequestWireDto(
          deviceId = session.deviceId,
          businessId = session.businessId,
          clientTimestamp = adjustedClockMs(),
          lastKnownCatalogVersion = lastKnown.catalogVersion,
          lastKnownProductsVersion = lastKnown.productsVersion,
          lastKnownCategoriesVersion = lastKnown.categoriesVersion,
          lastKnownImagesVersion = lastKnown.imagesVersion,
          lastKnownSettingsVersion = lastKnown.settingsVersion,
          lastKnownTablesVersion = lastKnown.tablesVersion,
          lastKnownMenuCmsVersion = lastKnown.menuCmsVersion,
        ),
      )
    }
    val plain = when (replyPlain) {
      is OwnerV2CallResult.Success -> replyPlain.value
      is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
      is OwnerV2CallResult.HttpApiError -> return replyPlain
      is OwnerV2CallResult.IdentityMismatch -> return replyPlain
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
      is OwnerV2CallResult.NetworkError -> return replyPlain
    }
    val dto = OwnerV2JsonCodec.decodeSyncStateResponse(plain)
      ?: return OwnerV2CallResult.NetworkError("Malformed decrypted sync state response.")
    if (!LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.businessId)) {
      return OwnerV2CallResult.IdentityMismatch(
        "Sync state business ID mismatch with paired Owner.",
      )
    }
    session.updateExpiryMetadata(dto.sessionExpiresAtMs, dto.refreshRecommended)
    return OwnerV2CallResult.Success(dto)
  }

  /**
   * Fetches Owner v6 SmartBusiness Customer Menu CMS snapshot/delta from
   * `POST /api/v2/smartbusiness/menu-cms` and verifies businessId matching.
   */
  fun fetchMenuCms(
    session: OwnerV2Session,
    sinceMenuCmsVersion: Long = 0L,
    includeUnchanged: Boolean = true,
  ): OwnerV2CallResult<SmartBusinessMenuCmsSyncResponseWireDto> {
    if (!com.example.domain.qr.CmsAssetKeys.isValidBusinessId(session.businessId)) {
      return OwnerV2CallResult.IdentityMismatch("Invalid businessId format for Menu CMS sync.")
    }
    val replyPlain = sendEncryptedFrameWithClockSkewRetry(session, ENDPOINT_SB_MENU_CMS) {
      OwnerV2JsonCodec.encodeMenuCmsRequest(
        SmartBusinessMenuCmsSyncRequestWireDto(
          deviceId = session.deviceId,
          businessId = session.businessId,
          clientTimestamp = adjustedClockMs(),
          sinceMenuCmsVersion = sinceMenuCmsVersion.coerceAtLeast(0L),
          includeUnchanged = includeUnchanged,
        ),
      )
    }
    val plain = when (replyPlain) {
      is OwnerV2CallResult.Success -> replyPlain.value
      is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
      is OwnerV2CallResult.HttpApiError -> return replyPlain
      is OwnerV2CallResult.IdentityMismatch -> return replyPlain
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
      is OwnerV2CallResult.NetworkError -> return replyPlain
    }
    val dto = OwnerV2JsonCodec.decodeMenuCmsResponse(plain)
      ?: return OwnerV2CallResult.NetworkError("Malformed decrypted Menu CMS response.")
    if (!LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.businessId)) {
      return OwnerV2CallResult.IdentityMismatch("Menu CMS response business ID mismatch.")
    }
    if (dto.config != null &&
      !LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.config.businessId)
    ) {
      return OwnerV2CallResult.IdentityMismatch("Menu CMS config business ID mismatch.")
    }
    if (dto.banners.any { !LanV2SecureChannel.areBusinessIdsEqual(session.businessId, it.businessId) } ||
      dto.categories.any { !LanV2SecureChannel.areBusinessIdsEqual(session.businessId, it.businessId) } ||
      dto.itemDetails.any { !LanV2SecureChannel.areBusinessIdsEqual(session.businessId, it.businessId) }
    ) {
      return OwnerV2CallResult.IdentityMismatch("Menu CMS payload contains cross-business records.")
    }
    return OwnerV2CallResult.Success(dto)
  }

  /**
   * Downloads an Owner v6 SmartBusiness CMS brand asset (`logo`, `cover`, or `banner`) over the
   * active encrypted LAN v2 session using bounded chunks (`POST /api/v2/smartbusiness/menu-cms/asset`).
   */
  fun downloadCmsAsset(
    session: OwnerV2Session,
    assetKey: String,
    imageId: String = "",
    maxTotalBytes: Int = MAX_PRODUCT_IMAGE_BYTES,
  ): OwnerV2CallResult<ProductImageBytesResult> {
    if (!com.example.domain.qr.CmsAssetKeys.isValidBusinessId(session.businessId)) {
      return OwnerV2CallResult.IdentityMismatch("Invalid businessId format for CMS asset transfer.")
    }
    val cleanKey = assetKey.trim()
    if (!com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(session.businessId, cleanKey)) {
      return OwnerV2CallResult.IdentityMismatch("Rejected invalid or cross-business CMS asset key.")
    }
    val cleanImageId = imageId.trim()
    if (cleanImageId.isNotEmpty() && !com.example.domain.qr.CmsAssetKeys.isSafeIdentifier(cleanImageId)) {
      return OwnerV2CallResult.IdentityMismatch("Rejected unsafe CMS imageId.")
    }
    val out = ByteArrayOutputStream()
    var offsetBytes = 0L
    var expectedTotal = -1L
    var mimeType: String? = null
    var sha256: String? = null
    var version: String? = null
    var activeImageId = cleanImageId
    var chunkCount = 0
    var restartedForRange = false
    var restartedForReplace = false

    while (chunkCount < MAX_IMAGE_CHUNKS) {
      chunkCount++
      val reqOffset = offsetBytes
      val replyPlain = sendEncryptedFrameWithClockSkewRetry(session, ENDPOINT_SB_MENU_CMS_ASSET) {
        OwnerV2JsonCodec.encodeCmsAssetChunkRequest(
          SmartBusinessAssetChunkRequestWireDto(
            deviceId = session.deviceId,
            businessId = session.businessId,
            clientTimestamp = adjustedClockMs(),
            assetKey = cleanKey,
            imageId = activeImageId,
            offsetBytes = reqOffset,
            maxChunkBytes = DEFAULT_IMAGE_CHUNK_BYTES.coerceAtMost(MAX_IMAGE_CHUNK_BYTES),
          ),
        )
      }
      val plain = when (replyPlain) {
        is OwnerV2CallResult.Success -> replyPlain.value
        is OwnerV2CallResult.HttpApiError -> {
          if ((replyPlain.httpCode == 416 || replyPlain.errorCode == OwnerV2ErrorCodes.RANGE_NOT_SATISFIABLE) &&
            !restartedForRange
          ) {
            restartedForRange = true
            out.reset()
            offsetBytes = 0L
            expectedTotal = -1L
            mimeType = null
            sha256 = null
            version = null
            continue
          }
          if (replyPlain.httpCode == 409 &&
            (replyPlain.errorCode == OwnerV2ErrorCodes.ASSET_REPLACED ||
              replyPlain.errorCode == OwnerV2ErrorCodes.IMAGE_REPLACED ||
              replyPlain.errorCode == null) &&
            !restartedForReplace
          ) {
            restartedForReplace = true
            out.reset()
            offsetBytes = 0L
            expectedTotal = -1L
            mimeType = null
            sha256 = null
            version = null
            activeImageId = ""
            continue
          }
          return replyPlain
        }
        is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
        is OwnerV2CallResult.IdentityMismatch -> return replyPlain
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
        is OwnerV2CallResult.NetworkError -> return replyPlain
      }
      val dto = OwnerV2JsonCodec.decodeCmsAssetChunkResponse(plain)
        ?: return OwnerV2CallResult.NetworkError("Malformed CMS asset chunk response.")
      if (!LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.businessId)) {
        return OwnerV2CallResult.IdentityMismatch("CMS asset response businessId mismatch.")
      }
      if (dto.assetKey != cleanKey) {
        return OwnerV2CallResult.IdentityMismatch("CMS asset response key mismatch.")
      }
      if (activeImageId.isNotEmpty() && dto.imageId != activeImageId) {
        return OwnerV2CallResult.HttpApiError(
          httpCode = 409,
          errorCode = OwnerV2ErrorCodes.ASSET_REPLACED,
          message = "CMS asset imageId changed mid-transfer.",
        )
      }
      if (activeImageId.isEmpty()) {
        activeImageId = dto.imageId
      }
      if (dto.totalSizeBytes <= 0L || dto.totalSizeBytes > maxTotalBytes.toLong()) {
        return OwnerV2CallResult.NetworkError("CMS asset size is invalid or exceeds 2 MiB limit.")
      }
      if (expectedTotal < 0L) {
        expectedTotal = dto.totalSizeBytes
      } else if (expectedTotal != dto.totalSizeBytes) {
        if (!restartedForReplace) {
          restartedForReplace = true
          out.reset()
          offsetBytes = 0L
          expectedTotal = -1L
          mimeType = null
          sha256 = null
          version = null
          activeImageId = ""
          continue
        }
        return OwnerV2CallResult.HttpApiError(
          httpCode = 409,
          errorCode = OwnerV2ErrorCodes.ASSET_REPLACED,
          message = "CMS asset changed mid-transfer.",
        )
      }
      if (dto.offsetBytes != reqOffset) {
        return OwnerV2CallResult.NetworkError("CMS asset chunk offset mismatch.")
      }
      val chunkBytes = try {
        android.util.Base64.decode(dto.dataB64, android.util.Base64.DEFAULT)
      } catch (_: Exception) {
        return OwnerV2CallResult.NetworkError("Malformed base64 CMS asset chunk.")
      }
      if (chunkBytes.size != dto.chunkSizeBytes) {
        return OwnerV2CallResult.NetworkError("CMS asset chunk size mismatch.")
      }
      if (out.size() + chunkBytes.size > maxTotalBytes) {
        return OwnerV2CallResult.NetworkError("CMS asset exceeded maximum allowed size.")
      }
      out.write(chunkBytes)
      val expectedNextOffset = reqOffset + chunkBytes.size
      if (dto.nextOffsetBytes != expectedNextOffset) {
        return OwnerV2CallResult.NetworkError("CMS asset nextOffsetBytes mismatch.")
      }
      offsetBytes = dto.nextOffsetBytes
      if (mimeType == null) mimeType = dto.mimeType.takeIf { it.isNotBlank() }
      if (sha256 == null) sha256 = dto.sha256.takeIf { it.isNotBlank() }
      if (version == null) version = dto.version.takeIf { it > 0L }?.toString()
      if (!dto.hasMore || offsetBytes >= expectedTotal) {
        val bytes = out.toByteArray()
        if (bytes.size.toLong() != expectedTotal) {
          return OwnerV2CallResult.NetworkError("Incomplete CMS asset transfer.")
        }
        return OwnerV2CallResult.Success(
          ProductImageBytesResult(
            bytes = bytes,
            mimeType = mimeType,
            sha256 = sha256,
            version = version,
          ),
        )
      }
      if (chunkBytes.isEmpty()) {
        return OwnerV2CallResult.NetworkError("Empty non-terminal CMS asset chunk.")
      }
    }
    return OwnerV2CallResult.NetworkError("CMS asset transfer exceeded chunk limit.")
  }

  /**
   * Fetches encrypted catalog from `POST /api/v2/catalog` and verifies businessId + pinned Owner PK.
   */
  fun fetchCatalog(
    session: OwnerV2Session,
    sinceCatalogVersion: Long? = null,
    includeUnchanged: Boolean = false,
    includeQrSecrets: Boolean = false,
  ): OwnerV2CallResult<CatalogSyncResponseWireDto> {
    val replyPlain = sendEncryptedFrameWithClockSkewRetry(session, "/api/v2/catalog") {
      val now = adjustedClockMs()
      OwnerV2JsonCodec.encodeCatalogRequest(
        CatalogSyncRequestWireDto(
          deviceId = session.deviceId,
          businessId = session.businessId,
          timestamp = now,
          clientTimestamp = now,
          sinceCatalogVersion = sinceCatalogVersion,
          includeUnchanged = includeUnchanged,
          includeQrSecrets = includeQrSecrets,
        ),
      )
    }
    val plain = when (replyPlain) {
      is OwnerV2CallResult.Success -> replyPlain.value
      is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
      is OwnerV2CallResult.HttpApiError -> return replyPlain
      is OwnerV2CallResult.IdentityMismatch -> return replyPlain
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
      is OwnerV2CallResult.NetworkError -> return replyPlain
    }
    val dto = OwnerV2JsonCodec.decodeCatalogResponse(plain)
      ?: run {
        diagnostics.record(
          SyncDiagnosticStage.CATALOG_PARSE,
          false,
          "Malformed decrypted catalog JSON (missing required fields, invalid numbers/units, or duplicate IDs).",
        )
        return OwnerV2CallResult.NetworkError("Malformed decrypted catalog response.")
      }
    diagnostics.record(
      SyncDiagnosticStage.CATALOG_PARSE,
      true,
      "Parsed catalog: products=${dto.products.size}, categories=${dto.categories.size}, tables=${dto.tables.size}, v=${dto.catalogVersion}, upToDate=${dto.upToDate}",
    )
    val businessMatches = LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.businessId)
    val keyMatches = dto.serverPublicKey.isNotBlank() &&
      LanV2SecureChannel.arePublicKeysEqual(session.trustedOwnerPublicKey, dto.serverPublicKey)
    if (!businessMatches || !keyMatches) {
      diagnostics.record(
        SyncDiagnosticStage.IDENTITY_VERIFICATION,
        false,
        "Catalog identity mismatch (businessMatch=$businessMatches, keyMatch=$keyMatches)",
      )
      return OwnerV2CallResult.IdentityMismatch(
        "Catalog response failed pinned Owner identity verification.",
      )
    }
    session.updateExpiryMetadata(dto.sessionExpiresAtMs, dto.refreshRecommended)
    diagnostics.record(
      SyncDiagnosticStage.IDENTITY_VERIFICATION,
      true,
      "Catalog businessId and pinned Owner public key verified.",
    )
    return OwnerV2CallResult.Success(dto)
  }

  /**
   * Uploads a batch of transactions (up to 500) over `POST /api/v2/transactions/push`
   * with per-tx SHA-256 checksum, canonical `batchDigest`, and ECDSA batch signature.
   */
  fun pushTransactions(
    session: OwnerV2Session,
    cashierName: String,
    transactions: List<CashierTransactionPushWireDto>,
  ): OwnerV2CallResult<PushTransactionsResponseWireDto> {
    if (transactions.isEmpty()) {
      return OwnerV2CallResult.Success(
        PushTransactionsResponseWireDto(
          success = true,
          acknowledgedIds = emptyList(),
          rejectedIds = emptyList(),
          message = "No pending sales to upload.",
          serverTimestamp = clockMs(),
          rejectedReasons = emptyList(),
        ),
      )
    }
    if (transactions.size > LanV2SecureChannel.MAX_TRANSACTIONS_PER_BATCH) {
      return OwnerV2CallResult.NetworkError(
        "Batch exceeds Owner maximum of ${LanV2SecureChannel.MAX_TRANSACTIONS_PER_BATCH} transactions.",
      )
    }

    val withChecksums = transactions.map { tx ->
      if (tx.checksum.isBlank()) tx.copy(checksum = LanV2SecureChannel.computeTransactionChecksum(tx)) else tx
    }
    val batchDigest = LanV2SecureChannel.computePushBatchDigest(withChecksums)
    val cleanCashierName = cashierName.trim().ifBlank { "Cashier" }

    // Pre-check plaintext size against Owner limits so multi-sale batches split cleanly before sending.
    val probeJson = OwnerV2JsonCodec.encodePushRequest(
      PushTransactionsRequestWireDto(
        deviceId = session.deviceId,
        cashierName = cleanCashierName,
        authToken = session.sessionId,
        businessId = session.businessId,
        signature = "",
        transactions = withChecksums,
        clientTimestamp = adjustedClockMs(),
        batchDigest = batchDigest,
      ),
    )
    if (probeJson.toByteArray(Charsets.UTF_8).size > LanV2SecureChannel.MAX_PLAINTEXT_JSON_BYTES - 1_024) {
      return OwnerV2CallResult.HttpApiError(
        httpCode = 413,
        errorCode = OwnerV2ErrorCodes.PAYLOAD_TOO_LARGE,
        message = "Transaction batch exceeds Owner frame payload limit.",
      )
    }

    val replyPlain = sendEncryptedFrameWithClockSkewRetry(session, "/api/v2/transactions/push") {
      val pushTimestamp = adjustedClockMs()
      val signature = identityStore.sign(
        LanV2SecureChannel.buildPushBatchSignaturePayload(
          deviceId = session.deviceId,
          businessId = session.businessId,
          clientTimestamp = pushTimestamp,
          batchDigest = batchDigest,
        ),
      )
      val pushReq = PushTransactionsRequestWireDto(
        deviceId = session.deviceId,
        cashierName = cleanCashierName,
        authToken = session.sessionId,
        businessId = session.businessId,
        signature = signature,
        transactions = withChecksums,
        clientTimestamp = pushTimestamp,
        batchDigest = batchDigest,
      )
      OwnerV2JsonCodec.encodePushRequest(pushReq)
    }
    val plain = when (replyPlain) {
      is OwnerV2CallResult.Success -> replyPlain.value
      is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
      is OwnerV2CallResult.HttpApiError -> return replyPlain
      is OwnerV2CallResult.IdentityMismatch -> return replyPlain
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
      is OwnerV2CallResult.NetworkError -> return replyPlain
    }
    val dto = OwnerV2JsonCodec.decodePushResponse(plain)
      ?: return OwnerV2CallResult.NetworkError("Malformed decrypted transaction push reply.")
    return OwnerV2CallResult.Success(dto)
  }

  /**
   * Verifies cashier ID and PIN over the authenticated encrypted LAN v2 session using
   * `POST /api/v2/auth/cashier/verify` per `OWNER_CREDENTIAL_PROTOCOL_HANDOFF.txt`.
   *
   * Never logs or persists raw PIN contents. Validates the complete encrypted response
   * envelope, GCM tag, monotonic S2C sequence, nonce uniqueness, business/device binding,
   * and response status consistency before trusting any authentication result.
   */
  fun verifyCashierCredentials(
    session: OwnerV2Session,
    rawCashierId: String,
    pin: CharArray,
  ): OwnerV2CallResult<CashierCredentialVerifyResponseDto> {
    val normalizedId = rawCashierId.trim().uppercase(Locale.ROOT)
    if (!CASHIER_ID_REGEX.matches(normalizedId)) {
      return OwnerV2CallResult.Success(
        CashierCredentialVerifyResponseDto(
          authorized = false,
          status = CashierCredentialVerifyStatus.INVALID_CREDENTIALS.name,
          cashierId = "",
          cashierName = "",
          credentialVersion = 0,
          businessId = session.businessId,
          deviceId = session.deviceId,
          verifiedAtMs = 0L,
          retryAfterSeconds = 0,
          message = "Invalid Cashier ID or PIN",
        ),
      )
    }
    if (pin.size !in 4..8 || !pin.all { it in '0'..'9' }) {
      return OwnerV2CallResult.Success(
        CashierCredentialVerifyResponseDto(
          authorized = false,
          status = CashierCredentialVerifyStatus.INVALID_CREDENTIALS.name,
          cashierId = "",
          cashierName = "",
          credentialVersion = 0,
          businessId = session.businessId,
          deviceId = session.deviceId,
          verifiedAtMs = 0L,
          retryAfterSeconds = 0,
          message = "Invalid Cashier ID or PIN",
        ),
      )
    }
    if (session.isClosed || session.isExpired(adjustedClockMs())) {
      return OwnerV2CallResult.AuthOrApprovalError(
        status = null,
        httpCode = 401,
        message = "LAN v2 session expired. Re-establishing session required.",
      )
    }

    val pinString = String(pin)
    val replyPlain = sendEncryptedFrameWithClockSkewRetry(session, ENDPOINT_CASHIER_AUTH_VERIFY) {
      OwnerV2JsonCodec.encodeCashierCredentialVerifyRequest(
        CashierCredentialVerifyRequestDto(
          deviceId = session.deviceId,
          businessId = session.businessId,
          clientTimestamp = adjustedClockMs(),
          cashierId = normalizedId,
          pin = pinString,
        ),
      )
    }
    val plain = when (replyPlain) {
      is OwnerV2CallResult.Success -> replyPlain.value
      is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
      is OwnerV2CallResult.HttpApiError -> return replyPlain
      is OwnerV2CallResult.IdentityMismatch -> return replyPlain
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
      is OwnerV2CallResult.NetworkError -> return replyPlain
    }
    val dto = OwnerV2JsonCodec.decodeCashierCredentialVerifyResponse(plain)
      ?: return OwnerV2CallResult.NetworkError("Malformed decrypted credential verification response.")

    if (!LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.businessId) ||
      dto.deviceId != session.deviceId
    ) {
      return OwnerV2CallResult.IdentityMismatch(
        "Credential verification response identity mismatch with active Owner session.",
      )
    }

    val parsedStatus = dto.parsedStatus
      ?: return OwnerV2CallResult.IdentityMismatch(
        "Unrecognized credential verification status from Owner.",
      )

    return when (parsedStatus) {
      CashierCredentialVerifyStatus.VERIFIED -> {
        if (!dto.authorized ||
          dto.cashierId.isBlank() ||
          dto.cashierId.trim().uppercase(Locale.ROOT) != normalizedId
        ) {
          OwnerV2CallResult.IdentityMismatch(
            "Inconsistent VERIFIED credential response from Owner.",
          )
        } else {
          OwnerV2CallResult.Success(dto)
        }
      }

      CashierCredentialVerifyStatus.INVALID_CREDENTIALS,
      CashierCredentialVerifyStatus.ACCOUNT_INACTIVE,
      CashierCredentialVerifyStatus.RATE_LIMITED,
      -> {
        if (dto.authorized) {
          OwnerV2CallResult.IdentityMismatch(
            "Inconsistent non-verified credential response marked authorized.",
          )
        } else {
          OwnerV2CallResult.Success(dto)
        }
      }
    }
  }

  /**
   * Downloads a product image over the active encrypted LAN v2 session using bounded chunks
   * (`POST /api/v2/products/image`). Fails gracefully with HTTP 404/405/501 when the Owner build
   * does not expose the image endpoint yet.
   */
  fun downloadProductImage(
    session: OwnerV2Session,
    productId: String,
    imageId: String,
    endpointPath: String = ENDPOINT_PRODUCT_IMAGE,
    maxTotalBytes: Int = MAX_PRODUCT_IMAGE_BYTES,
  ): OwnerV2CallResult<ProductImageBytesResult> {
    if (!com.example.domain.qr.CmsAssetKeys.isSafeIdentifier(productId)) {
      return OwnerV2CallResult.IdentityMismatch("Rejected unsafe productId for image transfer.")
    }
    if (!com.example.domain.qr.CmsAssetKeys.isSafeIdentifier(imageId)) {
      return OwnerV2CallResult.IdentityMismatch("Rejected unsafe imageId for image transfer.")
    }
    val safeEndpoint = endpointPath.trim().takeIf {
      it.startsWith("/api/v2/") && !it.contains("..") && !it.contains('\\')
    } ?: ENDPOINT_PRODUCT_IMAGE
    val out = ByteArrayOutputStream()
    var offsetBytes = 0L
    var expectedTotal = -1L
    var mimeType: String? = null
    var sha256: String? = null
    var version: String? = null
    var chunkCount = 0
    var restartedForRange = false
    var restartedForReplace = false

    while (chunkCount < MAX_IMAGE_CHUNKS) {
      chunkCount++
      val reqOffset = offsetBytes
      val replyPlain = sendEncryptedFrameWithClockSkewRetry(session, safeEndpoint) {
        OwnerV2JsonCodec.encodeProductImageRequest(
          ProductImageSyncRequestWireDto(
            deviceId = session.deviceId,
            businessId = session.businessId,
            productId = productId,
            imageId = imageId,
            offsetBytes = reqOffset,
            maxChunkBytes = ProductImageSyncRequestWireDto.DEFAULT_IMAGE_CHUNK_BYTES,
            clientTimestamp = adjustedClockMs(),
          ),
        )
      }
      val plain = when (replyPlain) {
        is OwnerV2CallResult.Success -> replyPlain.value
        is OwnerV2CallResult.HttpApiError -> {
          // HTTP 416: restart download once from offset zero.
          if (replyPlain.httpCode == 416 && !restartedForRange) {
            restartedForRange = true
            out.reset()
            offsetBytes = 0L
            expectedTotal = -1L
            mimeType = null
            sha256 = null
            version = null
            continue
          }
          // HTTP 409 IMAGE_REPLACED: restart transfer once from offset zero; if it persists, bubble up so caller refreshes catalog.
          if (replyPlain.httpCode == 409 &&
            (replyPlain.errorCode == OwnerV2ErrorCodes.IMAGE_REPLACED || replyPlain.errorCode == null) &&
            !restartedForReplace
          ) {
            restartedForReplace = true
            out.reset()
            offsetBytes = 0L
            expectedTotal = -1L
            mimeType = null
            sha256 = null
            version = null
            continue
          }
          return replyPlain
        }
        is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
        is OwnerV2CallResult.IdentityMismatch -> return replyPlain
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
        is OwnerV2CallResult.NetworkError -> return replyPlain
      }
      val dto = OwnerV2JsonCodec.decodeProductImageResponse(plain)
        ?: return OwnerV2CallResult.NetworkError("Malformed product image response.")
      if (!LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.businessId)) {
        return OwnerV2CallResult.IdentityMismatch(
          "Product image response businessId did not match active session.",
        )
      }
      if (dto.productId != productId || dto.imageId != imageId) {
        return OwnerV2CallResult.IdentityMismatch("Product image response did not match requested item.")
      }
      if (dto.totalSizeBytes <= 0L || dto.totalSizeBytes > maxTotalBytes.toLong()) {
        return OwnerV2CallResult.NetworkError("Product image size is invalid or exceeds 2 MiB limit.")
      }
      if (expectedTotal < 0L) {
        expectedTotal = dto.totalSizeBytes
      } else if (expectedTotal != dto.totalSizeBytes) {
        if (!restartedForReplace) {
          restartedForReplace = true
          out.reset()
          offsetBytes = 0L
          expectedTotal = -1L
          mimeType = null
          sha256 = null
          version = null
          continue
        }
        return OwnerV2CallResult.HttpApiError(
          httpCode = 409,
          errorCode = OwnerV2ErrorCodes.IMAGE_REPLACED,
          message = "Product image changed mid-transfer.",
        )
      }
      if (dto.offsetBytes != reqOffset) {
        return OwnerV2CallResult.NetworkError("Product image chunk offset mismatch.")
      }
      val chunkBytes = try {
        android.util.Base64.decode(dto.dataB64, android.util.Base64.DEFAULT)
      } catch (_: Exception) {
        return OwnerV2CallResult.NetworkError("Malformed base64 product image chunk.")
      }
      if (chunkBytes.size != dto.chunkSizeBytes) {
        return OwnerV2CallResult.NetworkError("Product image chunk size mismatch.")
      }
      if (out.size() + chunkBytes.size > maxTotalBytes) {
        return OwnerV2CallResult.NetworkError("Product image exceeded maximum allowed size.")
      }
      out.write(chunkBytes)
      val expectedNextOffset = reqOffset + chunkBytes.size
      if (dto.nextOffsetBytes != expectedNextOffset) {
        return OwnerV2CallResult.NetworkError("Product image nextOffsetBytes mismatch.")
      }
      offsetBytes = dto.nextOffsetBytes
      if (mimeType == null) mimeType = dto.mimeType
      if (sha256 == null) sha256 = dto.sha256
      if (version == null) version = dto.version
      if (!dto.hasMore || offsetBytes >= expectedTotal) {
        val bytes = out.toByteArray()
        if (bytes.size.toLong() != expectedTotal) {
          return OwnerV2CallResult.NetworkError("Incomplete product image transfer.")
        }
        return OwnerV2CallResult.Success(
          ProductImageBytesResult(
            bytes = bytes,
            mimeType = mimeType,
            sha256 = sha256,
            version = version,
          ),
        )
      }
      if (chunkBytes.isEmpty()) {
        return OwnerV2CallResult.NetworkError("Empty non-terminal product image chunk.")
      }
    }
    return OwnerV2CallResult.NetworkError("Product image transfer exceeded chunk limit.")
  }

  private inline fun sendEncryptedFrameWithClockSkewRetry(
    session: OwnerV2Session,
    endpoint: String,
    plaintextBuilder: () -> String,
  ): OwnerV2CallResult<String> {
    val first = sendEncryptedFrame(session, endpoint, plaintextBuilder())
    if (first is OwnerV2CallResult.AuthOrApprovalError &&
      !first.rehandshakeRequired &&
      !session.isClosed &&
      first.httpCode == 401 &&
      first.errorCode == OwnerV2ErrorCodes.CLOCK_SKEW_EXCEEDED &&
      applyClockOffsetFromServerTimestamp(first.serverTimestamp)
    ) {
      diagnostics.record(
        SyncDiagnosticStage.IDENTITY_VERIFICATION,
        true,
        "Adjusted clock offset by ${clockOffsetMs}ms after CLOCK_SKEW_EXCEEDED; retrying $endpoint once.",
      )
      return sendEncryptedFrame(session, endpoint, plaintextBuilder())
    }
    return first
  }

  private fun sendEncryptedFrame(
    session: OwnerV2Session,
    endpoint: String,
    plaintextJson: String,
  ): OwnerV2CallResult<String> = synchronized(session.frameIoLock) {
    sendEncryptedFrameLocked(session, endpoint, plaintextJson)
  }

  private fun sendEncryptedFrameLocked(
    session: OwnerV2Session,
    endpoint: String,
    plaintextJson: String,
  ): OwnerV2CallResult<String> {
    val frame = synchronized(session) {
      if (session.isClosed) {
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "LAN v2 session is closed.",
          errorCode = OwnerV2ErrorCodes.SESSION_EXPIRED,
          rehandshakeRequired = true,
          retryable = true,
          pairingPreserved = true,
        )
      }
      val seq = session.nextC2sSeq
      val encrypted = try {
        LanV2SecureChannel.encryptFrame(
          keys = session.trafficKeys,
          direction = LanV2SecureChannel.DIR_C2S,
          sessionId = session.sessionId,
          deviceId = session.deviceId,
          businessId = session.businessId,
          endpoint = endpoint,
          seq = seq,
          plaintextJson = plaintextJson,
        )
      } catch (_: IllegalArgumentException) {
        return OwnerV2CallResult.HttpApiError(
          httpCode = 413,
          errorCode = OwnerV2ErrorCodes.PAYLOAD_TOO_LARGE,
          message = "Encrypted request for $endpoint exceeds Owner frame payload limit.",
        )
      } catch (_: Exception) {
        return OwnerV2CallResult.NetworkError("Failed to encrypt request for $endpoint.")
      }
      session.nextC2sSeq = seq + 1L
      encrypted
    }
    val httpRes = executeRequest(
      host = session.host,
      port = session.port,
      method = "POST",
      path = endpoint,
      body = OwnerV2JsonCodec.encodeSecureFrame(frame),
    ) ?: return OwnerV2CallResult.NetworkError("Connection lost talking to Owner at ${session.host}:${session.port}.")

    diagnostics.record(
      SyncDiagnosticStage.HTTP_STATUS,
      httpRes.isSuccessful,
      "$endpoint -> HTTP ${httpRes.code}",
    )
    if (httpRes.code == 426) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked("Owner requires encrypted LAN v2.")
    }
    if (!httpRes.isSuccessful) {
      val apiErr = OwnerV2JsonCodec.decodeApiError(httpRes.body)
      val msg = apiErr?.message ?: "Encrypted request to $endpoint failed (${httpRes.code})."
      val retryAfter = httpRes.retryAfterSeconds ?: apiErr?.retryAfterSeconds
      val isReauth = apiErr != null && (
        apiErr.rehandshakeRequired ||
          apiErr.code == OwnerV2ErrorCodes.REAUTH_REQUIRED ||
          apiErr.code == OwnerV2ErrorCodes.REFRESH_REPLAY_DETECTED
        )
      if (isReauth) {
        if (apiErr.code == OwnerV2ErrorCodes.CLOCK_SKEW_EXCEEDED) {
          applyClockOffsetFromServerTimestamp(apiErr.serverTimestamp)
        }
        session.close()
        return OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = httpRes.code,
          message = "HTTP ${httpRes.code}: $msg",
          errorCode = apiErr.code,
          retryAfterSeconds = retryAfter,
          serverTimestamp = apiErr.serverTimestamp,
          rehandshakeRequired = true,
          retryable = apiErr.retryable,
          pairingPreserved = apiErr.pairingPreserved,
        )
      }
      return when (httpRes.code) {
        401, 403 -> OwnerV2CallResult.AuthOrApprovalError(
          status = classifyHandshakeOrSessionAuthStatus(msg),
          httpCode = httpRes.code,
          message = "HTTP ${httpRes.code}: $msg",
          errorCode = apiErr?.code,
          retryAfterSeconds = retryAfter,
          serverTimestamp = apiErr?.serverTimestamp,
          rehandshakeRequired = apiErr?.rehandshakeRequired ?: false,
          retryable = apiErr?.retryable ?: false,
          pairingPreserved = apiErr?.pairingPreserved ?: false,
        )
        404, 405, 501 -> OwnerV2CallResult.HttpApiError(
          httpCode = httpRes.code,
          errorCode = apiErr?.code,
          message = "HTTP ${httpRes.code}: $msg",
          retryAfterSeconds = retryAfter,
          serverTimestamp = apiErr?.serverTimestamp,
        )
        409, 413, 416, 429, 503 -> {
          val defaultCode = when (httpRes.code) {
            409 -> if (endpoint == ENDPOINT_SB_MENU_CMS_ASSET) OwnerV2ErrorCodes.ASSET_REPLACED else OwnerV2ErrorCodes.IMAGE_REPLACED
            413 -> OwnerV2ErrorCodes.PAYLOAD_TOO_LARGE
            416 -> OwnerV2ErrorCodes.RANGE_NOT_SATISFIABLE
            429 -> OwnerV2ErrorCodes.RATE_LIMITED
            503 -> OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS
            else -> null
          }
          val effectiveRetry = retryAfter ?: if (httpRes.code == 503) DEFAULT_RECOVERY_RETRY_SECONDS else null
          OwnerV2CallResult.HttpApiError(
            httpCode = httpRes.code,
            errorCode = apiErr?.code ?: defaultCode,
            message = "HTTP ${httpRes.code}: $msg",
            retryAfterSeconds = effectiveRetry,
            serverTimestamp = apiErr?.serverTimestamp,
          )
        }
        else -> OwnerV2CallResult.NetworkError("HTTP ${httpRes.code}: $msg", retryAfterSeconds = retryAfter)
      }
    }
    val replyEnv = OwnerV2JsonCodec.decodeSecureFrame(httpRes.body)
      ?: run {
        diagnostics.record(
          SyncDiagnosticStage.FRAME_VALIDATION,
          false,
          "$endpoint returned malformed SecureFrameEnvelope",
        )
        return OwnerV2CallResult.NetworkError("Malformed encrypted reply envelope from $endpoint.")
      }

    return synchronized(session) {
      if (session.isClosed) {
        return@synchronized OwnerV2CallResult.AuthOrApprovalError(
          status = null,
          httpCode = 401,
          message = "LAN v2 session is closed.",
        )
      }
      if (replyEnv.protocolVersion != LanV2SecureChannel.PROTOCOL_VERSION ||
        replyEnv.endpoint != endpoint ||
        replyEnv.sessionId != session.sessionId ||
        replyEnv.deviceId != session.deviceId ||
        !LanV2SecureChannel.areBusinessIdsEqual(replyEnv.businessId, session.businessId) ||
        replyEnv.seq != session.expectedS2cSeq ||
        session.hasSeenS2cFrameNonce(replyEnv.frameNonce)
      ) {
        diagnostics.record(
          SyncDiagnosticStage.FRAME_VALIDATION,
          false,
          "$endpoint frame header/seq/replay check failed (seq=${replyEnv.seq}, expected=${session.expectedS2cSeq})",
        )
        return@synchronized OwnerV2CallResult.IdentityMismatch(
          "Out-of-order, replayed, or mismatched reply frame from $endpoint.",
        )
      }
      try {
        val plain = LanV2SecureChannel.decryptFrame(
          keys = session.trafficKeys,
          expectedDirection = LanV2SecureChannel.DIR_S2C,
          expectedEndpoint = endpoint,
          envelope = replyEnv,
        )
        // Advance replay window ONLY after GCM authentication succeeds.
        session.recordS2cFrameNonce(replyEnv.frameNonce)
        session.expectedS2cSeq++
        diagnostics.record(
          SyncDiagnosticStage.FRAME_VALIDATION,
          true,
          "$endpoint AES-256-GCM frame verified (seq=${replyEnv.seq})",
        )
        OwnerV2CallResult.Success(plain)
      } catch (_: Exception) {
        diagnostics.record(
          SyncDiagnosticStage.FRAME_VALIDATION,
          false,
          "$endpoint AES-256-GCM authentication failed",
        )
        OwnerV2CallResult.IdentityMismatch("Encrypted reply from $endpoint failed authentication.")
      }
    }
  }

  internal fun executeRequest(
    host: String,
    port: Int,
    method: String,
    path: String,
    body: String?,
  ): RawHttpResponse? {
    if (!LanV2SecureChannel.isPrivateHotspotOrLanHost(host)) {
      throw SecurityException("Blocked non-private LAN host: $host")
    }
    if (port !in 1..65535) {
      throw IllegalArgumentException("Invalid Owner port: $port")
    }
    val bodyBytes = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
    if (bodyBytes.size > LanV2SecureChannel.MAX_OWNER_HTTP_BODY_BYTES) {
      return RawHttpResponse(
        code = 413,
        body = """{"code":"PAYLOAD_TOO_LARGE","message":"Request body exceeds Owner 1 MiB limit."}""",
      )
    }
    return try {
      Socket().use { socket ->
        socket.soTimeout = readTimeoutMs
        socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
        val out = socket.getOutputStream()
        val headers = StringBuilder().apply {
          append("$method $path HTTP/1.1\r\n")
          append("Host: $host:$port\r\n")
          append("Connection: close\r\n")
          if (method.equals("POST", ignoreCase = true) || body != null) {
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
          }
          append("\r\n")
        }
        out.write(headers.toString().toByteArray(Charsets.UTF_8))
        if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
        out.flush()

        val rawIn = BufferedInputStream(socket.getInputStream())
        val statusLine = readLineCrLf(rawIn) ?: return null
        val statusCode = parseHttpStatusCode(statusLine) ?: return null
        var contentLength = -1
        var hasContentLength = false
        var invalidContentLength = false
        var isChunked = false
        var retryAfterSeconds: Int? = null
        var headerCount = 0
        while (true) {
          val line = readLineCrLf(rawIn) ?: break
          if (line.isEmpty()) break
          headerCount++
          if (headerCount > MAX_HEADER_COUNT) {
            throw IllegalStateException("HTTP response exceeded header count limit")
          }
          val colon = line.indexOf(':')
          if (colon > 0) {
            val k = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            val v = line.substring(colon + 1).trim()
            if (k == "content-length") {
              val parsed = v.toIntOrNull()
              if (parsed == null || parsed < 0 || (hasContentLength && contentLength != parsed)) {
                invalidContentLength = true
              } else {
                hasContentLength = true
                contentLength = parsed
              }
            } else if (k == "transfer-encoding") {
              if (v.lowercase(Locale.ROOT).contains("chunked")) {
                isChunked = true
              }
            } else if (k == "retry-after") {
              val parsed = v.toIntOrNull()
              if (parsed != null && parsed >= 0) {
                retryAfterSeconds = parsed.coerceAtMost(MAX_RETRY_AFTER_SECONDS)
              }
            }
          }
        }
        if (invalidContentLength) {
          throw IllegalStateException("Owner HTTP response has invalid Content-Length")
        }
        if (hasContentLength && contentLength > LanV2SecureChannel.MAX_HTTP_BODY_BYTES) {
          throw IllegalStateException("Owner HTTP response exceeds 2 MiB limit")
        }
        val responseBody = when {
          isChunked -> readChunkedBody(rawIn, LanV2SecureChannel.MAX_HTTP_BODY_BYTES)
          hasContentLength -> readFixedLengthBody(rawIn, contentLength)
          else -> readBoundedUntilEof(rawIn, LanV2SecureChannel.MAX_HTTP_BODY_BYTES)
        }
        diagnostics.record(
          SyncDiagnosticStage.TCP_HTTP_CONNECT,
          true,
          "$method $path to $host:$port -> HTTP $statusCode",
        )
        RawHttpResponse(statusCode, responseBody, retryAfterSeconds)
      }
    } catch (e: Exception) {
      diagnostics.record(
        SyncDiagnosticStage.TCP_HTTP_CONNECT,
        false,
        "$method $path to $host:$port failed (${e.javaClass.simpleName})",
      )
      null
    }
  }

  internal fun parseHttpStatusCode(statusLine: String): Int? {
    val trimmed = statusLine.trim()
    if (!trimmed.startsWith("HTTP/1.")) return null
    val parts = trimmed.split(Regex("\\s+"), limit = 3)
    if (parts.size < 2) return null
    val code = parts[1].toIntOrNull() ?: return null
    return if (code in 100..599) code else null
  }

  internal fun readFixedLengthBody(input: InputStream, contentLength: Int): String {
    if (contentLength <= 0) return ""
    val outBuf = ByteArrayOutputStream(minOf(contentLength, STREAM_BUFFER_BYTES))
    val chunk = ByteArray(STREAM_BUFFER_BYTES)
    var remaining = contentLength
    while (remaining > 0) {
      val toRead = minOf(remaining, chunk.size)
      val r = input.read(chunk, 0, toRead)
      if (r == -1) {
        throw java.io.EOFException("Truncated HTTP response body: missing $remaining bytes")
      }
      outBuf.write(chunk, 0, r)
      remaining -= r
    }
    return outBuf.toString(Charsets.UTF_8.name())
  }

  internal fun readBoundedUntilEof(input: InputStream, maxBytes: Int): String {
    val outBuf = ByteArrayOutputStream()
    val chunk = ByteArray(STREAM_BUFFER_BYTES)
    while (true) {
      val r = input.read(chunk)
      if (r == -1) break
      if (outBuf.size() + r > maxBytes) {
        throw IllegalStateException("Owner HTTP response exceeds 2 MiB limit")
      }
      outBuf.write(chunk, 0, r)
    }
    return outBuf.toString(Charsets.UTF_8.name())
  }

  internal fun readChunkedBody(input: InputStream, maxBytes: Int): String {
    val outBuf = ByteArrayOutputStream()
    val chunk = ByteArray(STREAM_BUFFER_BYTES)
    var chunkCount = 0
    while (true) {
      chunkCount++
      if (chunkCount > MAX_CHUNK_COUNT) {
        throw IllegalStateException("Owner HTTP chunked response exceeded chunk limit")
      }
      val sizeLine = readLineCrLf(input)
        ?: throw java.io.EOFException("Unexpected EOF reading HTTP chunk size")
      val sizeToken = sizeLine.substringBefore(';').trim()
      val chunkSize = sizeToken.toIntOrNull(16)
        ?: throw IllegalStateException("Malformed HTTP chunk size")
      if (chunkSize < 0) {
        throw IllegalStateException("Negative HTTP chunk size")
      }
      if (chunkSize == 0) {
        // Consume optional trailers up to bounded limit.
        var trailers = 0
        while (trailers <= MAX_HEADER_COUNT) {
          val trailer = readLineCrLf(input) ?: break
          if (trailer.isEmpty()) break
          trailers++
        }
        break
      }
      if (outBuf.size() + chunkSize > maxBytes) {
        throw IllegalStateException("Owner HTTP chunked response exceeds 2 MiB limit")
      }
      var remaining = chunkSize
      while (remaining > 0) {
        val r = input.read(chunk, 0, minOf(remaining, chunk.size))
        if (r == -1) {
          throw java.io.EOFException("Unexpected EOF reading HTTP chunk payload")
        }
        outBuf.write(chunk, 0, r)
        remaining -= r
      }
      val crlf = readLineCrLf(input)
        ?: throw java.io.EOFException("Missing CRLF after HTTP chunk payload")
      if (crlf.isNotEmpty()) {
        throw IllegalStateException("Malformed CRLF delimiter after HTTP chunk payload")
      }
    }
    return outBuf.toString(Charsets.UTF_8.name())
  }

  private fun readLineCrLf(input: InputStream): String? {
    val buffer = ByteArrayOutputStream(128)
    while (true) {
      val b = input.read()
      if (b == -1) {
        return if (buffer.size() == 0) null else buffer.toString(Charsets.UTF_8.name())
      }
      if (b == '\n'.code) {
        val bytes = buffer.toByteArray()
        val len = if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) {
          bytes.size - 1
        } else {
          bytes.size
        }
        return String(bytes, 0, len, Charsets.UTF_8)
      }
      if (buffer.size() >= MAX_HEADER_LINE_BYTES) {
        throw IllegalStateException("HTTP response header exceeded limit")
      }
      buffer.write(b)
    }
  }

  private fun classifyHandshakeOrSessionAuthStatus(msg: String): OwnerV2DeviceStatus? {
    val lower = msg.lowercase(Locale.ROOT)
    // Owner returns combined 403 messages ("...pending approval, or revoked...").
    // Preserve local device state rather than falsely escalating PENDING_APPROVAL to REVOKED.
    if (lower.contains("pending") && lower.contains("revoked")) {
      return null
    }
    return when {
      lower.contains("revoked") -> OwnerV2DeviceStatus.REVOKED
      lower.contains("pending") -> OwnerV2DeviceStatus.PENDING_APPROVAL
      lower.contains("not registered") -> OwnerV2DeviceStatus.NOT_PAIRED
      else -> null
    }
  }

  companion object {
    const val ENDPOINT_HANDSHAKE_REFRESH = "/api/v2/handshake/refresh"
    const val ENDPOINT_SYNC_STATE = "/api/v2/sync/state"
    const val ENDPOINT_CASHIER_AUTH_VERIFY = "/api/v2/auth/cashier/verify"
    const val ENDPOINT_PRODUCT_IMAGE = "/api/v2/products/image"
    const val ENDPOINT_SB_MENU_CMS = "/api/v2/smartbusiness/menu-cms"
    const val ENDPOINT_SB_MENU_CMS_ASSET = "/api/v2/smartbusiness/menu-cms/asset"
    const val ENDPOINT_SB_TABLES = "/api/v2/smartbusiness/tables"
    const val ENDPOINT_SB_STAFF = "/api/v2/smartbusiness/staff"
    const val ENDPOINT_SB_QR_ORDERS_SYNC = "/api/v2/smartbusiness/qr-orders/sync"
    const val DEFAULT_IMAGE_CHUNK_BYTES = 128 * 1024
    const val MAX_IMAGE_CHUNK_BYTES = 256 * 1024
    val CASHIER_ID_REGEX = Regex("^[A-Z0-9_-]{3,32}$")
    const val DEFAULT_CONNECT_TIMEOUT_MS = 6_000
    const val DEFAULT_READ_TIMEOUT_MS = 15_000
    const val MAX_PRODUCT_IMAGE_BYTES = 2 * 1024 * 1024
    const val DEFAULT_RECOVERY_RETRY_SECONDS = 5
    const val MAX_RETRY_AFTER_SECONDS = 3_600
    private const val MAX_IMAGE_CHUNKS = 32
    private const val MAX_HEADER_LINE_BYTES = 16 * 1024
    private const val STREAM_BUFFER_BYTES = 8 * 1024
    private const val MAX_HEADER_COUNT = 128
    private const val MAX_CHUNK_COUNT = 4096
    private const val MAX_SEEN_REFRESH_ITEMS = 64
    private const val REFRESH_REPLAY_TTL_MS = 60L * 60L * 1000L
  }

  private class BoundedReplayCache(
    private val maxSize: Int,
    private val ttlMs: Long,
  ) {
    private val entries = LinkedHashMap<String, Long>(maxSize, 0.75f, false)

    private fun prune(nowMs: Long) {
      val iter = entries.entries.iterator()
      while (iter.hasNext()) {
        val e = iter.next()
        if (nowMs - e.value > ttlMs) iter.remove()
      }
      while (entries.size > maxSize) {
        val firstKey = entries.entries.firstOrNull()?.key ?: break
        entries.remove(firstKey)
      }
    }

    fun contains(value: String, nowMs: Long): Boolean {
      prune(nowMs)
      return entries.containsKey(value)
    }

    fun record(value: String, nowMs: Long) {
      prune(nowMs)
      entries.remove(value)
      entries[value] = nowMs
      while (entries.size > maxSize) {
        val firstKey = entries.entries.firstOrNull()?.key ?: break
        entries.remove(firstKey)
      }
    }
  }
}

data class ProductImageBytesResult(
  val bytes: ByteArray,
  val mimeType: String?,
  val sha256: String?,
  val version: String?,
)
