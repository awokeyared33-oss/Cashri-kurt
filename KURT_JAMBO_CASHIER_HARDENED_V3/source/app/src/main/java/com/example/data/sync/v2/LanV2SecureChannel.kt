package com.example.data.sync.v2

import android.util.Base64
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic transport primitives implementing Kurt & Jambo LAN Sync Protocol v2 verbatim:
 * - Strict NIST P-256 (secp256r1) curve parameter and on-curve point validation
 * - Ephemeral ECDH P-256 key agreement
 * - RFC 5869 HKDF-SHA256 directional key and IV-prefix derivation
 * - AES-256-GCM authenticated encryption (128-bit tag, 96-bit IV = prefix4 || seq64_BE)
 * - Exact AAD binding protocolVersion, direction, sessionId, deviceId, businessId, endpoint, seq, frameNonce
 * - Canonical SHA-256 transaction checksum and batchDigest matching Owner's `LanSecureChannel.kt`
 * - Exact `BigDecimal` conversion between Cashier integer minor units and Owner decimal wire fields
 */
object LanV2SecureChannel {
  const val PROTOCOL_VERSION = 2
  const val CIPHER_SUITE = "ECDH-P256-HKDF-SHA256-AES-256-GCM"
  const val DEFAULT_PORT = 8089
  const val DIR_C2S = "C2S"
  const val DIR_S2C = "S2C"

  const val MAX_PLAINTEXT_JSON_BYTES = 700_000
  const val MAX_CIPHERTEXT_B64_CHARS = 960_000
  const val MAX_HTTP_BODY_BYTES = 2 * 1024 * 1024
  const val MAX_OWNER_HTTP_BODY_BYTES = 1 * 1024 * 1024
  const val MAX_TRANSACTIONS_PER_BATCH = 500
  const val CHALLENGE_TTL_MS = 60_000L
  const val SESSION_TTL_MS = 15L * 60L * 1000L
  const val SESSION_REFRESH_BUFFER_MS = 2L * 60L * 1000L
  const val SESSION_REFRESH_RECOMMEND_WINDOW_MS = 3L * 60L * 1000L
  const val REFRESH_NONCE_MIN_LEN = 16
  const val REFRESH_NONCE_MAX_LEN = 128
  const val MAX_TIMESTAMP_SKEW_MS = 5L * 60L * 1000L
  const val MAX_CLOCK_OFFSET_MS = 365L * 24L * 60L * 60L * 1000L

  private const val GCM_TAG_BITS = 128
  private const val IV_PREFIX_LEN = 4
  private const val IV_TOTAL_LEN = 12
  private const val AES_KEY_LEN = 32
  private const val HKDF_OKM_LEN = (AES_KEY_LEN * 2) + (IV_PREFIX_LEN * 2) // 72 bytes
  private const val SIGN_ALGORITHM = "SHA256withECDSA"

  private val secureRandom = SecureRandom()

  data class SessionKeys(
    val c2sKeyBytes: ByteArray,
    val s2cKeyBytes: ByteArray,
    val c2sIvPrefix4: ByteArray,
    val s2cIvPrefix4: ByteArray,
  ) {
    fun keyForDirection(direction: String): ByteArray =
      if (direction == DIR_C2S) c2sKeyBytes else s2cKeyBytes

    fun ivPrefixForDirection(direction: String): ByteArray =
      if (direction == DIR_C2S) c2sIvPrefix4 else s2cIvPrefix4

    fun wipe() {
      c2sKeyBytes.fill(0)
      s2cKeyBytes.fill(0)
      c2sIvPrefix4.fill(0)
      s2cIvPrefix4.fill(0)
    }

    override fun toString(): String = "SessionKeys([REDACTED])"
  }

  private val P256_P = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16)
  private val P256_A = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFC", 16)
  private val P256_B = BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16)
  private val P256_GX = BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16)
  private val P256_GY = BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16)
  private val P256_N = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
  private val EXP_2 = BigInteger.valueOf(2L)
  private val EXP_3 = BigInteger.valueOf(3L)

  fun validateNistP256PublicKey(publicKey: PublicKey): ECPublicKey {
    val ecKey = publicKey as? ECPublicKey
      ?: throw IllegalArgumentException("Public key must be an EC key")
    val point = ecKey.w
    require(point != ECPoint.POINT_INFINITY) {
      "Rejected EC point at infinity"
    }
    val params = ecKey.params
      ?: throw IllegalArgumentException("Missing EC domain parameters")
    val field = params.curve.field as? ECFieldFp
      ?: throw IllegalArgumentException("Rejected non-prime EC field; NIST P-256 required")
    require(
      field.p == P256_P &&
        params.curve.a == P256_A &&
        params.curve.b == P256_B &&
        params.generator.affineX == P256_GX &&
        params.generator.affineY == P256_GY &&
        params.order == P256_N &&
        params.cofactor == 1,
    ) {
      "Rejected non-P-256 elliptic curve; only NIST P-256 (secp256r1) is permitted"
    }

    val x = point.affineX
    val y = point.affineY
    require(x > BigInteger.ZERO && x < P256_P && y > BigInteger.ZERO && y < P256_P) {
      "Rejected EC point with out-of-range coordinates"
    }
    val lhs = y.modPow(EXP_2, P256_P)
    val rhs = x.modPow(EXP_3, P256_P).add(P256_A.multiply(x)).add(P256_B).mod(P256_P)
    require(lhs == rhs) {
      "Rejected invalid EC point not lying on NIST P-256 curve"
    }
    return ecKey
  }

  fun generateEphemeralEcKeyPair(): KeyPair {
    val kpg = KeyPairGenerator.getInstance("EC")
    kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
    return kpg.generateKeyPair()
  }

  fun encodePublicKey(publicKey: PublicKey): String =
    Base64.encodeToString(publicKey.encoded, Base64.NO_WRAP)

  fun decodeEcPublicKey(publicKeyBase64: String): ECPublicKey {
    require(publicKeyBase64.isNotBlank()) { "Blank EC public key" }
    require(
      publicKeyBase64.length == 124 &&
        publicKeyBase64.endsWith("==") &&
        publicKeyBase64.all {
          it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '='
        },
    ) {
      "EC public key must be canonical standard Base64 (124 chars, NO_WRAP, ending in ==)"
    }
    val bytes = Base64.decode(publicKeyBase64, Base64.NO_WRAP)
    require(bytes.size == 91) {
      "EC public key must be a 91-byte DER X.509 SPKI NIST P-256 key"
    }
    require(Base64.encodeToString(bytes, Base64.NO_WRAP) == publicKeyBase64) {
      "Non-canonical Base64 encoding for EC public key"
    }
    val kf = KeyFactory.getInstance("EC")
    val pub = kf.generatePublic(X509EncodedKeySpec(bytes))
    return validateNistP256PublicKey(pub)
  }

  fun isValidEcPublicKeyBase64(publicKeyBase64: String): Boolean {
    if (publicKeyBase64.isBlank()) return false
    return try {
      decodeEcPublicKey(publicKeyBase64)
      true
    } catch (_: Exception) {
      false
    }
  }

  fun computeKeyThumbprint(pubKeyBase64: String): String = try {
    val bytes = Base64.decode(pubKeyBase64, Base64.NO_WRAP)
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    digest.take(6).joinToString("") { "%02X".format(it) }
  } catch (_: Exception) {
    "UNKNOWN"
  }

  fun arePublicKeysEqual(pk1: String, pk2: String): Boolean =
    MessageDigest.isEqual(
      pk1.toByteArray(Charsets.UTF_8),
      pk2.toByteArray(Charsets.UTF_8),
    )

  val BUSINESS_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,64}$")

  fun isValidBusinessId(id: String?): Boolean {
    if (id.isNullOrBlank()) return false
    return BUSINESS_ID_REGEX.matches(id.trim())
  }

  fun areBusinessIdsEqual(id1: String?, id2: String?): Boolean {
    if (id1.isNullOrBlank() || id2.isNullOrBlank()) return false
    return MessageDigest.isEqual(
      id1.trim().toByteArray(Charsets.UTF_8),
      id2.trim().toByteArray(Charsets.UTF_8),
    )
  }

  fun signWithKey(privateKey: PrivateKey, data: ByteArray): String {
    val sig = Signature.getInstance(SIGN_ALGORITHM)
    sig.initSign(privateKey)
    sig.update(data)
    return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
  }

  fun verifySignature(data: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean =
    try {
      if (signatureBase64.isBlank()) return false
      val publicKey = decodeEcPublicKey(publicKeyBase64)
      val sigBytes = Base64.decode(signatureBase64, Base64.NO_WRAP)
      val verifier = Signature.getInstance(SIGN_ALGORITHM)
      verifier.initVerify(publicKey)
      verifier.update(data)
      verifier.verify(sigBytes)
    } catch (_: Exception) {
      false
    }

  fun generateFrameNonce(): String {
    val bytes = ByteArray(16)
    secureRandom.nextBytes(bytes)
    return Base64.encodeToString(bytes, Base64.NO_WRAP)
  }

  /** Generates a fresh 24-byte SecureRandom nonce encoded with standard Base64.NO_WRAP (matches Owner). */
  fun generateRefreshNonce(): String {
    val bytes = ByteArray(24)
    secureRandom.nextBytes(bytes)
    return Base64.encodeToString(bytes, Base64.NO_WRAP)
  }

  /** Exact Owner `isValidRefreshNonce` format validation: len 16..128, ASCII 0x21..0x7E, no '|'. */
  fun isValidRefreshNonce(nonce: String): Boolean =
    nonce.length in REFRESH_NONCE_MIN_LEN..REFRESH_NONCE_MAX_LEN &&
      nonce.all { it.code in 0x21..0x7E && it != '|' }

  fun computeChallengeSalt(
    challengeNonce: String,
    ownerEphemeralPublicKeyB64: String,
    cashierEphemeralPublicKeyB64: String,
  ): ByteArray {
    val input = "$challengeNonce|$ownerEphemeralPublicKeyB64|$cashierEphemeralPublicKeyB64"
      .toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(input)
  }

  /**
   * Derives a domain-separated HKDF-SHA256 salt for LAN v2 session refresh key rotation,
   * binding the previous session ID, both fresh nonces, and both fresh P-256 ephemeral keys.
   * Exact Owner order: Owner ephemeral public key FIRST, Cashier ephemeral public key SECOND.
   */
  fun computeRefreshSalt(
    oldSessionId: String,
    refreshNonce: String,
    serverNonce: String,
    ownerEphemeralPublicKeyB64: String,
    cashierEphemeralPublicKeyB64: String,
  ): ByteArray {
    val input = "V2_REFRESH|$oldSessionId|$refreshNonce|$serverNonce|$ownerEphemeralPublicKeyB64|$cashierEphemeralPublicKeyB64"
      .toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(input)
  }

  /** Exact Owner disjointness check: all four AES key / IV prefix slices must differ (constant-time). */
  fun areTrafficKeysDisjoint(oldKeys: SessionKeys, newKeys: SessionKeys): Boolean =
    !MessageDigest.isEqual(oldKeys.c2sKeyBytes, newKeys.c2sKeyBytes) &&
      !MessageDigest.isEqual(oldKeys.s2cKeyBytes, newKeys.s2cKeyBytes) &&
      !MessageDigest.isEqual(oldKeys.c2sIvPrefix4, newKeys.c2sIvPrefix4) &&
      !MessageDigest.isEqual(oldKeys.s2cIvPrefix4, newKeys.s2cIvPrefix4)

  fun computeEcdhSharedSecret(localPrivate: PrivateKey, remotePublicBase64: String): ByteArray {
    val remotePub = decodeEcPublicKey(remotePublicBase64)
    val ka = KeyAgreement.getInstance("ECDH")
    ka.init(localPrivate)
    ka.doPhase(remotePub, true)
    val secret = ka.generateSecret()
    require(secret.size >= 32 && secret.any { it != 0.toByte() }) {
      "Invalid ECDH shared secret"
    }
    return secret
  }

  fun deriveSessionKeys(
    sharedSecret: ByteArray,
    salt: ByteArray,
    domain: String,
    sessionId: String,
    deviceId: String,
    businessId: String,
  ): SessionKeys {
    val info = "KJ-LAN-v2|$domain|$sessionId|$deviceId|$businessId".toByteArray(Charsets.UTF_8)
    val okm = hkdfSha256(sharedSecret, salt, info, HKDF_OKM_LEN)
    return SessionKeys(
      c2sKeyBytes = okm.copyOfRange(0, 32),
      s2cKeyBytes = okm.copyOfRange(32, 64),
      c2sIvPrefix4 = okm.copyOfRange(64, 68),
      s2cIvPrefix4 = okm.copyOfRange(68, 72),
    )
  }

  /** RFC 5869 HKDF using HMAC-SHA256. */
  internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, outputLen: Int): ByteArray {
    val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
    val extractMac = Mac.getInstance("HmacSHA256")
    extractMac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
    val prk = extractMac.doFinal(ikm)

    val result = ByteArray(outputLen)
    var t = ByteArray(0)
    var offset = 0
    var counter = 1
    val expandMac = Mac.getInstance("HmacSHA256")
    expandMac.init(SecretKeySpec(prk, "HmacSHA256"))
    while (offset < outputLen) {
      expandMac.reset()
      expandMac.update(t)
      expandMac.update(info)
      expandMac.update(counter.toByte())
      t = expandMac.doFinal()
      val copyLen = minOf(t.size, outputLen - offset)
      System.arraycopy(t, 0, result, offset, copyLen)
      offset += copyLen
      counter++
    }
    prk.fill(0)
    return result
  }

  fun buildAad(
    direction: String,
    sessionId: String,
    deviceId: String,
    businessId: String,
    endpoint: String,
    seq: Long,
    frameNonce: String,
  ): ByteArray =
    "KJ-LAN-v2|$direction|$sessionId|$deviceId|$businessId|$endpoint|$seq|$frameNonce"
      .toByteArray(Charsets.UTF_8)

  fun buildDeterministicIv(prefix4: ByteArray, seq: Long): ByteArray {
    require(prefix4.size == IV_PREFIX_LEN) { "IV prefix must be 4 bytes" }
    require(seq > 0L) { "Sequence number must be positive" }
    return ByteBuffer.allocate(IV_TOTAL_LEN).apply {
      put(prefix4)
      putLong(seq)
    }.array()
  }

  fun encryptFrame(
    keys: SessionKeys,
    direction: String,
    sessionId: String,
    deviceId: String,
    businessId: String,
    endpoint: String,
    seq: Long,
    plaintextJson: String,
    frameNonce: String = generateFrameNonce(),
  ): SecureFrameEnvelopeDto {
    val plainBytes = plaintextJson.toByteArray(Charsets.UTF_8)
    require(plainBytes.size <= MAX_PLAINTEXT_JSON_BYTES) {
      "Frame payload exceeds maximum plaintext size"
    }
    val key = SecretKeySpec(keys.keyForDirection(direction), "AES")
    val iv = buildDeterministicIv(keys.ivPrefixForDirection(direction), seq)
    val aad = buildAad(direction, sessionId, deviceId, businessId, endpoint, seq, frameNonce)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
    cipher.updateAAD(aad)
    val cipherBytes = cipher.doFinal(plainBytes)

    return SecureFrameEnvelopeDto(
      protocolVersion = PROTOCOL_VERSION,
      sessionId = sessionId,
      deviceId = deviceId,
      businessId = businessId,
      endpoint = endpoint,
      seq = seq,
      frameNonce = frameNonce,
      ciphertextB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP),
    )
  }

  fun decryptFrame(
    keys: SessionKeys,
    expectedDirection: String,
    expectedEndpoint: String,
    envelope: SecureFrameEnvelopeDto,
  ): String {
    require(envelope.protocolVersion == PROTOCOL_VERSION) {
      "Unsupported LAN protocol version: ${envelope.protocolVersion}"
    }
    require(envelope.endpoint == expectedEndpoint) {
      "Endpoint mismatch: expected $expectedEndpoint, got ${envelope.endpoint}"
    }
    require(envelope.seq > 0L) { "Invalid non-positive frame sequence ${envelope.seq}" }
    require(envelope.frameNonce.length in 12..128) { "Invalid frame nonce length" }
    require(envelope.ciphertextB64.isNotBlank() && envelope.ciphertextB64.length <= MAX_CIPHERTEXT_B64_CHARS) {
      "Invalid or oversized frame ciphertext"
    }

    val cipherBytes = Base64.decode(envelope.ciphertextB64, Base64.NO_WRAP)
    require(cipherBytes.size >= 16) { "Truncated GCM ciphertext" }

    val key = SecretKeySpec(keys.keyForDirection(expectedDirection), "AES")
    val iv = buildDeterministicIv(keys.ivPrefixForDirection(expectedDirection), envelope.seq)
    val aad = buildAad(
      direction = expectedDirection,
      sessionId = envelope.sessionId,
      deviceId = envelope.deviceId,
      businessId = envelope.businessId,
      endpoint = envelope.endpoint,
      seq = envelope.seq,
      frameNonce = envelope.frameNonce,
    )

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
    cipher.updateAAD(aad)
    val plainBytes = cipher.doFinal(cipherBytes)
    require(plainBytes.size <= MAX_PLAINTEXT_JSON_BYTES) {
      "Frame payload exceeds maximum plaintext size"
    }
    return String(plainBytes, Charsets.UTF_8)
  }

  fun buildServerEphemeralSignaturePayload(
    nonce: String,
    timestamp: Long,
    businessId: String,
    serverEphemeralPublicKey: String,
  ): ByteArray = "$nonce|$timestamp|$businessId|$serverEphemeralPublicKey".toByteArray(Charsets.UTF_8)

  fun buildClientHandshakeSignaturePayload(
    challengeNonce: String,
    deviceId: String,
    businessId: String,
    serverEphemeralPublicKey: String,
    clientEphemeralPublicKey: String,
  ): ByteArray =
    "V2_AUTH|$challengeNonce|$deviceId|$businessId|$serverEphemeralPublicKey|$clientEphemeralPublicKey"
      .toByteArray(Charsets.UTF_8)

  fun buildClientRegisterSignaturePayload(
    challengeNonce: String,
    deviceId: String,
    businessId: String,
    clientEphemeralPublicKey: String,
    frameNonce: String,
    ciphertextB64: String,
  ): ByteArray =
    "V2_REG|$challengeNonce|$deviceId|$businessId|$clientEphemeralPublicKey|$frameNonce|$ciphertextB64"
      .toByteArray(Charsets.UTF_8)

  fun buildClientRegistrationIdentityPayload(
    deviceId: String,
    businessId: String,
    cashierName: String,
  ): ByteArray = "$deviceId|$businessId|$cashierName".toByteArray(Charsets.UTF_8)

  fun buildClientRefreshSignaturePayload(
    oldSessionId: String,
    refreshNonce: String,
    deviceId: String,
    businessId: String,
    clientTimestamp: Long,
    clientEphemeralPublicKey: String,
  ): ByteArray =
    "V2_REFRESH_REQ|$oldSessionId|$refreshNonce|$deviceId|$businessId|$clientTimestamp|$clientEphemeralPublicKey"
      .toByteArray(Charsets.UTF_8)

  fun buildServerRefreshSignaturePayload(
    oldSessionId: String,
    newSessionId: String,
    refreshNonce: String,
    serverNonce: String,
    deviceId: String,
    businessId: String,
    serverTimestamp: Long,
    sessionExpiresAtMs: Long,
    clientEphemeralPublicKey: String,
    serverEphemeralPublicKey: String,
  ): ByteArray = (
    "V2_REFRESH_RES|$oldSessionId|$newSessionId|$refreshNonce|$serverNonce|" +
      "$deviceId|$businessId|$serverTimestamp|$sessionExpiresAtMs|" +
      "$clientEphemeralPublicKey|$serverEphemeralPublicKey"
    ).toByteArray(Charsets.UTF_8)

  fun buildPushBatchSignaturePayload(
    deviceId: String,
    businessId: String,
    clientTimestamp: Long,
    batchDigest: String,
  ): ByteArray = "V2_PUSH|$deviceId|$businessId|$clientTimestamp|$batchDigest".toByteArray(Charsets.UTF_8)

  fun formatCanonicalAmount(value: Double): String =
    if (value.isFinite()) String.format(Locale.US, "%.4f", if (value == -0.0) 0.0 else value) else "NaN"

  fun computeTransactionChecksum(tx: CashierTransactionPushWireDto): String {
    val itemsPart = tx.items.joinToString(";") { item ->
      listOf(
        item.id.trim(),
        item.productId.trim(),
        item.quantity.toString(),
        formatCanonicalAmount(item.weightKg),
        formatCanonicalAmount(item.unitPrice),
        formatCanonicalAmount(item.customPriceMultiplier),
        formatCanonicalAmount(item.totalPrice),
        item.isWeightBased.toString(),
        item.unit.trim(),
      ).joinToString(",")
    }
    val canonical = listOf(
      "v2",
      tx.id.trim(),
      tx.orderNumber.trim(),
      tx.sequenceNumber.toString(),
      tx.timestamp.toString(),
      tx.deviceId.trim(),
      tx.cashierId.trim(),
      tx.paymentMethod.trim(),
      formatCanonicalAmount(tx.subtotal),
      formatCanonicalAmount(tx.tax),
      formatCanonicalAmount(tx.total),
      formatCanonicalAmount(tx.totalCost),
      formatCanonicalAmount(tx.amountTendered),
      formatCanonicalAmount(tx.changeDue),
      formatCanonicalAmount(tx.cashAmount),
      formatCanonicalAmount(tx.telebirrAmount),
      formatCanonicalAmount(tx.cbeAmount),
      formatCanonicalAmount(tx.creditAmount),
      tx.customerName?.trim().orEmpty(),
      tx.telebirrRef?.trim().orEmpty(),
      itemsPart,
    ).joinToString("|")
    return MessageDigest.getInstance("SHA-256")
      .digest(canonical.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
  }

  fun computePushBatchDigest(transactions: List<CashierTransactionPushWireDto>): String {
    val entries = transactions.joinToString(";") { tx ->
      val effChecksum = tx.checksum.ifBlank { computeTransactionChecksum(tx) }
      "${tx.id.trim()}:${tx.sequenceNumber}:${tx.timestamp}:${formatCanonicalAmount(tx.total)}:$effChecksum"
    }
    return MessageDigest.getInstance("SHA-256")
      .digest(entries.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
  }

  /**
   * Exact BigDecimal conversion from Cashier integer minor units (e.g. santim) to Owner wire Double.
   * Zero floating-point accumulation during Cashier math.
   */
  fun minorUnitsToWireDouble(minor: Long, fractionDigits: Int): Double =
    BigDecimal.valueOf(minor, fractionDigits.coerceIn(0, 6)).toDouble()

  /**
   * Exact BigDecimal conversion from Owner wire Double price to Cashier integer minor units.
   * Rejects non-finite, negative, or overflowing values cleanly.
   */
  fun wireDoubleToMinorUnitsOrNull(amount: Double, fractionDigits: Int): Long? {
    if (!amount.isFinite() || amount < 0.0) return null
    return try {
      BigDecimal.valueOf(amount)
        .movePointRight(fractionDigits.coerceIn(0, 6))
        .setScale(0, RoundingMode.HALF_UP)
        .longValueExact()
    } catch (_: ArithmeticException) {
      null
    }
  }

  /**
   * Enforces Owner's private/hotspot/LAN IPv4 host policy (loopback allowed for local testing).
   * Rejects public internet hosts, hostnames, multicast, and malformed IP literals to prevent
   * SSRF and accidental cloud/WAN exposure of POS traffic.
   */
  fun isPrivateHotspotOrLanHost(rawHost: String): Boolean {
    val host = rawHost.trim()
    if (host.isEmpty() || host.length > 64) return false
    val parts = host.split(".")
    if (parts.size != 4) return false
    val octets = IntArray(4)
    for (i in 0..3) {
      val part = parts[i]
      if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
      val v = part.toIntOrNull() ?: return false
      if (v !in 0..255) return false
      octets[i] = v
    }
    return try {
      val addr = InetAddress.getByName(host) as? Inet4Address ?: return false
      if (addr.isLoopbackAddress) return true
      val a = octets[0]
      val b = octets[1]
      when {
        a == 10 -> true // RFC 1918 10.0.0.0/8
        a == 172 && b in 16..31 -> true // RFC 1918 172.16.0.0/12
        a == 192 && b == 168 -> true // RFC 1918 192.168.0.0/16 (incl. Android hotspot 192.168.43.x / 192.168.x.x)
        a == 169 && b == 254 -> true // RFC 3927 link-local
        else -> false
      }
    } catch (_: Exception) {
      false
    }
  }
}
