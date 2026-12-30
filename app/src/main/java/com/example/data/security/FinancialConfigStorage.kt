package com.example.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxMode
import com.example.domain.finance.TaxPolicy
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Arrays
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Business-scoped encrypted persistence for authoritative Owner financial configuration.
 * Preserves Room database schema v6 untouched while surviving process death and app restarts.
 */
interface FinancialConfigStorage {
  fun save(config: AuthoritativeFinancialConfig)
  fun load(businessId: String): AuthoritativeFinancialConfig?
  fun clear(businessId: String)
}

/**
 * Thread-safe in-memory store for deterministic JVM and Robolectric tests.
 */
class InMemoryFinancialConfigStorage : FinancialConfigStorage {
  private val configs = ConcurrentHashMap<String, AuthoritativeFinancialConfig>()

  override fun save(config: AuthoritativeFinancialConfig) {
    val cleanBiz = config.businessId.trim()
    if (cleanBiz.isNotEmpty()) {
      configs[cleanBiz] = config.copy(businessId = cleanBiz)
    }
  }

  override fun load(businessId: String): AuthoritativeFinancialConfig? {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return null
    return configs[cleanBiz]
  }

  override fun clear(businessId: String) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isNotEmpty()) {
      configs.remove(cleanBiz)
    }
  }
}

/**
 * Android Keystore AES-256-GCM encrypted SharedPreferences store for per-business
 * authoritative financial configuration received from Kurt & Jambo Owner.
 * Fails closed (removes corrupted record and returns null) on decryption or validation errors.
 */
class KeystoreFinancialConfigStorage(
  context: Context,
) : FinancialConfigStorage {

  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  @Synchronized
  override fun save(config: AuthoritativeFinancialConfig) {
    val cleanBiz = config.businessId.trim()
    if (cleanBiz.isEmpty()) return
    val keyPrefix = keyPrefixFor(cleanBiz)
    var plainBytes: ByteArray? = null
    try {
      plainBytes = encode(config.copy(businessId = cleanBiz)).toByteArray(Charsets.UTF_8)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
      cipher.updateAAD(aadFor(cleanBiz))
      val iv = cipher.iv
      val ciphertext = cipher.doFinal(plainBytes)
      prefs.edit()
        .putString("${keyPrefix}_iv", Base64.encodeToString(iv, Base64.NO_WRAP))
        .putString("${keyPrefix}_payload", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        .commit()
    } catch (_: Exception) {
      // Fail closed: never persist corrupt or plaintext financial policy records.
      clear(cleanBiz)
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  @Synchronized
  override fun load(businessId: String): AuthoritativeFinancialConfig? {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return null
    val keyPrefix = keyPrefixFor(cleanBiz)
    val ivEncoded = prefs.getString("${keyPrefix}_iv", null) ?: return null
    val payloadEncoded = prefs.getString("${keyPrefix}_payload", null) ?: return null
    var plainBytes: ByteArray? = null
    return try {
      val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
      val ciphertext = Base64.decode(payloadEncoded, Base64.NO_WRAP)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
      cipher.updateAAD(aadFor(cleanBiz))
      plainBytes = cipher.doFinal(ciphertext)
      val decoded = decode(String(plainBytes, Charsets.UTF_8))
      if (decoded == null || decoded.businessId != cleanBiz) {
        clear(cleanBiz)
        null
      } else {
        decoded
      }
    } catch (_: Exception) {
      clear(cleanBiz)
      null
    } finally {
      plainBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  @Synchronized
  override fun clear(businessId: String) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return
    val keyPrefix = keyPrefixFor(cleanBiz)
    prefs.edit()
      .remove("${keyPrefix}_iv")
      .remove("${keyPrefix}_payload")
      .commit()
  }

  private fun keyPrefixFor(businessId: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
      .digest(businessId.toByteArray(Charsets.UTF_8))
      .take(12)
      .joinToString("") { "%02x".format(it) }
    return "fin_cfg_$hash"
  }

  private fun aadFor(businessId: String): ByteArray =
    "kj_financial_config_v1|$businessId".toByteArray(Charsets.UTF_8)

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

  private fun encode(c: AuthoritativeFinancialConfig): String = JSONObject().apply {
    put("businessId", c.businessId)
    put("currencyCode", c.currencyCode)
    put("currencySymbol", c.currencySymbol)
    put("currencyFractionDigits", c.currencyFractionDigits)
    put("taxPolicy", c.taxPolicy.name)
    put("discountPolicy", c.discountPolicy ?: JSONObject.NULL)
    put("roundingMode", c.roundingMode.name)
    put("taxMode", c.taxMode?.name ?: JSONObject.NULL)
    put("taxRateBasisPoints", c.taxRateBasisPoints ?: JSONObject.NULL)
    put("taxCalculationMode", c.taxCalculationMode ?: JSONObject.NULL)
    put("financialConfigComplete", c.financialConfigComplete)
    put("updatedAtEpochMs", c.updatedAtEpochMs)
  }.toString()

  private fun decode(json: String): AuthoritativeFinancialConfig? = runCatching {
    val o = JSONObject(json)
    val businessId = o.optString("businessId", "").trim()
    val currencyCode = o.optString("currencyCode", "").trim()
    if (businessId.isEmpty() || currencyCode.isEmpty()) return@runCatching null
    val currencySymbol = o.optString("currencySymbol", currencyCode).trim().ifBlank { currencyCode }
    val fractionDigits = o.optInt("currencyFractionDigits", -1)
    if (fractionDigits !in 0..CurrencyConfig.MAX_FRACTION_DIGITS) return@runCatching null
    val taxPolicy = TaxPolicy.fromWireOrNull(o.optString("taxPolicy", "")) ?: return@runCatching null
    val roundingMode = FinancialRoundingMode.entries.firstOrNull {
      it.name == o.optString("roundingMode", "")
    } ?: return@runCatching null
    val taxMode = if (o.isNull("taxMode")) {
      null
    } else {
      TaxMode.entries.firstOrNull { it.name == o.optString("taxMode", "") } ?: return@runCatching null
    }
    val taxRateBps = if (o.isNull("taxRateBasisPoints")) {
      null
    } else {
      o.optInt("taxRateBasisPoints", -1).takeIf { it in 0..10_000 } ?: return@runCatching null
    }
    val discountPolicy = if (o.isNull("discountPolicy")) {
      null
    } else {
      o.optString("discountPolicy").trim().takeIf { it.isNotEmpty() }
    }
    val taxCalcMode = if (o.isNull("taxCalculationMode")) {
      null
    } else {
      o.optString("taxCalculationMode").trim().takeIf { it.isNotEmpty() }
    }
    AuthoritativeFinancialConfig(
      businessId = businessId,
      currencyCode = currencyCode,
      currencySymbol = currencySymbol,
      currencyFractionDigits = fractionDigits,
      taxPolicy = taxPolicy,
      discountPolicy = discountPolicy,
      roundingMode = roundingMode,
      taxMode = taxMode,
      taxRateBasisPoints = taxRateBps,
      taxCalculationMode = taxCalcMode,
      financialConfigComplete = o.optBoolean("financialConfigComplete", false),
      updatedAtEpochMs = o.optLong("updatedAtEpochMs", 0L).coerceAtLeast(0L),
    )
  }.getOrNull()

  companion object {
    const val PREFS_NAME = "kj_financial_config_prefs"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "kj_financial_config_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
  }
}
