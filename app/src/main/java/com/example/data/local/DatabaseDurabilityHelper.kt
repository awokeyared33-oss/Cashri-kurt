package com.example.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Observed effective SQLite durability settings on an open database connection.
 */
data class SqlitePragmaSnapshot(
  val journalMode: String,
  val synchronous: Int,
  val foreignKeysEnabled: Boolean,
  val userVersion: Int,
) {
  val isWalEnabled: Boolean
    get() = journalMode.equals("wal", ignoreCase = true)

  val isSynchronousFull: Boolean
    get() = synchronous >= SYNCHRONOUS_FULL

  companion object {
    const val SYNCHRONOUS_OFF = 0
    const val SYNCHRONOUS_NORMAL = 1
    const val SYNCHRONOUS_FULL = 2
    const val SYNCHRONOUS_EXTRA = 3
  }
}

/**
 * Result of a SQLite `PRAGMA quick_check` or `PRAGMA integrity_check`.
 */
sealed class IntegrityCheckResult {
  data object Healthy : IntegrityCheckResult()
  data class Corrupted(val detail: String) : IntegrityCheckResult()
}

/**
 * Explicit SQLite durability and integrity helper compatible with Room and Android API 24+.
 *
 * Guarantees:
 * - Never executes unsafe PRAGMA mutations inside an active SQLite transaction.
 * - Uses `query(...)` cursor consumption for PRAGMAs so behavior is consistent across Android
 *   SQLite versions (API 24–37+).
 * - Called once on `RoomDatabase.Callback.onOpen`, not on every ordinary query.
 */
object DatabaseDurabilityHelper {

  /**
   * Configures `PRAGMA synchronous = FULL` and `PRAGMA foreign_keys = ON` on an open connection
   * outside any active transaction. WAL mode is set explicitly via Room's
   * `setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)`.
   */
  fun applyDurabilityPragmas(db: SupportSQLiteDatabase) {
    if (db.inTransaction()) return
    runCatching {
      db.query("PRAGMA synchronous = FULL").use { it.moveToFirst() }
    }
    runCatching {
      db.query("PRAGMA foreign_keys = ON").use { it.moveToFirst() }
    }
  }

  /**
   * Reads the effective PRAGMA settings from a live [SupportSQLiteDatabase].
   */
  fun readPragmaSnapshot(db: SupportSQLiteDatabase): SqlitePragmaSnapshot {
    val journalMode = querySingleString(db, "PRAGMA journal_mode").orEmpty().lowercase()
    val synchronous = querySingleInt(db, "PRAGMA synchronous") ?: -1
    val foreignKeys = (querySingleInt(db, "PRAGMA foreign_keys") ?: 0) == 1
    val userVersion = querySingleInt(db, "PRAGMA user_version") ?: db.version
    return SqlitePragmaSnapshot(
      journalMode = journalMode,
      synchronous = synchronous,
      foreignKeysEnabled = foreignKeys,
      userVersion = userVersion,
    )
  }

  /**
   * Runs `PRAGMA quick_check(1)` on a [SupportSQLiteDatabase].
   */
  fun runQuickCheck(db: SupportSQLiteDatabase): IntegrityCheckResult = try {
    db.query("PRAGMA quick_check(1)").use { cursor ->
      if (!cursor.moveToFirst()) {
        IntegrityCheckResult.Corrupted("PRAGMA quick_check returned no rows.")
      } else {
        val value = cursor.getString(0)?.trim().orEmpty()
        if (value.equals("ok", ignoreCase = true)) {
          IntegrityCheckResult.Healthy
        } else {
          IntegrityCheckResult.Corrupted(value.ifBlank { "Unknown integrity error." })
        }
      }
    }
  } catch (e: Exception) {
    IntegrityCheckResult.Corrupted(e.message ?: e.javaClass.simpleName)
  }

  /**
   * Runs `PRAGMA quick_check(1)` directly on a framework [SQLiteDatabase].
   */
  fun runQuickCheck(db: SQLiteDatabase): IntegrityCheckResult = try {
    db.rawQuery("PRAGMA quick_check(1)", null).use { cursor ->
      if (!cursor.moveToFirst()) {
        IntegrityCheckResult.Corrupted("PRAGMA quick_check returned no rows.")
      } else {
        val value = cursor.getString(0)?.trim().orEmpty()
        if (value.equals("ok", ignoreCase = true)) {
          IntegrityCheckResult.Healthy
        } else {
          IntegrityCheckResult.Corrupted(value.ifBlank { "Unknown integrity error." })
        }
      }
    }
  } catch (e: Exception) {
    IntegrityCheckResult.Corrupted(e.message ?: e.javaClass.simpleName)
  }

  /**
   * Runs full `PRAGMA integrity_check` on a [SupportSQLiteDatabase].
   */
  fun runIntegrityCheck(db: SupportSQLiteDatabase): IntegrityCheckResult = try {
    db.query("PRAGMA integrity_check").use { cursor ->
      if (!cursor.moveToFirst()) {
        return IntegrityCheckResult.Corrupted("PRAGMA integrity_check returned no rows.")
      }
      val issues = ArrayList<String>()
      do {
        val line = cursor.getString(0)?.trim().orEmpty()
        if (!line.equals("ok", ignoreCase = true)) {
          issues.add(line)
        }
      } while (cursor.moveToNext() && issues.size < 5)
      if (issues.isEmpty()) {
        IntegrityCheckResult.Healthy
      } else {
        IntegrityCheckResult.Corrupted(issues.joinToString("; "))
      }
    }
  } catch (e: Exception) {
    IntegrityCheckResult.Corrupted(e.message ?: e.javaClass.simpleName)
  }

  /**
   * Checkpoints committed WAL frames into the main database file outside any transaction.
   */
  fun checkpointWalTruncate(db: SQLiteDatabase): Boolean {
    if (db.inTransaction()) return false
    return runCatching {
      db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
        if (cursor.moveToFirst()) {
          // column 0 = busy (0 means checkpoint completed with no blocking reader)
          cursor.getInt(0) == 0
        } else {
          false
        }
      }
    }.getOrDefault(false)
  }

  private fun querySingleString(db: SupportSQLiteDatabase, sql: String): String? =
    runCatching {
      db.query(sql).use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
      }
    }.getOrNull()

  private fun querySingleInt(db: SupportSQLiteDatabase, sql: String): Int? =
    runCatching {
      db.query(sql).use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else null
      }
    }.getOrNull()
}
