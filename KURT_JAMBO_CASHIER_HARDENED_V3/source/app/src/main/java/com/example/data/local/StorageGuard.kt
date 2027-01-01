package com.example.data.local

import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOutOfMemoryException
import android.os.StatFs
import java.io.File
import java.io.IOException

/**
 * Result of a pre-flight available-storage check before substantial disk writes.
 */
sealed class StorageCheckResult {
  data class Sufficient(
    val availableBytes: Long,
    val isLowStorage: Boolean,
  ) : StorageCheckResult()

  data class Insufficient(
    val availableBytes: Long,
    val requiredBytes: Long,
    val userMessage: String,
  ) : StorageCheckResult()
}

/**
 * Android API 24+ storage-exhaustion guard using [StatFs].
 *
 * Guarantees:
 * - Checks free space before sale commits, large catalog snapshots, and pre-migration DB copies.
 * - Never deletes pending sales or financial history to reclaim space.
 * - Classifies `SQLiteFullException`, `SQLITE_FULL`, and `ENOSPC` into clear offline messages.
 */
class StorageGuard(
  private val availableBytesProvider: (File) -> Long = { dir -> readStatFsAvailableBytes(dir) },
) {

  fun checkAvailableBytes(
    targetDir: File,
    requiredBytes: Long,
    operationLabel: String = "save data",
  ): StorageCheckResult {
    val safeRequired = requiredBytes.coerceAtLeast(0L)
    val available = runCatching { availableBytesProvider(targetDir) }.getOrDefault(-1L)
    if (available < 0L) {
      // Do not falsely block checkout/operations if the OS declines to report StatFs metrics;
      // actual SQLite/IO writes remain protected by exception classification.
      return StorageCheckResult.Sufficient(availableBytes = -1L, isLowStorage = false)
    }
    return if (available < safeRequired) {
      val neededMb = formatMiB(safeRequired)
      val availMb = formatMiB(available)
      StorageCheckResult.Insufficient(
        availableBytes = available,
        requiredBytes = safeRequired,
        userMessage = "Device storage is too low to $operationLabel " +
          "($availMb free, $neededMb needed). No saved sales were deleted. " +
          "Free storage space and try again.",
      )
    } else {
      StorageCheckResult.Sufficient(
        availableBytes = available,
        isLowStorage = available < LOW_STORAGE_WARNING_BYTES,
      )
    }
  }

  fun checkForSaleWrite(targetDir: File): StorageCheckResult =
    checkAvailableBytes(
      targetDir = targetDir,
      requiredBytes = MIN_SALE_WRITE_BYTES,
      operationLabel = "complete this sale",
    )

  fun checkForCatalogSnapshot(
    targetDir: File,
    categoryCount: Int,
    productCount: Int,
  ): StorageCheckResult {
    val estimated = (MIN_CATALOG_SNAPSHOT_BYTES +
      (categoryCount.coerceAtLeast(0).toLong() * ESTIMATED_BYTES_PER_CATEGORY) +
      (productCount.coerceAtLeast(0).toLong() * ESTIMATED_BYTES_PER_PRODUCT))
    return checkAvailableBytes(
      targetDir = targetDir,
      requiredBytes = estimated,
      operationLabel = "save the updated catalog",
    )
  }

  fun checkForMigrationSnapshot(
    targetDir: File,
    dbFileBytes: Long,
    walFileBytes: Long,
  ): StorageCheckResult {
    val snapshotPlusHeadroom = ((dbFileBytes.coerceAtLeast(0L) + walFileBytes.coerceAtLeast(0L)) * 2L) +
      MIGRATION_SNAPSHOT_SAFETY_MARGIN_BYTES
    return checkAvailableBytes(
      targetDir = targetDir,
      requiredBytes = snapshotPlusHeadroom,
      operationLabel = "create a database safety backup before upgrading",
    )
  }

  companion object {
    const val MIN_SALE_WRITE_BYTES: Long = 1L * 1024L * 1024L
    const val MIN_CATALOG_SNAPSHOT_BYTES: Long = 4L * 1024L * 1024L
    const val MIGRATION_SNAPSHOT_SAFETY_MARGIN_BYTES: Long = 8L * 1024L * 1024L
    const val LOW_STORAGE_WARNING_BYTES: Long = 50L * 1024L * 1024L
    private const val ESTIMATED_BYTES_PER_CATEGORY: Long = 1_024L
    private const val ESTIMATED_BYTES_PER_PRODUCT: Long = 2_048L

    val default: StorageGuard = StorageGuard()

    private fun readStatFsAvailableBytes(dir: File): Long {
      val probe = if (dir.exists()) dir else dir.parentFile ?: return -1L
      val stat = StatFs(probe.absolutePath)
      return stat.availableBytes
    }

    fun isStorageFullError(throwable: Throwable?): Boolean {
      var cur = throwable
      var depth = 0
      while (cur != null && depth < 8) {
        if (cur is SQLiteFullException || cur is SQLiteOutOfMemoryException) {
          return true
        }
        val msg = cur.message.orEmpty()
        if (msg.contains("SQLITE_FULL", ignoreCase = true) ||
          msg.contains("database or disk is full", ignoreCase = true) ||
          msg.contains("ENOSPC", ignoreCase = true) ||
          msg.contains("No space left on device", ignoreCase = true)
        ) {
          return true
        }
        if (cur is IOException && msg.contains("space", ignoreCase = true)) {
          return true
        }
        cur = cur.cause
        depth++
      }
      return false
    }

    fun toOfflineErrorMessage(throwable: Throwable, fallback: String): String =
      if (isStorageFullError(throwable)) {
        "Device storage is full. No saved sales were deleted. Free storage space and try again."
      } else {
        throwable.message?.takeIf { it.isNotBlank() } ?: fallback
      }

    private fun formatMiB(bytes: Long): String {
      val safeBytes = bytes.coerceAtLeast(0L)
      val mibTenths = (safeBytes * 10L) / (1024L * 1024L)
      val whole = mibTenths / 10L
      val frac = mibTenths % 10L
      return "$whole.$frac MB"
    }
  }
}

/**
 * Thrown when a pre-flight storage check rejects a substantial write before touching SQLite.
 */
class InsufficientStorageException(
  val checkResult: StorageCheckResult.Insufficient,
) : IOException(checkResult.userMessage)
