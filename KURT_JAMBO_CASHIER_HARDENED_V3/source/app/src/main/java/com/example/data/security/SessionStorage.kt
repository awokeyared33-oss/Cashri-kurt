package com.example.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import org.json.JSONObject
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistence boundary for authenticated session metadata (never stores PINs or passwords).
 */
interface SessionStorage {
  fun save(session: CashierSession)
  fun load(): CashierSession?
  fun clear()
}

/**
 * In-memory storage for deterministic unit tests and fallback environments.
 */
class InMemorySessionStorage : SessionStorage {
  private var cached: CashierSession? = null
  override fun save(session: CashierSession) {
    cached = session
  }

  override fun load(): CashierSession? = cached

  override fun clear() {
    cached = null
  }
}

/**
 * Android Keystore-backed AES-256-GCM encrypted SharedPreferences storage for session metadata.
 * Fails closed (returns null and wipes corrupted data) if decryption or parsing fails.
 */
class KeystoreSessionStorage(
  context: Context,
) : SessionStorage {

  private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  override fun save(session: CashierSession) {
    var payload: ByteArray? = null
    try {
      payload = encodeSession(session).toByteArray(Charsets.UTF_8)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
      val iv = cipher.iv
      val ciphertext = cipher.doFinal(payload)
      prefs.edit()
        .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
        .putString(KEY_PAYLOAD, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        .apply()
    } catch (_: Exception) {
      // Fail closed: avoid leaving partially written or plaintext session records
      clear()
    } finally {
      payload?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  override fun load(): CashierSession? {
    val ivEncoded = prefs.getString(KEY_IV, null) ?: return null
    val payloadEncoded = prefs.getString(KEY_PAYLOAD, null) ?: return null
    var plainBytes: ByteArray? = null
    return try {
      val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
      val ciphertext = Base64.decode(payloadEncoded, Base64.NO_WRAP)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      val key = getOrCreateSecretKey()
      cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
      plainBytes = cipher.doFinal(ciphertext)
      decodeSession(String(plainBytes, Charsets.UTF_8)) ?: run {
        clear()
        null
      }
    } catch (_: Exception) {
      clear()
      null
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  override fun clear() {
    prefs.edit().remove(KEY_IV).remove(KEY_PAYLOAD).apply()
  }

  private fun getOrCreateSecretKey(): SecretKey {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = keyStore.getKey(KEY_ALIAS, null)
    if (existing is SecretKey) return existing

    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec = KeyGenParameterSpec.Builder(
      KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    generator.init(spec)
    return generator.generateKey()
  }

  private fun encodeSession(session: CashierSession): String =
    JSONObject().apply {
      put("sessionId", session.sessionId)
      put("cashierId", session.cashierId)
      put("displayName", session.displayName)
      put("businessId", session.businessId ?: JSONObject.NULL)
      put("role", session.role)
      put("source", session.source.name)
      put("authenticatedAtEpochMs", session.authenticatedAtEpochMs)
      put("expiresAtEpochMs", session.expiresAtEpochMs ?: JSONObject.NULL)
      put("credentialVersion", session.credentialVersion)
      put("verifiedAtMs", session.verifiedAtMs ?: JSONObject.NULL)
    }.toString()

  private fun decodeSession(json: String): CashierSession? {
    val obj = JSONObject(json)
    val sourceName = obj.optString("source", "")
    val source = SessionSource.entries.firstOrNull { it.name == sourceName } ?: return null
    val sessionId = obj.optString("sessionId", "").takeIf { it.isNotBlank() } ?: return null
    val cashierId = obj.optString("cashierId", "").takeIf { it.isNotBlank() } ?: return null
    val displayName = obj.optString("displayName", "").takeIf { it.isNotBlank() } ?: return null
    val role = obj.optString("role", "").takeIf { it.isNotBlank() } ?: return null
    val businessId = if (obj.isNull("businessId")) null else obj.optString("businessId").takeIf { it.isNotBlank() }
    val authenticatedAt = obj.optLong("authenticatedAtEpochMs", -1L).takeIf { it >= 0L } ?: return null
    val expiresAt = if (obj.isNull("expiresAtEpochMs")) null else obj.optLong("expiresAtEpochMs")
    val credentialVersion = obj.optInt("credentialVersion", 0).coerceAtLeast(0)
    val verifiedAtMs = if (!obj.has("verifiedAtMs") || obj.isNull("verifiedAtMs")) {
      null
    } else {
      obj.optLong("verifiedAtMs", -1L).takeIf { it >= 0L }
    }
    return CashierSession(
      sessionId = sessionId,
      cashierId = cashierId,
      displayName = displayName,
      businessId = businessId,
      role = role,
      source = source,
      authenticatedAtEpochMs = authenticatedAt,
      expiresAtEpochMs = expiresAt,
      credentialVersion = credentialVersion,
      verifiedAtMs = verifiedAtMs,
    )
  }

  companion object {
    const val PREFS_NAME = "kj_secure_session_prefs"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "kj_cashier_session_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val KEY_IV = "session_iv"
    private const val KEY_PAYLOAD = "session_payload"
  }
}
