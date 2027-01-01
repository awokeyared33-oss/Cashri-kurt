package com.example.data.backup

import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxMode
import com.example.domain.finance.TaxPolicy
import org.json.JSONObject

/**
 * Versioned metadata stored inside the encrypted portable backup envelope.
 *
 * Security invariants:
 * - Contains ZERO Keystore private keys, pairing secrets, session tokens, cashier PINs, or passphrases.
 * - Cross-device restores preserve all finalized sales, payments, catalog, shifts, and business
 *   settings, and explicitly flag that Owner LAN pairing must be re-established safely.
 */
data class PortableBackupManifest(
  val formatVersion: Int,
  val appVersionName: String,
  val appVersionCode: Int,
  val dbSchemaVersion: Int,
  val createdAtEpochMs: Long,
  val businessId: String?,
  val dbSizeBytes: Long,
  val dbSha256: String,
  val rowCounts: Map<String, Long>,
  val financialConfig: ExportedFinancialConfig? = null,
  val nonSecretSettings: Map<String, String> = emptyMap(),
  val requiresOwnerRepairOnNewDevice: Boolean = true,
  val note: String = DEFAULT_PORTABLE_NOTE,
) {
  fun toJsonString(): String {
    val root = JSONObject()
    root.put("formatVersion", formatVersion)
    root.put("appVersionName", appVersionName)
    root.put("appVersionCode", appVersionCode)
    root.put("dbSchemaVersion", dbSchemaVersion)
    root.put("createdAtEpochMs", createdAtEpochMs)
    if (!businessId.isNullOrBlank()) root.put("businessId", businessId)
    root.put("dbSizeBytes", dbSizeBytes)
    root.put("dbSha256", dbSha256)
    val countsObj = JSONObject()
    rowCounts.forEach { (k, v) -> countsObj.put(k, v) }
    root.put("rowCounts", countsObj)
    financialConfig?.let { fc -> root.put("financialConfig", fc.toJsonObject()) }
    val settingsObj = JSONObject()
    nonSecretSettings.forEach { (k, v) ->
      if (!isForbiddenSecretKey(k)) {
        settingsObj.put(k, v)
      }
    }
    root.put("nonSecretSettings", settingsObj)
    root.put("requiresOwnerRepairOnNewDevice", requiresOwnerRepairOnNewDevice)
    root.put("note", note)
    return root.toString()
  }

  companion object {
    const val LEGACY_FORMAT_VERSION_V1 = 1
    const val CHUNKED_AEAD_FORMAT_VERSION_V2 = 2
    const val MULTIDB_ZIP_FORMAT_VERSION_V3 = 3
    const val CURRENT_FORMAT_VERSION = CHUNKED_AEAD_FORMAT_VERSION_V2
    const val DEFAULT_PORTABLE_NOTE =
      "Independent Kurt & Jambo Cashier encrypted backup. Device Keystore keys, PINs, and Owner pairing tokens are excluded; re-pair with Owner on a new device."

    private val FORBIDDEN_KEY_FRAGMENTS = listOf(
      "pin",
      "password",
      "passphrase",
      "secret",
      "token",
      "private",
      "keystore",
      "session",
      "pairing",
      "auth",
    )

    fun isForbiddenSecretKey(key: String): Boolean {
      val lower = key.lowercase()
      return FORBIDDEN_KEY_FRAGMENTS.any { lower.contains(it) }
    }

    fun fromJsonString(json: String): PortableBackupManifest {
      val root = JSONObject(json)
      val formatVersion = root.getInt("formatVersion")
      val appVersionName = root.optString("appVersionName", "")
      val appVersionCode = root.optInt("appVersionCode", 0)
      val dbSchemaVersion = root.getInt("dbSchemaVersion")
      val createdAtEpochMs = root.getLong("createdAtEpochMs")
      val businessId = root.optString("businessId", "").takeIf { it.isNotBlank() }
      val dbSizeBytes = root.getLong("dbSizeBytes")
      val dbSha256 = root.getString("dbSha256")
      require(dbSizeBytes > 0L) { "Invalid backup database size." }
      require(dbSha256.length == 64) { "Invalid backup database checksum." }

      val counts = LinkedHashMap<String, Long>()
      val countsObj = root.optJSONObject("rowCounts")
      if (countsObj != null) {
        val keys = countsObj.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          counts[k] = countsObj.getLong(k)
        }
      }

      val finConfig = root.optJSONObject("financialConfig")?.let {
        ExportedFinancialConfig.fromJsonObject(it)
      }

      val settings = LinkedHashMap<String, String>()
      val settingsObj = root.optJSONObject("nonSecretSettings")
      if (settingsObj != null) {
        val keys = settingsObj.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          if (!isForbiddenSecretKey(k)) {
            settings[k] = settingsObj.optString(k, "")
          }
        }
      }

      return PortableBackupManifest(
        formatVersion = formatVersion,
        appVersionName = appVersionName,
        appVersionCode = appVersionCode,
        dbSchemaVersion = dbSchemaVersion,
        createdAtEpochMs = createdAtEpochMs,
        businessId = businessId,
        dbSizeBytes = dbSizeBytes,
        dbSha256 = dbSha256,
        rowCounts = counts,
        financialConfig = finConfig,
        nonSecretSettings = settings,
        requiresOwnerRepairOnNewDevice = root.optBoolean("requiresOwnerRepairOnNewDevice", true),
        note = root.optString("note", DEFAULT_PORTABLE_NOTE),
      )
    }
  }
}

/**
 * Portable, non-secret business financial configuration exported with the database.
 */
data class ExportedFinancialConfig(
  val businessId: String,
  val currencyCode: String,
  val currencySymbol: String,
  val currencyFractionDigits: Int,
  val taxPolicy: String,
  val discountPolicy: String? = null,
  val roundingMode: String,
  val taxMode: String? = null,
  val taxRateBasisPoints: Int? = null,
  val taxCalculationMode: String? = null,
  val financialConfigComplete: Boolean = false,
  val updatedAtEpochMs: Long = 0L,
) {
  fun toJsonObject(): JSONObject = JSONObject().apply {
    put("businessId", businessId)
    put("currencyCode", currencyCode)
    put("currencySymbol", currencySymbol)
    put("currencyFractionDigits", currencyFractionDigits)
    put("taxPolicy", taxPolicy)
    discountPolicy?.let { put("discountPolicy", it) }
    put("roundingMode", roundingMode)
    taxMode?.let { put("taxMode", it) }
    taxRateBasisPoints?.let { put("taxRateBasisPoints", it) }
    taxCalculationMode?.let { put("taxCalculationMode", it) }
    put("financialConfigComplete", financialConfigComplete)
    put("updatedAtEpochMs", updatedAtEpochMs)
  }

  fun toDomain(): AuthoritativeFinancialConfig = AuthoritativeFinancialConfig(
    businessId = businessId,
    currencyCode = currencyCode,
    currencySymbol = currencySymbol,
    currencyFractionDigits = currencyFractionDigits.coerceIn(0, CurrencyConfig.MAX_FRACTION_DIGITS),
    taxPolicy = TaxPolicy.fromWireOrNull(taxPolicy) ?: TaxPolicy.UNCONFIGURED,
    discountPolicy = discountPolicy,
    roundingMode = FinancialRoundingMode.entries.firstOrNull { it.name == roundingMode }
      ?: FinancialRoundingMode.HALF_UP,
    taxMode = taxMode?.let { raw -> TaxMode.entries.firstOrNull { it.name == raw } },
    taxRateBasisPoints = taxRateBasisPoints,
    taxCalculationMode = taxCalculationMode,
    financialConfigComplete = financialConfigComplete,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  companion object {
    fun fromDomain(config: AuthoritativeFinancialConfig): ExportedFinancialConfig =
      ExportedFinancialConfig(
        businessId = config.businessId,
        currencyCode = config.currencyCode,
        currencySymbol = config.currencySymbol,
        currencyFractionDigits = config.currencyFractionDigits,
        taxPolicy = config.taxPolicy.name,
        discountPolicy = config.discountPolicy,
        roundingMode = config.roundingMode.name,
        taxMode = config.taxMode?.name,
        taxRateBasisPoints = config.taxRateBasisPoints,
        taxCalculationMode = config.taxCalculationMode,
        financialConfigComplete = config.financialConfigComplete,
        updatedAtEpochMs = config.updatedAtEpochMs,
      )

    fun fromJsonObject(obj: JSONObject): ExportedFinancialConfig = ExportedFinancialConfig(
      businessId = obj.getString("businessId"),
      currencyCode = obj.getString("currencyCode"),
      currencySymbol = obj.optString("currencySymbol", obj.getString("currencyCode")),
      currencyFractionDigits = obj.optInt("currencyFractionDigits", 2),
      taxPolicy = obj.optString("taxPolicy", TaxPolicy.UNCONFIGURED.name),
      discountPolicy = obj.optString("discountPolicy", "").takeIf { it.isNotBlank() },
      roundingMode = obj.optString("roundingMode", FinancialRoundingMode.HALF_UP.name),
      taxMode = obj.optString("taxMode", "").takeIf { it.isNotBlank() },
      taxRateBasisPoints = if (obj.has("taxRateBasisPoints") && !obj.isNull("taxRateBasisPoints")) {
        obj.getInt("taxRateBasisPoints")
      } else {
        null
      },
      taxCalculationMode = obj.optString("taxCalculationMode", "").takeIf { it.isNotBlank() },
      financialConfigComplete = obj.optBoolean(
        "financialConfigComplete",
        obj.optBoolean("isCompleteForCheckout", false),
      ),
      updatedAtEpochMs = obj.optLong("updatedAtEpochMs", 0L).coerceAtLeast(0L),
    )
  }
}

/**
 * Unencrypted envelope header prepended to every portable backup file and authenticated via AES-GCM AAD.
 *
 * Binary layout (fixed 58 bytes):
 * - `[0..3]`   Magic ASCII `"KJCB"`
 * - `[4..5]`   Format version (uint16 big-endian)
 * - `[6..9]`   KDF algorithm ID (`1` = PBKDF2WithHmacSHA256)
 * - `[10..13]` KDF iterations (int32 big-endian, validated within safe bounds)
 * - `[14..45]` Random 32-byte salt
 * - `[46..57]` Random 12-byte AES-GCM IV/nonce
 */
data class BackupEnvelopeHeader(
  val formatVersion: Int,
  val kdfId: Int,
  val iterations: Int,
  val salt: ByteArray,
  val iv: ByteArray,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is BackupEnvelopeHeader) return false
    return formatVersion == other.formatVersion &&
      kdfId == other.kdfId &&
      iterations == other.iterations &&
      salt.contentEquals(other.salt) &&
      iv.contentEquals(other.iv)
  }

  override fun hashCode(): Int {
    var result = formatVersion
    result = 31 * result + kdfId
    result = 31 * result + iterations
    result = 31 * result + salt.contentHashCode()
    result = 31 * result + iv.contentHashCode()
    return result
  }

  companion object {
    val MAGIC = byteArrayOf('K'.code.toByte(), 'J'.code.toByte(), 'C'.code.toByte(), 'B'.code.toByte())
    const val KDF_PBKDF2_HMAC_SHA256 = 1
    const val SALT_LENGTH_BYTES = 32
    const val IV_LENGTH_BYTES = 12
    const val HEADER_LENGTH_BYTES = 4 + 2 + 4 + 4 + SALT_LENGTH_BYTES + IV_LENGTH_BYTES // 58 bytes
    const val DEFAULT_ITERATIONS = 120_000
    const val MIN_ITERATIONS = 10_000
    const val MAX_ITERATIONS = 1_000_000
  }
}

/**
 * Typed outcomes for backup export, verification, and restore operations.
 */
sealed class BackupExportResult {
  data class Success(
    val manifest: PortableBackupManifest,
    val totalEncryptedBytes: Long,
  ) : BackupExportResult()

  data class Failed(val userMessage: String) : BackupExportResult()
}

sealed class BackupVerifyResult {
  data class Valid(
    val manifest: PortableBackupManifest,
    val tableRowCounts: Map<String, Long>,
    val schemaUpgradeRequired: Boolean,
  ) : BackupVerifyResult()

  data class Invalid(val userMessage: String) : BackupVerifyResult()
}

sealed class BackupRestoreResult {
  data class Success(
    val manifest: PortableBackupManifest,
    val restoredRowCounts: Map<String, Long>,
    val requiresOwnerRepair: Boolean,
    val schemaMigrated: Boolean,
    val safetySnapshotPath: String?,
  ) : BackupRestoreResult()

  data class Failed(
    val userMessage: String,
    val originalDatabasePreserved: Boolean,
    val liveDatabaseClosed: Boolean = false,
    val recoveryRequired: Boolean = false,
  ) : BackupRestoreResult()
}

/**
 * Persisted local backup history record (never contains passphrases or keys).
 */
data class BackupHistoryEntry(
  val backupId: String,
  val createdAtEpochMs: Long,
  val fileSizeBytes: Long,
  val dbSchemaVersion: Int,
  val businessId: String?,
  val locationLabel: String,
  val isExternalSaf: Boolean,
  val verified: Boolean,
  val localFilePath: String? = null,
)
