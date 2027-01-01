package com.example.data.qr

import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated, encrypted, replay-protected transport envelope for Staff/Waiter LAN traffic
 * over local Wi-Fi / mobile hotspot (`POST /api/qr/v1/staff/secure`).
 *
 * Uses HKDF-SHA256 to derive a 256-bit AES-GCM key from the per-business `staffToken`
 * (never transmits PINs, `X-KJ-Staff-Session`, or staff orders in plaintext over Wi-Fi).
 * Every envelope includes a fresh 12-byte GCM IV, UTC timestamp, and random nonce bound into AAD.
 *
 * Security note: Keys are derived from the static paired `staffToken`, so this envelope provides
 * confidentiality, integrity, and replay protection without per-session forward secrecy (PFS),
 * preserving backward compatibility with paired Waiter devices.
 *
 * Note: Customer browser endpoints (`/menu`, `/api/qr/v1/menu`, `/api/qr/v1/orders`) remain
 * reachable from stock phone cameras/browsers without installing an app.
 */
object StaffLanSecurity {
  const val SECURE_ENDPOINT = "/api/qr/v1/staff/secure"
  const val ENVELOPE_VERSION = 1
  const val MAX_CLOCK_SKEW_MS = 5L * 60L * 1000L // 5 minutes
  const val MAX_ENVELOPE_BYTES = 256 * 1024
  private const val GCM_IV_BYTES = 12
  private const val GCM_TAG_BYTES = 16
  private const val GCM_TAG_BITS = 128
  private const val NONCE_BYTES = 16
  private val HKDF_SALT = "kj-staff-lan-hkdf-salt-v1".toByteArray(Charsets.UTF_8)
  private val HKDF_INFO_REQ = "kj-staff-lan-req-aes256gcm-v1".toByteArray(Charsets.UTF_8)
  private val HKDF_INFO_RES = "kj-staff-lan-res-aes256gcm-v1".toByteArray(Charsets.UTF_8)
  private val rng = SecureRandom()

  /**
   * Derives a 32-byte AES key using RFC 5869 HKDF-SHA256.
   */
  fun deriveKey(staffToken: String, businessId: String, isResponse: Boolean): SecretKeySpec {
    val ikm = "${staffToken.trim()}|${businessId.trim()}".toByteArray(Charsets.UTF_8)
    val prk = hmacSha256(HKDF_SALT, ikm)
    val info = if (isResponse) HKDF_INFO_RES else HKDF_INFO_REQ
    val t1 = hmacSha256(prk, info + byteArrayOf(0x01))
    return SecretKeySpec(t1, 0, 32, "AES")
  }

  private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
  }

  fun sealRequest(
    staffToken: String,
    businessId: String,
    innerPayloadJson: String,
    timestampMs: Long = System.currentTimeMillis(),
  ): String {
    val nonceBytes = ByteArray(NONCE_BYTES).also { rng.nextBytes(it) }
    val nonceB64 = encodeB64(nonceBytes)
    val iv = ByteArray(GCM_IV_BYTES).also { rng.nextBytes(it) }
    val aad = buildAad(businessId, timestampMs, nonceB64, "REQ")
    val key = deriveKey(staffToken, businessId, isResponse = false)
    val ct = aesGcmEncrypt(key, iv, aad, innerPayloadJson.toByteArray(Charsets.UTF_8))
    return JSONObject().apply {
      put("v", ENVELOPE_VERSION)
      put("ts", timestampMs)
      put("nonce", nonceB64)
      put("iv", encodeB64(iv))
      put("ct", encodeB64(ct))
    }.toString()
  }

  fun openRequest(
    staffToken: String,
    businessId: String,
    envelopeJson: String,
    replayGuard: StaffReplayGuard,
    nowMs: Long = System.currentTimeMillis(),
  ): Result<DecryptedRequest> = runCatching {
    require(envelopeJson.toByteArray(Charsets.UTF_8).size <= MAX_ENVELOPE_BYTES) {
      "Encrypted staff envelope exceeds maximum size."
    }
    val o = JSONObject(envelopeJson)
    require(o.optInt("v", 0) == ENVELOPE_VERSION) { "Unsupported envelope version." }
    val ts = o.optLong("ts", 0L)
    require(ts > 0L && kotlin.math.abs(nowMs - ts) <= MAX_CLOCK_SKEW_MS) {
      "Envelope timestamp outside allowed clock window."
    }
    val nonce = o.optString("nonce", "").trim()
    require(nonce.length in 12..64) { "Invalid envelope nonce." }
    val iv = decodeB64(o.optString("iv", ""))
    require(iv.size == GCM_IV_BYTES) { "Invalid IV length." }
    val ct = decodeB64(o.optString("ct", ""))
    require(ct.size >= GCM_TAG_BYTES) { "Invalid ciphertext length." }
    val aad = buildAad(businessId, ts, nonce, "REQ")
    val key = deriveKey(staffToken, businessId, isResponse = false)
    val plain = aesGcmDecrypt(key, iv, aad, ct)
    // Consume replay nonce ONLY after AES-GCM authentication succeeds to prevent
    // unauthenticated replay-cache exhaustion DoS attacks.
    require(replayGuard.acceptNonce(nonce, ts, nowMs)) { "Replayed staff request rejected." }
    DecryptedRequest(
      nonce = nonce,
      timestampMs = ts,
      payload = JSONObject(String(plain, Charsets.UTF_8)),
    )
  }

  fun sealResponse(
    staffToken: String,
    businessId: String,
    requestNonce: String,
    statusCode: Int,
    contentType: String,
    bodyUtf8: String,
    timestampMs: Long = System.currentTimeMillis(),
  ): String {
    val iv = ByteArray(GCM_IV_BYTES).also { rng.nextBytes(it) }
    val aad = buildAad(businessId, timestampMs, requestNonce, "RES")
    val key = deriveKey(staffToken, businessId, isResponse = true)
    val inner = JSONObject().apply {
      put("status", statusCode)
      put("contentType", contentType)
      put("body", bodyUtf8)
    }.toString()
    val ct = aesGcmEncrypt(key, iv, aad, inner.toByteArray(Charsets.UTF_8))
    return JSONObject().apply {
      put("v", ENVELOPE_VERSION)
      put("ts", timestampMs)
      put("nonce", requestNonce)
      put("iv", encodeB64(iv))
      put("ct", encodeB64(ct))
    }.toString()
  }

  fun openResponse(
    staffToken: String,
    businessId: String,
    expectedNonce: String,
    envelopeJson: String,
    nowMs: Long? = null,
  ): Result<DecryptedResponse> = runCatching {
    require(envelopeJson.toByteArray(Charsets.UTF_8).size <= MAX_ENVELOPE_BYTES) {
      "Encrypted staff response exceeds maximum size."
    }
    val o = JSONObject(envelopeJson)
    require(o.optInt("v", 0) == ENVELOPE_VERSION) { "Unsupported response envelope version." }
    val nonce = o.optString("nonce", "")
    require(nonce == expectedNonce && nonce.length in 12..64) { "Response nonce mismatch." }
    val ts = o.optLong("ts", 0L)
    require(ts > 0L) { "Invalid response timestamp." }
    if (nowMs != null) {
      require(kotlin.math.abs(nowMs - ts) <= MAX_CLOCK_SKEW_MS) {
        "Response timestamp outside allowed clock window."
      }
    }
    val iv = decodeB64(o.optString("iv", ""))
    require(iv.size == GCM_IV_BYTES) { "Invalid response IV length." }
    val ct = decodeB64(o.optString("ct", ""))
    require(ct.size >= GCM_TAG_BYTES) { "Invalid response ciphertext length." }
    val aad = buildAad(businessId, ts, nonce, "RES")
    val key = deriveKey(staffToken, businessId, isResponse = true)
    val plain = JSONObject(String(aesGcmDecrypt(key, iv, aad, ct), Charsets.UTF_8))
    DecryptedResponse(
      statusCode = plain.optInt("status", 500),
      contentType = plain.optString("contentType", "application/json; charset=utf-8"),
      body = plain.optString("body", ""),
    )
  }

  private fun buildAad(businessId: String, ts: Long, nonce: String, direction: String): ByteArray =
    "kj-staff-lan-v1|$direction|${businessId.trim()}|$ts|$nonce".toByteArray(Charsets.UTF_8)

  private fun aesGcmEncrypt(key: SecretKeySpec, iv: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
    cipher.updateAAD(aad)
    return cipher.doFinal(plaintext)
  }

  private fun aesGcmDecrypt(key: SecretKeySpec, iv: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
    cipher.updateAAD(aad)
    return cipher.doFinal(ciphertext)
  }

  private fun encodeB64(bytes: ByteArray): String = Base64UrlCompat.encode(bytes)

  private fun decodeB64(raw: String): ByteArray = Base64UrlCompat.decode(raw)

  /** Pure-Kotlin RFC 4648 Base64URL (no padding) working on API 24+ and plain JVM unit tests. */
  private object Base64UrlCompat {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
      for (i in ALPHABET.indices) this[ALPHABET[i].code] = i
    }

    fun encode(input: ByteArray): String {
      if (input.isEmpty()) return ""
      val out = StringBuilder(((input.size + 2) / 3) * 4)
      var i = 0
      while (i < input.size) {
        val b0 = input[i++].toInt() and 0xFF
        val hasB1 = i < input.size
        val b1 = if (hasB1) input[i++].toInt() and 0xFF else 0
        val hasB2 = i < input.size
        val b2 = if (hasB2) input[i++].toInt() and 0xFF else 0
        out.append(ALPHABET[b0 ushr 2])
        out.append(ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
        if (hasB1) out.append(ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
        if (hasB2) out.append(ALPHABET[b2 and 0x3F])
      }
      return out.toString()
    }

    fun decode(input: String): ByteArray {
      val s = input.trim().trimEnd('=')
      if (s.isEmpty()) return ByteArray(0)
      val out = ByteArray((s.length * 3) / 4)
      var outIdx = 0
      var i = 0
      while (i < s.length) {
        val c0 = charVal(s[i++])
        val c1 = if (i < s.length) charVal(s[i++]) else throw IllegalArgumentException("Invalid base64url length")
        val hasC2 = i < s.length
        val c2 = if (hasC2) charVal(s[i++]) else 0
        val hasC3 = i < s.length
        val c3 = if (hasC3) charVal(s[i++]) else 0
        out[outIdx++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
        if (hasC2 && outIdx < out.size) out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
        if (hasC3 && outIdx < out.size) out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
      }
      return if (outIdx == out.size) out else out.copyOf(outIdx)
    }

    private fun charVal(ch: Char): Int {
      val code = ch.code
      if (code >= DECODE_TABLE.size || DECODE_TABLE[code] < 0) {
        throw IllegalArgumentException("Invalid base64url character")
      }
      return DECODE_TABLE[code]
    }
  }

  data class DecryptedRequest(
    val nonce: String,
    val timestampMs: Long,
    val payload: JSONObject,
  )

  data class DecryptedResponse(
    val statusCode: Int,
    val contentType: String,
    val body: String,
  )
}

/**
 * Bounded in-memory nonce replay detector with TTL pruning so memory never grows unboundedly.
 */
class StaffReplayGuard(
  private val maxEntries: Int = 2_048,
  private val ttlMs: Long = StaffLanSecurity.MAX_CLOCK_SKEW_MS * 2L,
) {
  private val seen = ConcurrentHashMap<String, Long>()

  fun acceptNonce(nonce: String, timestampMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (seen.size >= maxEntries) {
      seen.entries.removeIf { nowMs - it.value > ttlMs }
      if (seen.size >= maxEntries) {
        return false
      }
    }
    return seen.putIfAbsent(nonce, timestampMs) == null
  }

  fun clear() {
    seen.clear()
  }
}
