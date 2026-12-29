package com.example.data.sync.v2

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import org.json.JSONObject
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import java.util.Arrays
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistent, encrypted identity & Owner v2 pairing metadata store for Cashier.
 * Never persists private keys, PINs, or session keys in plaintext.
 * - Identity signing keypair: NIST P-256 (secp256r1) generated inside Android Keystore.
 * - Metadata blob (host, port, businessId, pinned Owner PK, pending one-time pairingToken,
 *   device approval status, last Owner display name): encrypted with Android Keystore AES-256-GCM.
 */
data class OwnerV2ConnectionConfig(
  val deviceId: String = "",
  val ownerHost: String = "",
  val ownerPort: Int = LanV2SecureChannel.DEFAULT_PORT,
  val businessId: String = "",
  val businessName: String = "",
  val trustedOwnerPublicKey: String = "",
  val pendingPairingToken: String = "",
  val deviceStatus: OwnerV2DeviceStatus = OwnerV2DeviceStatus.NOT_PAIRED,
  val lastStatusMessage: String = "",
  val lastPairedAtEpochMs: Long = 0L,
  val nextTxSequenceNumber: Long = 1L,
) {
  val hasPinnedOwner: Boolean
    get() = businessId.isNotBlank() && trustedOwnerPublicKey.isNotBlank() && ownerHost.isNotBlank()

  override fun toString(): String =
    "OwnerV2ConnectionConfig(deviceId=${deviceId.take(8)}, host=$ownerHost:$ownerPort, " +
      "biz=${businessId.take(4)}***, hasPk=${trustedOwnerPublicKey.isNotBlank()}, " +
      "hasPendingToken=${pendingPairingToken.isNotBlank()}, status=$deviceStatus)"
}

interface OwnerV2IdentityStore {
  fun getOrCreateDeviceKeyPair(): KeyPair
  fun getDevicePublicKeyBase64(): String =
    LanV2SecureChannel.encodePublicKey(getOrCreateDeviceKeyPair().public)
  fun sign(data: ByteArray): String =
    LanV2SecureChannel.signWithKey(getOrCreateDeviceKeyPair().private, data)
  fun getOrCreateDeviceId(): String
  fun loadConfig(): OwnerV2ConnectionConfig
  fun saveConfig(config: OwnerV2ConnectionConfig)
  fun clearPairing()
  fun clearPendingPairingToken()
  fun nextTransactionSequenceNumber(): Long
}

/**
 * Strictly in-memory implementation for deterministic JVM/Robolectric unit tests.
 */
class InMemoryOwnerV2IdentityStore(
  initialConfig: OwnerV2ConnectionConfig = OwnerV2ConnectionConfig(),
  private val keyPair: KeyPair = LanV2SecureChannel.generateEphemeralEcKeyPair(),
  initialDeviceId: String = "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12),
) : OwnerV2IdentityStore {
  private var config: OwnerV2ConnectionConfig = initialConfig.copy(
    deviceId = initialConfig.deviceId.ifBlank { initialDeviceId },
  )

  override fun getOrCreateDeviceKeyPair(): KeyPair = keyPair

  override fun getOrCreateDeviceId(): String {
    if (config.deviceId.isBlank()) {
      config = config.copy(deviceId = "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12))
    }
    return config.deviceId
  }

  override fun loadConfig(): OwnerV2ConnectionConfig = config

  override fun saveConfig(config: OwnerV2ConnectionConfig) {
    this.config = config.copy(deviceId = config.deviceId.ifBlank { getOrCreateDeviceId() })
  }

  override fun clearPairing() {
    val devId = getOrCreateDeviceId()
    val seq = config.nextTxSequenceNumber
    config = OwnerV2ConnectionConfig(deviceId = devId, nextTxSequenceNumber = seq)
  }

  override fun clearPendingPairingToken() {
    config = config.copy(pendingPairingToken = "")
  }

  @Synchronized
  override fun nextTransactionSequenceNumber(): Long {
    val seq = config.nextTxSequenceNumber.coerceAtLeast(1L)
    config = config.copy(nextTxSequenceNumber = seq + 1L)
    return seq
  }
}

/**
 * Production Android Keystore-backed identity & encrypted pairing metadata store.
 * Fails closed (wipes unreadable ciphertext, never falls back to plaintext) if decryption fails.
 */
class KeystoreOwnerV2IdentityStore(
  context: Context,
) : OwnerV2IdentityStore {

  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  @Volatile
  private var cachedKeyPair: KeyPair? = null

  @Synchronized
  override fun getOrCreateDeviceKeyPair(): KeyPair {
    cachedKeyPair?.let { return it }
    var keystoreError: Throwable? = null
    try {
      val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      if (keyStore.containsAlias(IDENTITY_KEY_ALIAS)) {
        val entry = keyStore.getEntry(IDENTITY_KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry
        if (entry != null) {
          LanV2SecureChannel.validateNistP256PublicKey(entry.certificate.publicKey)
          val pair = KeyPair(entry.certificate.publicKey, entry.privateKey)
          cachedKeyPair = pair
          return pair
        }
      }
      val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
      val spec = KeyGenParameterSpec.Builder(
        IDENTITY_KEY_ALIAS,
        KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
      )
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_SHA256)
        .build()
      kpg.initialize(spec)
      val pair = kpg.generateKeyPair()
      cachedKeyPair = pair
      return pair
    } catch (t: Throwable) {
      keystoreError = t
    }
    throw SecurityException(
      "Fail-closed: Android Keystore unavailable for Owner v2 device identity key",
      keystoreError,
    )
  }

  @Synchronized
  override fun getOrCreateDeviceId(): String {
    val current = loadConfig()
    if (current.deviceId.isNotBlank()) return current.deviceId
    val generated = "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12)
    saveConfig(current.copy(deviceId = generated))
    return generated
  }

  @Synchronized
  override fun loadConfig(): OwnerV2ConnectionConfig {
    val ivB64 = prefs.getString(KEY_IV, null) ?: return OwnerV2ConnectionConfig()
    val payloadB64 = prefs.getString(KEY_PAYLOAD, null) ?: return OwnerV2ConnectionConfig()
    var plainBytes: ByteArray? = null
    return try {
      val iv = Base64.decode(ivB64, Base64.NO_WRAP)
      val cipherBytes = Base64.decode(payloadB64, Base64.NO_WRAP)
      val cipher = Cipher.getInstance(AES_TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
      cipher.updateAAD(AAD_BYTES)
      plainBytes = cipher.doFinal(cipherBytes)
      decodeConfig(String(plainBytes, Charsets.UTF_8)) ?: run {
        wipePrefs()
        OwnerV2ConnectionConfig()
      }
    } catch (_: Exception) {
      // Fail closed on corruption or key invalidation
      wipePrefs()
      OwnerV2ConnectionConfig()
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  @Synchronized
  override fun saveConfig(config: OwnerV2ConnectionConfig) {
    var plainBytes: ByteArray? = null
    try {
      plainBytes = encodeConfig(config).toByteArray(Charsets.UTF_8)
      val cipher = Cipher.getInstance(AES_TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
      cipher.updateAAD(AAD_BYTES)
      val iv = cipher.iv
      val cipherBytes = cipher.doFinal(plainBytes)
      prefs.edit()
        .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
        .putString(KEY_PAYLOAD, Base64.encodeToString(cipherBytes, Base64.NO_WRAP))
        .commit()
    } catch (_: Exception) {
      // Fail closed: never persist plaintext pairing token or Owner keys
      wipePrefs()
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  @Synchronized
  override fun clearPairing() {
    val current = loadConfig()
    val devId = current.deviceId.ifBlank {
      "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12)
    }
    saveConfig(
      OwnerV2ConnectionConfig(
        deviceId = devId,
        nextTxSequenceNumber = current.nextTxSequenceNumber.coerceAtLeast(1L),
      ),
    )
  }

  @Synchronized
  override fun clearPendingPairingToken() {
    val current = loadConfig()
    if (current.pendingPairingToken.isNotEmpty()) {
      saveConfig(current.copy(pendingPairingToken = ""))
    }
  }

  @Synchronized
  override fun nextTransactionSequenceNumber(): Long {
    val current = loadConfig()
    val seq = current.nextTxSequenceNumber.coerceAtLeast(1L)
    saveConfig(current.copy(nextTxSequenceNumber = seq + 1L))
    return seq
  }

  private fun wipePrefs() {
    prefs.edit().remove(KEY_IV).remove(KEY_PAYLOAD).commit()
  }

  private fun getOrCreateAesKey(): SecretKey {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = keyStore.getKey(AES_KEY_ALIAS, null)
    if (existing is SecretKey) return existing
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec = KeyGenParameterSpec.Builder(
      AES_KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    generator.init(spec)
    return generator.generateKey()
  }

  private fun encodeConfig(c: OwnerV2ConnectionConfig): String = JSONObject().apply {
    put("deviceId", c.deviceId)
    put("ownerHost", c.ownerHost)
    put("ownerPort", c.ownerPort)
    put("businessId", c.businessId)
    put("businessName", c.businessName)
    put("trustedOwnerPublicKey", c.trustedOwnerPublicKey)
    put("pendingPairingToken", c.pendingPairingToken)
    put("deviceStatus", c.deviceStatus.name)
    put("lastStatusMessage", c.lastStatusMessage)
    put("lastPairedAtEpochMs", c.lastPairedAtEpochMs)
    put("nextTxSequenceNumber", c.nextTxSequenceNumber.coerceAtLeast(1L))
  }.toString()

  private fun decodeConfig(json: String): OwnerV2ConnectionConfig? = runCatching {
    val o = JSONObject(json)
    OwnerV2ConnectionConfig(
      deviceId = o.optString("deviceId", ""),
      ownerHost = o.optString("ownerHost", ""),
      ownerPort = o.optInt("ownerPort", LanV2SecureChannel.DEFAULT_PORT)
        .takeIf { it in 1..65535 } ?: LanV2SecureChannel.DEFAULT_PORT,
      businessId = o.optString("businessId", ""),
      businessName = o.optString("businessName", ""),
      trustedOwnerPublicKey = o.optString("trustedOwnerPublicKey", ""),
      pendingPairingToken = o.optString("pendingPairingToken", ""),
      deviceStatus = OwnerV2DeviceStatus.fromPersistedOrDefault(o.optString("deviceStatus", "")),
      lastStatusMessage = o.optString("lastStatusMessage", ""),
      lastPairedAtEpochMs = o.optLong("lastPairedAtEpochMs", 0L).coerceAtLeast(0L),
      nextTxSequenceNumber = o.optLong("nextTxSequenceNumber", 1L).coerceAtLeast(1L),
    )
  }.getOrNull()

  @VisibleForTesting
  fun getPrefsNameForVerification(): String = PREFS_NAME

  companion object {
    const val PREFS_NAME = "kj_owner_v2_identity_prefs"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val IDENTITY_KEY_ALIAS = "kj_cashier_v2_ec_identity_key"
    private const val AES_KEY_ALIAS = "kj_owner_v2_identity_aes_key"
    private const val AES_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val KEY_IV = "v2_iv"
    private const val KEY_PAYLOAD = "v2_payload"
    private val AAD_BYTES = "kj_owner_v2_identity_store_v1".toByteArray(Charsets.UTF_8)
  }
}
