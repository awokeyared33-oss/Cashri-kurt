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
) : AutoCloseable {
  override fun close() {
    trafficKeys.wipe()
  }
}

sealed class OwnerV2CallResult<out T> {
  data class Success<T>(val value: T) : OwnerV2CallResult<T>()
  data class AuthOrApprovalError(
    val status: OwnerV2DeviceStatus?,
    val httpCode: Int,
    val message: String,
  ) : OwnerV2CallResult<Nothing>()
  data class IdentityMismatch(val message: String) : OwnerV2CallResult<Nothing>()
  data class ProtocolDowngradeBlocked(val message: String) : OwnerV2CallResult<Nothing>()
  data class NetworkError(val message: String) : OwnerV2CallResult<Nothing>()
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
) {

  data class RawHttpResponse(
    val code: Int,
    val body: String,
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

    if (dto.protocolVersion != LanV2SecureChannel.PROTOCOL_VERSION ||
      dto.nonce.isBlank() ||
      dto.serverEphemeralPublicKey.isBlank() ||
      dto.serverEphemeralSignature.isBlank()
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
    if (abs(clockMs() - dto.serverTimestamp) > LanV2SecureChannel.MAX_TIMESTAMP_SKEW_MS) {
      return OwnerV2CallResult.IdentityMismatch(
        "Device clock differs too far from Owner clock (> 5 min). Check device date & time.",
      )
    }
    val sigPayload = LanV2SecureChannel.buildServerEphemeralSignaturePayload(
      nonce = dto.nonce,
      timestamp = dto.serverTimestamp,
      businessId = dto.businessId,
      serverEphemeralPublicKey = dto.serverEphemeralPublicKey,
    )
    if (!LanV2SecureChannel.verifySignature(sigPayload, dto.serverEphemeralSignature, trustedOwnerPublicKey)) {
      return OwnerV2CallResult.IdentityMismatch(
        "Owner ephemeral signature verification failed. Connection aborted.",
      )
    }
    return OwnerV2CallResult.Success(dto)
  }

  /**
   * Registers this Cashier device using an encrypted `POST /api/v2/register/complete` frame
   * carrying either a one-time `pairingToken` or manual Owner `pin`.
   */
  fun registerDevice(
    host: String,
    port: Int,
    businessId: String,
    trustedOwnerPublicKey: String,
    cashierName: String,
    pairingToken: String,
    manualPin: String = "",
  ): OwnerV2CallResult<OwnerV2RegistrationOutcome> {
    val challengeRes = fetchVerifiedChallenge(host, port, businessId, trustedOwnerPublicKey)
    val challenge = when (challengeRes) {
      is OwnerV2CallResult.Success -> challengeRes.value
      is OwnerV2CallResult.AuthOrApprovalError -> return challengeRes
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
        pin = manualPin,
        businessId = businessId,
        publicKey = clientPubKey,
        signature = identitySig,
        pairingToken = pairingToken,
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
      is OwnerV2CallResult.IdentityMismatch -> return challengeRes
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return challengeRes
      is OwnerV2CallResult.NetworkError -> return challengeRes
    }
    return completeHandshake(host, port, businessId, trustedOwnerPublicKey, challenge)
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
      clientTimestamp = clockMs(),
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
      val msg = OwnerV2JsonCodec.decodeErrorMessage(httpRes.body)
        ?: "Handshake denied (${httpRes.code})."
      val status = classifyHandshakeOrSessionAuthStatus(msg)
      if (httpRes.code == 403 && msg.contains("business", ignoreCase = true)) {
        return OwnerV2CallResult.IdentityMismatch(msg)
      }
      return OwnerV2CallResult.AuthOrApprovalError(status, httpRes.code, msg)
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
   * Fetches encrypted catalog from `POST /api/v2/catalog` and verifies businessId + pinned Owner PK.
   */
  fun fetchCatalog(session: OwnerV2Session): OwnerV2CallResult<CatalogSyncResponseWireDto> {
    val reqJson = OwnerV2JsonCodec.encodeCatalogRequest(
      CatalogSyncRequestWireDto(
        deviceId = session.deviceId,
        businessId = session.businessId,
        timestamp = clockMs(),
      ),
    )
    val replyPlain = sendEncryptedFrame(session, "/api/v2/catalog", reqJson)
    val plain = when (replyPlain) {
      is OwnerV2CallResult.Success -> replyPlain.value
      is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
      is OwnerV2CallResult.IdentityMismatch -> return replyPlain
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
      is OwnerV2CallResult.NetworkError -> return replyPlain
    }
    val dto = OwnerV2JsonCodec.decodeCatalogResponse(plain)
      ?: return OwnerV2CallResult.NetworkError("Malformed decrypted catalog response.")
    if (!LanV2SecureChannel.areBusinessIdsEqual(session.businessId, dto.businessId) ||
      dto.serverPublicKey.isBlank() ||
      !LanV2SecureChannel.arePublicKeysEqual(session.trustedOwnerPublicKey, dto.serverPublicKey)
    ) {
      return OwnerV2CallResult.IdentityMismatch(
        "Catalog response failed pinned Owner identity verification.",
      )
    }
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
    val pushTimestamp = clockMs()
    val batchDigest = LanV2SecureChannel.computePushBatchDigest(withChecksums)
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
      cashierName = cashierName.trim().ifBlank { "Cashier" },
      authToken = session.sessionId,
      businessId = session.businessId,
      signature = signature,
      transactions = withChecksums,
      clientTimestamp = pushTimestamp,
      batchDigest = batchDigest,
    )
    val replyPlain = sendEncryptedFrame(
      session = session,
      endpoint = "/api/v2/transactions/push",
      plaintextJson = OwnerV2JsonCodec.encodePushRequest(pushReq),
    )
    val plain = when (replyPlain) {
      is OwnerV2CallResult.Success -> replyPlain.value
      is OwnerV2CallResult.AuthOrApprovalError -> return replyPlain
      is OwnerV2CallResult.IdentityMismatch -> return replyPlain
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return replyPlain
      is OwnerV2CallResult.NetworkError -> return replyPlain
    }
    val dto = OwnerV2JsonCodec.decodePushResponse(plain)
      ?: return OwnerV2CallResult.NetworkError("Malformed decrypted transaction push reply.")
    return OwnerV2CallResult.Success(dto)
  }

  private fun sendEncryptedFrame(
    session: OwnerV2Session,
    endpoint: String,
    plaintextJson: String,
  ): OwnerV2CallResult<String> {
    val frame = try {
      LanV2SecureChannel.encryptFrame(
        keys = session.trafficKeys,
        direction = LanV2SecureChannel.DIR_C2S,
        sessionId = session.sessionId,
        deviceId = session.deviceId,
        businessId = session.businessId,
        endpoint = endpoint,
        seq = session.nextC2sSeq++,
        plaintextJson = plaintextJson,
      )
    } catch (e: Exception) {
      return OwnerV2CallResult.NetworkError("Failed to encrypt request: ${e.message ?: "error"}")
    }
    val httpRes = executeRequest(
      host = session.host,
      port = session.port,
      method = "POST",
      path = endpoint,
      body = OwnerV2JsonCodec.encodeSecureFrame(frame),
    ) ?: return OwnerV2CallResult.NetworkError("Connection lost talking to Owner at ${session.host}:${session.port}.")

    if (httpRes.code == 426) {
      return OwnerV2CallResult.ProtocolDowngradeBlocked("Owner requires encrypted LAN v2.")
    }
    if (!httpRes.isSuccessful) {
      val msg = OwnerV2JsonCodec.decodeErrorMessage(httpRes.body)
        ?: "Encrypted request to $endpoint failed (${httpRes.code})."
      return when (httpRes.code) {
        401, 403 -> OwnerV2CallResult.AuthOrApprovalError(
          status = classifyHandshakeOrSessionAuthStatus(msg),
          httpCode = httpRes.code,
          message = msg,
        )
        else -> OwnerV2CallResult.NetworkError(msg)
      }
    }
    val replyEnv = OwnerV2JsonCodec.decodeSecureFrame(httpRes.body)
      ?: return OwnerV2CallResult.NetworkError("Malformed encrypted reply envelope from $endpoint.")
    if (replyEnv.sessionId != session.sessionId || replyEnv.seq != session.expectedS2cSeq) {
      return OwnerV2CallResult.IdentityMismatch("Out-of-order or mismatched reply frame from $endpoint.")
    }
    session.expectedS2cSeq++
    return try {
      val plain = LanV2SecureChannel.decryptFrame(
        keys = session.trafficKeys,
        expectedDirection = LanV2SecureChannel.DIR_S2C,
        expectedEndpoint = endpoint,
        envelope = replyEnv,
      )
      OwnerV2CallResult.Success(plain)
    } catch (_: Exception) {
      OwnerV2CallResult.IdentityMismatch("Encrypted reply from $endpoint failed authentication.")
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
    if (bodyBytes.size > LanV2SecureChannel.MAX_HTTP_BODY_BYTES) {
      return null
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
        val statusCode = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 502
        var contentLength = -1
        while (true) {
          val line = readLineCrLf(rawIn) ?: break
          if (line.isEmpty()) break
          val colon = line.indexOf(':')
          if (colon > 0) {
            val k = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            val v = line.substring(colon + 1).trim()
            if (k == "content-length") {
              contentLength = v.toIntOrNull() ?: -1
            }
          }
        }
        if (contentLength > LanV2SecureChannel.MAX_HTTP_BODY_BYTES) {
          throw IllegalStateException("Owner HTTP response exceeds 2 MiB limit")
        }
        val responseBody = if (contentLength >= 0) {
          val buf = ByteArray(contentLength)
          var totalRead = 0
          while (totalRead < contentLength) {
            val r = rawIn.read(buf, totalRead, contentLength - totalRead)
            if (r == -1) break
            totalRead += r
          }
          String(buf, 0, totalRead, Charsets.UTF_8)
        } else {
          val outBuf = ByteArrayOutputStream()
          val chunk = ByteArray(4096)
          while (outBuf.size() < LanV2SecureChannel.MAX_HTTP_BODY_BYTES) {
            val r = rawIn.read(chunk)
            if (r == -1) break
            outBuf.write(chunk, 0, minOf(r, LanV2SecureChannel.MAX_HTTP_BODY_BYTES - outBuf.size()))
          }
          outBuf.toString(Charsets.UTF_8.name())
        }
        RawHttpResponse(statusCode, responseBody)
      }
    } catch (_: Exception) {
      null
    }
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
    const val DEFAULT_CONNECT_TIMEOUT_MS = 6_000
    const val DEFAULT_READ_TIMEOUT_MS = 15_000
    private const val MAX_HEADER_LINE_BYTES = 16 * 1024
  }
}
