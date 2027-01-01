package com.example.data.local

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Snapshot of SQLite storage, WAL, freelist, and maintenance status used by diagnostics and tests.
 */
data class DatabaseMaintenanceReport(
  val executedAtEpochMs: Long,
  val dbSizeBytes: Long,
  val walSizeBytes: Long,
  val shmSizeBytes: Long,
  val pageCount: Long,
  val pageSizeBytes: Long,
  val freelistCount: Long,
  val wastedRatio: Double,
  val checkpointMode: String,
  val checkpointBusy: Int,
  val checkpointLogFrames: Int,
  val checkpointCheckpointedFrames: Int,
  val optimizeExecuted: Boolean,
  val vacuumExecuted: Boolean,
  val vacuumSkippedReason: String? = null,
  val quickCheckHealthy: Boolean,
  val quickCheckDetail: String,
  val prunedSyncedOutboxRows: Int,
  val deletedTempFiles: Int,
  val availableStorageBytes: Long,
  val deferredReason: String? = null,
  val secondaryDbSizeBytes: Long = 0L,
  val secondaryWalSizeBytes: Long = 0L,
  val secondaryDbHealthy: Boolean = true,
  val secondaryQuickCheckDetail: String? = null,
) {
  val wasDeferred: Boolean
    get() = deferredReason != null
}

/**
 * Lightweight, zero-dependency database maintenance manager suitable for multi-year offline POS use.
 *
 * Responsibilities:
 * - Inspect DB, WAL, SHM, page count, and freelist fragmentation.
 * - Run `PRAGMA wal_checkpoint(PASSIVE)` (or `TRUNCATE` during idle maintenance).
 * - Run `PRAGMA optimize` and `PRAGMA quick_check(1)`.
 * - Run conditional `VACUUM` ONLY when freelist fragmentation exceeds threshold, sufficient free
 *   storage exists, and no checkout/sync/recovery operation is active.
 * - Safely prune obsolete, Owner-acknowledged `sync_outbox` metadata older than retention window
 *   while keeping at least [MIN_RETAINED_SYNCED_OUTBOX_ROWS] newest entries and NEVER touching
 *   finalized sales, line items, payments, or any unsynced/failed/rejected/debug rows.
 * - Clean stale `.tmp`/`.staging` files without touching active database or safety snapshots.
 */
class DatabaseMaintenanceManager(
  private val dbFile: File,
  private val writableDatabaseProvider: () -> SupportSQLiteDatabase,
  private val pruneSyncedOutbox: (suspend (cutoffEpochMs: Long, minRetainCount: Int) -> Int)? = null,
  private val tempDirsProvider: () -> List<File> = { emptyList() },
  private val storageGuard: StorageGuard = StorageGuard.default,
  private val recoveryGate: DatabaseRecoveryGate = DatabaseRecoveryGate,
  private val prefs: SharedPreferences? = null,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val secondaryDbFile: File? = null,
  private val secondaryDbProvider: (() -> SupportSQLiteDatabase)? = null,
) {

  /**
   * Executes one full maintenance pass safely guarded by [DatabaseRecoveryGate].
   * Returns a deferred report (with zero destructive side effects) if checkout, sync, or recovery
   * is currently active.
   */
  suspend fun runMaintenancePass(
    allowVacuum: Boolean = true,
    useTruncateCheckpoint: Boolean = false,
    outboxRetentionDays: Int = DEFAULT_OUTBOX_RETENTION_DAYS,
    minRetainSyncedOutboxRows: Int = MIN_RETAINED_SYNCED_OUTBOX_ROWS,
    tempMaxAgeMs: Long = DEFAULT_TEMP_MAX_AGE_MS,
  ): DatabaseMaintenanceReport = withContext(ioDispatcher) {
    val now = clockMs()
    val result = recoveryGate.tryRunMaintenance {
      executeMaintenanceLocked(
        now = now,
        allowVacuum = allowVacuum,
        useTruncateCheckpoint = useTruncateCheckpoint,
        outboxRetentionDays = outboxRetentionDays.coerceAtLeast(MIN_OUTBOX_RETENTION_DAYS),
        minRetainSyncedOutboxRows = minRetainSyncedOutboxRows.coerceAtLeast(100),
        tempMaxAgeMs = tempMaxAgeMs.coerceAtLeast(60_000L),
      )
    }
    if (result != null) {
      persistLastReportSummary(result)
      result
    } else {
      val dbSize = dbFile.takeIf { it.exists() }?.length() ?: 0L
      val walSize = walFile().takeIf { it.exists() }?.length() ?: 0L
      val shmSize = shmFile().takeIf { it.exists() }?.length() ?: 0L
      val freeBytes = readFreeBytes(dbFile.parentFile ?: dbFile)
      DatabaseMaintenanceReport(
        executedAtEpochMs = now,
        dbSizeBytes = dbSize,
        walSizeBytes = walSize,
        shmSizeBytes = shmSize,
        pageCount = 0L,
        pageSizeBytes = 0L,
        freelistCount = 0L,
        wastedRatio = 0.0,
        checkpointMode = "SKIPPED",
        checkpointBusy = -1,
        checkpointLogFrames = 0,
        checkpointCheckpointedFrames = 0,
        optimizeExecuted = false,
        vacuumExecuted = false,
        vacuumSkippedReason = "Deferred (${recoveryGate.currentState().name})",
        quickCheckHealthy = true,
        quickCheckDetail = "Skipped while busy",
        prunedSyncedOutboxRows = 0,
        deletedTempFiles = 0,
        availableStorageBytes = freeBytes,
        deferredReason = "Deferred because ${recoveryGate.currentState().name} is active",
      )
    }
  }

  private suspend fun executeMaintenanceLocked(
    now: Long,
    allowVacuum: Boolean,
    useTruncateCheckpoint: Boolean,
    outboxRetentionDays: Int,
    minRetainSyncedOutboxRows: Int,
    tempMaxAgeMs: Long,
  ): DatabaseMaintenanceReport {
    val dbDir = dbFile.parentFile ?: dbFile
    val freeBytes = readFreeBytes(dbDir)

    val deletedTemps = cleanupStaleTempFiles(now = now, maxAgeMs = tempMaxAgeMs)

    val cutoffMs = now - outboxRetentionDays.toLong() * MS_PER_DAY
    val pruneFn = pruneSyncedOutbox
    val prunedRows = if (pruneFn != null) {
      runCatching { pruneFn.invoke(cutoffMs, minRetainSyncedOutboxRows) }.getOrDefault(0)
    } else {
      0
    }

    val db = writableDatabaseProvider()
    val checkpointMode = if (useTruncateCheckpoint) "TRUNCATE" else "PASSIVE"
    val checkpoint = runWalCheckpoint(db, checkpointMode)

    val optimizeExecuted = runCatching {
      db.execSQL("PRAGMA optimize")
      true
    }.getOrDefault(false)

    val pageCount = queryLongPragma(db, "PRAGMA page_count")
    val pageSizeBytes = queryLongPragma(db, "PRAGMA page_size")
    val freelistCount = queryLongPragma(db, "PRAGMA freelist_count")
    val wastedBytes = freelistCount * pageSizeBytes
    val wastedRatio = if (pageCount > 0L) freelistCount.toDouble() / pageCount.toDouble() else 0.0

    val quickCheck = DatabaseDurabilityHelper.runQuickCheck(db)
    val isHealthy = quickCheck is IntegrityCheckResult.Healthy
    val quickCheckDetail = when (quickCheck) {
      IntegrityCheckResult.Healthy -> "ok"
      is IntegrityCheckResult.Corrupted -> quickCheck.detail
    }

    var vacuumExecuted = false
    var vacuumSkippedReason: String? = null
    val dbSizeBeforeVacuum = dbFile.takeIf { it.exists() }?.length() ?: 0L
    val requiredFreeForVacuum = maxOf(dbSizeBeforeVacuum + VACUUM_SAFETY_MARGIN_BYTES, MIN_FREE_FOR_VACUUM_BYTES)

    if (!allowVacuum) {
      vacuumSkippedReason = "Disabled for this pass"
    } else if (!isHealthy) {
      vacuumSkippedReason = "Skipped because integrity check reported an issue"
    } else if (checkpoint.busy != 0) {
      vacuumSkippedReason = "Skipped because WAL checkpoint was busy"
    } else if (wastedRatio < VACUUM_FREELIST_RATIO_THRESHOLD || wastedBytes < VACUUM_MIN_WASTED_BYTES) {
      vacuumSkippedReason = "Not needed (freelist=${"%.1f".format(wastedRatio * 100.0)}%)"
    } else if (freeBytes in 0L until requiredFreeForVacuum) {
      vacuumSkippedReason = "Skipped due to insufficient free storage"
    } else {
      try {
        db.execSQL("VACUUM")
        vacuumExecuted = true
        // Re-checkpoint after VACUUM if WAL is active
        runWalCheckpoint(db, "PASSIVE")
      } catch (e: Exception) {
        vacuumSkippedReason = "VACUUM failed safely: ${e.javaClass.simpleName}"
      }
    }

    var secDbSize = secondaryDbFile?.takeIf { it.exists() }?.length() ?: 0L
    var secWalSize = secondaryDbFile?.let { File(it.path + "-wal").takeIf { f -> f.exists() }?.length() } ?: 0L
    var secHealthy = true
    var secDetail: String? = null
    val secDb = runCatching { secondaryDbProvider?.invoke() }.getOrNull()
    if (secDb != null) {
      runWalCheckpoint(secDb, checkpointMode)
      runCatching { secDb.execSQL("PRAGMA optimize") }
      val secCheck = DatabaseDurabilityHelper.runQuickCheck(secDb)
      secHealthy = secCheck is IntegrityCheckResult.Healthy
      secDetail = when (secCheck) {
        IntegrityCheckResult.Healthy -> "ok"
        is IntegrityCheckResult.Corrupted -> secCheck.detail
      }
      secDbSize = secondaryDbFile?.takeIf { it.exists() }?.length() ?: secDbSize
      secWalSize = secondaryDbFile?.let { File(it.path + "-wal").takeIf { f -> f.exists() }?.length() } ?: secWalSize
    }

    return DatabaseMaintenanceReport(
      executedAtEpochMs = now,
      dbSizeBytes = dbFile.takeIf { it.exists() }?.length() ?: 0L,
      walSizeBytes = walFile().takeIf { it.exists() }?.length() ?: 0L,
      shmSizeBytes = shmFile().takeIf { it.exists() }?.length() ?: 0L,
      pageCount = pageCount,
      pageSizeBytes = pageSizeBytes,
      freelistCount = freelistCount,
      wastedRatio = wastedRatio,
      checkpointMode = checkpointMode,
      checkpointBusy = checkpoint.busy,
      checkpointLogFrames = checkpoint.logFrames,
      checkpointCheckpointedFrames = checkpoint.checkpointedFrames,
      optimizeExecuted = optimizeExecuted,
      vacuumExecuted = vacuumExecuted,
      vacuumSkippedReason = vacuumSkippedReason,
      quickCheckHealthy = isHealthy,
      quickCheckDetail = quickCheckDetail,
      prunedSyncedOutboxRows = prunedRows,
      deletedTempFiles = deletedTemps,
      availableStorageBytes = readFreeBytes(dbDir),
      deferredReason = null,
      secondaryDbSizeBytes = secDbSize,
      secondaryWalSizeBytes = secWalSize,
      secondaryDbHealthy = secHealthy,
      secondaryQuickCheckDetail = secDetail,
    )
  }

  private fun readFreeBytes(dir: File): Long = when (
    val check = storageGuard.checkAvailableBytes(dir, requiredBytes = 0L, operationLabel = "run database maintenance")
  ) {
    is StorageCheckResult.Sufficient -> check.availableBytes
    is StorageCheckResult.Insufficient -> check.availableBytes
  }

  /**
   * Returns lightweight database size/WAL/last-maintenance snapshot without locking SQLite writes.
   */
  fun readLastMaintenanceSnapshot(): LastMaintenanceSummary? {
    val sp = prefs ?: return null
    val timestamp = sp.getLong(KEY_LAST_MAINTENANCE_MS, 0L)
    if (timestamp <= 0L) return null
    return LastMaintenanceSummary(
      lastExecutedEpochMs = timestamp,
      lastWalSizeBytes = sp.getLong(KEY_LAST_WAL_BYTES, 0L),
      lastDbSizeBytes = sp.getLong(KEY_LAST_DB_BYTES, 0L),
      lastHealthy = sp.getBoolean(KEY_LAST_HEALTHY, true),
      lastPrunedOutboxRows = sp.getInt(KEY_LAST_PRUNED_OUTBOX, 0),
      lastVacuumExecuted = sp.getBoolean(KEY_LAST_VACUUM, false),
    )
  }

  /**
   * True when the database has not completed a maintenance pass within [minIntervalMs]
   * OR when the WAL file has exceeded [WAL_PRESSURE_THRESHOLD_BYTES].
   */
  fun shouldRunMaintenance(minIntervalMs: Long = DEFAULT_MAINTENANCE_INTERVAL_MS): Boolean {
    val walBytes = walFile().takeIf { it.exists() }?.length() ?: 0L
    if (walBytes >= WAL_PRESSURE_THRESHOLD_BYTES) return true
    val last = prefs?.getLong(KEY_LAST_MAINTENANCE_MS, 0L) ?: 0L
    if (last <= 0L) return true
    return (clockMs() - last) >= minIntervalMs
  }

  private fun cleanupStaleTempFiles(now: Long, maxAgeMs: Long): Int {
    val dirs = tempDirsProvider()
    if (dirs.isEmpty()) return 0
    var deleted = 0
    for (dir in dirs) {
      if (!dir.exists() || !dir.isDirectory) continue
      val children = dir.listFiles() ?: continue
      for (file in children) {
        if (!file.isFile) continue
        val name = file.name
        val isTempArtifact = name.endsWith(".tmp") ||
          name.endsWith(".staging") ||
          name.endsWith(".partial")
        if (!isTempArtifact) continue
        // Never touch active safety snapshots, staging files, rollback copies, or recovery markers.
        if (
          name.contains("pre_migration") ||
          name.contains("restore_in_progress") ||
          name.contains("restore_rollback") ||
          name.contains("restore_stage") ||
          name.contains("pre_restore") ||
          name.contains("export_snapshot") ||
          DatabaseRecoveryGate.isProtectedFile(file)
        ) {
          continue
        }
        val ageMs = now - file.lastModified()
        if (ageMs >= maxAgeMs && runCatching { file.delete() }.getOrDefault(false)) {
          deleted++
        }
      }
    }
    return deleted
  }

  private fun runWalCheckpoint(db: SupportSQLiteDatabase, mode: String): WalCheckpointResult {
    return try {
      db.query("PRAGMA wal_checkpoint($mode)").use { cursor ->
        if (cursor.moveToFirst()) {
          WalCheckpointResult(
            busy = cursor.getInt(0),
            logFrames = cursor.getInt(1),
            checkpointedFrames = cursor.getInt(2),
          )
        } else {
          WalCheckpointResult(busy = -1, logFrames = 0, checkpointedFrames = 0)
        }
      }
    } catch (_: Exception) {
      WalCheckpointResult(busy = -1, logFrames = 0, checkpointedFrames = 0)
    }
  }

  private fun queryLongPragma(db: SupportSQLiteDatabase, sql: String): Long {
    return runCatching {
      db.query(sql).use { cursor ->
        if (cursor.moveToFirst()) cursor.getLong(0) else 0L
      }
    }.getOrDefault(0L)
  }

  private fun persistLastReportSummary(report: DatabaseMaintenanceReport) {
    val sp = prefs ?: return
    sp.edit()
      .putLong(KEY_LAST_MAINTENANCE_MS, report.executedAtEpochMs)
      .putLong(KEY_LAST_WAL_BYTES, report.walSizeBytes)
      .putLong(KEY_LAST_DB_BYTES, report.dbSizeBytes)
      .putBoolean(KEY_LAST_HEALTHY, report.quickCheckHealthy)
      .putInt(KEY_LAST_PRUNED_OUTBOX, report.prunedSyncedOutboxRows)
      .putBoolean(KEY_LAST_VACUUM, report.vacuumExecuted)
      .apply()
  }

  private fun walFile(): File = File(dbFile.path + "-wal")
  private fun shmFile(): File = File(dbFile.path + "-shm")

  private data class WalCheckpointResult(
    val busy: Int,
    val logFrames: Int,
    val checkpointedFrames: Int,
  )

  data class LastMaintenanceSummary(
    val lastExecutedEpochMs: Long,
    val lastWalSizeBytes: Long,
    val lastDbSizeBytes: Long,
    val lastHealthy: Boolean,
    val lastPrunedOutboxRows: Int,
    val lastVacuumExecuted: Boolean,
  )

  companion object {
    const val PREFS_NAME = "kj_maintenance_prefs"
    private const val KEY_LAST_MAINTENANCE_MS = "last_maintenance_epoch_ms"
    private const val KEY_LAST_WAL_BYTES = "last_wal_bytes"
    private const val KEY_LAST_DB_BYTES = "last_db_bytes"
    private const val KEY_LAST_HEALTHY = "last_healthy"
    private const val KEY_LAST_PRUNED_OUTBOX = "last_pruned_outbox"
    private const val KEY_LAST_VACUUM = "last_vacuum"

    const val MS_PER_DAY = 24L * 60L * 60L * 1000L
    const val DEFAULT_MAINTENANCE_INTERVAL_MS = MS_PER_DAY
    const val DEFAULT_OUTBOX_RETENTION_DAYS = 90
    const val MIN_OUTBOX_RETENTION_DAYS = 30
    const val MIN_RETAINED_SYNCED_OUTBOX_ROWS = 500
    const val DEFAULT_TEMP_MAX_AGE_MS = 6L * 60L * 60L * 1000L
    const val WAL_PRESSURE_THRESHOLD_BYTES = 16L * 1024L * 1024L
    const val VACUUM_FREELIST_RATIO_THRESHOLD = 0.25
    const val VACUUM_MIN_WASTED_BYTES = 512L * 1024L
    const val VACUUM_SAFETY_MARGIN_BYTES = 16L * 1024L * 1024L
    const val MIN_FREE_FOR_VACUUM_BYTES = 32L * 1024L * 1024L
    const val PERIODIC_JOB_ID = 7401

    /**
     * Schedules an optional idle maintenance job using the platform API 24+ [JobScheduler]
     * (zero WorkManager APK overhead). Never blocks app startup if scheduling is unavailable.
     */
    fun scheduleIdleJobIfSupported(
      context: Context,
      serviceClass: Class<*>,
      intervalMs: Long = DEFAULT_MAINTENANCE_INTERVAL_MS,
    ): Boolean = runCatching {
      val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
        ?: return false
      val component = ComponentName(context, serviceClass)
      val jobInfo = JobInfo.Builder(PERIODIC_JOB_ID, component)
        .setPeriodic(intervalMs.coerceAtLeast(15L * 60L * 1000L))
        .setRequiresDeviceIdle(true)
        .setRequiresCharging(false)
        .build()
      scheduler.schedule(jobInfo) == JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)
  }
}
