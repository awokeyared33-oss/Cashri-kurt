package com.example.data.qr

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrOrderingContract
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Configuration stored for Waiter remote mode (connecting to the Cashier QR host over local Wi-Fi/hotspot).
 */
data class WaiterHostConnectionConfig(
  val host: String = "",
  val port: Int = QrOrderingContract.QR_ORDERING_DEFAULT_PORT,
  val businessId: String = "",
  val businessName: String = "",
  val staffToken: String = "",
  val staffSessionToken: String = "",
)

/**
 * Keystore-encrypted storage for per-business CSPRNG `X-KJ-Staff-Token` and Waiter host config.
 * Never logs raw tokens. Falls back safely to in-memory/null on Keystore errors (fail-closed).
 */
interface QrTokenStorage {
  fun getOrCreateStaffToken(businessId: String): String
  fun getStaffToken(businessId: String): String?
  fun rotateStaffToken(businessId: String): String
  fun isHostModeEnabled(businessId: String): Boolean
  fun setHostModeEnabled(businessId: String, enabled: Boolean)
  fun saveWaiterHostConfig(config: WaiterHostConnectionConfig)
  fun loadWaiterHostConfig(): WaiterHostConnectionConfig
  fun clearWaiterHostConfig()
  fun storeTableSecret(businessId: String, tableId: String, secret: String): Boolean
  fun loadTableSecret(businessId: String, tableId: String): String?
  fun markOwnerManagedTable(businessId: String, tableId: String)
  fun isOwnerManagedTable(businessId: String, tableId: String): Boolean
}

class InMemoryQrTokenStorage : QrTokenStorage {
  private val tokens = LinkedHashMap<String, String>()
  private val hostFlags = LinkedHashMap<String, Boolean>()
  private val tableSecrets = LinkedHashMap<String, String>()
  private val ownerManagedTables = HashMap<String, MutableSet<String>>()
  private var waiterConfig = WaiterHostConnectionConfig()

  @Synchronized
  override fun getOrCreateStaffToken(businessId: String): String =
    tokens.getOrPut(businessId.trim()) { QrCryptoHelper.generateStaffToken() }

  @Synchronized
  override fun getStaffToken(businessId: String): String? = tokens[businessId.trim()]

  @Synchronized
  override fun rotateStaffToken(businessId: String): String {
    val next = QrCryptoHelper.generateStaffToken()
    tokens[businessId.trim()] = next
    return next
  }

  @Synchronized
  override fun isHostModeEnabled(businessId: String): Boolean =
    hostFlags[businessId.trim()] ?: true

  @Synchronized
  override fun setHostModeEnabled(businessId: String, enabled: Boolean) {
    hostFlags[businessId.trim()] = enabled
  }

  @Synchronized
  override fun saveWaiterHostConfig(config: WaiterHostConnectionConfig) {
    waiterConfig = config
  }

  @Synchronized
  override fun loadWaiterHostConfig(): WaiterHostConnectionConfig = waiterConfig

  @Synchronized
  override fun clearWaiterHostConfig() {
    waiterConfig = WaiterHostConnectionConfig()
  }

  @Synchronized
  override fun storeTableSecret(businessId: String, tableId: String, secret: String): Boolean {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    val cleanSecret = secret.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty() || cleanSecret.isEmpty()) return false
    tableSecrets["$cleanBiz|$cleanTid"] = cleanSecret
    return true
  }

  @Synchronized
  override fun loadTableSecret(businessId: String, tableId: String): String? {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty()) return null
    return tableSecrets["$cleanBiz|$cleanTid"]
  }

  @Synchronized
  override fun markOwnerManagedTable(businessId: String, tableId: String) {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty()) return
    ownerManagedTables.getOrPut(cleanBiz) { LinkedHashSet() }.add(cleanTid)
  }

  @Synchronized
  override fun isOwnerManagedTable(businessId: String, tableId: String): Boolean {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty()) return false
    return ownerManagedTables[cleanBiz]?.contains(cleanTid) == true
  }
}

class KeystoreQrTokenStorage(
  context: Context,
) : QrTokenStorage {
  private val prefs: SharedPreferences =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val lock = Any()

  override fun getOrCreateStaffToken(businessId: String): String = synchronized(lock) {
    val existing = getStaffToken(businessId)
    if (!existing.isNullOrBlank()) return existing
    return rotateStaffToken(businessId)
  }

  override fun getStaffToken(businessId: String): String? = synchronized(lock) {
    val key = tokenKey(businessId)
    val blob = prefs.getString(key, null) ?: return null
    return decryptString(blob)?.takeIf { it.isNotBlank() }
  }

  override fun rotateStaffToken(businessId: String): String = synchronized(lock) {
    val token = QrCryptoHelper.generateStaffToken()
    val encrypted = encryptString(token)
    prefs.edit().putString(tokenKey(businessId), encrypted ?: "").apply()
    return token
  }

  override fun isHostModeEnabled(businessId: String): Boolean = synchronized(lock) {
    prefs.getBoolean("host_enabled_${businessId.trim()}", true)
  }

  override fun setHostModeEnabled(businessId: String, enabled: Boolean) = synchronized(lock) {
    prefs.edit().putBoolean("host_enabled_${businessId.trim()}", enabled).apply()
  }

  override fun saveWaiterHostConfig(config: WaiterHostConnectionConfig) = synchronized(lock) {
    val encToken = if (config.staffToken.isNotBlank()) encryptString(config.staffToken).orEmpty() else ""
    val encSession = if (config.staffSessionToken.isNotBlank()) encryptString(config.staffSessionToken).orEmpty() else ""
    prefs.edit()
      .putString(KEY_WAITER_HOST, config.host.trim())
      .putInt(KEY_WAITER_PORT, config.port)
      .putString(KEY_WAITER_BIZ, config.businessId.trim())
      .putString(KEY_WAITER_BIZ_NAME, config.businessName.trim())
      .putString(KEY_WAITER_TOKEN, encToken)
      .putString(KEY_WAITER_SESSION, encSession)
      .apply()
  }

  override fun loadWaiterHostConfig(): WaiterHostConnectionConfig = synchronized(lock) {
    val encToken = prefs.getString(KEY_WAITER_TOKEN, "").orEmpty()
    val encSession = prefs.getString(KEY_WAITER_SESSION, "").orEmpty()
    WaiterHostConnectionConfig(
      host = prefs.getString(KEY_WAITER_HOST, "").orEmpty(),
      port = prefs.getInt(KEY_WAITER_PORT, QrOrderingContract.QR_ORDERING_DEFAULT_PORT),
      businessId = prefs.getString(KEY_WAITER_BIZ, "").orEmpty(),
      businessName = prefs.getString(KEY_WAITER_BIZ_NAME, "").orEmpty(),
      staffToken = if (encToken.isNotBlank()) decryptString(encToken).orEmpty() else "",
      staffSessionToken = if (encSession.isNotBlank()) decryptString(encSession).orEmpty() else "",
    )
  }

  override fun clearWaiterHostConfig() = synchronized(lock) {
    prefs.edit()
      .remove(KEY_WAITER_HOST)
      .remove(KEY_WAITER_PORT)
      .remove(KEY_WAITER_BIZ)
      .remove(KEY_WAITER_BIZ_NAME)
      .remove(KEY_WAITER_TOKEN)
      .remove(KEY_WAITER_SESSION)
      .apply()
  }

  override fun storeTableSecret(businessId: String, tableId: String, secret: String): Boolean = synchronized(lock) {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    val cleanSecret = secret.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty() || cleanSecret.isEmpty()) return false
    val encrypted = encryptString(cleanSecret) ?: return false
    return prefs.edit().putString(tableSecretKey(cleanBiz, cleanTid), encrypted).commit()
  }

  override fun loadTableSecret(businessId: String, tableId: String): String? = synchronized(lock) {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty()) return null
    val blob = prefs.getString(tableSecretKey(cleanBiz, cleanTid), null) ?: return null
    return decryptString(blob)?.takeIf { it.isNotBlank() }
  }

  override fun markOwnerManagedTable(businessId: String, tableId: String) {
    synchronized(lock) {
      val cleanBiz = businessId.trim()
      val cleanTid = tableId.trim()
      if (cleanBiz.isEmpty() || cleanTid.isEmpty()) return@synchronized
      val key = ownerManagedKey(cleanBiz)
      val current = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: LinkedHashSet()
      if (current.add(cleanTid)) {
        prefs.edit().putStringSet(key, current).commit()
      }
    }
  }

  override fun isOwnerManagedTable(businessId: String, tableId: String): Boolean = synchronized(lock) {
    val cleanBiz = businessId.trim()
    val cleanTid = tableId.trim()
    if (cleanBiz.isEmpty() || cleanTid.isEmpty()) return false
    return prefs.getStringSet(ownerManagedKey(cleanBiz), emptySet())?.contains(cleanTid) == true
  }

  private fun tokenKey(businessId: String): String = "staff_token_${businessId.trim()}"
  private fun tableSecretKey(businessId: String, tableId: String): String =
    "tbl_sec_${QrCryptoHelper.sha256Hex("${businessId.trim()}|${tableId.trim()}")}"
  private fun ownerManagedKey(businessId: String): String =
    "owner_tbls_${QrCryptoHelper.sha256Hex(businessId.trim())}"

  private fun getOrCreateAesKey(): SecretKey? = runCatching {
    val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
    if (existing != null) return@runCatching existing
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    val spec = KeyGenParameterSpec.Builder(
      KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    gen.init(spec)
    gen.generateKey()
  }.getOrNull()

  private fun encryptString(plaintext: String): String? = runCatching {
    val key = getOrCreateAesKey() ?: return@runCatching null
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val iv = cipher.iv
    val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
  }.getOrNull()

  private fun decryptString(blob: String): String? = runCatching {
    if (blob.isBlank() || !blob.contains(':')) return@runCatching null
    val key = getOrCreateAesKey() ?: return@runCatching null
    val parts = blob.split(':', limit = 2)
    val iv = Base64.decode(parts[0], Base64.NO_WRAP)
    val ct = Base64.decode(parts[1], Base64.NO_WRAP)
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
    String(cipher.doFinal(ct), Charsets.UTF_8)
  }.getOrNull()

  private companion object {
    const val PREFS_NAME = "kj_qr_ordering_secure_prefs"
    const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    const val KEY_ALIAS = "kj_qr_ordering_aes_key_v1"
    const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    const val KEY_WAITER_HOST = "waiter_host"
    const val KEY_WAITER_PORT = "waiter_port"
    const val KEY_WAITER_BIZ = "waiter_biz"
    const val KEY_WAITER_BIZ_NAME = "waiter_biz_name"
    const val KEY_WAITER_TOKEN = "waiter_token_enc"
    const val KEY_WAITER_SESSION = "waiter_session_enc"
  }
}
