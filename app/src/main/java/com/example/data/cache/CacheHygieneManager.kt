package com.example.data.cache

import android.content.ComponentCallbacks2
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Lightweight snapshot of cache hygiene metrics for offline diagnostics and regression tests.
 */
data class CacheHygieneMetrics(
  val entryCount: Int = 0,
  val approximateBytes: Long = 0L,
  val maxBytes: Long = 0L,
  val evictionCount: Long = 0L,
  val trimEventCount: Long = 0L,
  val invalidationCount: Long = 0L,
  val lastTempCleanupDeletedCount: Int = 0,
  val lastTrimEpochMs: Long? = null,
)

/**
 * Thread-safe, strictly bounded in-memory LRU cache with explicit memory-pressure trimming,
 * stale temp cleanup, and domain invalidation hooks.
 *
 * CRITICAL: Never stores active cart items, uncommitted checkout state, pending outbox entries,
 * PINs, passphrases, or Keystore keys. Evicting or clearing this cache is always safe and lossless.
 */
class CacheHygieneManager(
  private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
  private val maxBytes: Long = DEFAULT_MAX_BYTES,
  @Volatile
  private var cacheDirsProvider: () -> List<File> = { emptyList() },
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  private val lock = Any()
  private val entries = object : LinkedHashMap<String, CacheEntry>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean = false
  }

  private var currentBytes: Long = 0L
  private var evictionCount: Long = 0L
  private var trimEventCount: Long = 0L
  private var invalidationCount: Long = 0L
  private var lastTempCleanupDeleted: Int = 0
  @Volatile
  private var lastTrimEpochMs: Long? = null
  @Volatile
  private var onClearImageCachesCallback: (() -> Unit)? = null

  private val _metrics = MutableStateFlow(CacheHygieneMetrics(maxBytes = maxBytes))
  val metrics: StateFlow<CacheHygieneMetrics> = _metrics.asStateFlow()

  fun configureCacheDirsProvider(provider: () -> List<File>) {
    cacheDirsProvider = provider
  }

  fun configureImageCacheClearCallback(callback: (() -> Unit)?) {
    onClearImageCachesCallback = callback
  }

  fun put(key: String, payloadBytes: Long, tag: String = TAG_GENERAL) {
    if (key.isBlank() || payloadBytes < 0L) return
    val clampedBytes = payloadBytes.coerceAtMost(maxBytes)
    synchronized(lock) {
      entries.remove(key)?.let { prev -> currentBytes -= prev.sizeBytes }
      entries[key] = CacheEntry(
        sizeBytes = clampedBytes,
        tag = tag,
        createdAtEpochMs = clockMs(),
      )
      currentBytes += clampedBytes
      evictOverBudgetLocked(targetEntries = maxEntries, targetBytes = maxBytes)
      publishMetricsLocked()
    }
  }

  fun contains(key: String): Boolean = synchronized(lock) {
    entries.containsKey(key)
  }

  fun invalidateTag(tag: String) {
    synchronized(lock) {
      val iter = entries.entries.iterator()
      var removed = 0
      while (iter.hasNext()) {
        val item = iter.next()
        if (item.value.tag == tag) {
          currentBytes -= item.value.sizeBytes
          iter.remove()
          removed++
        }
      }
      if (removed > 0) {
        invalidationCount += removed
        publishMetricsLocked()
      }
    }
  }

  fun onProductOrCategoryChanged() {
    invalidateTag(TAG_CATALOG)
  }

  fun onSaleFinalizedOrSynced() {
    invalidateTag(TAG_SUMMARY)
  }

  /**
   * Responds to Android [ComponentCallbacks2.onTrimMemory] levels safely without touching
   * any operational POS state.
   */
  @Suppress("DEPRECATION")
  fun onTrimMemory(level: Int) {
    synchronized(lock) {
      trimEventCount++
      lastTrimEpochMs = clockMs()
      when {
        level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
          // TRIM_MEMORY_MODERATE (60) and TRIM_MEMORY_COMPLETE (80)
          clearAllLocked()
          onClearImageCachesCallback?.invoke()
        }
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
          level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
          // TRIM_MEMORY_BACKGROUND (40) and TRIM_MEMORY_RUNNING_CRITICAL (15)
          evictOverBudgetLocked(targetEntries = maxEntries / 4, targetBytes = maxBytes / 4)
        }
        level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
          level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
          // TRIM_MEMORY_UI_HIDDEN (20) and TRIM_MEMORY_RUNNING_LOW (10)
          evictOverBudgetLocked(targetEntries = maxEntries / 2, targetBytes = maxBytes / 2)
        }
      }
      publishMetricsLocked()
    }
  }

  fun onLowMemory() {
    synchronized(lock) {
      trimEventCount++
      lastTrimEpochMs = clockMs()
      clearAllLocked()
      publishMetricsLocked()
    }
    onClearImageCachesCallback?.invoke()
    cleanupStaleCacheFiles(maxAgeMs = LOW_MEMORY_TEMP_MAX_AGE_MS)
  }

  fun cleanupStaleCacheFiles(maxAgeMs: Long = DEFAULT_TEMP_MAX_AGE_MS): Int {
    val now = clockMs()
    val dirs = cacheDirsProvider()
    var deleted = 0
    for (dir in dirs) {
      if (!dir.exists() || !dir.isDirectory) continue
      val files = dir.listFiles() ?: continue
      for (file in files) {
        if (!file.isFile) continue
        val name = file.name
        val safeTemp = name.endsWith(".tmp") || name.endsWith(".cache") || name.endsWith(".partial")
        if (!safeTemp) continue
        if (
          name.contains("pre_migration") ||
          name.contains("restore_in_progress") ||
          name.contains("restore_rollback") ||
          name.contains("restore_stage") ||
          name.contains("pre_restore") ||
          name.contains("export_snapshot") ||
          com.example.data.local.DatabaseRecoveryGate.isProtectedFile(file)
        ) {
          continue
        }
        if ((now - file.lastModified()) >= maxAgeMs && runCatching { file.delete() }.getOrDefault(false)) {
          deleted++
        }
      }
    }
    synchronized(lock) {
      lastTempCleanupDeleted = deleted
      publishMetricsLocked()
    }
    return deleted
  }

  fun snapshot(): CacheHygieneMetrics = _metrics.value

  private fun clearAllLocked() {
    if (entries.isNotEmpty()) {
      evictionCount += entries.size
      entries.clear()
    }
    currentBytes = 0L
  }

  private fun evictOverBudgetLocked(targetEntries: Int, targetBytes: Long) {
    val iter = entries.entries.iterator()
    while (iter.hasNext() && (entries.size > targetEntries || currentBytes > targetBytes)) {
      val eldest = iter.next()
      currentBytes -= eldest.value.sizeBytes
      iter.remove()
      evictionCount++
    }
    if (currentBytes < 0L) currentBytes = 0L
  }

  private fun publishMetricsLocked() {
    _metrics.value = CacheHygieneMetrics(
      entryCount = entries.size,
      approximateBytes = currentBytes,
      maxBytes = maxBytes,
      evictionCount = evictionCount,
      trimEventCount = trimEventCount,
      invalidationCount = invalidationCount,
      lastTempCleanupDeletedCount = lastTempCleanupDeleted,
      lastTrimEpochMs = lastTrimEpochMs,
    )
  }

  private data class CacheEntry(
    val sizeBytes: Long,
    val tag: String,
    val createdAtEpochMs: Long,
  )

  companion object {
    const val TAG_GENERAL = "general"
    const val TAG_CATALOG = "catalog"
    const val TAG_SUMMARY = "summary"
    const val DEFAULT_MAX_ENTRIES = 256
    const val DEFAULT_MAX_BYTES = 4L * 1024L * 1024L
    const val DEFAULT_TEMP_MAX_AGE_MS = 12L * 60L * 60L * 1000L
    const val LOW_MEMORY_TEMP_MAX_AGE_MS = 5L * 60L * 1000L

    val shared: CacheHygieneManager by lazy { CacheHygieneManager() }
  }
}
