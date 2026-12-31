package com.example.domain.qr

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic and URL helpers matching `KJ_SMART_BUSINESS_3Y_CASHIER_WAITER_CONTRACT.md` (v1).
 *
 * Uses pure Java/JDK APIs compatible with Android API 24+ (wait: uses our own Base64URL helper
 * so it works seamlessly on API 24-25 AND JVM unit tests without `java.util.Base64` API 26 gate!).
 */
object QrCryptoHelper {
  private const val HMAC_ALGORITHM = "HmacSHA256"
  private const val SECRET_BYTES = 32 // 256-bit
  private const val SESSION_TOKEN_BYTES = 32 // 256-bit
  private const val STAFF_TOKEN_BYTES = 32 // 256-bit
  private const val SIG_TRUNCATE_BYTES = 16 // 128-bit truncated HMAC as required by contract
  private const val SESSION_TOKEN_PREFIX = "kjsess_"
  private val secureRandom = SecureRandom()

  fun generateTableSecret(): String {
    val bytes = ByteArray(SECRET_BYTES)
    secureRandom.nextBytes(bytes)
    return base64UrlEncodeNoPad(bytes)
  }

  fun generateSessionToken(): String {
    val bytes = ByteArray(SESSION_TOKEN_BYTES)
    secureRandom.nextBytes(bytes)
    return SESSION_TOKEN_PREFIX + base64UrlEncodeNoPad(bytes)
  }

  fun generateStaffToken(): String {
    val bytes = ByteArray(STAFF_TOKEN_BYTES)
    secureRandom.nextBytes(bytes)
    return base64UrlEncodeNoPad(bytes)
  }

  fun generateStaffSessionToken(): String {
    val bytes = ByteArray(SESSION_TOKEN_BYTES)
    secureRandom.nextBytes(bytes)
    return "kjstaff_" + base64UrlEncodeNoPad(bytes)
  }

  /**
   * Contract Section 2 canonical HMAC formula:
   *   canonical = "v1|" + businessId + "|" + tableId + "|" + qrVersion
   *   sig = Base64UrlNoPad(HMAC-SHA256(key = Base64UrlDecode(qrTokenSecret), data = UTF8(canonical))[0..15])
   */
  fun computeTableSignature(
    qrTokenSecret: String,
    businessId: String,
    tableId: String,
    qrVersion: Int,
  ): String {
    val keyBytes = base64UrlDecode(qrTokenSecret)
      ?: throw IllegalArgumentException("Invalid Base64URL qrTokenSecret")
    val canonical = "v1|${businessId.trim()}|${tableId.trim()}|$qrVersion"
    val mac = Mac.getInstance(HMAC_ALGORITHM)
    mac.init(SecretKeySpec(keyBytes, HMAC_ALGORITHM))
    val full = mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
    val truncated = full.copyOfRange(0, SIG_TRUNCATE_BYTES)
    return base64UrlEncodeNoPad(truncated)
  }

  /**
   * Constant-time HMAC verification using `MessageDigest.isEqual`.
   */
  fun verifyTableSignature(
    qrTokenSecret: String,
    businessId: String,
    tableId: String,
    qrVersion: Int,
    providedSig: String,
  ): Boolean {
    if (qrTokenSecret.isBlank() || providedSig.isBlank() || qrVersion < 1) return false
    val expectedSig = runCatching {
      computeTableSignature(qrTokenSecret, businessId, tableId, qrVersion)
    }.getOrNull() ?: return false
    return constantTimeEquals(expectedSig, providedSig.trim())
  }

  fun sha256Hex(raw: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
      for (b in digest) {
        val v = b.toInt() and 0xFF
        append(HEX[v ushr 4])
        append(HEX[v and 0x0F])
      }
    }
  }

  fun constantTimeEquals(a: String, b: String): Boolean {
    val bytesA = a.toByteArray(Charsets.UTF_8)
    val bytesB = b.toByteArray(Charsets.UTF_8)
    return MessageDigest.isEqual(bytesA, bytesB)
  }

  fun buildTableHttpUrl(
    host: String,
    port: Int,
    table: DiningTable,
  ): String {
    val sig = computeTableSignature(table.qrTokenSecret, table.businessId, table.tableId, table.qrVersion)
    return "http://$host:$port/menu?v=${QrOrderingContract.QR_CONTRACT_VERSION}" +
      "&biz=${urlEncode(table.businessId)}" +
      "&tid=${urlEncode(table.tableId)}" +
      "&qv=${table.qrVersion}" +
      "&sig=${urlEncode(sig)}"
  }

  fun buildTableDeepLink(table: DiningTable): String {
    val sig = computeTableSignature(table.qrTokenSecret, table.businessId, table.tableId, table.qrVersion)
    return "kjmenu://t?v=${QrOrderingContract.QR_CONTRACT_VERSION}" +
      "&biz=${urlEncode(table.businessId)}" +
      "&tid=${urlEncode(table.tableId)}" +
      "&qv=${table.qrVersion}" +
      "&sig=${urlEncode(sig)}"
  }

  /**
   * Parses either `http://<HOST>:<PORT>/menu?v=1&biz=...&tid=...&qv=...&sig=...`
   * or `kjmenu://t?v=1&biz=...&tid=...&qv=...&sig=...`.
   */
  fun parseTableQrUri(rawUri: String): ParsedTableQr? {
    val trimmed = rawUri.trim()
    if (trimmed.isEmpty()) return null
    val qIndex = trimmed.indexOf('?')
    if (qIndex < 0 || qIndex == trimmed.lastIndex) return null
    val prefix = trimmed.substring(0, qIndex)
    val query = trimmed.substring(qIndex + 1)

    var host: String? = null
    var port: Int? = null
    when {
      prefix.startsWith("kjmenu://t") -> Unit
      prefix.startsWith("http://") || prefix.startsWith("https://") -> {
        val afterScheme = prefix.substringAfter("://")
        val authority = afterScheme.substringBefore("/")
        val colonIdx = authority.lastIndexOf(':')
        if (colonIdx > 0) {
          host = authority.substring(0, colonIdx)
          port = authority.substring(colonIdx + 1).toIntOrNull()
        } else {
          host = authority
          port = if (prefix.startsWith("https://")) 443 else 80
        }
      }
      else -> return null
    }

    val params = parseQueryParams(query)
    val version = params["v"]?.toIntOrNull() ?: return null
    if (version != QrOrderingContract.QR_CONTRACT_VERSION) return null
    val biz = params["biz"]?.trim().orEmpty()
    val tid = params["tid"]?.trim().orEmpty()
    val qv = params["qv"]?.toIntOrNull() ?: return null
    val sig = params["sig"]?.trim().orEmpty()
    if (biz.isEmpty() || tid.isEmpty() || qv < 1 || sig.isEmpty()) return null
    return ParsedTableQr(
      version = version,
      businessId = biz,
      tableId = tid,
      qrVersion = qv,
      sig = sig,
      host = host,
      port = port,
    )
  }

  fun parseQueryParams(queryString: String): Map<String, String> {
    if (queryString.isBlank()) return emptyMap()
    val map = LinkedHashMap<String, String>()
    for (pair in queryString.split('&')) {
      if (pair.isEmpty()) continue
      val eq = pair.indexOf('=')
      val key = if (eq >= 0) pair.substring(0, eq) else pair
      val value = if (eq >= 0) pair.substring(eq + 1) else ""
      val decodedKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
      val decodedValue = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
      if (decodedKey.isNotEmpty()) {
        map[decodedKey] = decodedValue
      }
    }
    return map
  }

  fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

  // API 24+ safe Base64URL (RFC 4648 §5, no padding) implementation
  fun base64UrlEncodeNoPad(data: ByteArray): String {
    if (data.isEmpty()) return ""
    val sb = StringBuilder(((data.size + 2) / 3) * 4)
    var i = 0
    while (i < data.size) {
      val b0 = data[i].toInt() and 0xFF
      val hasB1 = i + 1 < data.size
      val hasB2 = i + 2 < data.size
      val b1 = if (hasB1) data[i + 1].toInt() and 0xFF else 0
      val b2 = if (hasB2) data[i + 2].toInt() and 0xFF else 0
      val triple = (b0 shl 16) or (b1 shl 8) or b2
      sb.append(B64_URL_ALPHABET[(triple ushr 18) and 0x3F])
      sb.append(B64_URL_ALPHABET[(triple ushr 12) and 0x3F])
      if (hasB1) sb.append(B64_URL_ALPHABET[(triple ushr 6) and 0x3F])
      if (hasB2) sb.append(B64_URL_ALPHABET[triple and 0x3F])
      i += 3
    }
    return sb.toString()
  }

  fun base64UrlDecode(encoded: String): ByteArray? {
    val clean = encoded.trim().trimEnd('=')
    if (clean.isEmpty()) return ByteArray(0)
    if (clean.length % 4 == 1) return null
    val outSize = (clean.length * 3) / 4
    val out = ByteArray(outSize)
    var outIdx = 0
    var i = 0
    while (i < clean.length) {
      val c0 = decodeB64UrlChar(clean[i]) ?: return null
      val c1 = decodeB64UrlChar(clean[i + 1]) ?: return null
      val hasC2 = i + 2 < clean.length
      val hasC3 = i + 3 < clean.length
      val c2 = if (hasC2) decodeB64UrlChar(clean[i + 2]) ?: return null else 0
      val c3 = if (hasC3) decodeB64UrlChar(clean[i + 3]) ?: return null else 0
      val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
      out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
      if (hasC2 && outIdx < out.size) out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
      if (hasC3 && outIdx < out.size) out[outIdx++] = (triple and 0xFF).toByte()
      i += 4
    }
    return out
  }

  private fun decodeB64UrlChar(c: Char): Int? = when (c) {
    in 'A'..'Z' -> c - 'A'
    in 'a'..'z' -> (c - 'a') + 26
    in '0'..'9' -> (c - '0') + 52
    '-', '+' -> 62
    '_', '/' -> 63
    else -> null
  }

  fun sanitizeCustomerText(input: String, maxLen: Int): String =
    input.replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")
      .trim()
      .take(maxLen)

  fun sanitizePhone(input: String): String =
    input.filter { it.isDigit() || it == '+' }.take(20)

  private const val B64_URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
  private const val HEX = "0123456789abcdef"
}
