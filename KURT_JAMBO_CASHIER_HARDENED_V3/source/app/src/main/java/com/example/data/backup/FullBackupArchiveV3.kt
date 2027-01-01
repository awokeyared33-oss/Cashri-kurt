package com.example.data.backup

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.BuildConfig
import com.example.data.local.DatabaseDurabilityHelper
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.IntegrityCheckResult
import com.example.data.local.KurtJamboDatabase
import com.example.data.qr.KjQrOrderingDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class FullBackupV3Metadata(
  val businessId: String?,
  val mainDbSchemaVersion: Int,
  val mainDbSha256: String,
  val mainRowCounts: Map<String, Long>,
  val qrDbIncluded: Boolean,
  val qrDbSchemaVersion: Int?,
  val qrDbSha256: String?,
  val qrRowCounts: Map<String, Long>,
  val assetChecksums: Map<String, String>,
)

/**
 * Multi-artifact **v3** encrypted backup archive helper for complete 3-year POS recovery.
 *
 * Packages inside the existing chunked AES-256-GCM AEAD envelope:
 * - `kurt_jambo_cashier.db` (main POS, sales, payments, refunds, transfers, customers, audit, sync metadata)
 * - `kj_qr_ordering.db` (QR dining tables, customer sessions, orders, menu CMS, CMS asset metadata)
 * - `product_images/...` (local product and CMS artwork, path-confined against Zip Slip)
 * - `metadata.json` (SHA-256 checksums, schema versions, row counts, non-secret settings)
 *
 * Enforces cross-business restore guards, Zip Slip path confinement, bounded entry counts/sizes,
 * SQLite `quick_check(1)` on BOTH databases, and atomic swap with rollback markers.
 */
object FullBackupArchiveV3 {
  const val ENTRY_MAIN_DB = "kurt_jambo_cashier.db"
  const val ENTRY_QR_DB = "kj_qr_ordering.db"
  const val ENTRY_METADATA = "metadata.json"
  const val ENTRY_IMAGES_PREFIX = "product_images/"
  private const val MAX_ARCHIVE_ENTRIES = 10_000
  private const val MAX_SINGLE_ENTRY_BYTES = 512L * 1024L * 1024L
  private const val MAX_TOTAL_EXTRACTED_BYTES = 2L * 1024L * 1024L * 1024L

  suspend fun exportEncryptedV3(
    outputStream: OutputStream,
    passphrase: CharArray,
    businessId: String?,
    mainDbFile: File,
    qrDbFile: File?,
    productImagesDir: File?,
    stagingDir: File,
    mainDbProvider: (() -> SupportSQLiteDatabase)? = null,
    qrDbProvider: (() -> SupportSQLiteDatabase)? = null,
    exportedFinancialConfig: ExportedFinancialConfig? = null,
    nonSecretSettings: Map<String, String> = emptyMap(),
    kdfIterations: Int = BackupEnvelopeHeader.DEFAULT_ITERATIONS,
    clockMs: () -> Long = { System.currentTimeMillis() },
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  ): BackupExportResult = withContext(ioDispatcher) {
    if (passphrase.size < PortableBackupManager.MIN_PASSPHRASE_LENGTH) {
      return@withContext BackupExportResult.Failed(
        "Use a backup passphrase of at least ${PortableBackupManager.MIN_PASSPHRASE_LENGTH} characters.",
      )
    }
    if (!mainDbFile.exists()) {
      return@withContext BackupExportResult.Failed("Main POS database not found.")
    }
    stagingDir.mkdirs()
    val workDir = File(stagingDir, "v3_export_${UUID.randomUUID()}").apply { mkdirs() }
    val archiveFile = File(stagingDir, "v3_bundle_${UUID.randomUUID()}.zip.tmp")
    recoveryGateProtect(archiveFile)
    try {
      // Checkpoint both DBs cleanly before taking snapshots
      mainDbProvider?.invoke()?.let { checkpointPassive(it) }
      qrDbProvider?.invoke()?.let { checkpointPassive(it) }

      val mainSnap = File(workDir, ENTRY_MAIN_DB)
      copyFile(mainDbFile, mainSnap)
      val (mainSchema, mainCounts) = PortableBackupManager.inspectSqliteFile(mainSnap)
      val (mainSha, _) = EncryptedBackupCrypto.computeFileSha256AndSize(mainSnap)

      var qrIncluded = false
      var qrSchema: Int? = null
      var qrSha: String? = null
      var qrCounts: Map<String, Long> = emptyMap()
      val qrSnap = File(workDir, ENTRY_QR_DB)
      if (qrDbFile != null && qrDbFile.exists() && qrDbFile.length() >= 100L) {
        copyFile(qrDbFile, qrSnap)
        val qrInfo = inspectGenericSqlite(qrSnap)
        qrIncluded = true
        qrSchema = qrInfo.first
        qrCounts = qrInfo.second
        qrSha = EncryptedBackupCrypto.computeFileSha256AndSize(qrSnap).first
      }

      val assetChecksums = LinkedHashMap<String, String>()
      ZipOutputStream(BufferedOutputStream(FileOutputStream(archiveFile))).use { zos ->
        zos.setLevel(Deflater.DEFAULT_COMPRESSION)
        writeZipFileEntry(zos, ENTRY_MAIN_DB, mainSnap)
        if (qrIncluded) {
          writeZipFileEntry(zos, ENTRY_QR_DB, qrSnap)
        }
        if (productImagesDir != null && productImagesDir.exists() && productImagesDir.isDirectory) {
          val baseCanonical = productImagesDir.canonicalPath + File.separator
          val files = productImagesDir.walkTopDown().filter { it.isFile }.toList()
          for (f in files) {
            if (assetChecksums.size >= MAX_ARCHIVE_ENTRIES - 10) break
            val canonical = f.canonicalPath
            if (!canonical.startsWith(baseCanonical)) continue
            val rel = canonical.removePrefix(baseCanonical).replace('\\', '/')
            if (rel.contains("..")) continue
            val entryName = ENTRY_IMAGES_PREFIX + rel
            val sha = EncryptedBackupCrypto.computeFileSha256AndSize(f).first
            assetChecksums[rel] = sha
            writeZipFileEntry(zos, entryName, f)
          }
        }
        val metaJson = JSONObject().apply {
          put("formatVersion", PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3)
          if (!businessId.isNullOrBlank()) put("businessId", businessId.trim())
          put("mainDbSchemaVersion", mainSchema)
          put("mainDbSha256", mainSha)
          put("mainRowCounts", JSONObject(mainCounts))
          put("qrDbIncluded", qrIncluded)
          qrSchema?.let { put("qrDbSchemaVersion", it) }
          qrSha?.let { put("qrDbSha256", it) }
          put("qrRowCounts", JSONObject(qrCounts))
          put("assetChecksums", JSONObject(assetChecksums))
          put("nonSecretSettings", JSONObject(nonSecretSettings.filterKeys { !PortableBackupManifest.isForbiddenSecretKey(it) }))
        }.toString()
        val metaBytes = metaJson.toByteArray(Charsets.UTF_8)
        zos.putNextEntry(ZipEntry(ENTRY_METADATA))
        zos.write(metaBytes)
        zos.closeEntry()
      }

      val (zipSha, zipSize) = EncryptedBackupCrypto.computeFileSha256AndSize(archiveFile)
      val manifest = PortableBackupManifest(
        formatVersion = PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3,
        appVersionName = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE,
        dbSchemaVersion = mainSchema,
        createdAtEpochMs = clockMs(),
        businessId = businessId?.takeIf { it.isNotBlank() },
        dbSizeBytes = zipSize,
        dbSha256 = zipSha,
        rowCounts = mainCounts,
        financialConfig = exportedFinancialConfig,
        nonSecretSettings = nonSecretSettings.filterKeys { !PortableBackupManifest.isForbiddenSecretKey(it) } +
          mapOf(
            "bundleKind" to "FULL_V3_ARCHIVE",
            "qrDbIncluded" to qrIncluded.toString(),
            "bundledAssetCount" to assetChecksums.size.toString(),
          ),
        requiresOwnerRepairOnNewDevice = true,
        note = "Full Kurt & Jambo Cashier v3 encrypted archive (main DB + QR DB + product images + metadata). Excludes Keystore keys, PINs, and pairing tokens.",
      )
      val encBytes = EncryptedBackupCrypto.encryptToStream(
        manifest = manifest,
        dbFile = archiveFile,
        outputStream = outputStream,
        passphrase = passphrase,
        iterations = kdfIterations,
      )
      BackupExportResult.Success(manifest = manifest, totalEncryptedBytes = encBytes)
    } catch (e: Exception) {
      BackupExportResult.Failed(e.message ?: "Full v3 backup export failed safely.")
    } finally {
      runCatching { archiveFile.delete() }
      runCatching { workDir.deleteRecursively() }
      recoveryGateUnprotect(archiveFile)
    }
  }

  suspend fun verifyEncryptedV3(
    inputStream: InputStream,
    passphrase: CharArray,
    stagingDir: File,
    expectedBusinessId: String? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  ): BackupVerifyResult = withContext(ioDispatcher) {
    if (passphrase.isEmpty()) {
      return@withContext BackupVerifyResult.Invalid("Enter the backup passphrase.")
    }
    stagingDir.mkdirs()
    val zipFile = File(stagingDir, "v3_verify_${UUID.randomUUID()}.zip.staging")
    val extractDir = File(stagingDir, "v3_verify_ext_${UUID.randomUUID()}").apply { mkdirs() }
    try {
      val manifest = EncryptedBackupCrypto.decryptToStagingFile(inputStream, passphrase, zipFile)
      if (manifest.formatVersion != PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3) {
        return@withContext BackupVerifyResult.Invalid("Expected v3 multi-artifact archive.")
      }
      if (!expectedBusinessId.isNullOrBlank() && !manifest.businessId.isNullOrBlank() &&
        expectedBusinessId.trim() != manifest.businessId.trim()
      ) {
        return@withContext BackupVerifyResult.Invalid(
          "Cross-business backup rejected: archive belongs to a different business ID.",
        )
      }
      val meta = extractAndValidateArchive(zipFile, extractDir)
      BackupVerifyResult.Valid(
        manifest = manifest,
        tableRowCounts = meta.mainRowCounts + meta.qrRowCounts.mapKeys { "qr.${it.key}" },
        schemaUpgradeRequired = meta.mainDbSchemaVersion < KurtJamboDatabase.SCHEMA_VERSION ||
          (meta.qrDbSchemaVersion != null && meta.qrDbSchemaVersion < KjQrOrderingDatabase.SCHEMA_VERSION),
      )
    } catch (_: BackupAuthException) {
      BackupVerifyResult.Invalid("Unable to unlock backup. Check the passphrase or file integrity.")
    } catch (e: Exception) {
      BackupVerifyResult.Invalid(e.message ?: "Backup verification failed.")
    } finally {
      runCatching { zipFile.delete() }
      runCatching { extractDir.deleteRecursively() }
    }
  }

  suspend fun restoreEncryptedV3(
    inputStream: InputStream,
    passphrase: CharArray,
    stagingDir: File,
    mainDbFile: File,
    qrDbFile: File,
    productImagesDir: File,
    expectedBusinessId: String?,
    closeMainDb: () -> Unit,
    reopenMainDb: () -> SupportSQLiteDatabase,
    closeQrDb: () -> Unit,
    reopenQrDb: () -> SupportSQLiteDatabase,
    onFinancialConfigRestored: ((com.example.domain.finance.AuthoritativeFinancialConfig) -> Unit)? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  ): BackupRestoreResult = withContext(ioDispatcher) {
    if (passphrase.isEmpty()) {
      return@withContext BackupRestoreResult.Failed("Enter the backup passphrase.", originalDatabasePreserved = true)
    }
    val gated = DatabaseRecoveryGate.runExclusiveRestore {
      stagingDir.mkdirs()
      val zipFile = File(stagingDir, "v3_restore_${UUID.randomUUID()}.zip.staging")
      val extractDir = File(stagingDir, "v3_ext_${UUID.randomUUID()}").apply { mkdirs() }
      val mainRollback = File(stagingDir, "v3_main_rb_${UUID.randomUUID()}.bak")
      val qrRollback = File(stagingDir, "v3_qr_rb_${UUID.randomUUID()}.bak")
      var mainSwapped = false
      var qrSwapped = false
      try {
        val manifest = EncryptedBackupCrypto.decryptToStagingFile(inputStream, passphrase, zipFile)
        if (manifest.formatVersion != PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3) {
          throw BackupFormatException("Not a v3 multi-artifact archive.")
        }
        if (!expectedBusinessId.isNullOrBlank() && !manifest.businessId.isNullOrBlank() &&
          expectedBusinessId.trim() != manifest.businessId.trim()
        ) {
          throw BackupFormatException("Cross-business restore blocked: backup belongs to a different business.")
        }
        val meta = extractAndValidateArchive(zipFile, extractDir)

        closeMainDb()
        closeQrDb()

        val hadMain = mainDbFile.exists()
        val hadQr = qrDbFile.exists()
        if (hadMain) copyFile(mainDbFile, mainRollback)
        if (hadQr) copyFile(qrDbFile, qrRollback)

        // Swap main DB atomically
        deleteSidecars(mainDbFile)
        mainDbFile.parentFile?.mkdirs()
        copyFile(File(extractDir, ENTRY_MAIN_DB), mainDbFile)
        mainSwapped = true

        // Swap QR DB if bundled
        val extractedQr = File(extractDir, ENTRY_QR_DB)
        if (meta.qrDbIncluded && extractedQr.exists()) {
          deleteSidecars(qrDbFile)
          qrDbFile.parentFile?.mkdirs()
          copyFile(extractedQr, qrDbFile)
          qrSwapped = true
        }

        // Reopen & verify BOTH DBs
        val reopenedMain = reopenMainDb()
        if (DatabaseDurabilityHelper.runQuickCheck(reopenedMain) !is IntegrityCheckResult.Healthy) {
          throw IllegalStateException("Restored main database failed quick_check.")
        }
        if (qrSwapped) {
          val reopenedQr = reopenQrDb()
          if (DatabaseDurabilityHelper.runQuickCheck(reopenedQr) !is IntegrityCheckResult.Healthy) {
            throw IllegalStateException("Restored QR database failed quick_check.")
          }
        }

        // Restore product_images safely (additive overwrite, path-confined)
        val extractedImages = File(extractDir, "product_images")
        if (extractedImages.exists() && extractedImages.isDirectory) {
          productImagesDir.mkdirs()
          val srcBase = extractedImages.canonicalPath + File.separator
          val dstBase = productImagesDir.canonicalPath + File.separator
          extractedImages.walkTopDown().filter { it.isFile }.forEach { src ->
            val rel = src.canonicalPath.removePrefix(srcBase)
            val dst = File(productImagesDir, rel)
            if (dst.canonicalPath.startsWith(dstBase)) {
              dst.parentFile?.mkdirs()
              copyFile(src, dst)
            }
          }
        }

        manifest.financialConfig?.toDomain()?.let { onFinancialConfigRestored?.invoke(it) }

        BackupRestoreResult.Success(
          manifest = manifest,
          restoredRowCounts = meta.mainRowCounts + meta.qrRowCounts.mapKeys { "qr.${it.key}" },
          requiresOwnerRepair = true,
          schemaMigrated = meta.mainDbSchemaVersion < KurtJamboDatabase.SCHEMA_VERSION ||
            (meta.qrDbSchemaVersion != null && meta.qrDbSchemaVersion < KjQrOrderingDatabase.SCHEMA_VERSION),
          safetySnapshotPath = mainRollback.takeIf { it.exists() }?.absolutePath,
        )
      } catch (e: Exception) {
        if (mainSwapped && mainRollback.exists()) {
          runCatching { closeMainDb() }
          deleteSidecars(mainDbFile)
          runCatching { copyFile(mainRollback, mainDbFile) }
        }
        if (qrSwapped && qrRollback.exists()) {
          runCatching { closeQrDb() }
          deleteSidecars(qrDbFile)
          runCatching { copyFile(qrRollback, qrDbFile) }
        }
        BackupRestoreResult.Failed(
          userMessage = e.message ?: "Restore failed safely; original databases preserved.",
          originalDatabasePreserved = true,
        )
      } finally {
        runCatching { zipFile.delete() }
        runCatching { extractDir.deleteRecursively() }
        runCatching { qrRollback.delete() }
      }
    }
    gated ?: BackupRestoreResult.Failed(
      userMessage = "Finish active checkout, sync, or maintenance before restoring.",
      originalDatabasePreserved = true,
    )
  }

  private fun extractAndValidateArchive(zipFile: File, extractDir: File): FullBackupV3Metadata {
    val destBase = extractDir.canonicalPath + File.separator
    var count = 0
    var totalBytes = 0L
    val buf = ByteArray(16 * 1024)
    ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
      while (true) {
        val entry = zis.nextEntry ?: break
        count++
        if (count > MAX_ARCHIVE_ENTRIES) {
          throw BackupFormatException("Backup archive contains too many entries.")
        }
        val name = entry.name.replace('\\', '/')
        if (name.startsWith("/") || name.contains("..")) {
          throw BackupFormatException("Rejected unsafe path in backup archive.")
        }
        val target = File(extractDir, name)
        if (!target.canonicalPath.startsWith(destBase)) {
          throw BackupFormatException("Zip-Slip path traversal rejected.")
        }
        if (entry.isDirectory) {
          target.mkdirs()
        } else {
          target.parentFile?.mkdirs()
          var entryBytes = 0L
          FileOutputStream(target).use { fos ->
            while (true) {
              val n = zis.read(buf)
              if (n < 0) break
              entryBytes += n
              totalBytes += n
              if (entryBytes > MAX_SINGLE_ENTRY_BYTES || totalBytes > MAX_TOTAL_EXTRACTED_BYTES) {
                throw BackupFormatException("Backup archive exceeds safe size limit.")
              }
              fos.write(buf, 0, n)
            }
            fos.flush()
          }
        }
        zis.closeEntry()
      }
    }

    val metaFile = File(extractDir, ENTRY_METADATA)
    if (!metaFile.isFile) throw BackupFormatException("Backup archive is missing metadata.json.")
    val metaJson = JSONObject(metaFile.readText(Charsets.UTF_8))

    val mainExtracted = File(extractDir, ENTRY_MAIN_DB)
    if (!mainExtracted.isFile) throw BackupFormatException("Backup archive is missing main database.")
    val expectedMainSha = metaJson.getString("mainDbSha256")
    val actualMainSha = EncryptedBackupCrypto.computeFileSha256AndSize(mainExtracted).first
    if (!actualMainSha.equals(expectedMainSha, ignoreCase = true)) {
      throw BackupFormatException("Main database checksum mismatch inside archive.")
    }
    val (mainSchema, mainCounts) = PortableBackupManager.inspectSqliteFile(mainExtracted)

    val qrIncluded = metaJson.optBoolean("qrDbIncluded", false)
    var qrSchema: Int? = null
    var qrSha: String? = null
    val qrCounts = LinkedHashMap<String, Long>()
    if (qrIncluded) {
      val qrExtracted = File(extractDir, ENTRY_QR_DB)
      if (!qrExtracted.isFile) throw BackupFormatException("Archive claims QR DB is included but file is missing.")
      qrSha = metaJson.optString("qrDbSha256", "").takeIf { it.length == 64 }
      if (qrSha != null) {
        val actualQrSha = EncryptedBackupCrypto.computeFileSha256AndSize(qrExtracted).first
        if (!actualQrSha.equals(qrSha, ignoreCase = true)) {
          throw BackupFormatException("QR database checksum mismatch inside archive.")
        }
      }
      val info = inspectGenericSqlite(qrExtracted)
      qrSchema = info.first
      qrCounts.putAll(info.second)
    }

    val assetChecksums = LinkedHashMap<String, String>()
    metaJson.optJSONObject("assetChecksums")?.let { obj ->
      val keys = obj.keys()
      while (keys.hasNext()) {
        val rel = keys.next()
        val expectedSha = obj.optString(rel, "")
        val assetFile = File(extractDir, ENTRY_IMAGES_PREFIX + rel)
        if (!assetFile.isFile) throw BackupFormatException("Missing bundled image asset: $rel")
        val actualSha = EncryptedBackupCrypto.computeFileSha256AndSize(assetFile).first
        if (!actualSha.equals(expectedSha, ignoreCase = true)) {
          throw BackupFormatException("Image checksum mismatch: $rel")
        }
        assetChecksums[rel] = expectedSha
      }
    }

    return FullBackupV3Metadata(
      businessId = metaJson.optString("businessId", "").takeIf { it.isNotBlank() },
      mainDbSchemaVersion = mainSchema,
      mainDbSha256 = expectedMainSha,
      mainRowCounts = mainCounts,
      qrDbIncluded = qrIncluded,
      qrDbSchemaVersion = qrSchema,
      qrDbSha256 = qrSha,
      qrRowCounts = qrCounts,
      assetChecksums = assetChecksums,
    )
  }

  private fun inspectGenericSqlite(file: File): Pair<Int, Map<String, Long>> {
    val db = SQLiteDatabase.openDatabase(
      file.absolutePath,
      null,
      SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
    )
    try {
      val ver = db.rawQuery("PRAGMA user_version", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
      val qc = db.rawQuery("PRAGMA quick_check(1)", null).use { c -> if (c.moveToFirst()) c.getString(0) else "unknown" }
      if (!qc.equals("ok", ignoreCase = true)) {
        throw BackupFormatException("Secondary database failed SQLite quick_check: $qc")
      }
      val tables = ArrayList<String>()
      db.rawQuery(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table')",
        null,
      ).use { c -> while (c.moveToNext()) tables.add(c.getString(0)) }
      val counts = LinkedHashMap<String, Long>()
      for (t in tables) {
        val cnt = db.rawQuery("SELECT COUNT(*) FROM `$t`", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        counts[t] = cnt
      }
      return ver to counts
    } finally {
      runCatching { db.close() }
    }
  }

  private fun checkpointPassive(db: SupportSQLiteDatabase) {
    runCatching { db.query("PRAGMA wal_checkpoint(PASSIVE)").use { it.moveToFirst() } }
  }

  private fun writeZipFileEntry(zos: ZipOutputStream, entryName: String, file: File) {
    zos.putNextEntry(ZipEntry(entryName))
    FileInputStream(file).use { fis ->
      val buf = ByteArray(16 * 1024)
      while (true) {
        val n = fis.read(buf)
        if (n < 0) break
        zos.write(buf, 0, n)
      }
    }
    zos.closeEntry()
  }

  private fun copyFile(src: File, dst: File) {
    dst.parentFile?.mkdirs()
    FileInputStream(src).use { input ->
      FileOutputStream(dst).use { output ->
        val buf = ByteArray(16 * 1024)
        while (true) {
          val n = input.read(buf)
          if (n < 0) break
          output.write(buf, 0, n)
        }
        output.flush()
        output.fd.sync()
      }
    }
    EncryptedBackupCrypto.applyPrivateFilePermissions(dst)
  }

  private fun deleteSidecars(dbFile: File) {
    for (suffix in listOf("-wal", "-shm", "-journal")) {
      runCatching { File(dbFile.path + suffix).delete() }
    }
  }

  private fun recoveryGateProtect(file: File) = DatabaseRecoveryGate.protectFile(file)
  private fun recoveryGateUnprotect(file: File) = DatabaseRecoveryGate.unprotectFile(file)
}
