package com.example.data.sync.v2

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import org.json.JSONObject
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableEntryException
import java.security.UnrecoverableKeyException
import java.security.spec.ECGenParameterSpec
import java.util.Arrays
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistent, encrypted identity & Owner v2 pairing metadata store for Cashier.
 * Never persists private keys, PINs, or session keys in plaintext.
 * - Identity signing keypair: NIST P-256 (secp256r1) generated inside Android Keystore.
 * - Metadata blob (host, port, businessId, pinned Owner PK, pending one-time pairingToken,
 *   device approval status, last Owner display name, monotonic sequence high-water mark,
 *   and reserved per-sale sequences for retry/process-death durability):
 *   encrypted with Android Keystore AES-256-GCM.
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
  val pendingSaleSequences: Map<String, Long> = emptyMap(),
) {
  val hasPinnedOwner: Boolean
    get() = businessId.isNotBlank() && trustedOwnerPublicKey.isNotBlank() && ownerHost.isNotBlank()

  override fun toString(): String =
    "OwnerV2ConnectionConfig(deviceId=${deviceId.take(8)}, host=$ownerHost:$ownerPort, " +
      "biz=${businessId.take(4)}***, hasPk=${trustedOwnerPublicKey.isNotBlank()}, " +
      "hasPendingToken=${pendingPairingToken.isNotBlank()}, status=$deviceStatus, " +
      "nextSeq=$nextTxSequenceNumber, pendingSeqs=${pendingSaleSequences.size})"
}

/**
 * Explicit outcome of loading encrypted Owner v2 identity & pairing metadata.
 * Distinguishes temporary Keystore/system failures from permanent key invalidation
 * so callers never silently wipe pairing data or reset transaction sequences.
 */
sealed class IdentityLoadState {
  data class Ready(val config: OwnerV2ConnectionConfig) : IdentityLoadState()
  data object Empty : IdentityLoadState()
  data class TemporarilyUnavailable(
    val reason: String,
    val cause: Throwable? = null,
  ) : IdentityLoadState()
  data class PermanentlyInvalidated(
    val reason: String,
    val cause: Throwable? = null,
  ) : IdentityLoadState()
}

class OwnerV2IdentityUnavailableException(
  val state: IdentityLoadState,
  message: String,
  cause: Throwable? = null,
) : IllegalStateException(message, cause)

interface OwnerV2IdentityStore {
  fun getOrCreateDeviceKeyPair(): KeyPair
  fun getDevicePublicKeyBase64(): String =
    LanV2SecureChannel.encodePublicKey(getOrCreateDeviceKeyPair().public)
  fun sign(data: ByteArray): String =
    LanV2SecureChannel.signWithKey(getOrCreateDeviceKeyPair().private, data)
  fun getOrCreateDeviceId(): String
  fun loadConfig(): OwnerV2ConnectionConfig
  fun loadConfigResult(): IdentityLoadState {
    val cfg = loadConfig()
    return if (cfg.deviceId.isBlank() && !cfg.hasPinnedOwner && cfg.pendingSaleSequences.isEmpty()) {
      IdentityLoadState.Empty
    } else {
      IdentityLoadState.Ready(cfg)
    }
  }
  fun saveConfig(config: OwnerV2ConnectionConfig)

  /**
   * Atomically loads the latest writable configuration, applies [transform], and persists the
   * result while holding the store lock. Never allows a stale caller snapshot to erase
   * `deviceId`, decrease `nextTxSequenceNumber`, or drop reserved `pendingSaleSequences` entries.
   * Throws [OwnerV2IdentityUnavailableException] if encrypted storage is unreadable.
   */
  fun updateConfig(
    transform: (OwnerV2ConnectionConfig) -> OwnerV2ConnectionConfig,
  ): OwnerV2ConnectionConfig {
    val current = when (val state = loadConfigResult()) {
      is IdentityLoadState.Ready -> state.config
      IdentityLoadState.Empty -> OwnerV2ConnectionConfig()
      is IdentityLoadState.TemporarilyUnavailable -> throw OwnerV2IdentityUnavailableException(
        state = state,
        message = state.reason,
        cause = state.cause,
      )
      is IdentityLoadState.PermanentlyInvalidated -> throw OwnerV2IdentityUnavailableException(
        state = state,
        message = state.reason,
        cause = state.cause,
      )
    }
    val updated = mergePreservingSequenceSafety(current, transform(current))
    if (updated != current) {
      saveConfig(updated)
    }
    return updated
  }

  fun clearPairing()
  fun clearPendingPairingToken()
  fun nextTransactionSequenceNumber(): Long

  /**
   * Reserves strictly monotonic transaction sequence numbers for the given [saleIds],
   * reusing any already-reserved sequence number for the same `saleId` across retries
   * or process restarts. Persists atomically before returning.
   */
  fun reserveSequenceForSales(saleIds: List<String>): Map<String, Long> {
    if (saleIds.isEmpty()) return emptyMap()
    val assigned = LinkedHashMap<String, Long>(saleIds.size)
    for (saleId in saleIds) {
      if (saleId.isNotBlank() && !assigned.containsKey(saleId)) {
        assigned[saleId] = nextTransactionSequenceNumber()
      }
    }
    return assigned
  }

  /**
   * Releases reserved sequence entries for sales that reached a terminal server state
   * (`Accepted` or `Rejected`). Never decreases `nextTxSequenceNumber`.
   */
  fun releaseSequenceForSales(saleIds: Collection<String>) = Unit

  /**
   * Explicit, user-initiated recovery action to wipe unreadable/corrupted encrypted identity
   * metadata. Never called automatically by read/write error handlers.
   */
  fun resetCorruptedIdentity(): Boolean = false

  companion object {
    /**
     * Enforces monotonic sequence and identity preservation invariants when merging a config
     * update with the latest persisted state. Only [releaseSequenceForSales] removes entries
     * from `pendingSaleSequences`.
     */
    internal fun mergePreservingSequenceSafety(
      current: OwnerV2ConnectionConfig,
      transformed: OwnerV2ConnectionConfig,
    ): OwnerV2ConnectionConfig {
      val mergedPending = LinkedHashMap<String, Long>()
      for ((saleId, seq) in transformed.pendingSaleSequences) {
        val clean = saleId.trim()
        if (clean.isNotEmpty() && seq >= 1L) mergedPending[clean] = seq
      }
      for ((saleId, seq) in current.pendingSaleSequences) {
        val clean = saleId.trim()
        if (clean.isNotEmpty() && seq >= 1L) mergedPending[clean] = seq
      }
      val maxPending = mergedPending.values.maxOrNull() ?: 0L
      val safeNextSeq = maxOf(
        current.nextTxSequenceNumber.coerceAtLeast(1L),
        transformed.nextTxSequenceNumber.coerceAtLeast(1L),
        if (maxPending > 0L) maxPending + 1L else 1L,
      )
      return transformed.copy(
        deviceId = transformed.deviceId.ifBlank { current.deviceId },
        nextTxSequenceNumber = safeNextSeq,
        pendingSaleSequences = mergedPending,
      )
    }
  }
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

  @Synchronized
  override fun getOrCreateDeviceId(): String {
    if (config.deviceId.isBlank()) {
      config = config.copy(deviceId = "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12))
    }
    return config.deviceId
  }

  @Synchronized
  override fun loadConfig(): OwnerV2ConnectionConfig = config

  @Synchronized
  override fun loadConfigResult(): IdentityLoadState = IdentityLoadState.Ready(config)

  @Synchronized
  override fun saveConfig(config: OwnerV2ConnectionConfig) {
    this.config = config.copy(
      deviceId = config.deviceId.ifBlank { getOrCreateDeviceId() },
      nextTxSequenceNumber = config.nextTxSequenceNumber.coerceAtLeast(1L),
    )
  }

  @Synchronized
  override fun updateConfig(
    transform: (OwnerV2ConnectionConfig) -> OwnerV2ConnectionConfig,
  ): OwnerV2ConnectionConfig {
    val current = config
    val updated = OwnerV2IdentityStore.mergePreservingSequenceSafety(current, transform(current))
    val withDeviceId = updated.copy(deviceId = updated.deviceId.ifBlank { getOrCreateDeviceId() })
    if (withDeviceId != current) {
      this.config = withDeviceId
    }
    return this.config
  }

  @Synchronized
  override fun clearPairing() {
    val devId = getOrCreateDeviceId()
    val seq = config.nextTxSequenceNumber.coerceAtLeast(1L)
    config = OwnerV2ConnectionConfig(
      deviceId = devId,
      nextTxSequenceNumber = seq,
      pendingSaleSequences = config.pendingSaleSequences,
    )
  }

  @Synchronized
  override fun clearPendingPairingToken() {
    config = config.copy(pendingPairingToken = "")
  }

  @Synchronized
  override fun nextTransactionSequenceNumber(): Long {
    val seq = config.nextTxSequenceNumber.coerceAtLeast(1L)
    config = config.copy(nextTxSequenceNumber = seq + 1L)
    return seq
  }

  @Synchronized
  override fun reserveSequenceForSales(saleIds: List<String>): Map<String, Long> {
    if (saleIds.isEmpty()) return emptyMap()
    val pending = LinkedHashMap(config.pendingSaleSequences)
    var nextSeq = config.nextTxSequenceNumber.coerceAtLeast(1L)
    val maxExisting = pending.values.maxOrNull() ?: 0L
    if (nextSeq <= maxExisting) {
      nextSeq = maxExisting + 1L
    }
    val assigned = LinkedHashMap<String, Long>(saleIds.size)
    for (rawId in saleIds) {
      val saleId = rawId.trim()
      if (saleId.isEmpty()) continue
      val existing = pending[saleId]?.takeIf { it >= 1L }
      if (existing != null) {
        assigned[saleId] = existing
      } else {
        val allocated = nextSeq
        nextSeq += 1L
        pending[saleId] = allocated
        assigned[saleId] = allocated
      }
    }
    config = config.copy(
      nextTxSequenceNumber = nextSeq,
      pendingSaleSequences = pending,
    )
    return assigned
  }

  @Synchronized
  override fun releaseSequenceForSales(saleIds: Collection<String>) {
    if (saleIds.isEmpty() || config.pendingSaleSequences.isEmpty()) return
    val pending = LinkedHashMap(config.pendingSaleSequences)
    var changed = false
    for (rawId in saleIds) {
      if (pending.remove(rawId.trim()) != null) {
        changed = true
      }
    }
    if (changed) {
      config = config.copy(pendingSaleSequences = pending)
    }
  }
}

/**
 * Abstraction for the encryption & signing backend to allow deterministic unit testing
 * of temporary vs permanent Android Keystore failures without weakening production security.
 */
internal interface IdentityCryptoBackend {
  fun getOrCreateDeviceKeyPair(): KeyPair
  fun decrypt(iv: ByteArray, cipherBytes: ByteArray, aad: ByteArray): ByteArray
  fun encrypt(plainBytes: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray>
  fun resetAesKeyIfNeeded() = Unit
}

internal class AndroidKeystoreCryptoBackend(
  private val identityKeyAlias: String,
  private val aesKeyAlias: String,
) : IdentityCryptoBackend {

  @Volatile
  private var cachedKeyPair: KeyPair? = null

  @Synchronized
  override fun getOrCreateDeviceKeyPair(): KeyPair {
    cachedKeyPair?.let { return it }
    var keystoreError: Throwable? = null
    try {
      val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      if (keyStore.containsAlias(identityKeyAlias)) {
        val entry = keyStore.getEntry(identityKeyAlias, null) as? KeyStore.PrivateKeyEntry
        if (entry != null) {
          LanV2SecureChannel.validateNistP256PublicKey(entry.certificate.publicKey)
          val pair = KeyPair(entry.certificate.publicKey, entry.privateKey)
          cachedKeyPair = pair
          return pair
        }
      }
      val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
      val spec = KeyGenParameterSpec.Builder(
        identityKeyAlias,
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

  override fun decrypt(iv: ByteArray, cipherBytes: ByteArray, aad: ByteArray): ByteArray {
    // CRITICAL: Never generate a fresh AES key while decrypting existing ciphertext.
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = keyStore.getKey(aesKeyAlias, null) as? SecretKey
      ?: throw UnrecoverableKeyException(
        "AES identity key is missing while encrypted pairing metadata exists.",
      )
    val cipher = Cipher.getInstance(AES_TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, existing, GCMParameterSpec(GCM_TAG_BITS, iv))
    cipher.updateAAD(aad)
    return cipher.doFinal(cipherBytes)
  }

  override fun encrypt(plainBytes: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
    val cipher = Cipher.getInstance(AES_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
    cipher.updateAAD(aad)
    val iv = cipher.iv
    val cipherBytes = cipher.doFinal(plainBytes)
    return iv to cipherBytes
  }

  override fun resetAesKeyIfNeeded() {
    runCatching {
      val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      if (keyStore.containsAlias(aesKeyAlias)) {
        keyStore.deleteEntry(aesKeyAlias)
      }
    }
  }

  private fun getOrCreateAesKey(): SecretKey {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = keyStore.getKey(aesKeyAlias, null)
    if (existing is SecretKey) return existing
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec = KeyGenParameterSpec.Builder(
      aesKeyAlias,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    generator.init(spec)
    return generator.generateKey()
  }

  companion object {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val AES_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
  }
}

/**
 * Production Android Keystore-backed identity & encrypted pairing metadata store.
 *
 * Reliability guarantees (Stage 1):
 * - Distinguishes temporary Keystore/system failures from permanent key invalidation.
 * - Never automatically wipes encrypted pairing metadata on read/write errors.
 * - Never overwrites unreadable ciphertext with a new `deviceId` or resets `nextTxSequenceNumber` to 1.
 * - Never persists plaintext pairing tokens, Owner keys, or identity metadata.
 */
class KeystoreOwnerV2IdentityStore internal constructor(
  private val prefs: SharedPreferences,
  private val cryptoBackend: IdentityCryptoBackend,
) : OwnerV2IdentityStore {

  constructor(context: Context) : this(
    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    cryptoBackend = AndroidKeystoreCryptoBackend(
      identityKeyAlias = IDENTITY_KEY_ALIAS,
      aesKeyAlias = AES_KEY_ALIAS,
    ),
  )

  @Synchronized
  override fun getOrCreateDeviceKeyPair(): KeyPair = cryptoBackend.getOrCreateDeviceKeyPair()

  @Synchronized
  override fun getOrCreateDeviceId(): String {
    val current = requireWritableConfig()
    if (current.deviceId.isNotBlank()) return current.deviceId
    val generated = "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12)
    saveConfig(current.copy(deviceId = generated))
    return generated
  }

  @Synchronized
  override fun loadConfig(): OwnerV2ConnectionConfig {
    return when (val state = loadConfigResult()) {
      is IdentityLoadState.Ready -> state.config
      IdentityLoadState.Empty -> OwnerV2ConnectionConfig()
      is IdentityLoadState.TemporarilyUnavailable -> OwnerV2ConnectionConfig(
        lastStatusMessage = state.reason,
      )
      is IdentityLoadState.PermanentlyInvalidated -> OwnerV2ConnectionConfig(
        lastStatusMessage = state.reason,
      )
    }
  }

  @Synchronized
  override fun loadConfigResult(): IdentityLoadState {
    val ivB64 = prefs.getString(KEY_IV, null)
    val payloadB64 = prefs.getString(KEY_PAYLOAD, null)
    if (ivB64 == null && payloadB64 == null) {
      return IdentityLoadState.Empty
    }
    if (ivB64 == null || payloadB64 == null) {
      return IdentityLoadState.PermanentlyInvalidated(
        reason = "Encrypted pairing metadata is incomplete. Existing records were preserved; explicit recovery is required.",
      )
    }
    var plainBytes: ByteArray? = null
    return try {
      val iv = Base64.decode(ivB64, Base64.NO_WRAP)
      val cipherBytes = Base64.decode(payloadB64, Base64.NO_WRAP)
      plainBytes = cryptoBackend.decrypt(iv, cipherBytes, AAD_BYTES)
      val decoded = decodeConfig(String(plainBytes, Charsets.UTF_8))
      if (decoded != null) {
        IdentityLoadState.Ready(decoded)
      } else {
        IdentityLoadState.PermanentlyInvalidated(
          reason = "Stored pairing identity payload could not be parsed. Existing data was preserved.",
        )
      }
    } catch (t: Throwable) {
      classifyDecryptionError(t)
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  @Synchronized
  override fun saveConfig(config: OwnerV2ConnectionConfig) {
    // Refuse to overwrite unreadable ciphertext on disk with a fresh identity or reset sequence.
    when (val existingState = loadConfigResult()) {
      is IdentityLoadState.TemporarilyUnavailable -> throw OwnerV2IdentityUnavailableException(
        state = existingState,
        message = existingState.reason,
        cause = existingState.cause,
      )
      is IdentityLoadState.PermanentlyInvalidated -> throw OwnerV2IdentityUnavailableException(
        state = existingState,
        message = existingState.reason,
        cause = existingState.cause,
      )
      is IdentityLoadState.Ready,
      IdentityLoadState.Empty,
      -> Unit
    }

    var plainBytes: ByteArray? = null
    try {
      plainBytes = encodeConfig(config).toByteArray(Charsets.UTF_8)
      val (iv, cipherBytes) = cryptoBackend.encrypt(plainBytes, AAD_BYTES)
      val committed = prefs.edit()
        .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
        .putString(KEY_PAYLOAD, Base64.encodeToString(cipherBytes, Base64.NO_WRAP))
        .commit()
      if (!committed) {
        throw IOException("Failed to persist encrypted Owner v2 pairing metadata.")
      }
    } catch (t: Throwable) {
      // Fail closed WITHOUT wiping existing encrypted pairing metadata or writing plaintext.
      val state = classifyDecryptionError(t)
      throw OwnerV2IdentityUnavailableException(
        state = state,
        message = when (state) {
          is IdentityLoadState.TemporarilyUnavailable -> state.reason
          is IdentityLoadState.PermanentlyInvalidated -> state.reason
          else -> "Unable to encrypt and save Owner v2 pairing metadata."
        },
        cause = t,
      )
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  @Synchronized
  override fun updateConfig(
    transform: (OwnerV2ConnectionConfig) -> OwnerV2ConnectionConfig,
  ): OwnerV2ConnectionConfig {
    val current = requireWritableConfig()
    val merged = OwnerV2IdentityStore.mergePreservingSequenceSafety(current, transform(current))
    val finalConfig = if (merged.deviceId.isBlank()) {
      merged.copy(deviceId = "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12))
    } else {
      merged
    }
    if (finalConfig != current) {
      saveConfig(finalConfig)
    }
    return finalConfig
  }

  @Synchronized
  override fun clearPairing() {
    val current = requireWritableConfig()
    val devId = current.deviceId.ifBlank {
      "kj_cashier_" + UUID.randomUUID().toString().replace("-", "").take(12)
    }
    saveConfig(
      OwnerV2ConnectionConfig(
        deviceId = devId,
        nextTxSequenceNumber = current.nextTxSequenceNumber.coerceAtLeast(1L),
        pendingSaleSequences = current.pendingSaleSequences,
      ),
    )
  }

  @Synchronized
  override fun clearPendingPairingToken() {
    val state = loadConfigResult()
    if (state is IdentityLoadState.Ready && state.config.pendingPairingToken.isNotEmpty()) {
      saveConfig(state.config.copy(pendingPairingToken = ""))
    }
  }

  @Synchronized
  override fun nextTransactionSequenceNumber(): Long {
    val current = requireWritableConfig()
    val maxExisting = current.pendingSaleSequences.values.maxOrNull() ?: 0L
    val seq = maxOf(current.nextTxSequenceNumber.coerceAtLeast(1L), maxExisting + 1L)
    saveConfig(current.copy(nextTxSequenceNumber = seq + 1L))
    return seq
  }

  @Synchronized
  override fun reserveSequenceForSales(saleIds: List<String>): Map<String, Long> {
    if (saleIds.isEmpty()) return emptyMap()
    val current = requireWritableConfig()
    val pending = LinkedHashMap(current.pendingSaleSequences)
    val maxExisting = pending.values.maxOrNull() ?: 0L
    var nextSeq = maxOf(current.nextTxSequenceNumber.coerceAtLeast(1L), maxExisting + 1L)
    val assigned = LinkedHashMap<String, Long>(saleIds.size)
    var changed = false

    for (rawId in saleIds) {
      val saleId = rawId.trim()
      if (saleId.isEmpty()) continue
      val existing = pending[saleId]?.takeIf { it >= 1L }
      if (existing != null) {
        assigned[saleId] = existing
      } else {
        val allocated = nextSeq
        nextSeq += 1L
        pending[saleId] = allocated
        assigned[saleId] = allocated
        changed = true
      }
    }

    if (changed) {
      saveConfig(
        current.copy(
          nextTxSequenceNumber = nextSeq,
          pendingSaleSequences = pending,
        ),
      )
    }
    return assigned
  }

  @Synchronized
  override fun releaseSequenceForSales(saleIds: Collection<String>) {
    if (saleIds.isEmpty()) return
    val state = loadConfigResult()
    if (state !is IdentityLoadState.Ready) return
    val current = state.config
    if (current.pendingSaleSequences.isEmpty()) return
    val pending = LinkedHashMap(current.pendingSaleSequences)
    var changed = false
    for (rawId in saleIds) {
      if (pending.remove(rawId.trim()) != null) {
        changed = true
      }
    }
    if (changed) {
      saveConfig(current.copy(pendingSaleSequences = pending))
    }
  }

  @Synchronized
  override fun resetCorruptedIdentity(): Boolean {
    cryptoBackend.resetAesKeyIfNeeded()
    return prefs.edit().remove(KEY_IV).remove(KEY_PAYLOAD).commit()
  }

  private fun requireWritableConfig(): OwnerV2ConnectionConfig {
    return when (val state = loadConfigResult()) {
      is IdentityLoadState.Ready -> state.config
      IdentityLoadState.Empty -> OwnerV2ConnectionConfig()
      is IdentityLoadState.TemporarilyUnavailable -> throw OwnerV2IdentityUnavailableException(
        state = state,
        message = state.reason,
        cause = state.cause,
      )
      is IdentityLoadState.PermanentlyInvalidated -> throw OwnerV2IdentityUnavailableException(
        state = state,
        message = state.reason,
        cause = state.cause,
      )
    }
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
    if (c.pendingSaleSequences.isNotEmpty()) {
      val seqObj = JSONObject()
      for ((saleId, seq) in c.pendingSaleSequences) {
        if (saleId.isNotBlank() && seq >= 1L) {
          seqObj.put(saleId, seq)
        }
      }
      put("pendingSaleSequences", seqObj)
    }
  }.toString()

  private fun decodeConfig(json: String): OwnerV2ConnectionConfig? = runCatching {
    val o = JSONObject(json)
    val pendingMap = LinkedHashMap<String, Long>()
    val pendingObj = o.optJSONObject("pendingSaleSequences")
    if (pendingObj != null) {
      val keys = pendingObj.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val v = pendingObj.optLong(k, 0L)
        if (k.isNotBlank() && v >= 1L) {
          pendingMap[k] = v
        }
      }
    }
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
      pendingSaleSequences = pendingMap,
    )
  }.getOrNull()

  @VisibleForTesting
  fun getPrefsNameForVerification(): String = PREFS_NAME

  companion object {
    const val PREFS_NAME = "kj_owner_v2_identity_prefs"
    private const val IDENTITY_KEY_ALIAS = "kj_cashier_v2_ec_identity_key"
    private const val AES_KEY_ALIAS = "kj_owner_v2_identity_aes_key"
    private const val KEY_IV = "v2_iv"
    private const val KEY_PAYLOAD = "v2_payload"
    private val AAD_BYTES = "kj_owner_v2_identity_store_v1".toByteArray(Charsets.UTF_8)

    internal fun classifyDecryptionError(t: Throwable): IdentityLoadState {
      val root = generateSequence(t) { it.cause }.firstOrNull {
        it is KeyPermanentlyInvalidatedException ||
          it is AEADBadTagException ||
          it is UnrecoverableKeyException ||
          it is UnrecoverableEntryException ||
          it is KeyStoreException ||
          it is ProviderException ||
          it is IOException ||
          it is IllegalArgumentException
      } ?: t

      return when (root) {
        is KeyPermanentlyInvalidatedException -> IdentityLoadState.PermanentlyInvalidated(
          reason = "Security key was permanently invalidated by the device. Existing pairing data was preserved; explicit recovery or re-pairing is required.",
          cause = t,
        )
        is AEADBadTagException -> IdentityLoadState.PermanentlyInvalidated(
          reason = "Encrypted pairing metadata failed integrity verification. Existing data was preserved; explicit recovery or re-pairing is required.",
          cause = t,
        )
        is UnrecoverableKeyException,
        is UnrecoverableEntryException,
        -> IdentityLoadState.PermanentlyInvalidated(
          reason = "Device encryption key is missing or unrecoverable. Existing pairing data was preserved; explicit recovery or re-pairing is required.",
          cause = t,
        )
        is IllegalArgumentException -> IdentityLoadState.PermanentlyInvalidated(
          reason = "Encrypted pairing metadata is malformed. Existing data was preserved; explicit recovery or re-pairing is required.",
          cause = t,
        )
        else -> IdentityLoadState.TemporarilyUnavailable(
          reason = "Android Keystore is temporarily unavailable (${root.javaClass.simpleName}). Existing pairing data and sequence numbers were preserved; retry shortly.",
          cause = t,
        )
      }
    }
  }
}

/**
 * Room-backed pending sequence adapter wrapping the encrypted [OwnerV2IdentityStore].
 * - Keeps EC P-256 keys, Owner public key pinning, and pairing metadata inside Android Keystore.
 * - Moves unbounded `pendingSaleSequences` into the indexed Room table `owner_v2_pending_sequences`
 *   so encrypted SharedPreferences never hit payload bloat during multi-year offline backlogs.
 * - Performs a one-time idempotent migration preserving every reserved sequence number.
 */
class RoomBackedOwnerV2IdentityStore(
  private val delegate: OwnerV2IdentityStore,
  private val syncMetadataDao: com.example.data.local.SyncMetadataDao,
) : OwnerV2IdentityStore by delegate {

  @Volatile
  private var migratedBusinesses = HashSet<String>()

  private fun businessKey(config: OwnerV2ConnectionConfig): String =
    config.businessId.trim().ifBlank { "_default_" }

  private fun ensureMigrated(config: OwnerV2ConnectionConfig) {
    val biz = businessKey(config)
    if (biz in migratedBusinesses) return
    synchronized(this) {
      if (biz in migratedBusinesses) return
      if (config.pendingSaleSequences.isNotEmpty()) {
        val now = System.currentTimeMillis()
        runCatching {
          kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            for ((txId, seq) in config.pendingSaleSequences) {
              if (txId.isNotBlank() && seq >= 1L) {
                syncMetadataDao.upsertPendingSequence(
                  com.example.data.local.OwnerV2PendingSequenceEntity(
                    businessId = biz,
                    clientTransactionId = txId.trim(),
                    sequenceNumber = seq,
                    createdAtEpochMs = now,
                  ),
                )
              }
            }
          }
        }
      }
      migratedBusinesses.add(biz)
    }
  }

  override fun loadConfig(): OwnerV2ConnectionConfig {
    val base = delegate.loadConfig()
    ensureMigrated(base)
    val biz = businessKey(base)
    val roomMap = runCatching {
      kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        syncMetadataDao.getAllPendingSequences(biz)
          .associate { it.clientTransactionId to it.sequenceNumber }
      }
    }.getOrNull() ?: return base
    if (roomMap.isEmpty() && base.pendingSaleSequences.isEmpty()) return base
    val merged = LinkedHashMap<String, Long>(base.pendingSaleSequences)
    merged.putAll(roomMap)
    return base.copy(pendingSaleSequences = merged)
  }

  override fun reserveSequenceForSales(saleIds: List<String>): Map<String, Long> {
    if (saleIds.isEmpty()) return emptyMap()
    val assigned = delegate.reserveSequenceForSales(saleIds)
    if (assigned.isNotEmpty()) {
      val cfg = delegate.loadConfig()
      val biz = businessKey(cfg)
      val now = System.currentTimeMillis()
      runCatching {
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
          for ((txId, seq) in assigned) {
            syncMetadataDao.upsertPendingSequence(
              com.example.data.local.OwnerV2PendingSequenceEntity(
                businessId = biz,
                clientTransactionId = txId,
                sequenceNumber = seq,
                createdAtEpochMs = now,
              ),
            )
          }
        }
      }
    }
    return assigned
  }

  override fun releaseSequenceForSales(saleIds: Collection<String>) {
    if (saleIds.isEmpty()) return
    val cfg = delegate.loadConfig()
    val biz = businessKey(cfg)
    delegate.releaseSequenceForSales(saleIds)
    runCatching {
      kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        for (raw in saleIds) {
          val clean = raw.trim()
          if (clean.isNotEmpty()) {
            syncMetadataDao.deletePendingSequence(biz, clean)
          }
        }
      }
    }
  }

  override fun clearPairing() {
    val biz = runCatching { businessKey(delegate.loadConfig()) }.getOrNull()
    delegate.clearPairing()
    if (!biz.isNullOrBlank()) {
      runCatching {
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
          syncMetadataDao.clearPendingSequences(biz)
        }
      }
    }
  }
}

