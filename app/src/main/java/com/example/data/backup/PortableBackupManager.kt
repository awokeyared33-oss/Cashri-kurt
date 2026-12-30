package com.example.data.backup

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.BuildConfig
import com.example.data.local.DatabaseDurabilityHelper
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.IntegrityCheckResult
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.StorageCheckResult
import com.example.data.local.StorageGuard
import com.example.data.security.FinancialConfigStorage
import com.example.domain.finance.AuthoritativeFinancialConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Independent, offline-first encrypted backup export, verification, staged restore,
 * and interrupted-restore recovery manager for Kurt & Jambo Cashier.
 *
 * Guarantees:
 * - Export coordinates through [DatabaseRecoveryGate.runWithExportSnapshotAccess] ONLY during
 *   WAL checkpoint + snapshot copy, releasing the live DB before streaming v2 chunked AEAD
 *   encryption. Active snapshot/staging files are protected from concurrent cleanup.
 * - Restore executes under exclusive drain-aware [DatabaseRecoveryGate.runExclusiveRestore],
 *   checkpoints and verifies WAL completion before copying rollback/safety snapshots,
 *   syncs snapshots and the crash-recovery marker to disk, and never deletes recovery artifacts
 *   when rollback or verification is incomplete.
 */
class PortableBackupManager(
  private val dbFile: File,
  private val stagingDir: File,
  private val storageGuard: StorageGuard = StorageGuard.default,
  private val recoveryGate: DatabaseRecoveryGate = DatabaseRecoveryGate,
  private val rotationManager: BackupRotationManager = BackupRotationManager(),
  private val financialConfigStorage: FinancialConfigStorage? = null,
  private val kdfIterations: Int = BackupEnvelopeHeader.DEFAULT_ITERATIONS,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val appVersionName: String = BuildConfig.VERSION_NAME,
  private val appVersionCode: Int = BuildConfig.VERSION_CODE,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

  /**
   * Creates an encrypted, verified portable **v2 chunked AEAD** backup of the live SQLite database
   * and streams it to [outputStream].
   *
   * Holds [DatabaseRecoveryGate.runWithExportSnapshotAccess] only while checkpointing and copying
   * the consistent snapshot, then releases the database gate before encrypting so checkout is not
   * blocked for the duration of large exports.
   */
  suspend fun exportBackup(
    outputStream: OutputStream,
    passphrase: CharArray,
    businessId: String?,
    locationLabel: String,
    isExternalSaf: Boolean,
    localFilePathForRotation: String? = null,
    nonSecretSettings: Map<String, String> = emptyMap(),
    writableDatabaseProvider: (() -> SupportSQLiteDatabase)? = null,
    onProgress: ((percent: Int, stage: String) -> Unit)? = null,
  ): BackupExportResult = withContext(ioDispatcher) {
    if (passphrase.size < MIN_PASSPHRASE_LENGTH) {
      return@withContext BackupExportResult.Failed(
        "Use a backup passphrase of at least $MIN_PASSPHRASE_LENGTH characters.",
      )
    }
    if (!dbFile.exists()) {
      return@withContext BackupExportResult.Failed("No local database found to back up yet.")
    }

    val walLength = File(dbFile.path + "-wal").takeIf { it.exists() }?.length() ?: 0L
    val estimatedNeeded = maxOf((dbFile.length() + walLength) * 2L + 16L * 1024L * 1024L, 24L * 1024L * 1024L)
    val spaceCheck = checkBytesAvailable(stagingDir, estimatedNeeded)
    if (spaceCheck is StorageCheckResult.Insufficient) {
      return@withContext BackupExportResult.Failed(spaceCheck.userMessage)
    }

    stagingDir.mkdirs()
    val snapshotFile = File(stagingDir, "export_snapshot_${UUID.randomUUID()}.db.tmp")
    recoveryGate.protectFile(snapshotFile)
    try {
      onProgress?.invoke(10, "Preparing consistent database snapshot…")
      val snapshotPrep = recoveryGate.runWithExportSnapshotAccess {
        val db = writableDatabaseProvider?.invoke()
        if (db != null) {
          val cpResult = runWalCheckpointVerified(db, mode = "PASSIVE", maxAttempts = 2)
          if (!cpResult.complete) {
            // Best-effort FULL checkpoint only if passive left frames; still never corrupt live DB.
            runWalCheckpointVerified(db, mode = "FULL", maxAttempts = 2)
          }
        }
        if (!dbFile.exists()) {
          throw BackupFormatException("No local database found to back up.")
        }
        copyFileStreaming(dbFile, snapshotFile)
        val (schemaVersion, rowCounts) = inspectSqliteFile(snapshotFile)
        schemaVersion to rowCounts
      } ?: return@withContext BackupExportResult.Failed(
        "Database is busy with maintenance or recovery. Please try backing up again shortly.",
      )

      // Gate is already released here — checkout/writes proceed freely while encrypting!
      val (schemaVersion, rowCounts) = snapshotPrep
      onProgress?.invoke(30, "Calculating checksum…")
      val (sha256, dbSize) = EncryptedBackupCrypto.computeFileSha256AndSize(snapshotFile)
      val exportedFinConfig = businessId
        ?.takeIf { it.isNotBlank() }
        ?.let { biz -> runCatching { financialConfigStorage?.load(biz) }.getOrNull() }
        ?.let { ExportedFinancialConfig.fromDomain(it) }

      val manifest = PortableBackupManifest(
        formatVersion = PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2,
        appVersionName = appVersionName,
        appVersionCode = appVersionCode,
        dbSchemaVersion = schemaVersion,
        createdAtEpochMs = clockMs(),
        businessId = businessId?.takeIf { it.isNotBlank() },
        dbSizeBytes = dbSize,
        dbSha256 = sha256,
        rowCounts = rowCounts,
        financialConfig = exportedFinConfig,
        nonSecretSettings = nonSecretSettings.filterKeys {
          !PortableBackupManifest.isForbiddenSecretKey(it)
        },
        requiresOwnerRepairOnNewDevice = true,
      )

      onProgress?.invoke(45, "Encrypting backup…")
      val encryptedBytes = EncryptedBackupCrypto.encryptToStream(
        manifest = manifest,
        dbFile = snapshotFile,
        outputStream = outputStream,
        passphrase = passphrase,
        iterations = kdfIterations,
        onProgress = { done, total ->
          if (total > 0L) {
            val pct = 45 + ((done * 50L) / total).toInt().coerceIn(0, 50)
            onProgress?.invoke(pct, "Encrypting backup…")
          }
        },
      )

      onProgress?.invoke(100, "Backup completed")
      rotationManager.recordBackup(
        BackupHistoryEntry(
          backupId = UUID.randomUUID().toString(),
          createdAtEpochMs = manifest.createdAtEpochMs,
          fileSizeBytes = encryptedBytes,
          dbSchemaVersion = manifest.dbSchemaVersion,
          businessId = manifest.businessId,
          locationLabel = locationLabel,
          isExternalSaf = isExternalSaf,
          verified = true,
          localFilePath = if (!isExternalSaf) localFilePathForRotation else null,
        ),
      )
      if (!isExternalSaf) {
        rotationManager.rotateLocalBackups()
      }
      BackupExportResult.Success(
        manifest = manifest,
        totalEncryptedBytes = encryptedBytes,
      )
    } catch (e: BackupFormatException) {
      BackupExportResult.Failed(e.message ?: "Unable to create backup file.")
    } catch (e: Exception) {
      BackupExportResult.Failed(
        StorageGuard.toOfflineErrorMessage(
          e,
          "Backup failed safely. Your live data was not changed.",
        ),
      )
    } finally {
      runCatching { snapshotFile.delete() }
      recoveryGate.unprotectFile(snapshotFile)
    }
  }

  /**
   * Decrypts and validates an encrypted backup stream (v2 chunked AEAD or legacy v1) into a
   * temporary staging file without modifying the live database. Always deletes the temporary file.
   */
  suspend fun verifyBackup(
    inputStream: InputStream,
    passphrase: CharArray,
    onProgress: ((percent: Int, stage: String) -> Unit)? = null,
  ): BackupVerifyResult = withContext(ioDispatcher) {
    if (passphrase.isEmpty()) {
      return@withContext BackupVerifyResult.Invalid("Enter the backup passphrase to verify.")
    }
    stagingDir.mkdirs()
    val stagingFile = File(stagingDir, "verify_stage_${UUID.randomUUID()}.db.staging")
    recoveryGate.protectFile(stagingFile)
    try {
      onProgress?.invoke(15, "Decrypting backup for verification…")
      val manifest = EncryptedBackupCrypto.decryptToStagingFile(
        inputStream = inputStream,
        passphrase = passphrase,
        stagingDbFile = stagingFile,
        onProgress = { done, total ->
          if (total > 0L) {
            val pct = 15 + ((done * 65L) / total).toInt().coerceIn(0, 65)
            onProgress?.invoke(pct, "Decrypting backup for verification…")
          }
        },
      )
      onProgress?.invoke(85, "Checking SQLite integrity and tables…")
      val (schemaVersion, tableCounts) = inspectSqliteFile(stagingFile)
      validateSchemaAndCounts(manifest, schemaVersion, tableCounts)
      onProgress?.invoke(100, "Backup verified")
      BackupVerifyResult.Valid(
        manifest = manifest,
        tableRowCounts = tableCounts,
        schemaUpgradeRequired = schemaVersion < KurtJamboDatabase.SCHEMA_VERSION,
      )
    } catch (_: BackupAuthException) {
      BackupVerifyResult.Invalid(
        "Unable to unlock backup. Check the passphrase or confirm the file is not damaged.",
      )
    } catch (e: BackupFormatException) {
      BackupVerifyResult.Invalid(e.message ?: "Backup file is invalid or corrupted.")
    } catch (e: Exception) {
      BackupVerifyResult.Invalid(
        "Backup verification failed: ${e.message ?: "File could not be validated."}",
      )
    } finally {
      runCatching { stagingFile.delete() }
      recoveryGate.unprotectFile(stagingFile)
    }
  }

  /**
   * Executes a fail-safe, WAL-checkpointed staged restore under exclusive drain-aware
   * [DatabaseRecoveryGate] protection.
   */
  suspend fun restoreBackup(
    inputStream: InputStream,
    passphrase: CharArray,
    closeLiveDatabase: () -> Unit,
    reopenAndVerifyDatabase: () -> SupportSQLiteDatabase,
    onFinancialConfigRestored: ((AuthoritativeFinancialConfig) -> Unit)? = null,
    onProgress: ((percent: Int, stage: String) -> Unit)? = null,
    liveWritableDatabaseProvider: (() -> SupportSQLiteDatabase)? = null,
  ): BackupRestoreResult = withContext(ioDispatcher) {
    if (passphrase.isEmpty()) {
      return@withContext BackupRestoreResult.Failed(
        userMessage = "Enter the backup passphrase to restore.",
        originalDatabasePreserved = true,
      )
    }

    val gatedResult = recoveryGate.runExclusiveRestore {
      performRestoreExclusive(
        inputStream = inputStream,
        passphrase = passphrase,
        closeLiveDatabase = closeLiveDatabase,
        reopenAndVerifyDatabase = reopenAndVerifyDatabase,
        onFinancialConfigRestored = onFinancialConfigRestored,
        onProgress = onProgress,
        liveWritableDatabaseProvider = liveWritableDatabaseProvider,
      )
    }
    gatedResult ?: BackupRestoreResult.Failed(
      userMessage = "Finish active checkout, sync, or maintenance before restoring a backup.",
      originalDatabasePreserved = true,
    )
  }

  private fun performRestoreExclusive(
    inputStream: InputStream,
    passphrase: CharArray,
    closeLiveDatabase: () -> Unit,
    reopenAndVerifyDatabase: () -> SupportSQLiteDatabase,
    onFinancialConfigRestored: ((AuthoritativeFinancialConfig) -> Unit)?,
    onProgress: ((percent: Int, stage: String) -> Unit)?,
    liveWritableDatabaseProvider: (() -> SupportSQLiteDatabase)?,
  ): BackupRestoreResult {
    stagingDir.mkdirs()
    val stagingFile = File(stagingDir, "restore_stage_${UUID.randomUUID()}.db.staging")
    val safetySnapshot = File(stagingDir, "pre_restore_${clockMs()}.db.bak")
    val rollbackFile = File(stagingDir, "restore_rollback_${UUID.randomUUID()}.db.bak")
    val markerFile = restoreMarkerFile(dbFile)
    recoveryGate.protectFile(stagingFile)
    recoveryGate.protectFile(rollbackFile)
    recoveryGate.protectFile(safetySnapshot)

    var didCloseLiveDatabase = false
    var swappedLiveFile = false
    var markerWritten = false
    var rollbackSha256: String? = null
    var rollbackVerified = false
    var keepRecoveryArtifacts = false

    return try {
      onProgress?.invoke(10, "Decrypting backup to staging…")
      val manifest = EncryptedBackupCrypto.decryptToStagingFile(
        inputStream = inputStream,
        passphrase = passphrase,
        stagingDbFile = stagingFile,
        onProgress = { done, total ->
          if (total > 0L) {
            val pct = 10 + ((done * 40L) / total).toInt().coerceIn(0, 40)
            onProgress?.invoke(pct, "Decrypting backup to staging…")
          }
        },
      )

      onProgress?.invoke(55, "Verifying backup integrity…")
      val (stagedSchema, stagedCounts) = inspectSqliteFile(stagingFile)
      validateSchemaAndCounts(manifest, stagedSchema, stagedCounts)

      val walFile = File(dbFile.path + "-wal")
      val liveBytes = (dbFile.takeIf { it.exists() }?.length() ?: 0L) +
        (walFile.takeIf { it.exists() }?.length() ?: 0L)
      val neededBytes = maxOf(liveBytes * 2L + stagingFile.length() + 16L * 1024L * 1024L, 24L * 1024L * 1024L)
      val spaceCheck = checkBytesAvailable(dbFile.parentFile ?: stagingDir, neededBytes)
      if (spaceCheck is StorageCheckResult.Insufficient) {
        return BackupRestoreResult.Failed(
          userMessage = spaceCheck.userMessage,
          originalDatabasePreserved = true,
        )
      }

      // Check existing live WAL BEFORE closing if a live handle was supplied.
      if (dbFile.exists() && liveWritableDatabaseProvider != null) {
        onProgress?.invoke(62, "Checkpointing recent transactions…")
        val liveDb = liveWritableDatabaseProvider()
        val preCp = runWalCheckpointVerified(liveDb, mode = "TRUNCATE", maxAttempts = 3)
        if (!preCp.complete) {
          return BackupRestoreResult.Failed(
            userMessage = "Database has active transactions that could not be checkpointed safely. " +
              "No data was modified; please try again.",
            originalDatabasePreserved = true,
          )
        }
      }

      // Close live Room connections so WAL is quiescent and file replacement is safe.
      onProgress?.invoke(68, "Closing live database safely…")
      closeLiveDatabase()
      didCloseLiveDatabase = true

      if (dbFile.exists()) {
        // Ensure zero committed frames remain solely in -wal before copying rollback/safety files.
        if (walFile.exists() && walFile.length() > 0L) {
          val directCp = checkpointClosedSqliteFile(dbFile)
          if (!directCp.complete) {
            throw IllegalStateException(
              "Unable to checkpoint WAL before restore (busy=${directCp.busy}, " +
                "log=${directCp.logFrames}, checkpointed=${directCp.checkpointedFrames}).",
            )
          }
        }
        val remainingWalBytes = walFile.takeIf { it.exists() }?.length() ?: 0L
        if (remainingWalBytes > 0L) {
          throw IllegalStateException(
            "Database WAL file still contains $remainingWalBytes bytes after checkpoint; aborting restore to preserve data.",
          )
        }

        onProgress?.invoke(72, "Saving verified safety copy of current data…")
        copyFileStreaming(dbFile, safetySnapshot)
        copyFileStreaming(dbFile, rollbackFile)
        val (rbSchema, _) = inspectSqliteFile(rollbackFile)
        if (rbSchema < MIN_SUPPORTED_SCHEMA_VERSION || rbSchema > KurtJamboDatabase.SCHEMA_VERSION) {
          throw IllegalStateException("Pre-restore rollback copy has unexpected schema v$rbSchema.")
        }
        val (rbHash, _) = EncryptedBackupCrypto.computeFileSha256AndSize(rollbackFile)
        val (safetyHash, _) = EncryptedBackupCrypto.computeFileSha256AndSize(safetySnapshot)
        if (!rbHash.equals(safetyHash, ignoreCase = true)) {
          throw IllegalStateException("Pre-restore safety copy verification failed (checksum mismatch).")
        }
        rollbackSha256 = rbHash
        rollbackVerified = true

        // Write synced crash-recovery marker BEFORE removing sidecars or replacing live DB.
        writeMarkerAtomically(
          markerFile = markerFile,
          rollbackFile = rollbackFile,
          expectedSha256 = rbHash,
          expectedSchemaVersion = rbSchema,
        )
        markerWritten = true
      }

      onProgress?.invoke(78, "Replacing database safely…")
      deleteAuxiliarySqliteFiles(dbFile)
      if (dbFile.exists() && !dbFile.delete()) {
        throw IllegalStateException("Unable to replace live database file.")
      }
      dbFile.parentFile?.mkdirs()
      moveOrCopy(stagingFile, dbFile)
      swappedLiveFile = true

      onProgress?.invoke(88, "Verifying restored database…")
      val reopened = reopenAndVerifyDatabase()
      val postCheck = DatabaseDurabilityHelper.runQuickCheck(reopened)
      if (postCheck !is IntegrityCheckResult.Healthy) {
        throw IllegalStateException("Restored database failed integrity check.")
      }
      val verifiedCounts = queryTableCounts(reopened)
      val missingVerifiedTables = REQUIRED_TABLES.filter { !verifiedCounts.containsKey(it) }
      if (missingVerifiedTables.isNotEmpty()) {
        throw IllegalStateException(
          "Restored database is missing required tables: ${missingVerifiedTables.joinToString(", ")}.",
        )
      }
      for ((table, expected) in manifest.rowCounts) {
        val actual = verifiedCounts[table] ?: -1L
        if (actual != expected) {
          throw IllegalStateException(
            "Restored row count mismatch for $table (expected $expected, found $actual).",
          )
        }
      }

      // Restore portable non-secret financial configuration if present.
      manifest.financialConfig?.toDomain()?.let { restoredConfig ->
        financialConfigStorage?.save(restoredConfig)
        onFinancialConfigRestored?.invoke(restoredConfig)
      }

      // Verification succeeded — clear marker and discard temporary rollback copy.
      runCatching { markerFile.delete() }
      runCatching { rollbackFile.delete() }
      runCatching { stagingFile.delete() }
      onProgress?.invoke(100, "Restore complete")

      BackupRestoreResult.Success(
        manifest = manifest,
        restoredRowCounts = verifiedCounts,
        requiresOwnerRepair = true,
        schemaMigrated = stagedSchema < KurtJamboDatabase.SCHEMA_VERSION,
        safetySnapshotPath = safetySnapshot.takeIf { it.exists() }?.absolutePath,
      )
    } catch (e: BackupAuthException) {
      val outcome = handleRestoreFailure(
        swappedLiveFile = swappedLiveFile,
        didCloseLiveDatabase = didCloseLiveDatabase,
        markerWritten = markerWritten,
        rollbackVerified = rollbackVerified,
        rollbackSha256 = rollbackSha256,
        markerFile = markerFile,
        rollbackFile = rollbackFile,
        closeLiveDatabase = closeLiveDatabase,
      )
      keepRecoveryArtifacts = outcome.recoveryRequired
      BackupRestoreResult.Failed(
        userMessage = "Unable to unlock backup. Check the passphrase or confirm the file is intact.",
        originalDatabasePreserved = outcome.preserved,
        liveDatabaseClosed = didCloseLiveDatabase,
        recoveryRequired = outcome.recoveryRequired,
      )
    } catch (e: BackupFormatException) {
      val outcome = handleRestoreFailure(
        swappedLiveFile = swappedLiveFile,
        didCloseLiveDatabase = didCloseLiveDatabase,
        markerWritten = markerWritten,
        rollbackVerified = rollbackVerified,
        rollbackSha256 = rollbackSha256,
        markerFile = markerFile,
        rollbackFile = rollbackFile,
        closeLiveDatabase = closeLiveDatabase,
      )
      keepRecoveryArtifacts = outcome.recoveryRequired
      BackupRestoreResult.Failed(
        userMessage = e.message ?: "Backup file is invalid or corrupted.",
        originalDatabasePreserved = outcome.preserved,
        liveDatabaseClosed = didCloseLiveDatabase,
        recoveryRequired = outcome.recoveryRequired,
      )
    } catch (e: Exception) {
      val outcome = handleRestoreFailure(
        swappedLiveFile = swappedLiveFile,
        didCloseLiveDatabase = didCloseLiveDatabase,
        markerWritten = markerWritten,
        rollbackVerified = rollbackVerified,
        rollbackSha256 = rollbackSha256,
        markerFile = markerFile,
        rollbackFile = rollbackFile,
        closeLiveDatabase = closeLiveDatabase,
      )
      keepRecoveryArtifacts = outcome.recoveryRequired
      BackupRestoreResult.Failed(
        userMessage = if (outcome.preserved) {
          "Restore failed and your previous database was preserved safely: ${e.message ?: e.javaClass.simpleName}"
        } else {
          "Restore failed and automatic rollback could not finish. Recovery data preserved at ${safetySnapshot.absolutePath}. Restart the app to recover."
        },
        originalDatabasePreserved = outcome.preserved,
        liveDatabaseClosed = didCloseLiveDatabase,
        recoveryRequired = outcome.recoveryRequired,
      )
    } finally {
      runCatching { stagingFile.delete() }
      if (!keepRecoveryArtifacts && !markerFile.exists()) {
        runCatching { rollbackFile.delete() }
      }
      recoveryGate.unprotectFile(stagingFile)
      recoveryGate.unprotectFile(rollbackFile)
      recoveryGate.unprotectFile(safetySnapshot)
    }
  }

  private data class FailureOutcome(
    val preserved: Boolean,
    val recoveryRequired: Boolean,
  )

  private fun handleRestoreFailure(
    swappedLiveFile: Boolean,
    didCloseLiveDatabase: Boolean,
    markerWritten: Boolean,
    rollbackVerified: Boolean,
    rollbackSha256: String?,
    markerFile: File,
    rollbackFile: File,
    closeLiveDatabase: () -> Unit,
  ): FailureOutcome {
    if (swappedLiveFile) {
      val rolledBack = if (rollbackVerified) {
        restoreFromRollback(dbFile, rollbackFile, rollbackSha256, closeLiveDatabase)
      } else {
        false
      }
      if (rolledBack) {
        // Live DB has been re-verified against rollback SHA-256 + SQLite integrity + required tables.
        runCatching { markerFile.delete() }
        runCatching { rollbackFile.delete() }
        return FailureOutcome(preserved = true, recoveryRequired = false)
      }
      // CRITICAL: NEVER delete markerFile or rollbackFile when rollback failed or could not be verified.
      return FailureOutcome(preserved = false, recoveryRequired = true)
    }

    if (didCloseLiveDatabase && dbFile.exists()) {
      val liveStillHealthy = isVerifiedSqliteHealthy(dbFile, expectedSha256 = null)
      if (liveStillHealthy) {
        if (markerWritten) runCatching { markerFile.delete() }
        runCatching { rollbackFile.delete() }
        return FailureOutcome(preserved = true, recoveryRequired = false)
      }
      // Keep marker & rollback if live DB appears damaged.
      return FailureOutcome(preserved = false, recoveryRequired = true)
    }

    if (!markerWritten) {
      runCatching { rollbackFile.delete() }
    } else if (!dbFile.exists() || isVerifiedSqliteHealthy(dbFile, expectedSha256 = null)) {
      runCatching { markerFile.delete() }
      runCatching { rollbackFile.delete() }
    }
    return FailureOutcome(preserved = true, recoveryRequired = false)
  }

  private fun restoreFromRollback(
    liveDb: File,
    rollbackFile: File,
    expectedSha256: String?,
    closeLiveDatabase: () -> Unit,
  ): Boolean {
    return runCatching {
      runCatching { closeLiveDatabase() }
      if (!rollbackFile.exists()) return false
      if (!isVerifiedSqliteHealthy(rollbackFile, expectedSha256 = expectedSha256)) {
        return false
      }
      deleteAuxiliarySqliteFiles(liveDb)
      if (liveDb.exists() && !liveDb.delete()) {
        return false
      }
      copyFileStreaming(rollbackFile, liveDb)
      isVerifiedSqliteHealthy(liveDb, expectedSha256 = expectedSha256)
    }.getOrDefault(false)
  }

  private data class WalCheckpointOutcome(
    val busy: Int,
    val logFrames: Int,
    val checkpointedFrames: Int,
  ) {
    val complete: Boolean
      get() = busy == 0 && (logFrames == 0 || checkpointedFrames >= logFrames)
  }

  private fun runWalCheckpointVerified(
    db: SupportSQLiteDatabase,
    mode: String,
    maxAttempts: Int,
  ): WalCheckpointOutcome {
    var last = WalCheckpointOutcome(busy = 1, logFrames = -1, checkpointedFrames = 0)
    for (attempt in 1..maxAttempts) {
      val current = runCatching {
        db.query("PRAGMA wal_checkpoint($mode)").use { cursor ->
          if (cursor.moveToFirst()) {
            WalCheckpointOutcome(
              busy = cursor.getInt(0),
              logFrames = cursor.getInt(1),
              checkpointedFrames = cursor.getInt(2),
            )
          } else {
            WalCheckpointOutcome(busy = 1, logFrames = -1, checkpointedFrames = 0)
          }
        }
      }.getOrElse {
        WalCheckpointOutcome(busy = 1, logFrames = -1, checkpointedFrames = 0)
      }
      last = current
      if (current.complete) return current
      if (attempt < maxAttempts) {
        runCatching { Thread.sleep(40L) }
      }
    }
    return last
  }

  private fun checkpointClosedSqliteFile(file: File): WalCheckpointOutcome {
    var raw: SQLiteDatabase? = null
    return try {
      raw = SQLiteDatabase.openDatabase(
        file.absolutePath,
        null,
        SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
      )
      var last = WalCheckpointOutcome(busy = 1, logFrames = -1, checkpointedFrames = 0)
      for (attempt in 1..3) {
        val outcome = raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
          if (cursor.moveToFirst()) {
            WalCheckpointOutcome(
              busy = cursor.getInt(0),
              logFrames = cursor.getInt(1),
              checkpointedFrames = cursor.getInt(2),
            )
          } else {
            WalCheckpointOutcome(busy = 1, logFrames = -1, checkpointedFrames = 0)
          }
        }
        last = outcome
        if (outcome.complete) return outcome
        if (attempt < 3) runCatching { Thread.sleep(40L) }
      }
      last
    } catch (_: Exception) {
      WalCheckpointOutcome(busy = 1, logFrames = -1, checkpointedFrames = 0)
    } finally {
      runCatching { raw?.close() }
    }
  }

  private fun writeMarkerAtomically(
    markerFile: File,
    rollbackFile: File,
    expectedSha256: String,
    expectedSchemaVersion: Int,
  ) {
    markerFile.parentFile?.mkdirs()
    val tmpMarker = File(markerFile.path + ".tmp")
    val json = JSONObject().apply {
      put("rollbackPath", rollbackFile.absolutePath)
      put("expectedSha256", expectedSha256)
      put("expectedSchemaVersion", expectedSchemaVersion)
      put("createdAtEpochMs", clockMs())
    }.toString()
    FileOutputStream(tmpMarker).use { out ->
      out.write(json.toByteArray(Charsets.UTF_8))
      out.flush()
      out.fd.sync()
    }
    EncryptedBackupCrypto.applyPrivateFilePermissions(tmpMarker)
    if (!tmpMarker.renameTo(markerFile)) {
      copyFileStreaming(tmpMarker, markerFile)
      runCatching { tmpMarker.delete() }
    }
    EncryptedBackupCrypto.applyPrivateFilePermissions(markerFile)
  }

  private fun validateSchemaAndCounts(
    manifest: PortableBackupManifest,
    actualSchemaVersion: Int,
    actualCounts: Map<String, Long>,
  ) {
    if (actualSchemaVersion < MIN_SUPPORTED_SCHEMA_VERSION ||
      actualSchemaVersion > KurtJamboDatabase.SCHEMA_VERSION
    ) {
      throw BackupFormatException(
        "Backup database schema v$actualSchemaVersion is not compatible with this app version (v${KurtJamboDatabase.SCHEMA_VERSION}).",
      )
    }
    if (manifest.dbSchemaVersion != actualSchemaVersion) {
      throw BackupFormatException("Backup schema metadata does not match the database file.")
    }
    val missingTables = REQUIRED_TABLES.filter { !actualCounts.containsKey(it) }
    if (missingTables.isNotEmpty()) {
      throw BackupFormatException(
        "Backup is missing required tables: ${missingTables.joinToString(", ")}.",
      )
    }
    for ((table, expectedCount) in manifest.rowCounts) {
      val actualCount = actualCounts[table]
      if (actualCount != null && actualCount != expectedCount) {
        throw BackupFormatException("Backup row count verification failed for table $table.")
      }
    }
  }

  private fun queryTableCounts(db: SupportSQLiteDatabase): Map<String, Long> {
    val counts = LinkedHashMap<String, Long>()
    for (table in REQUIRED_TABLES) {
      val count = runCatching {
        db.query("SELECT COUNT(*) FROM `$table`").use { c ->
          if (c.moveToFirst()) c.getLong(0) else -1L
        }
      }.getOrDefault(-1L)
      if (count >= 0L) counts[table] = count
    }
    return counts
  }

  private fun checkBytesAvailable(dir: File, requiredBytes: Long): StorageCheckResult {
    dir.mkdirs()
    return storageGuard.checkAvailableBytes(
      targetDir = dir,
      requiredBytes = requiredBytes,
      operationLabel = "create or restore this encrypted backup",
    )
  }

  private fun copyFileStreaming(source: File, dest: File) {
    dest.parentFile?.mkdirs()
    val buffer = ByteArray(EncryptedBackupCrypto.STREAM_BUFFER_BYTES)
    FileInputStream(source).use { input ->
      FileOutputStream(dest).use { output ->
        while (true) {
          val read = input.read(buffer)
          if (read == -1) break
          output.write(buffer, 0, read)
        }
        output.flush()
        output.fd.sync()
      }
    }
    EncryptedBackupCrypto.applyPrivateFilePermissions(dest)
  }

  private fun moveOrCopy(source: File, dest: File) {
    if (!source.renameTo(dest)) {
      copyFileStreaming(source, dest)
      runCatching { source.delete() }
    }
  }

  private fun deleteAuxiliarySqliteFiles(dbFile: File) {
    for (suffix in listOf("-wal", "-shm", "-journal")) {
      val aux = File(dbFile.path + suffix)
      if (aux.exists()) {
        runCatching { aux.delete() }
      }
    }
  }

  companion object {
    const val MIN_PASSPHRASE_LENGTH = 8
    const val MIN_SUPPORTED_SCHEMA_VERSION = 4
    private const val RESTORE_MARKER_SUFFIX = ".restore_in_progress"

    val REQUIRED_TABLES = listOf(
      "product_categories",
      "products",
      "local_sale_records",
      "cart_headers",
      "cart_items",
      "sales",
      "sale_items",
      "payments",
      "sync_outbox",
      "staff_profiles",
      "cashier_shifts",
    )

    fun restoreMarkerFile(dbFile: File): File = File(dbFile.path + RESTORE_MARKER_SUFFIX)

    fun hasPendingRecoveryMarker(dbFile: File): Boolean = restoreMarkerFile(dbFile).exists()

    internal data class RestoreMarkerPayload(
      val rollbackPath: String,
      val expectedSha256: String?,
      val expectedSchemaVersion: Int?,
    )

    internal fun parseRestoreMarker(rawText: String): RestoreMarkerPayload? {
      val trimmed = rawText.trim()
      if (trimmed.isEmpty()) return null
      return if (trimmed.startsWith("{")) {
        runCatching {
          val obj = JSONObject(trimmed)
          val path = obj.optString("rollbackPath", "").trim()
          if (path.isEmpty()) return null
          RestoreMarkerPayload(
            rollbackPath = path,
            expectedSha256 = obj.optString("expectedSha256", "").trim().takeIf { it.length == 64 },
            expectedSchemaVersion = if (obj.has("expectedSchemaVersion")) {
              obj.optInt("expectedSchemaVersion").takeIf { it > 0 }
            } else {
              null
            },
          )
        }.getOrNull()
      } else {
        // Backward compatibility with plain-path marker files.
        RestoreMarkerPayload(
          rollbackPath = trimmed,
          expectedSha256 = null,
          expectedSchemaVersion = null,
        )
      }
    }

    internal fun inspectSqliteFile(file: File): Pair<Int, Map<String, Long>> {
      if (!file.exists() || file.length() < 100L) {
        throw BackupFormatException("Backup file does not contain a valid SQLite database.")
      }
      val sqliteHeader = ByteArray(16)
      FileInputStream(file).use { input ->
        val read = input.read(sqliteHeader)
        if (read < 16 || String(sqliteHeader, 0, 15, Charsets.US_ASCII) != "SQLite format 3") {
          throw BackupFormatException("Backup payload is not a valid SQLite database.")
        }
      }

      val db = SQLiteDatabase.openDatabase(
        file.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
      )
      try {
        val version = db.rawQuery("PRAGMA user_version", null).use { c ->
          if (c.moveToFirst()) c.getInt(0) else 0
        }
        val quick = db.rawQuery("PRAGMA quick_check(1)", null).use { c ->
          if (c.moveToFirst()) c.getString(0) else "unknown"
        }
        if (!quick.equals("ok", ignoreCase = true)) {
          throw BackupFormatException("Backup database failed SQLite quick_check: $quick")
        }
        val existingTables = HashSet<String>()
        db.rawQuery(
          "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata' AND name != 'room_master_table'",
          null,
        ).use { c ->
          while (c.moveToNext()) {
            existingTables.add(c.getString(0))
          }
        }
        val counts = LinkedHashMap<String, Long>()
        for (table in REQUIRED_TABLES) {
          if (table in existingTables) {
            val count = db.rawQuery("SELECT COUNT(*) FROM `$table`", null).use { c ->
              if (c.moveToFirst()) c.getLong(0) else 0L
            }
            counts[table] = count
          }
        }
        return version to counts
      } finally {
        runCatching { db.close() }
      }
    }

    internal fun isVerifiedSqliteHealthy(
      file: File,
      expectedSha256: String?,
      expectedSchemaVersion: Int? = null,
    ): Boolean {
      if (!file.exists() || file.length() < 100L) return false
      if (!expectedSha256.isNullOrBlank()) {
        val (actualSha, _) = runCatching {
          EncryptedBackupCrypto.computeFileSha256AndSize(file)
        }.getOrNull() ?: return false
        if (!actualSha.equals(expectedSha256, ignoreCase = true)) return false
      }
      val (schemaVersion, counts) = runCatching {
        inspectSqliteFile(file)
      }.getOrNull() ?: return false
      if (schemaVersion < MIN_SUPPORTED_SCHEMA_VERSION || schemaVersion > KurtJamboDatabase.SCHEMA_VERSION) {
        return false
      }
      if (expectedSchemaVersion != null && schemaVersion != expectedSchemaVersion) {
        return false
      }
      return REQUIRED_TABLES.all { counts.containsKey(it) }
    }

    /**
     * Checks whether a previous restore was interrupted by process death or power loss.
     *
     * Before copying rollback over [dbFile], verifies the rollback file's existence, checksum
     * (when present in the marker), SQLite `quick_check(1)`, required tables, and schema version.
     * After copying and `fd.sync()`, re-verifies the restored [dbFile] before removing the marker
     * and rollback file. If ANY check fails, preserves ALL recovery artifacts untouched.
     */
    fun recoverInterruptedRestoreIfNeeded(dbFile: File): Boolean {
      val marker = restoreMarkerFile(dbFile)
      if (!marker.exists()) return false
      return runCatching {
        val payload = parseRestoreMarker(marker.readText(Charsets.UTF_8)) ?: return false
        val rollback = File(payload.rollbackPath)
        val liveHealthy = isVerifiedSqliteHealthy(dbFile, expectedSha256 = null)

        if (!liveHealthy) {
          if (!isVerifiedSqliteHealthy(
              file = rollback,
              expectedSha256 = payload.expectedSha256,
              expectedSchemaVersion = payload.expectedSchemaVersion,
            )
          ) {
            // Preserve both marker and rollback so no recovery candidate is ever destroyed.
            return false
          }

          for (suffix in listOf("-wal", "-shm", "-journal")) {
            runCatching { File(dbFile.path + suffix).delete() }
          }
          if (dbFile.exists() && !dbFile.delete()) {
            return false
          }
          dbFile.parentFile?.mkdirs()
          val buffer = ByteArray(EncryptedBackupCrypto.STREAM_BUFFER_BYTES)
          FileInputStream(rollback).use { input ->
            FileOutputStream(dbFile).use { output ->
              while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
              }
              output.flush()
              output.fd.sync()
            }
          }
          EncryptedBackupCrypto.applyPrivateFilePermissions(dbFile)

          // Post-copy verification MUST pass before deleting marker or rollback copy.
          val restoredHealthy = isVerifiedSqliteHealthy(
            file = dbFile,
            expectedSha256 = payload.expectedSha256,
            expectedSchemaVersion = payload.expectedSchemaVersion,
          )
          if (!restoredHealthy) {
            return false
          }
          runCatching { rollback.delete() }
          runCatching { marker.delete() }
          true
        } else {
          // Live DB is healthy (all required tables, valid schema, quick_check ok).
          if (rollback.exists()) {
            runCatching { rollback.delete() }
          }
          runCatching { marker.delete() }
          false
        }
      }.getOrDefault(false)
    }
  }
}
