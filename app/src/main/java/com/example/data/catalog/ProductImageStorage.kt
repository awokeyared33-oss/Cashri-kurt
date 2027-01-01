package com.example.data.catalog

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.example.data.local.DatabaseRecoveryGate
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Validated result of saving a synced product image into app-private storage.
 */
sealed class ProductImageSaveResult {
  data class Saved(
    val absolutePath: String,
    val relativeName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
  ) : ProductImageSaveResult()

  data class Rejected(val reason: String) : ProductImageSaveResult()
}

/**
 * Metadata record for backup/restore compatibility of synced product images.
 */
data class StoredProductImageInfo(
  val relativeName: String,
  val sizeBytes: Long,
  val sha256: String,
)

/**
 * App-private, security-hardened storage and bounded LRU thumbnail cache for synced product photos
 * and business logo assets.
 *
 * Guarantees:
 * - Stored exclusively under [imagesDir] (e.g., `filesDir/product_images/`).
 * - Strict canonical path confinement blocks `..` and symlink traversal attacks.
 * - Rejects empty, oversized (> [maxImageBytes]), unsupported MIME, and magic-byte-mismatched payloads.
 * - Verifies SHA-256 checksum whenever supplied by Owner.
 * - Uses atomic temp-file write -> fsync -> rename replacement so interrupted writes never corrupt
 *   previously valid product images.
 * - Bounded in-memory LRU Bitmap cache keyed by `canonicalPath|lastModified|sizeBytes` so replacing
 *   an image invalidates the stale thumbnail immediately.
 * - Protected from accidental deletion during temp cleanup.
 */
class ProductImageStorage(
  val imagesDir: File,
  private val maxImageBytes: Int = DEFAULT_MAX_IMAGE_BYTES,
  private val maxCacheBytes: Int = DEFAULT_MAX_MEMORY_CACHE_BYTES,
  private val defaultTargetPx: Int = DEFAULT_THUMBNAIL_MAX_PX,
  private val legacyDirs: List<File> = emptyList(),
) {
  private val fileLock = Any()

  private val bitmapCache = object : LruCache<String, Bitmap>(maxCacheBytes.coerceAtLeast(64 * 1024)) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
  }

  init {
    runCatching { imagesDir.mkdirs() }
  }

  /**
   * Validates and atomically stores [bytes] for [productId] under [businessId].
   * Deletes [previousLocalPath] only after the replacement image is verified and committed on disk.
   */
  fun saveValidatedCmsAsset(
    businessId: String,
    assetKey: String,
    bytes: ByteArray,
    declaredMimeType: String? = null,
    expectedSha256: String? = null,
    expectedSizeBytes: Long? = null,
    previousLocalPath: String? = null,
  ): ProductImageSaveResult {
    val cleanBiz = businessId.trim()
    val cleanKey = assetKey.trim()
    if (!com.example.domain.qr.CmsAssetKeys.isValidBusinessId(cleanBiz)) {
      return ProductImageSaveResult.Rejected("Invalid business identifier for CMS asset.")
    }
    if (!com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(cleanBiz, cleanKey)) {
      return ProductImageSaveResult.Rejected("Invalid or cross-business CMS asset key.")
    }
    return saveValidatedInternal(
      safeBiz = cleanBiz,
      safeKey = cleanKey,
      bytes = bytes,
      declaredMimeType = declaredMimeType,
      expectedSha256 = expectedSha256,
      expectedSizeBytes = expectedSizeBytes,
      previousLocalPath = previousLocalPath,
    )
  }

  fun saveValidatedImage(
    businessId: String,
    productId: String,
    bytes: ByteArray,
    declaredMimeType: String? = null,
    expectedSha256: String? = null,
    expectedSizeBytes: Long? = null,
    previousLocalPath: String? = null,
  ): ProductImageSaveResult {
    val safeBiz = sanitizeIdentifier(businessId)
      ?: return ProductImageSaveResult.Rejected("Invalid business identifier for image.")
    val safeProd = sanitizeIdentifier(productId)
      ?: return ProductImageSaveResult.Rejected("Invalid product identifier for image.")
    return saveValidatedInternal(
      safeBiz = safeBiz,
      safeKey = safeProd,
      bytes = bytes,
      declaredMimeType = declaredMimeType,
      expectedSha256 = expectedSha256,
      expectedSizeBytes = expectedSizeBytes,
      previousLocalPath = previousLocalPath,
    )
  }

  private fun saveValidatedInternal(
    safeBiz: String,
    safeKey: String,
    bytes: ByteArray,
    declaredMimeType: String? = null,
    expectedSha256: String? = null,
    expectedSizeBytes: Long? = null,
    previousLocalPath: String? = null,
  ): ProductImageSaveResult {
    val safeProd = safeKey
    if (bytes.isEmpty()) {
      return ProductImageSaveResult.Rejected("Image payload is empty.")
    }
    if (bytes.size > maxImageBytes) {
      return ProductImageSaveResult.Rejected("Image exceeds maximum allowed size (${maxImageBytes / 1024} KB).")
    }
    if (expectedSizeBytes != null && expectedSizeBytes > 0L && bytes.size.toLong() != expectedSizeBytes) {
      return ProductImageSaveResult.Rejected("Image byte size does not match Owner metadata.")
    }

    val detected = detectImageFormat(bytes)
      ?: return ProductImageSaveResult.Rejected("Unsupported or corrupted image format.")
    val normalizedDeclared = declaredMimeType?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
    if (normalizedDeclared != null && normalizedDeclared !in SUPPORTED_MIME_TYPES) {
      return ProductImageSaveResult.Rejected("Unsupported image MIME type: $normalizedDeclared")
    }
    if (normalizedDeclared != null && !mimeMatchesDetected(normalizedDeclared, detected.mimeType)) {
      return ProductImageSaveResult.Rejected("Declared MIME type does not match actual image bytes.")
    }

    val actualSha256 = sha256Hex(bytes)
    val cleanExpected = expectedSha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
    if (cleanExpected != null && actualSha256 != cleanExpected) {
      return ProductImageSaveResult.Rejected("Image SHA-256 checksum mismatch.")
    }

    val fileName = "${safeBiz}_${safeProd}_${actualSha256.take(12)}.${detected.extension}"
    return synchronized(fileLock) {
      if (!imagesDir.exists() && !imagesDir.mkdirs()) {
        return@synchronized ProductImageSaveResult.Rejected("Unable to create product image directory.")
      }
      val targetFile = resolveConfinedFile(fileName)
        ?: return@synchronized ProductImageSaveResult.Rejected("Rejected unsafe image target path.")
      val tempFile = resolveConfinedFile("${fileName}.${UUID.randomUUID()}.tmp")
        ?: return@synchronized ProductImageSaveResult.Rejected("Rejected unsafe temporary image path.")

      DatabaseRecoveryGate.protectFile(tempFile)
      try {
        FileOutputStream(tempFile).use { fos ->
          fos.write(bytes)
          fos.flush()
          runCatching { fos.fd.sync() }
        }
        val writtenSha = sha256File(tempFile)
        if (writtenSha != actualSha256 || tempFile.length() != bytes.size.toLong()) {
          runCatching { tempFile.delete() }
          return@synchronized ProductImageSaveResult.Rejected("Written image failed verification.")
        }

        if (targetFile.exists() && targetFile.length() == tempFile.length() && sha256File(targetFile) == actualSha256) {
          runCatching { tempFile.delete() }
        } else {
          if (!atomicReplace(tempFile, targetFile)) {
            runCatching { tempFile.delete() }
            return@synchronized ProductImageSaveResult.Rejected("Failed to commit product image atomically.")
          }
        }

        invalidateCacheForPath(targetFile.absolutePath)
        if (!previousLocalPath.isNullOrBlank()) {
          val prevFile = resolveExistingConfinedFile(previousLocalPath)
          if (prevFile != null && prevFile.canonicalPath != targetFile.canonicalPath) {
            invalidateCacheForPath(prevFile.absolutePath)
            runCatching { prevFile.delete() }
          }
        }

        ProductImageSaveResult.Saved(
          absolutePath = targetFile.canonicalPath,
          relativeName = targetFile.name,
          mimeType = detected.mimeType,
          sizeBytes = targetFile.length(),
          sha256 = actualSha256,
        )
      } catch (e: Exception) {
        runCatching { tempFile.delete() }
        ProductImageSaveResult.Rejected("Image save failed (${e.javaClass.simpleName}).")
      } finally {
        DatabaseRecoveryGate.unprotectFile(tempFile)
      }
    }
  }

  /**
   * Returns true if [localPath] points to an existing confined file whose SHA-256 matches
   * [expectedSha256] (and size matches [expectedSizeBytes] when provided).
   */
  fun isLocalImageCurrent(
    localPath: String?,
    expectedSha256: String?,
    expectedSizeBytes: Long? = null,
  ): Boolean {
    if (localPath.isNullOrBlank()) return false
    val file = resolveExistingConfinedFile(localPath) ?: return false
    if (!file.isFile || file.length() <= 0L) return false
    if (expectedSizeBytes != null && expectedSizeBytes > 0L && file.length() != expectedSizeBytes) {
      return false
    }
    val cleanSha = expectedSha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
      ?: return false
    return runCatching { sha256File(file) == cleanSha }.getOrDefault(false)
  }

  /**
   * Deletes an existing confined product image file and evicts its cached thumbnails.
   */
  fun removeImageFile(localPath: String?): Boolean {
    if (localPath.isNullOrBlank()) return false
    return synchronized(fileLock) {
      val file = resolveExistingConfinedFile(localPath) ?: return@synchronized false
      invalidateCacheForPath(file.absolutePath)
      runCatching { file.delete() }.getOrDefault(false)
    }
  }

  /**
   * Safely resolves [candidatePath] ONLY if it resides strictly inside [imagesDir].
   * Rejects any `..`, cross-directory, or symlink escape.
   */
  fun resolveConfinedFile(fileNameOrPath: String): File? {
    if (fileNameOrPath.isBlank()) return null
    val trimmed = fileNameOrPath.trim()
    if (trimmed.contains("..") || trimmed.contains('\u0000')) return null
    return resolveConfinedInDir(imagesDir, trimmed)
  }

  private fun resolveConfinedInDir(baseDir: File, fileNameOrPath: String): File? = runCatching {
    val baseCanonical = baseDir.canonicalPath
    val basePrefix = if (baseCanonical.endsWith(File.separator)) baseCanonical else baseCanonical + File.separator
    val candidate = if (File(fileNameOrPath).isAbsolute) File(fileNameOrPath) else File(baseDir, fileNameOrPath)
    val candidateCanonical = candidate.canonicalPath
    if (!candidateCanonical.startsWith(basePrefix)) null else File(candidateCanonical)
  }.getOrNull()

  fun resolveExistingConfinedFile(localPath: String?): File? {
    if (localPath.isNullOrBlank()) return null
    val trimmed = localPath.trim()
    if (trimmed.contains("..") || trimmed.contains('\u0000')) return null
    val primary = resolveConfinedInDir(imagesDir, trimmed)
    if (primary != null && primary.exists() && primary.isFile) return primary
    for (legacy in legacyDirs) {
      val fallback = resolveConfinedInDir(legacy, trimmed)
      if (fallback != null && fallback.exists() && fallback.isFile) return fallback
    }
    return null
  }

  /**
   * Loads a downsampled [Bitmap] thumbnail from the bounded LRU cache or disk.
   * Safe to call on a background dispatcher; returns null gracefully if missing or unreadable.
   */
  fun loadThumbnail(
    localPath: String?,
    maxDimensionPx: Int = defaultTargetPx,
  ): Bitmap? {
    val file = resolveExistingConfinedFile(localPath) ?: return null
    val cacheKey = buildCacheKey(file, maxDimensionPx)
    bitmapCache.get(cacheKey)?.let { cached ->
      if (!cached.isRecycled) return cached
      bitmapCache.remove(cacheKey)
    }
    val decoded = runCatching { decodeDownsampled(file, maxDimensionPx) }.getOrNull() ?: return null
    bitmapCache.put(cacheKey, decoded)
    return decoded
  }

  fun invalidateCacheForPath(path: String) {
    val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
    val snapshot = bitmapCache.snapshot()
    for (key in snapshot.keys) {
      if (key.startsWith("$canonical|") || key.startsWith("$path|")) {
        bitmapCache.remove(key)
      }
    }
  }

  fun clearMemoryCache() {
    bitmapCache.evictAll()
  }

  /**
   * Removes orphaned `.tmp` files left behind by interrupted writes (never touches active images).
   */
  fun cleanupInterruptedTempFiles(): Int = synchronized(fileLock) {
    if (!imagesDir.exists() || !imagesDir.isDirectory) return@synchronized 0
    val files = imagesDir.listFiles() ?: return@synchronized 0
    var deleted = 0
    for (f in files) {
      if (f.isFile && f.name.endsWith(".tmp") && !DatabaseRecoveryGate.isProtectedFile(f)) {
        if (runCatching { f.delete() }.getOrDefault(false)) deleted++
      }
    }
    deleted
  }

  /**
   * Removes image files not referenced by any active path in [referencedPaths].
   */
  fun pruneUnreferencedFiles(referencedPaths: Set<String>): Int = synchronized(fileLock) {
    if (!imagesDir.exists() || !imagesDir.isDirectory) return@synchronized 0
    val activeCanonicals = referencedPaths.mapNotNull {
      resolveExistingConfinedFile(it)?.canonicalPath
    }.toSet()
    val files = imagesDir.listFiles() ?: return@synchronized 0
    var deleted = 0
    for (f in files) {
      if (!f.isFile || f.name.endsWith(".tmp") || DatabaseRecoveryGate.isProtectedFile(f)) continue
      val canonical = runCatching { f.canonicalPath }.getOrNull() ?: continue
      if (canonical !in activeCanonicals) {
        invalidateCacheForPath(canonical)
        if (runCatching { f.delete() }.getOrDefault(false)) deleted++
      }
    }
    deleted
  }

  /**
   * Lists confined product images for backup inventory / verification.
   */
  fun listStoredImages(): List<StoredProductImageInfo> = synchronized(fileLock) {
    if (!imagesDir.exists() || !imagesDir.isDirectory) return@synchronized emptyList()
    imagesDir.listFiles()
      ?.filter { it.isFile && !it.name.endsWith(".tmp") }
      ?.mapNotNull { file ->
        runCatching {
          StoredProductImageInfo(
            relativeName = file.name,
            sizeBytes = file.length(),
            sha256 = sha256File(file),
          )
        }.getOrNull()
      }
      ?: emptyList()
  }

  /**
   * Restores a single image file from a backup entry after verifying path confinement and SHA-256.
   */
  fun restoreImageFile(
    relativeName: String,
    bytes: ByteArray,
    expectedSha256: String?,
  ): ProductImageSaveResult {
    if (relativeName.contains('/') || relativeName.contains('\\') || relativeName.contains("..")) {
      return ProductImageSaveResult.Rejected("Unsafe backup image filename rejected.")
    }
    if (bytes.isEmpty() || bytes.size > maxImageBytes) {
      return ProductImageSaveResult.Rejected("Backup image size invalid or exceeds limit.")
    }
    val detected = detectImageFormat(bytes)
      ?: return ProductImageSaveResult.Rejected("Backup image format invalid.")
    val actualSha = sha256Hex(bytes)
    if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256.trim(), ignoreCase = true)) {
      return ProductImageSaveResult.Rejected("Backup image checksum mismatch.")
    }
    return synchronized(fileLock) {
      imagesDir.mkdirs()
      val target = resolveConfinedFile(relativeName)
        ?: return@synchronized ProductImageSaveResult.Rejected("Unsafe backup image target path.")
      val temp = resolveConfinedFile("${relativeName}.${UUID.randomUUID()}.tmp")
        ?: return@synchronized ProductImageSaveResult.Rejected("Unsafe backup image temp path.")
      try {
        FileOutputStream(temp).use { fos ->
          fos.write(bytes)
          fos.flush()
          runCatching { fos.fd.sync() }
        }
        if (!atomicReplace(temp, target)) {
          runCatching { temp.delete() }
          return@synchronized ProductImageSaveResult.Rejected("Failed to restore product image.")
        }
        invalidateCacheForPath(target.canonicalPath)
        ProductImageSaveResult.Saved(
          absolutePath = target.canonicalPath,
          relativeName = target.name,
          mimeType = detected.mimeType,
          sizeBytes = target.length(),
          sha256 = actualSha,
        )
      } catch (e: Exception) {
        runCatching { temp.delete() }
        ProductImageSaveResult.Rejected("Backup image restore failed (${e.javaClass.simpleName}).")
      }
    }
  }

  private fun atomicReplace(tempFile: File, targetFile: File): Boolean {
    if (tempFile.renameTo(targetFile)) return true
    return runCatching {
      tempFile.copyTo(targetFile, overwrite = true)
      val ok = targetFile.length() == tempFile.length()
      tempFile.delete()
      ok
    }.getOrDefault(false)
  }

  private fun buildCacheKey(file: File, maxDimPx: Int): String =
    "${file.canonicalPath}|${file.lastModified()}|${file.length()}|$maxDimPx"

  private fun decodeDownsampled(file: File, maxDimPx: Int): Bitmap? {
    val safeMax = maxDimPx.coerceIn(64, 1024)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (bounds.outWidth / sampleSize > safeMax * 2 || bounds.outHeight / sampleSize > safeMax * 2) {
      sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply {
      inSampleSize = sampleSize
      inPreferredConfig = Bitmap.Config.RGB_565
    }
    return BitmapFactory.decodeFile(file.absolutePath, opts)
  }

  private fun mimeMatchesDetected(declared: String, detected: String): Boolean {
    if (declared == detected) return true
    return (declared == "image/jpg" && detected == "image/jpeg")
  }

  internal data class DetectedImageFormat(val mimeType: String, val extension: String)

  companion object {
    const val DIRECTORY_NAME = "product_images"
    const val MEDIA_SUBDIR_PATH = "media/product_images"
    const val DEFAULT_MAX_IMAGE_BYTES = 2 * 1024 * 1024 // 2 MiB
    const val DEFAULT_MAX_MEMORY_CACHE_BYTES = 6 * 1024 * 1024 // 6 MiB
    const val DEFAULT_THUMBNAIL_MAX_PX = 512

    private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")
    private val SUPPORTED_MIME_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")

    fun isSafeIdentifier(raw: String?): Boolean =
      com.example.domain.qr.CmsAssetKeys.isSafeIdentifier(raw)

    fun sanitizeIdentifier(raw: String): String? {
      val cleaned = raw.trim().replace(SAFE_ID_REGEX, "_")
      return cleaned.takeIf { it.isNotEmpty() }?.take(64)
    }

    internal fun detectImageFormat(bytes: ByteArray): DetectedImageFormat? {
      if (bytes.size >= 3 &&
        (bytes[0].toInt() and 0xFF) == 0xFF &&
        (bytes[1].toInt() and 0xFF) == 0xD8 &&
        (bytes[2].toInt() and 0xFF) == 0xFF
      ) {
        return DetectedImageFormat("image/jpeg", "jpg")
      }
      if (bytes.size >= 8 &&
        (bytes[0].toInt() and 0xFF) == 0x89 &&
        bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() &&
        bytes[3] == 0x47.toByte() &&
        bytes[4] == 0x0D.toByte() &&
        bytes[5] == 0x0A.toByte() &&
        bytes[6] == 0x1A.toByte() &&
        bytes[7] == 0x0A.toByte()
      ) {
        return DetectedImageFormat("image/png", "png")
      }
      if (bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() &&
        bytes[11] == 'P'.code.toByte()
      ) {
        return DetectedImageFormat("image/webp", "webp")
      }
      return null
    }

    fun sha256Hex(bytes: ByteArray): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
      return digest.joinToString("") { "%02x".format(it) }
    }

    fun sha256File(file: File): String {
      val md = MessageDigest.getInstance("SHA-256")
      file.inputStream().use { input ->
        val buf = ByteArray(8192)
        while (true) {
          val r = input.read(buf)
          if (r <= 0) break
          md.update(buf, 0, r)
        }
      }
      return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("unused")
    private fun readStreamBounded(input: java.io.InputStream, maxBytes: Int): ByteArray? {
      val out = ByteArrayOutputStream()
      val buf = ByteArray(8192)
      while (true) {
        val r = input.read(buf)
        if (r == -1) break
        if (out.size() + r > maxBytes) return null
        out.write(buf, 0, r)
      }
      return out.toByteArray()
    }
  }
}
