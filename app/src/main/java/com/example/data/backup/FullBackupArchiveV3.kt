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
  const val V3_RECOVERY_MARKER_NAME = "v3_restore_in_progress.marker"
  private const val PHASE_PREPARING = "PREPARING"
  private const val PHASE_MAIN_SWAPPED = "MAIN_SWAPPED"
  private const val PHASE_QR_SWAPPED = "QR_SWAPPED"
  private const val PHASE_IMAGES_SWAPPED = "IMAGES_SWAPPED"
  private const val PHASE_COMMITTED = "COMMITTED"
  private const val PHASE_ROLLBACK_DONE = "ROLLBACK_DONE"
  private const val MAX_ARCHIVE_ENTRIES = 10_000
  private const val MAX_SINGLE_ENTRY_BYTES = 512L * 1024L * 1024L
  private const val MAX_TOTAL_EXTRACTED_BYTES = 2L * 1024L * 1024L * 1024L
  private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")

  fun v3RecoveryMarkerFile(mainDbFile: File): File =
    File(mainDbFile.parentFile ?: File("."), V3_RECOVERY_MARKER_NAME)

  fun hasPendingV3RecoveryMarker(mainDbFile: File): Boolean =
    v3RecoveryMarkerFile(mainDbFile).exists()

  /**
   * Automatically rolls back an interrupted v3 multi-artifact restore (main DB, QR DB, and
   * `product_images/`) before either database opens. If rollback cannot be completed safely,
   * the marker and rollback files are left in place so callers fail closed instead of opening
   * a half-restored state.
   */
  fun recoverInterruptedV3RestoreIfNeeded(
    mainDbFile: File,
    qrDbFile: File,
    productImagesDir: File,
  ): Boolean {
    val marker = v3RecoveryMarkerFile(mainDbFile)
    if (!marker.exists()) return false
    return try {
      val json = JSONObject(marker.readText(Charsets.UTF_8))
      val phase = json.optString("phase", "")
      if (phase == PHASE_COMMITTED || phase == PHASE_ROLLBACK_DONE) {
        val cleanupMainRb = json.optString("mainRollback", "").takeIf { it.isNotBlank() }?.let { File(it) }
        val cleanupQrRb = json.optString("qrRollback", "").takeIf { it.isNotBlank() }?.let { File(it) }
        val cleanupImgRb = json.optString("imagesRollbackDir", "").takeIf { it.isNotBlank() }?.let { File(it) }
        runCatching { cleanupMainRb?.delete() }
        runCatching { cleanupQrRb?.delete() }
        runCatching { cleanupImgRb?.deleteRecursively() }
        marker.delete()
        return true
      }

      val mainRollback = json.optString("mainRollback", "").takeIf { it.isNotBlank() }?.let { File(it) }
      val qrRollback = json.optString("qrRollback", "").takeIf { it.isNotBlank() }?.let { File(it) }
      val imagesRollback = json.optString("imagesRollbackDir", "").takeIf { it.isNotBlank() }?.let { File(it) }
      val hadMain = json.optBoolean("hadMain", false)
      val hadQr = json.optBoolean("hadQr", false)
      val hadImages = json.optBoolean("hadImages", false)

      if (phase in setOf(PHASE_MAIN_SWAPPED, PHASE_QR_SWAPPED, PHASE_IMAGES_SWAPPED)) {
        if (hadMain) {
          if (mainRollback == null || !mainRollback.isFile) return false
          deleteSidecars(mainDbFile)
          copyFile(mainRollback, mainDbFile)
        } else {
          deleteSidecars(mainDbFile)
          runCatching { mainDbFile.delete() }
        }
        if (hadQr) {
          if (qrRollback == null || !qrRollback.isFile) return false
          deleteSidecars(qrDbFile)
          copyFile(qrRollback, qrDbFile)
        } else {
          deleteSidecars(qrDbFile)
          runCatching { qrDbFile.delete() }
        }
        if (phase in setOf(PHASE_QR_SWAPPED, PHASE_IMAGES_SWAPPED)) {
          if (hadImages && imagesRollback != null && imagesRollback.isDirectory) {
            replaceDirectoryContents(imagesRollback, productImagesDir)
          } else if (phase == PHASE_IMAGES_SWAPPED) {
            if (hadImages) return false
            runCatching { productImagesDir.deleteRecursively() }
          }
        }
      }

      // Verify restored main DB is readable if it existed prior to restore
      if (hadMain && mainDbFile.exists()) {
        val mainInfo = PortableBackupManager.inspectSqliteFile(mainDbFile)
        if (mainInfo.first <= 0) return false
      }
      if (hadQr && qrDbFile.exists()) {
        val qrInfo = inspectGenericSqlite(qrDbFile)
        if (qrInfo.first <= 0) return false
      }

      runCatching { mainRollback?.delete() }
      runCatching { qrRollback?.delete() }
      runCatching { imagesRollback?.deleteRecursively() }
      marker.delete()
      true
    } catch (_: Exception) {
      false
    }
  }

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
            if (assetChecksums.size >= MAX_ARCHIVE_ENTRIES - 10) {
              throw BackupFormatException(
                "Too many image assets (${files.size}) for a single v3 backup archive (limit ${MAX_ARCHIVE_ENTRIES - 10}).",
              )
            }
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
      val manifestBiz = manifest.businessId?.trim().orEmpty()
      if (manifestBiz.isEmpty()) {
        return@withContext BackupVerifyResult.Invalid(
          "Backup archive is missing a business ID and cannot be verified safely.",
        )
      }
      if (!expectedBusinessId.isNullOrBlank() && expectedBusinessId.trim() != manifestBiz) {
        return@withContext BackupVerifyResult.Invalid(
          "Cross-business backup rejected: archive belongs to a different business ID.",
        )
      }
      val meta = extractAndValidateArchive(zipFile, extractDir, expectedBusinessId = manifestBiz)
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
      val imagesRollbackDir = File(stagingDir, "v3_img_rb_${UUID.randomUUID()}")
      val imagesStagedDir = File(stagingDir, "v3_img_staged_${UUID.randomUUID()}")
      var markerWritten = false
      var mainSwapped = false
      var qrSwapped = false
      var imagesSwapped = false
      var hadMain = false
      var hadQr = false
      var hadImages = false
      try {
        val manifest = EncryptedBackupCrypto.decryptToStagingFile(inputStream, passphrase, zipFile)
        if (manifest.formatVersion != PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3) {
          throw BackupFormatException("Not a v3 multi-artifact archive.")
        }
        val manifestBiz = manifest.businessId?.trim().orEmpty()
        if (manifestBiz.isEmpty()) {
          throw BackupFormatException("Backup archive is missing a business ID and cannot be restored.")
        }
        if (!expectedBusinessId.isNullOrBlank() && expectedBusinessId.trim() != manifestBiz) {
          throw BackupFormatException("Cross-business restore blocked: backup belongs to a different business.")
        }
        val meta = extractAndValidateArchive(zipFile, extractDir, expectedBusinessId = manifestBiz)

        // Stage extracted images before touching live files
        val extractedImages = File(extractDir, "product_images")
        val hasExtractedImages = extractedImages.exists() && extractedImages.isDirectory
        if (hasExtractedImages) {
          copyDirectoryConfined(extractedImages, imagesStagedDir)
        }

        closeMainDb()
        closeQrDb()

        hadMain = mainDbFile.exists()
        hadQr = qrDbFile.exists()
        hadImages = productImagesDir.exists() && productImagesDir.isDirectory
        if (hadMain) copyFile(mainDbFile, mainRollback)
        if (hadQr) copyFile(qrDbFile, qrRollback)
        if (hadImages) copyDirectoryConfined(productImagesDir, imagesRollbackDir)

        writeV3Marker(
          mainDbFile = mainDbFile,
          phase = PHASE_PREPARING,
          mainRollback = mainRollback,
          qrRollback = qrRollback,
          imagesRollbackDir = imagesRollbackDir,
          hadMain = hadMain,
          hadQr = hadQr,
          hadImages = hadImages,
        )
        markerWritten = true

        // Swap main DB atomically
        deleteSidecars(mainDbFile)
        mainDbFile.parentFile?.mkdirs()
        copyFile(File(extractDir, ENTRY_MAIN_DB), mainDbFile)
        mainSwapped = true
        writeV3Marker(mainDbFile, PHASE_MAIN_SWAPPED, mainRollback, qrRollback, imagesRollbackDir, hadMain, hadQr, hadImages)

        // Swap QR DB if bundled
        val extractedQr = File(extractDir, ENTRY_QR_DB)
        if (meta.qrDbIncluded && extractedQr.exists()) {
          deleteSidecars(qrDbFile)
          qrDbFile.parentFile?.mkdirs()
          copyFile(extractedQr, qrDbFile)
          qrSwapped = true
          writeV3Marker(mainDbFile, PHASE_QR_SWAPPED, mainRollback, qrRollback, imagesRollbackDir, hadMain, hadQr, hadImages)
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

        // Swap product_images safely using staged copy + rollback backup
        if (hasExtractedImages) {
          replaceDirectoryContents(imagesStagedDir, productImagesDir)
          imagesSwapped = true
          writeV3Marker(mainDbFile, PHASE_IMAGES_SWAPPED, mainRollback, qrRollback, imagesRollbackDir, hadMain, hadQr, hadImages)
        }

        writeV3Marker(mainDbFile, PHASE_COMMITTED, mainRollback, qrRollback, imagesRollbackDir, hadMain, hadQr, hadImages)
        manifest.financialConfig?.toDomain()?.let { onFinancialConfigRestored?.invoke(it) }

        runCatching { qrRollback.delete() }
        runCatching { imagesRollbackDir.deleteRecursively() }
        runCatching { v3RecoveryMarkerFile(mainDbFile).delete() }

        BackupRestoreResult.Success(
          manifest = manifest,
          restoredRowCounts = meta.mainRowCounts + meta.qrRowCounts.mapKeys { "qr.${it.key}" },
          requiresOwnerRepair = true,
          schemaMigrated = meta.mainDbSchemaVersion < KurtJamboDatabase.SCHEMA_VERSION ||
            (meta.qrDbSchemaVersion != null && meta.qrDbSchemaVersion < KjQrOrderingDatabase.SCHEMA_VERSION),
          safetySnapshotPath = mainRollback.takeIf { it.exists() }?.absolutePath,
        )
      } catch (e: Exception) {
        var rollbackOk = true
        if (mainSwapped) {
          runCatching { closeMainDb() }
          deleteSidecars(mainDbFile)
          if (hadMain && mainRollback.exists()) {
            rollbackOk = runCatching { copyFile(mainRollback, mainDbFile) }.isSuccess && rollbackOk
          } else if (!hadMain) {
            runCatching { mainDbFile.delete() }
          }
        }
        if (qrSwapped) {
          runCatching { closeQrDb() }
          deleteSidecars(qrDbFile)
          if (hadQr && qrRollback.exists()) {
            rollbackOk = runCatching { copyFile(qrRollback, qrDbFile) }.isSuccess && rollbackOk
          } else if (!hadQr) {
            runCatching { qrDbFile.delete() }
          }
        }
        if (imagesSwapped) {
          if (hadImages && imagesRollbackDir.exists()) {
            rollbackOk = runCatching { replaceDirectoryContents(imagesRollbackDir, productImagesDir) }.isSuccess && rollbackOk
          } else if (!hadImages) {
            runCatching { productImagesDir.deleteRecursively() }
          }
        }
        if (markerWritten && rollbackOk) {
          runCatching { v3RecoveryMarkerFile(mainDbFile).delete() }
          runCatching { qrRollback.delete() }
          runCatching { imagesRollbackDir.deleteRecursively() }
        }
        BackupRestoreResult.Failed(
          userMessage = e.message ?: "Restore failed safely; original databases preserved.",
          originalDatabasePreserved = rollbackOk,
        )
      } finally {
        runCatching { zipFile.delete() }
        runCatching { extractDir.deleteRecursively() }
        runCatching { imagesStagedDir.deleteRecursively() }
      }
    }
    gated ?: BackupRestoreResult.Failed(
      userMessage = "Finish active checkout, sync, or maintenance before restoring.",
      originalDatabasePreserved = true,
    )
  }

  private fun extractAndValidateArchive(
    zipFile: File,
    extractDir: File,
    expectedBusinessId: String,
  ): FullBackupV3Metadata {
    val destBase = extractDir.canonicalPath + File.separator
    var count = 0
    var totalBytes = 0L
    val seenEntries = HashSet<String>()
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
        if (!seenEntries.add(name)) {
          throw BackupFormatException("Backup archive contains duplicate entry: $name")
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

    val metaBiz = metaJson.optString("businessId", "").trim()
    if (metaBiz.isEmpty()) {
      throw BackupFormatException("Backup archive metadata is missing businessId.")
    }
    if (metaBiz != expectedBusinessId.trim()) {
      throw BackupFormatException("Backup archive metadata businessId does not match manifest.")
    }

    val mainExtracted = File(extractDir, ENTRY_MAIN_DB)
    if (!mainExtracted.isFile) throw BackupFormatException("Backup archive is missing main database.")
    val expectedMainSha = metaJson.optString("mainDbSha256", "").trim()
    if (!SHA256_HEX_REGEX.matches(expectedMainSha)) {
      throw BackupFormatException("Main database checksum is missing or invalid in metadata.")
    }
    val actualMainSha = EncryptedBackupCrypto.computeFileSha256AndSize(mainExtracted).first
    if (!actualMainSha.equals(expectedMainSha, ignoreCase = true)) {
      throw BackupFormatException("Main database checksum mismatch inside archive.")
    }
    val (mainSchema, mainCounts) = PortableBackupManager.inspectSqliteFile(mainExtracted)
    verifySqliteBusinessOwnership(mainExtracted, metaBiz)

    val qrIncluded = metaJson.optBoolean("qrDbIncluded", false)
    var qrSchema: Int? = null
    var qrSha: String? = null
    val qrCounts = LinkedHashMap<String, Long>()
    if (qrIncluded) {
      val qrExtracted = File(extractDir, ENTRY_QR_DB)
      if (!qrExtracted.isFile) throw BackupFormatException("Archive claims QR DB is included but file is missing.")
      val expectedQrSha = metaJson.optString("qrDbSha256", "").trim()
      if (!SHA256_HEX_REGEX.matches(expectedQrSha)) {
        throw BackupFormatException("QR database checksum is missing or invalid in metadata.")
      }
      val actualQrSha = EncryptedBackupCrypto.computeFileSha256AndSize(qrExtracted).first
      if (!actualQrSha.equals(expectedQrSha, ignoreCase = true)) {
        throw BackupFormatException("QR database checksum mismatch inside archive.")
      }
      qrSha = expectedQrSha
      val info = inspectGenericSqlite(qrExtracted)
      verifySqliteBusinessOwnership(
        qrExtracted,
        metaBiz,
        tables = listOf("qr_dining_tables", "qr_customer_orders", "local_staff_accounts", "customer_menu_config"),
      )
      qrSchema = info.first
      qrCounts.putAll(info.second)
    }

    val imagesExtractRoot = File(extractDir, "product_images").canonicalPath + File.separator
    val assetChecksums = LinkedHashMap<String, String>()
    metaJson.optJSONObject("assetChecksums")?.let { obj ->
      val keys = obj.keys()
      while (keys.hasNext()) {
        val rel = keys.next()
        if (rel.isBlank() || rel.startsWith("/") || rel.contains('\\') || rel.contains("..")) {
          throw BackupFormatException("Rejected unsafe image asset path in metadata: $rel")
        }
        val expectedSha = obj.optString(rel, "").trim()
        if (!SHA256_HEX_REGEX.matches(expectedSha)) {
          throw BackupFormatException("Invalid SHA-256 checksum for image asset: $rel")
        }
        val assetFile = File(extractDir, ENTRY_IMAGES_PREFIX + rel)
        if (!assetFile.canonicalPath.startsWith(imagesExtractRoot)) {
          throw BackupFormatException("Image asset path escapes product_images directory: $rel")
        }
        if (!assetFile.isFile) throw BackupFormatException("Missing bundled image asset: $rel")
        val actualSha = EncryptedBackupCrypto.computeFileSha256AndSize(assetFile).first
        if (!actualSha.equals(expectedSha, ignoreCase = true)) {
          throw BackupFormatException("Image checksum mismatch: $rel")
        }
        assetChecksums[rel] = expectedSha
      }
    }

    // Reject any unlisted file under product_images/ to prevent unverified asset injection.
    val imagesDir = File(extractDir, "product_images")
    if (imagesDir.exists() && imagesDir.isDirectory) {
      val rootCanonical = imagesDir.canonicalPath + File.separator
      imagesDir.walkTopDown().filter { it.isFile }.forEach { f ->
        val rel = f.canonicalPath.removePrefix(rootCanonical).replace('\\', '/')
        if (rel !in assetChecksums) {
          throw BackupFormatException("Backup archive contains unlisted image asset: $rel")
        }
      }
    }

    return FullBackupV3Metadata(
      businessId = metaBiz,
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

  private fun verifySqliteBusinessOwnership(
    dbFile: File,
    expectedBusinessId: String,
    tables: List<String> = listOf("sales", "products", "customers"),
  ) {
    val db = SQLiteDatabase.openDatabase(
      dbFile.absolutePath,
      null,
      SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
    )
    try {
      for (table in tables) {
        val exists = db.rawQuery(
          "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
          arrayOf(table),
        ).use { it.moveToFirst() }
        if (!exists) continue
        db.rawQuery("SELECT DISTINCT businessId FROM `$table` WHERE businessId IS NOT NULL AND businessId != '' LIMIT 5", null).use { c ->
          while (c.moveToNext()) {
            val found = c.getString(0).trim()
            if (found.isNotEmpty() && found != expectedBusinessId) {
              throw BackupFormatException("Archive contains records from a different business ID in $table.")
            }
          }
        }
      }
    } finally {
      runCatching { db.close() }
    }
  }

  private fun writeV3Marker(
    mainDbFile: File,
    phase: String,
    mainRollback: File,
    qrRollback: File,
    imagesRollbackDir: File,
    hadMain: Boolean,
    hadQr: Boolean,
    hadImages: Boolean,
  ) {
    val marker = v3RecoveryMarkerFile(mainDbFile)
    marker.parentFile?.mkdirs()
    val payload = JSONObject().apply {
      put("phase", phase)
      put("mainRollback", mainRollback.absolutePath)
      put("qrRollback", qrRollback.absolutePath)
      put("imagesRollbackDir", imagesRollbackDir.absolutePath)
      put("hadMain", hadMain)
      put("hadQr", hadQr)
      put("hadImages", hadImages)
      put("updatedAtEpochMs", System.currentTimeMillis())
    }.toString()
    FileOutputStream(marker).use { fos ->
      fos.write(payload.toByteArray(Charsets.UTF_8))
      fos.flush()
      fos.fd.sync()
    }
    EncryptedBackupCrypto.applyPrivateFilePermissions(marker)
  }

  private fun copyDirectoryConfined(srcDir: File, dstDir: File) {
    dstDir.mkdirs()
    val srcBase = srcDir.canonicalPath + File.separator
    val dstBase = dstDir.canonicalPath + File.separator
    srcDir.walkTopDown().filter { it.isFile }.forEach { src ->
      val rel = src.canonicalPath.removePrefix(srcBase)
      val dst = File(dstDir, rel)
      if (dst.canonicalPath.startsWith(dstBase)) {
        dst.parentFile?.mkdirs()
        copyFile(src, dst)
      }
    }
  }

  private fun replaceDirectoryContents(srcDir: File, dstDir: File) {
    if (dstDir.exists()) {
      dstDir.deleteRecursively()
    }
    copyDirectoryConfined(srcDir, dstDir)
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
