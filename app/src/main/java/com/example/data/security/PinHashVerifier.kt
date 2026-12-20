package com.example.data.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Salted PBKDF2-HMAC-SHA256 verifier for cashier PIN handling.
 * Never persists plaintext PINs, zeroes out char/byte buffers after use, and performs
 * constant-time digest comparison. Compatible with API 24+ and plain JVM tests.
 */
object PinHashVerifier {
  private const val ALGORITHM = "PBKDF2WithHmacSHA256"
  private const val ITERATIONS = 120_000
  private const val KEY_LENGTH_BITS = 256
  private const val SALT_BYTES = 16

  data class HashedPin(
    val algorithm: String,
    val iterations: Int,
    val saltHex: String,
    val hashHex: String,
  ) {
    override fun toString(): String = "HashedPin(redacted)"
  }

  fun hashPin(pin: CharArray): HashedPin {
    val salt = ByteArray(SALT_BYTES)
    SecureRandom().nextBytes(salt)
    val derived = derive(pin, salt, ITERATIONS, KEY_LENGTH_BITS)
    return try {
      HashedPin(
        algorithm = ALGORITHM,
        iterations = ITERATIONS,
        saltHex = encodeHex(salt),
        hashHex = encodeHex(derived),
      )
    } finally {
      pin.fill('\u0000')
      derived.fill(0)
    }
  }

  fun verifyPin(pin: CharArray, expected: HashedPin): Boolean {
    val salt = decodeHex(expected.saltHex) ?: run {
      pin.fill('\u0000')
      return false
    }
    val expectedHash = decodeHex(expected.hashHex) ?: run {
      pin.fill('\u0000')
      return false
    }
    val derived = derive(pin, salt, expected.iterations, expectedHash.size * 8)
    return try {
      MessageDigest.isEqual(derived, expectedHash)
    } finally {
      pin.fill('\u0000')
      derived.fill(0)
    }
  }

  private fun derive(pin: CharArray, salt: ByteArray, iterations: Int, keyLengthBits: Int): ByteArray {
    val spec = PBEKeySpec(pin, salt, iterations, keyLengthBits)
    return try {
      val factory = SecretKeyFactory.getInstance(ALGORITHM)
      factory.generateSecret(spec).encoded
    } finally {
      spec.clearPassword()
    }
  }

  private fun encodeHex(bytes: ByteArray): String =
    buildString(bytes.size * 2) {
      for (b in bytes) {
        val v = b.toInt() and 0xFF
        append(HEX_CHARS[v ushr 4])
        append(HEX_CHARS[v and 0x0F])
      }
    }

  private fun decodeHex(hex: String): ByteArray? {
    if (hex.length % 2 != 0) return null
    val result = ByteArray(hex.length / 2)
    for (i in result.indices) {
      val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
      val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
      result[i] = ((hi shl 4) or lo).toByte()
    }
    return result
  }

  private const val HEX_CHARS = "0123456789abcdef"
}
