package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Metadata recorded alongside a verified pre-migration SQLite safety snapshot.
 */
data class MigrationSnapshotInfo(
  val dbFilePath: String,
  val snapshotFilePath: String,
  val fromVersion: Int,
  val toVersion: Int,
  val sha256Hex: String,
  val sizeBytes: Long,
  val createdAtEpochMs: Long,
)

/**
 * Outcome of preparing a database file before Room executes schema migrations.
 */
sealed class MigrationPrepResult {
  data object NoUpgradeNeeded : MigrationPrepResult()
  data class SnapshotReady(val info: MigrationSnapshotInfo) : MigrationPrepResult()
  data class RecoveredInterruptedMigration(
    val restoredFromVersion: Int,
    val detail: String,
  ) : MigrationPrepResult()
  data class InsufficientStorage(
    val check: StorageCheckResult.Insufficient,
  ) : MigrationPrepResult()
  data class SnapshotFailed(val reason: String) : MigrationPrepResult()
}

/**
 * Outcome of restoring a pre-migration snapshot after a migration or integrity failure.
 */
sealed class MigrationRollbackResult {
  data class RolledBack(val info: MigrationSnapshotInfo) : MigrationRollbackResult()
  data class Failed(val reason: String) : MigrationRollbackResult()
}

/**
 * Outcome of running a protected migration + post-migration integrity check.
 */
sealed class ProtectedMigrationOutcome {
  data object Succeeded : ProtectedMigrationOutcome()
  data class SucceededAfterRecovery(val detail: String) : ProtectedMigrationOutcome()
  data class RolledBack(val cause: String, val snapshot: MigrationSnapshotInfo) : ProtectedMigrationOutcome()
  data class Blocked(val reason: String) : ProtectedMigrationOutcome()
}

/**
 * Non-destructive, checksum-verified pre-migration snapshot & rollback guard for SQLite/Room.
 *
 * Safety invariants:
 * - Never modifies historical Room migrations (`MIGRATION_1_2`..`MIGRATION_5_6`).
 * - Checks free storage via [StorageGuard] (`StatFs`) before creating a safety snapshot.
 * - Checkpoints WAL contents into the main `.db` file and closes the handle before copying.
 * - Verifies snapshot file size, SHA-256 digest, and `PRAGMA quick_check(1)` before upgrading.
 * - Keeps the snapshot and in-progress marker until post-migration integrity check passes.
 * - On failure or detected interrupted migration, closes connections and atomically restores
 *   the verified pre-migration database without silently deleting or resetting business data.
 */
class DatabaseMigrationGuard(
  private val storageGuard: StorageGuard = StorageGuard.default,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

  fun snapshotDirFor(dbFile: File): File = dbFile.parentFile ?: File(".")

  fun markerFileFor(dbFile: File): File =
    File(snapshotDirFor(dbFile), "${dbFile.name}$MARKER_SUFFIX")

  fun snapshotFileFor(dbFile: File, fromVersion: Int): File =
    File(snapshotDirFor(dbFile), "${dbFile.name}.pre_migration_v$fromVersion$SNAPSHOT_SUFFIX")

  /**
   * Inspects [dbFile] before Room opens it:
   * - Fresh install (no file) → [MigrationPrepResult.NoUpgradeNeeded].
   * - Interrupted previous migration marker present → verifies live DB; restores snapshot if damaged.
   * - Existing DB with `user_version < targetVersion` → checks storage, checkpoints WAL,
   *   creates & verifies SHA-256 + `quick_check(1)` safety snapshot, writes marker file.
   */
  fun prepareBeforeMigration(
    dbFile: File,
    targetVersion: Int,
  ): MigrationPrepResult {
    if (!dbFile.exists() || dbFile.length() == 0L) {
      return MigrationPrepResult.NoUpgradeNeeded
    }

    val markerFile = markerFileFor(dbFile)
    if (markerFile.exists()) {
      val existingMarker = readMarker(markerFile)
      if (existingMarker != null) {
        val recovered = handleInterruptedMigrationMarker(dbFile, targetVersion, existingMarker, markerFile)
        if (recovered != null) return recovered
      } else {
        // Corrupt marker: never delete snapshot blindly; leave intact and proceed to inspect live DB.
        runCatching { markerFile.delete() }
      }
    }

    val currentVersion = readUserVersionSafely(dbFile)
      ?: return MigrationPrepResult.SnapshotFailed(
        "Unable to inspect existing database version before upgrade. Original file preserved.",
      )

    if (currentVersion <= 0 || currentVersion >= targetVersion) {
      return MigrationPrepResult.NoUpgradeNeeded
    }

    val walFile = File("${dbFile.absolutePath}-wal")
    val storageCheck = storageGuard.checkForMigrationSnapshot(
      targetDir = snapshotDirFor(dbFile),
      dbFileBytes = dbFile.length(),
      walFileBytes = if (walFile.exists()) walFile.length() else 0L,
    )
    if (storageCheck is StorageCheckResult.Insufficient) {
      return MigrationPrepResult.InsufficientStorage(storageCheck)
    }

    // Safely checkpoint WAL frames into the main DB file before snapshotting.
    val checkpointError = checkpointDatabaseBeforeSnapshot(dbFile)
    if (checkpointError != null) {
      return MigrationPrepResult.SnapshotFailed(checkpointError)
    }

    val targetSnapshot = snapshotFileFor(dbFile, currentVersion)
    val tempSnapshot = File(snapshotDirFor(dbFile), "${targetSnapshot.name}.tmp")
    return try {
      runCatching { tempSnapshot.delete() }
      copyFileSync(dbFile, tempSnapshot)

      // Verify copied snapshot length & SQLite integrity before promoting it.
      if (tempSnapshot.length() != dbFile.length()) {
        runCatching { tempSnapshot.delete() }
        return MigrationPrepResult.SnapshotFailed(
          "Pre-migration snapshot size mismatch (${tempSnapshot.length()} != ${dbFile.length()}).",
        )
      }
      val snapshotCheck = verifySqliteFileIntegrity(tempSnapshot)
      if (snapshotCheck is IntegrityCheckResult.Corrupted) {
        runCatching { tempSnapshot.delete() }
        return MigrationPrepResult.SnapshotFailed(
          "Pre-migration snapshot failed integrity check: ${snapshotCheck.detail}",
        )
      }

      val digest = computeSha256Hex(tempSnapshot)
      runCatching { targetSnapshot.delete() }
      if (!tempSnapshot.renameTo(targetSnapshot)) {
        copyFileSync(tempSnapshot, targetSnapshot)
        runCatching { tempSnapshot.delete() }
      }

      val info = MigrationSnapshotInfo(
        dbFilePath = dbFile.absolutePath,
        snapshotFilePath = targetSnapshot.absolutePath,
        fromVersion = currentVersion,
        toVersion = targetVersion,
        sha256Hex = digest,
        sizeBytes = targetSnapshot.length(),
        createdAtEpochMs = clockMs(),
      )
      writeMarker(markerFile, info)
      MigrationPrepResult.SnapshotReady(info)
    } catch (e: Exception) {
      runCatching { tempSnapshot.delete() }
      MigrationPrepResult.SnapshotFailed(
        StorageGuard.toOfflineErrorMessage(
          e,
          "Failed to create pre-migration database safety snapshot.",
        ),
      )
    }
  }

  /**
   * Marks a migration as verified and removes the marker and temporary snapshot only AFTER
   * the migrated database passes integrity verification.
   */
  fun markMigrationVerified(
    dbFile: File,
    info: MigrationSnapshotInfo,
  ) {
    runCatching { markerFileFor(dbFile).delete() }
    runCatching { File(info.snapshotFilePath).delete() }
  }

  /**
   * Restores the verified pre-migration snapshot back over [dbFile].
   * Callers MUST ensure no Room or SQLiteDatabase connection is open on [dbFile].
   */
  fun rollbackToSnapshot(
    dbFile: File,
    info: MigrationSnapshotInfo,
  ): MigrationRollbackResult {
    val snapshotFile = File(info.snapshotFilePath)
    if (!snapshotFile.exists()) {
      return MigrationRollbackResult.Failed("Pre-migration snapshot file is missing.")
    }
    if (snapshotFile.length() != info.sizeBytes) {
      return MigrationRollbackResult.Failed("Pre-migration snapshot size changed unexpectedly.")
    }
    val actualHash = runCatching { computeSha256Hex(snapshotFile) }.getOrNull()
      ?: return MigrationRollbackResult.Failed("Unable to verify pre-migration snapshot checksum.")
    if (!actualHash.equals(info.sha256Hex, ignoreCase = true)) {
      return MigrationRollbackResult.Failed("Pre-migration snapshot checksum mismatch.")
    }

    val restoreTemp = File(snapshotDirFor(dbFile), "${dbFile.name}.restore.tmp")
    return try {
      runCatching { restoreTemp.delete() }
      copyFileSync(snapshotFile, restoreTemp)

      val tempCheck = verifySqliteFileIntegrity(restoreTemp)
      if (tempCheck is IntegrityCheckResult.Corrupted) {
        runCatching { restoreTemp.delete() }
        return MigrationRollbackResult.Failed(
          "Restored snapshot failed integrity check: ${tempCheck.detail}",
        )
      }

      // Remove stale WAL/SHM/journal sidecars from the failed migration before replacing main DB.
      deleteSidecarFiles(dbFile)
      if (dbFile.exists()) {
        dbFile.delete()
      }
      if (!restoreTemp.renameTo(dbFile)) {
        copyFileSync(restoreTemp, dbFile)
        runCatching { restoreTemp.delete() }
      }

      val restoredHash = computeSha256Hex(dbFile)
      if (!restoredHash.equals(info.sha256Hex, ignoreCase = true)) {
        return MigrationRollbackResult.Failed("Restored database checksum mismatch after copy.")
      }

      runCatching { markerFileFor(dbFile).delete() }
      MigrationRollbackResult.RolledBack(info)
    } catch (e: Exception) {
      runCatching { restoreTemp.delete() }
      MigrationRollbackResult.Failed(e.message ?: "Failed to restore pre-migration database.")
    }
  }

  /**
   * Executes a full guarded migration lifecycle given an [openAndMigrate] lambda that opens,
   * migrates, runs `PRAGMA quick_check(1)`, and returns an [IntegrityCheckResult].
   * [closeOpenConnections] is guaranteed to run before any rollback file replacement.
   */
  fun executeProtectedMigration(
    dbFile: File,
    targetVersion: Int,
    openAndMigrate: () -> IntegrityCheckResult,
    closeOpenConnections: () -> Unit,
  ): ProtectedMigrationOutcome {
    val prep = prepareBeforeMigration(dbFile, targetVersion)
    val snapshot = when (prep) {
      is MigrationPrepResult.NoUpgradeNeeded -> return runWithoutSnapshot(openAndMigrate)
      is MigrationPrepResult.RecoveredInterruptedMigration -> {
        val verify = runCatching { openAndMigrate() }
        return if (verify.getOrNull() is IntegrityCheckResult.Healthy) {
          ProtectedMigrationOutcome.SucceededAfterRecovery(prep.detail)
        } else {
          ProtectedMigrationOutcome.Blocked(
            verify.exceptionOrNull()?.message
              ?: (verify.getOrNull() as? IntegrityCheckResult.Corrupted)?.detail
              ?: "Database verification failed after recovering interrupted migration.",
          )
        }
      }
      is MigrationPrepResult.InsufficientStorage ->
        return ProtectedMigrationOutcome.Blocked(prep.check.userMessage)
      is MigrationPrepResult.SnapshotFailed ->
        return ProtectedMigrationOutcome.Blocked(prep.reason)
      is MigrationPrepResult.SnapshotReady -> prep.info
    }

    val failureReason = try {
      when (val check = openAndMigrate()) {
        IntegrityCheckResult.Healthy -> {
          markMigrationVerified(dbFile, snapshot)
          return ProtectedMigrationOutcome.Succeeded
        }
        is IntegrityCheckResult.Corrupted ->
          "Post-migration integrity check failed: ${check.detail}"
      }
    } catch (t: Throwable) {
      t.message ?: t.javaClass.simpleName
    }

    runCatching { closeOpenConnections() }
    return when (val rollback = rollbackToSnapshot(dbFile, snapshot)) {
      is MigrationRollbackResult.RolledBack ->
        ProtectedMigrationOutcome.RolledBack(failureReason, rollback.info)
      is MigrationRollbackResult.Failed ->
        ProtectedMigrationOutcome.Blocked(
          "Migration failed ($failureReason) and rollback failed (${rollback.reason}). " +
            "Safety snapshot preserved at ${snapshot.snapshotFilePath}.",
        )
    }
  }

  private fun runWithoutSnapshot(
    openAndMigrate: () -> IntegrityCheckResult,
  ): ProtectedMigrationOutcome = try {
    when (val check = openAndMigrate()) {
      IntegrityCheckResult.Healthy -> ProtectedMigrationOutcome.Succeeded
      is IntegrityCheckResult.Corrupted ->
        ProtectedMigrationOutcome.Blocked("Database integrity check failed: ${check.detail}")
    }
  } catch (t: Throwable) {
    ProtectedMigrationOutcome.Blocked(
      StorageGuard.toOfflineErrorMessage(t, "Unable to open database."),
    )
  }

  private fun handleInterruptedMigrationMarker(
    dbFile: File,
    targetVersion: Int,
    marker: MigrationSnapshotInfo,
    markerFile: File,
  ): MigrationPrepResult? {
    val liveVersion = readUserVersionSafely(dbFile)
    val liveIntegrity = verifySqliteFileIntegrity(dbFile)
    if (liveVersion != null && liveVersion >= targetVersion && liveIntegrity is IntegrityCheckResult.Healthy) {
      // Previous migration actually finished and DB is healthy — just clean up stale marker/snapshot.
      markMigrationVerified(dbFile, marker)
      return null
    }
    // Previous migration was interrupted or left DB corrupted — restore verified snapshot!
    return when (val rollback = rollbackToSnapshot(dbFile, marker)) {
      is MigrationRollbackResult.RolledBack ->
        MigrationPrepResult.RecoveredInterruptedMigration(
          restoredFromVersion = marker.fromVersion,
          detail = "Recovered interrupted migration from verified v${marker.fromVersion} snapshot.",
        )
      is MigrationRollbackResult.Failed -> {
        // Keep marker & snapshot intact for diagnostics/manual recovery; never wipe live DB.
        if (markerFile.exists()) {
          MigrationPrepResult.SnapshotFailed(
            "Previous migration was interrupted and automatic recovery failed: ${rollback.reason}",
          )
        } else {
          null
        }
      }
    }
  }

  private fun readUserVersionSafely(dbFile: File): Int? {
    var db: SQLiteDatabase? = null
    return try {
      db = SQLiteDatabase.openDatabase(
        dbFile.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY,
      )
      db.version
    } catch (_: Exception) {
      null
    } finally {
      runCatching { db?.close() }
    }
  }

  private fun checkpointDatabaseBeforeSnapshot(dbFile: File): String? {
    val walFile = File("${dbFile.absolutePath}-wal")
    if (!walFile.exists() || walFile.length() == 0L) return null
    var db: SQLiteDatabase? = null
    return try {
      db = SQLiteDatabase.openDatabase(
        dbFile.absolutePath,
        null,
        SQLiteDatabase.OPEN_READWRITE,
      )
      val ok = DatabaseDurabilityHelper.checkpointWalTruncate(db)
      if (!ok && walFile.length() > 0L) {
        "Unable to checkpoint WAL file safely before creating migration snapshot."
      } else {
        null
      }
    } catch (e: Exception) {
      "Failed to checkpoint database WAL before migration: ${e.message ?: e.javaClass.simpleName}"
    } finally {
      runCatching { db?.close() }
    }
  }

  fun verifySqliteFileIntegrity(file: File): IntegrityCheckResult {
    var db: SQLiteDatabase? = null
    return try {
      db = SQLiteDatabase.openDatabase(
        file.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY,
      )
      DatabaseDurabilityHelper.runQuickCheck(db)
    } catch (e: Exception) {
      IntegrityCheckResult.Corrupted(e.message ?: e.javaClass.simpleName)
    } finally {
      runCatching { db?.close() }
    }
  }

  private fun deleteSidecarFiles(dbFile: File) {
    runCatching { File("${dbFile.absolutePath}-wal").delete() }
    runCatching { File("${dbFile.absolutePath}-shm").delete() }
    runCatching { File("${dbFile.absolutePath}-journal").delete() }
  }

  private fun copyFileSync(source: File, dest: File) {
    FileInputStream(source).use { input ->
      FileOutputStream(dest).use { output ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
          val read = input.read(buffer)
          if (read <= 0) break
          output.write(buffer, 0, read)
        }
        output.flush()
        runCatching { output.fd.sync() }
      }
    }
  }

  fun computeSha256Hex(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
      val buffer = ByteArray(16 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        md.update(buffer, 0, read)
      }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
  }

  private fun writeMarker(file: File, info: MigrationSnapshotInfo) {
    val json = JSONObject().apply {
      put("dbFilePath", info.dbFilePath)
      put("snapshotFilePath", info.snapshotFilePath)
      put("fromVersion", info.fromVersion)
      put("toVersion", info.toVersion)
      put("sha256Hex", info.sha256Hex)
      put("sizeBytes", info.sizeBytes)
      put("createdAtEpochMs", info.createdAtEpochMs)
    }.toString()
    val tmp = File(file.parentFile ?: File("."), "${file.name}.tmp")
    FileOutputStream(tmp).use { out ->
      out.write(json.toByteArray(Charsets.UTF_8))
      out.flush()
      runCatching { out.fd.sync() }
    }
    runCatching { file.delete() }
    if (!tmp.renameTo(file)) {
      copyFileSync(tmp, file)
      runCatching { tmp.delete() }
    }
  }

  private fun readMarker(file: File): MigrationSnapshotInfo? = runCatching {
    val o = JSONObject(file.readText(Charsets.UTF_8))
    val snapshotPath = o.optString("snapshotFilePath", "").takeIf { it.isNotBlank() } ?: return@runCatching null
    val sha = o.optString("sha256Hex", "").takeIf { it.isNotBlank() } ?: return@runCatching null
    MigrationSnapshotInfo(
      dbFilePath = o.optString("dbFilePath", ""),
      snapshotFilePath = snapshotPath,
      fromVersion = o.optInt("fromVersion", 0),
      toVersion = o.optInt("toVersion", 0),
      sha256Hex = sha,
      sizeBytes = o.optLong("sizeBytes", -1L).takeIf { it >= 0L } ?: return@runCatching null,
      createdAtEpochMs = o.optLong("createdAtEpochMs", 0L),
    )
  }.getOrNull()

  companion object {
    const val MARKER_SUFFIX = ".migration_in_progress"
    const val SNAPSHOT_SUFFIX = ".bak"

    /**
     * Convenience helper for checking the live app database before `Room.databaseBuilder(...).build()`.
     */
    fun prepareAppDatabase(
      context: Context,
      dbName: String = KurtJamboDatabase.DATABASE_NAME,
      targetVersion: Int = KurtJamboDatabase.SCHEMA_VERSION,
      guard: DatabaseMigrationGuard = DatabaseMigrationGuard(),
    ): MigrationPrepResult = guard.prepareBeforeMigration(
      dbFile = context.applicationContext.getDatabasePath(dbName),
      targetVersion = targetVersion,
    )
  }
}
