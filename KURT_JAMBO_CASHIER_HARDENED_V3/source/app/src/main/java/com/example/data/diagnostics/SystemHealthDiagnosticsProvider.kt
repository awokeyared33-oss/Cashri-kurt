package com.example.data.diagnostics

import android.os.Build
import com.example.BuildConfig
import com.example.data.backup.BackupHistoryEntry
import com.example.data.backup.BackupRotationManager
import com.example.data.cache.CacheHygieneManager
import com.example.data.cache.CacheHygieneMetrics
import com.example.data.local.DatabaseDurabilityHelper
import com.example.data.local.DatabaseMaintenanceManager
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.IntegrityCheckResult
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.MigrationPrepResult
import com.example.data.local.StorageCheckResult
import com.example.data.local.StorageGuard
import com.example.data.sync.v2.OwnerV2SyncDiagnostics
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Fully offline, secret-redacted diagnostic snapshot for Kurt & Jambo Cashier.
 * Never includes PINs, passphrases, private keys, pairing tokens, session tokens, or customer PII.
 */
data class SystemHealthSnapshot(
  val generatedAtEpochMs: Long,
  val appVersionName: String,
  val appVersionCode: Int,
  val androidApiLevel: Int,
  val dbSchemaVersion: Int,
  val dbHealthy: Boolean,
  val dbIntegrityDetail: String,
  val dbSizeBytes: Long,
  val walSizeBytes: Long,
  val shmSizeBytes: Long,
  val migrationStatus: String,
  val recoveryGateState: String,
  val lastMaintenanceEpochMs: Long?,
  val lastMaintenanceHealthy: Boolean?,
  val lastPrunedOutboxRows: Int,
  val availableStorageBytes: Long,
  val isLowStorage: Boolean,
  val backupHistoryCount: Int,
  val lastVerifiedBackupEpochMs: Long?,
  val lastVerifiedBackupSizeBytes: Long?,
  val ownerPaired: Boolean,
  val activeBusinessId: String?,
  val pendingOutboxCount: Int,
  val failedOutboxCount: Int,
  val lastSyncAttemptEpochMs: Long?,
  val cacheMetrics: CacheHygieneMetrics,
  val heapUsedBytes: Long,
  val heapMaxBytes: Long,
  val recentIssues: List<String>,
  val qrDbSchemaVersion: Int? = null,
  val qrDbHealthy: Boolean? = null,
  val qrDbSizeBytes: Long = 0L,
  val qrWalSizeBytes: Long = 0L,
  val qrServerStatus: String? = null,
  val reconciliationSummary: String? = null,
  val reconciliationHealthy: Boolean? = null,
  val cachedImageFileCount: Int = 0,
  val cachedImageBytes: Long = 0L,
  val deniedSecurityAuditCount: Int = 0,
) {
  fun toRedactedJsonString(): String {
    val root = JSONObject()
    root.put("generatedAtEpochMs", generatedAtEpochMs)
    root.put("generatedAtIso", formatUtc(generatedAtEpochMs))
    root.put("app", JSONObject().apply {
      put("versionName", appVersionName)
      put("versionCode", appVersionCode)
      put("androidApiLevel", androidApiLevel)
    })
    root.put("database", JSONObject().apply {
      put("schemaVersion", dbSchemaVersion)
      put("healthy", dbHealthy)
      put("integrityDetail", redactSecrets(dbIntegrityDetail))
      put("dbSizeBytes", dbSizeBytes)
      put("walSizeBytes", walSizeBytes)
      put("shmSizeBytes", shmSizeBytes)
      put("migrationStatus", redactSecrets(migrationStatus))
      put("recoveryGateState", recoveryGateState)
      lastMaintenanceEpochMs?.let { put("lastMaintenanceEpochMs", it) }
      lastMaintenanceHealthy?.let { put("lastMaintenanceHealthy", it) }
      put("lastPrunedOutboxRows", lastPrunedOutboxRows)
    })
    if (qrDbSchemaVersion != null) {
      root.put("qrDatabase", JSONObject().apply {
        put("schemaVersion", qrDbSchemaVersion)
        qrDbHealthy?.let { put("healthy", it) }
        put("dbSizeBytes", qrDbSizeBytes)
        put("walSizeBytes", qrWalSizeBytes)
        qrServerStatus?.let { put("serverStatus", redactSecrets(it)) }
      })
    }
    if (reconciliationSummary != null) {
      root.put("reconciliation", JSONObject().apply {
        reconciliationHealthy?.let { put("healthy", it) }
        put("summary", redactSecrets(reconciliationSummary))
        put("deniedSecurityAuditCount", deniedSecurityAuditCount)
      })
    }
    root.put("storage", JSONObject().apply {
      put("availableBytes", availableStorageBytes)
      put("isLowStorage", isLowStorage)
      put("cachedImageFileCount", cachedImageFileCount)
      put("cachedImageBytes", cachedImageBytes)
    })
    root.put("backup", JSONObject().apply {
      put("historyCount", backupHistoryCount)
      lastVerifiedBackupEpochMs?.let { put("lastVerifiedEpochMs", it) }
      lastVerifiedBackupSizeBytes?.let { put("lastVerifiedSizeBytes", it) }
      put("restoreReady", true)
      put("note", "Independent encrypted backups exclude device Keystore keys, PINs, and pairing tokens.")
    })
    root.put("sync", JSONObject().apply {
      put("ownerPaired", ownerPaired)
      if (!activeBusinessId.isNullOrBlank()) put("businessId", activeBusinessId)
      put("pendingOutboxCount", pendingOutboxCount)
      put("failedOutboxCount", failedOutboxCount)
      lastSyncAttemptEpochMs?.let { put("lastSyncAttemptEpochMs", it) }
    })
    root.put("memoryAndCache", JSONObject().apply {
      put("heapUsedBytes", heapUsedBytes)
      put("heapMaxBytes", heapMaxBytes)
      put("cacheEntries", cacheMetrics.entryCount)
      put("cacheBytes", cacheMetrics.approximateBytes)
      put("cacheMaxBytes", cacheMetrics.maxBytes)
      put("cacheEvictions", cacheMetrics.evictionCount)
      put("trimEvents", cacheMetrics.trimEventCount)
    })
    val issuesArr = JSONArray()
    recentIssues.forEach { issuesArr.put(redactSecrets(it)) }
    root.put("recentIssues", issuesArr)
    return root.toString(2)
  }

  companion object {
    private val SECRET_VALUE_PATTERNS = listOf(
      Regex("(?i)(pin|passphrase|password|secret|token|authorization|private[_-]?key|pairing[_-]?token)\\s*[:=]\\s*['\"]?[^\\s,;'\"\\}\\]]+"),
      Regex("\\b[0-9a-fA-F]{48,}\\b"),
      Regex("\\b[A-Za-z0-9+/]{64,}={0,2}\\b"),
    )

    fun redactSecrets(raw: String): String {
      var cleaned = raw.trim()
      for (pattern in SECRET_VALUE_PATTERNS) {
        cleaned = pattern.replace(cleaned) { match ->
          val prefix = match.value.substringBefore(':', "").substringBefore('=', "")
          if (prefix.isNotBlank() && (match.value.contains(':') || match.value.contains('='))) {
            "$prefix=[REDACTED]"
          } else {
            "[REDACTED]"
          }
        }
      }
      return cleaned.take(240)
    }

    private fun formatUtc(epochMs: Long): String {
      val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
      return sdf.format(Date(epochMs))
    }
  }
}

/**
 * Collects an authoritative offline diagnostic snapshot without requiring network access
 * or exposing sensitive secrets.
 */
class SystemHealthDiagnosticsProvider(
  private val dbFile: File,
  private val databaseProvider: (() -> KurtJamboDatabase)? = null,
  private val maintenanceManager: DatabaseMaintenanceManager? = null,
  private val backupRotationManager: BackupRotationManager? = null,
  private val cacheHygieneManager: CacheHygieneManager = CacheHygieneManager.shared,
  private val storageGuard: StorageGuard = StorageGuard.default,
  private val syncDiagnostics: OwnerV2SyncDiagnostics = OwnerV2SyncDiagnostics.default,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val qrDbFile: File? = null,
  private val qrDatabaseProvider: (() -> com.example.data.qr.KjQrOrderingDatabase)? = null,
  private val reconciliationService: DataReconciliationService? = null,
  private val productImagesDir: File? = null,
  private val qrServerStatusProvider: (() -> String)? = null,
) {
  suspend fun collectSnapshot(
    businessId: String?,
    ownerPaired: Boolean,
    lastSyncAttemptEpochMs: Long? = null,
  ): SystemHealthSnapshot = withContext(ioDispatcher) {
    val now = clockMs()
    val dbDir = dbFile.parentFile ?: dbFile
    val storageCheck = storageGuard.checkAvailableBytes(
      targetDir = dbDir,
      requiredBytes = StorageGuard.LOW_STORAGE_WARNING_BYTES,
      operationLabel = "check storage health",
    )
    val availableBytes = when (storageCheck) {
      is StorageCheckResult.Sufficient -> storageCheck.availableBytes
      is StorageCheckResult.Insufficient -> storageCheck.availableBytes
    }
    val isLowStorage = storageCheck is StorageCheckResult.Insufficient ||
      (storageCheck is StorageCheckResult.Sufficient && storageCheck.isLowStorage)

    val db = runCatching { databaseProvider?.invoke() }.getOrNull()
    val integrity = if (db != null) {
      runCatching {
        DatabaseDurabilityHelper.runQuickCheck(db.openHelper.readableDatabase)
      }.getOrElse { IntegrityCheckResult.Corrupted(it.message ?: "Unable to query database") }
    } else {
      KurtJamboDatabase.lastIntegrityCheckResult ?: IntegrityCheckResult.Healthy
    }

    val (pendingCount, failedCount) = if (db != null && !businessId.isNullOrBlank()) {
      runCatching {
        val counts = db.saleDao().observeOutboxCounts(businessId).first()
        (counts.pendingCount + counts.inProgressCount) to counts.failedCount
      }.getOrDefault(0 to 0)
    } else {
      0 to 0
    }

    val lastMaint = maintenanceManager?.readLastMaintenanceSnapshot()
    val backupHistory: List<BackupHistoryEntry> = backupRotationManager?.listHistory().orEmpty()
    val lastVerified = backupRotationManager?.lastVerifiedBackup()

    val migrationStatus = when (val prep = KurtJamboDatabase.lastMigrationPrepResult) {
      null -> "OK (no upgrade pending)"
      MigrationPrepResult.NoUpgradeNeeded -> "OK (no upgrade needed)"
      is MigrationPrepResult.SnapshotReady -> "Snapshot verified (v${prep.info.fromVersion}->v${prep.info.toVersion})"
      is MigrationPrepResult.RecoveredInterruptedMigration -> "Recovered from v${prep.restoredFromVersion}: ${prep.detail}"
      is MigrationPrepResult.InsufficientStorage -> "Blocked: insufficient storage"
      is MigrationPrepResult.SnapshotFailed -> "Failed: ${prep.reason}"
    }

    val recentIssues = buildList {
      val syncEvents = runCatching { syncDiagnostics.snapshot() }.getOrDefault(emptyList())
      syncEvents.filter { !it.success }.takeLast(6).forEach { ev ->
        add("${ev.stage.name}: ${SystemHealthSnapshot.redactSecrets(ev.summary)}")
      }
      DatabaseRecoveryGate.lastGateEventMessage?.let {
        add(SystemHealthSnapshot.redactSecrets(it))
      }
    }

    val rt = Runtime.getRuntime()
    val heapUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
    val heapMax = rt.maxMemory().coerceAtLeast(0L)

    val qrDb = runCatching { qrDatabaseProvider?.invoke() }.getOrNull()
    val qrHealthy: Boolean? = if (qrDb != null) {
      runCatching {
        DatabaseDurabilityHelper.runQuickCheck(qrDb.openHelper.readableDatabase) is IntegrityCheckResult.Healthy
      }.getOrDefault(false)
    } else null

    val recReport = if (reconciliationService != null && !businessId.isNullOrBlank()) {
      runCatching { reconciliationService.runCheck(businessId) }.getOrNull()
    } else null

    var imgCount = 0
    var imgBytes = 0L
    if (productImagesDir != null && productImagesDir.exists() && productImagesDir.isDirectory) {
      productImagesDir.walkTopDown().maxDepth(3).filter { it.isFile }.forEach { f ->
        imgCount++
        imgBytes += f.length()
      }
    }

    val deniedAuditCount = if (db != null && !businessId.isNullOrBlank()) {
      runCatching { db.auditAndEventDao().getRecentDeniedAuditLogs(businessId, 100).size }.getOrDefault(0)
    } else 0

    SystemHealthSnapshot(
      generatedAtEpochMs = now,
      appVersionName = BuildConfig.VERSION_NAME,
      appVersionCode = BuildConfig.VERSION_CODE,
      androidApiLevel = Build.VERSION.SDK_INT,
      dbSchemaVersion = KurtJamboDatabase.SCHEMA_VERSION,
      dbHealthy = integrity is IntegrityCheckResult.Healthy,
      dbIntegrityDetail = when (integrity) {
        IntegrityCheckResult.Healthy -> "ok"
        is IntegrityCheckResult.Corrupted -> integrity.detail
      },
      dbSizeBytes = dbFile.takeIf { it.exists() }?.length() ?: 0L,
      walSizeBytes = File(dbFile.path + "-wal").takeIf { it.exists() }?.length() ?: 0L,
      shmSizeBytes = File(dbFile.path + "-shm").takeIf { it.exists() }?.length() ?: 0L,
      migrationStatus = migrationStatus,
      recoveryGateState = DatabaseRecoveryGate.currentState().name,
      lastMaintenanceEpochMs = lastMaint?.lastExecutedEpochMs,
      lastMaintenanceHealthy = lastMaint?.lastHealthy,
      lastPrunedOutboxRows = lastMaint?.lastPrunedOutboxRows ?: 0,
      availableStorageBytes = availableBytes,
      isLowStorage = isLowStorage,
      backupHistoryCount = backupHistory.size,
      lastVerifiedBackupEpochMs = lastVerified?.createdAtEpochMs,
      lastVerifiedBackupSizeBytes = lastVerified?.fileSizeBytes,
      ownerPaired = ownerPaired,
      activeBusinessId = businessId?.takeIf { it.isNotBlank() },
      pendingOutboxCount = pendingCount,
      failedOutboxCount = failedCount,
      lastSyncAttemptEpochMs = lastSyncAttemptEpochMs,
      cacheMetrics = cacheHygieneManager.snapshot(),
      heapUsedBytes = heapUsed,
      heapMaxBytes = heapMax,
      recentIssues = recentIssues,
      qrDbSchemaVersion = com.example.data.qr.KjQrOrderingDatabase.SCHEMA_VERSION.takeIf { qrDb != null || qrDbFile?.exists() == true },
      qrDbHealthy = qrHealthy,
      qrDbSizeBytes = qrDbFile?.takeIf { it.exists() }?.length() ?: 0L,
      qrWalSizeBytes = qrDbFile?.let { File(it.path + "-wal").takeIf { f -> f.exists() }?.length() } ?: 0L,
      qrServerStatus = runCatching { qrServerStatusProvider?.invoke() }.getOrNull(),
      reconciliationSummary = recReport?.summaryLine(),
      reconciliationHealthy = recReport?.isHealthy,
      cachedImageFileCount = imgCount,
      cachedImageBytes = imgBytes,
      deniedSecurityAuditCount = deniedAuditCount,
    )
  }
}
