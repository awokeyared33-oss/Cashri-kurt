package com.example.data.backup

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Manages backup history metadata and safe local retention/rotation.
 *
 * Strict safety rules:
 * - Never deletes the only verified backup.
 * - Never treats an incomplete/unverified backup as valid.
 * - Never deletes an older verified backup before a new one is verified.
 * - Never deletes or modifies user-exported external SAF backups.
 */
class BackupRotationManager(
  private val prefs: SharedPreferences? = null,
  private val maxLocalBackupsToKeep: Int = DEFAULT_MAX_LOCAL_BACKUPS,
  private val maxHistoryEntries: Int = DEFAULT_MAX_HISTORY_ENTRIES,
) {
  private val lock = Any()
  private val inMemoryHistory = ArrayList<BackupHistoryEntry>()

  fun recordBackup(entry: BackupHistoryEntry) {
    synchronized(lock) {
      val current = loadUnlocked().toMutableList()
      current.removeAll { it.backupId == entry.backupId }
      current.add(0, entry)
      val trimmed = current.take(maxHistoryEntries)
      saveUnlocked(trimmed)
    }
  }

  fun listHistory(): List<BackupHistoryEntry> = synchronized(lock) {
    loadUnlocked()
  }

  /**
   * Prunes only old *local* (non-SAF) verified backup files exceeding [maxLocalBackupsToKeep].
   * Always retains at least ONE verified local backup and never deletes external SAF entries.
   */
  fun rotateLocalBackups(): Int {
    synchronized(lock) {
      val keepCount = maxLocalBackupsToKeep.coerceAtLeast(1)
      val current = loadUnlocked().toMutableList()
      val verifiedLocals = current
        .filter { !it.isExternalSaf && it.verified && !it.localFilePath.isNullOrBlank() }
        .sortedByDescending { it.createdAtEpochMs }

      if (verifiedLocals.size <= keepCount) return 0

      val toDelete = verifiedLocals.drop(keepCount)
      var deletedCount = 0
      val deletedIds = HashSet<String>()
      for (entry in toDelete) {
        val file = File(entry.localFilePath!!)
        val removed = !file.exists() || runCatching { file.delete() }.getOrDefault(false)
        if (removed) {
          deletedIds.add(entry.backupId)
          deletedCount++
        }
      }
      if (deletedIds.isNotEmpty()) {
        current.removeAll { it.backupId in deletedIds }
        saveUnlocked(current)
      }
      return deletedCount
    }
  }

  fun lastVerifiedBackup(): BackupHistoryEntry? = synchronized(lock) {
    loadUnlocked()
      .filter { it.verified }
      .maxByOrNull { it.createdAtEpochMs }
  }

  private fun loadUnlocked(): List<BackupHistoryEntry> {
    val sp = prefs ?: return inMemoryHistory.toList()
    val raw = sp.getString(KEY_HISTORY_JSON, null) ?: return emptyList()
    return runCatching {
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.getJSONObject(i)
          add(
            BackupHistoryEntry(
              backupId = obj.getString("backupId"),
              createdAtEpochMs = obj.getLong("createdAtEpochMs"),
              fileSizeBytes = obj.getLong("fileSizeBytes"),
              dbSchemaVersion = obj.getInt("dbSchemaVersion"),
              businessId = obj.optString("businessId", "").takeIf { it.isNotBlank() },
              locationLabel = obj.optString("locationLabel", "Local backup"),
              isExternalSaf = obj.optBoolean("isExternalSaf", false),
              verified = obj.optBoolean("verified", false),
              localFilePath = obj.optString("localFilePath", "").takeIf { it.isNotBlank() },
            ),
          )
        }
      }
    }.getOrDefault(emptyList())
  }

  private fun saveUnlocked(entries: List<BackupHistoryEntry>) {
    val sp = prefs
    if (sp == null) {
      inMemoryHistory.clear()
      inMemoryHistory.addAll(entries)
      return
    }
    val arr = JSONArray()
    for (entry in entries) {
      val obj = JSONObject().apply {
        put("backupId", entry.backupId)
        put("createdAtEpochMs", entry.createdAtEpochMs)
        put("fileSizeBytes", entry.fileSizeBytes)
        put("dbSchemaVersion", entry.dbSchemaVersion)
        entry.businessId?.let { put("businessId", it) }
        put("locationLabel", entry.locationLabel)
        put("isExternalSaf", entry.isExternalSaf)
        put("verified", entry.verified)
        entry.localFilePath?.let { put("localFilePath", it) }
      }
      arr.put(obj)
    }
    sp.edit().putString(KEY_HISTORY_JSON, arr.toString()).apply()
  }

  companion object {
    const val PREFS_NAME = "kj_backup_history_prefs"
    private const val KEY_HISTORY_JSON = "backup_history_v1"
    const val DEFAULT_MAX_LOCAL_BACKUPS = 3
    const val DEFAULT_MAX_HISTORY_ENTRIES = 25
  }
}
