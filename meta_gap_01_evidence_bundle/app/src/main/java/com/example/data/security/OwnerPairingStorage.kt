package com.example.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.SyncMetadataRecord
import org.json.JSONObject
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistence boundary for encrypted Owner pairing metadata, optional connection token,
 * and non-secret synchronization telemetry. Never stores cashier PINs or passwords.
 */
interface OwnerPairingStorage {
  fun save(snapshot: OwnerPairingSnapshot)
  fun load(): OwnerPairingSnapshot
  fun clearPairingKeepMetadata()
  fun clearAll()
}

/**
 * In-memory implementation used for deterministic unit tests.
 */
class InMemoryOwnerPairingStorage(
  initial: OwnerPairingSnapshot = OwnerPairingSnapshot(),
) : OwnerPairingStorage {
  private var cached: OwnerPairingSnapshot = initial

  override fun save(snapshot: OwnerPairingSnapshot) {
    cached = snapshot
  }

  override fun load(): OwnerPairingSnapshot = cached

  override fun clearPairingKeepMetadata() {
    cached = cached.copy(
      pairingRecord = null,
      connectionToken = null,
    )
  }

  override fun clearAll() {
    cached = OwnerPairingSnapshot()
  }
}

/**
 * Android Keystore-backed AES-256-GCM encrypted SharedPreferences storage for Owner pairing
 * state and sync metadata. Fails closed (wipes stored ciphertext and returns empty state)
 * if decryption, tag authentication, or JSON parsing fails.
 */
class KeystoreOwnerPairingStorage(
  context: Context,
) : OwnerPairingStorage {

  private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  override fun save(snapshot: OwnerPairingSnapshot) {
    var payloadBytes: ByteArray? = null
    try {
      payloadBytes = encodeSnapshot(snapshot).toByteArray(Charsets.UTF_8)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
      val iv = cipher.iv
      val ciphertext = cipher.doFinal(payloadBytes)
      prefs.edit()
        .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
        .putString(KEY_PAYLOAD, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        .apply()
    } catch (_: Exception) {
      // Fail closed: never persist partially written or plaintext pairing credentials
      clearAll()
    } finally {
      payloadBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  override fun load(): OwnerPairingSnapshot {
    val ivEncoded = prefs.getString(KEY_IV, null) ?: return OwnerPairingSnapshot()
    val payloadEncoded = prefs.getString(KEY_PAYLOAD, null) ?: return OwnerPairingSnapshot()
    var plainBytes: ByteArray? = null
    return try {
      val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
      val ciphertext = Base64.decode(payloadEncoded, Base64.NO_WRAP)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      val key = getOrCreateSecretKey()
      cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
      plainBytes = cipher.doFinal(ciphertext)
      decodeSnapshot(String(plainBytes, Charsets.UTF_8)) ?: run {
        clearAll()
        OwnerPairingSnapshot()
      }
    } catch (_: Exception) {
      clearAll()
      OwnerPairingSnapshot()
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  override fun clearPairingKeepMetadata() {
    val current = load()
    save(
      OwnerPairingSnapshot(
        pairingRecord = null,
        connectionToken = null,
        syncMetadata = current.syncMetadata,
      ),
    )
  }

  override fun clearAll() {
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

  private fun encodeSnapshot(snapshot: OwnerPairingSnapshot): String {
    val root = JSONObject()
    val pairing = snapshot.pairingRecord
    if (pairing != null) {
      root.put(
        "pairing",
        JSONObject().apply {
          put("pairedBusinessId", pairing.pairedBusinessId)
          put("pairedBusinessName", pairing.pairedBusinessName ?: JSONObject.NULL)
          put("pairedOwnerId", pairing.pairedOwnerId)
          put("pairedAtEpochMs", pairing.pairedAtEpochMs)
          put("lastVerifiedEpochMs", pairing.lastVerifiedEpochMs)
          put("expiresAtEpochMs", pairing.expiresAtEpochMs ?: JSONObject.NULL)
          put("verificationStatus", pairing.verificationStatus.name)
          put("isRevoked", pairing.isRevoked)
        },
      )
    } else {
      root.put("pairing", JSONObject.NULL)
    }

    root.put("connectionToken", snapshot.connectionToken?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)

    val meta = snapshot.syncMetadata
    root.put(
      "syncMetadata",
      JSONObject().apply {
        put("lastSuccessfulSyncEpochMs", meta.lastSuccessfulSyncEpochMs ?: JSONObject.NULL)
        put("lastCatalogSyncEpochMs", meta.lastCatalogSyncEpochMs ?: JSONObject.NULL)
        put("lastSyncAttemptEpochMs", meta.lastSyncAttemptEpochMs ?: JSONObject.NULL)
        put("lastSyncErrorSummary", meta.lastSyncErrorSummary ?: JSONObject.NULL)
        put("lastRejectedCount", meta.lastRejectedCount)
      },
    )
    return root.toString()
  }

  private fun decodeSnapshot(json: String): OwnerPairingSnapshot? {
    val root = JSONObject(json)
    val pairingRecord = if (root.isNull("pairing")) {
      null
    } else {
      val obj = root.optJSONObject("pairing") ?: return null
      val businessId = obj.optString("pairedBusinessId", "").takeIf { it.isNotBlank() } ?: return null
      val ownerId = obj.optString("pairedOwnerId", "").takeIf { it.isNotBlank() } ?: return null
      val pairedAt = obj.optLong("pairedAtEpochMs", -1L).takeIf { it >= 0L } ?: return null
      val lastVerified = obj.optLong("lastVerifiedEpochMs", -1L).takeIf { it >= 0L } ?: return null
      val expiresAt = if (obj.isNull("expiresAtEpochMs")) null else obj.optLong("expiresAtEpochMs")
      val businessName = if (obj.isNull("pairedBusinessName")) {
        null
      } else {
        obj.optString("pairedBusinessName").takeIf { it.isNotBlank() }
      }
      val statusName = obj.optString("verificationStatus", "")
      val status = BusinessVerificationStatus.entries.firstOrNull { it.name == statusName }
        ?: BusinessVerificationStatus.UNVERIFIED
      OwnerPairingRecord(
        pairedBusinessId = businessId,
        pairedBusinessName = businessName,
        pairedOwnerId = ownerId,
        pairedAtEpochMs = pairedAt,
        lastVerifiedEpochMs = lastVerified,
        expiresAtEpochMs = expiresAt,
        verificationStatus = status,
        isRevoked = obj.optBoolean("isRevoked", false),
      )
    }

    val token = if (root.isNull("connectionToken")) {
      null
    } else {
      root.optString("connectionToken").takeIf { it.isNotBlank() }
    }

    val syncMetadata = if (root.isNull("syncMetadata")) {
      SyncMetadataRecord()
    } else {
      val m = root.optJSONObject("syncMetadata") ?: return null
      SyncMetadataRecord(
        lastSuccessfulSyncEpochMs = if (m.isNull("lastSuccessfulSyncEpochMs")) {
          null
        } else {
          m.optLong("lastSuccessfulSyncEpochMs")
        },
        lastCatalogSyncEpochMs = if (m.isNull("lastCatalogSyncEpochMs")) {
          null
        } else {
          m.optLong("lastCatalogSyncEpochMs")
        },
        lastSyncAttemptEpochMs = if (m.isNull("lastSyncAttemptEpochMs")) {
          null
        } else {
          m.optLong("lastSyncAttemptEpochMs")
        },
        lastSyncErrorSummary = if (m.isNull("lastSyncErrorSummary")) {
          null
        } else {
          m.optString("lastSyncErrorSummary").takeIf { it.isNotBlank() }
        },
        lastRejectedCount = m.optInt("lastRejectedCount", 0).coerceAtLeast(0),
      )
    }

    return OwnerPairingSnapshot(
      pairingRecord = pairingRecord,
      connectionToken = token,
      syncMetadata = syncMetadata,
    )
  }

  companion object {
    const val PREFS_NAME = "kj_owner_pairing_prefs"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "kj_owner_pairing_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val KEY_IV = "pairing_iv"
    private const val KEY_PAYLOAD = "pairing_payload"
  }
}
