package com.example.data.local

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Operational mode currently holding exclusive or shared access over the local SQLite database.
 */
enum class RecoveryGateState {
  IDLE,
  CHECKOUT_ACTIVE,
  SYNC_ACTIVE,
  WRITER_ACTIVE,
  EXPORT_SNAPSHOT_ACTIVE,
  MAINTENANCE_ACTIVE,
  RESTORE_ACTIVE,
  MIGRATION_ACTIVE,
}

/**
 * Process-wide mutual-exclusion coordinator ensuring database maintenance, backup export
 * snapshot creation, staged restore, migration recovery, checkout finalization, cart/catalog/
 * staff/shift writes, and Owner synchronization never race against each other.
 *
 * Concurrency model (deadlock-free):
 * - Shared operations ([runWithWriteAccess], [runWithCheckoutAccess], [runWithSyncAccess],
 *   [runWithExportSnapshotAccess]) may run concurrently with one another; SQLite WAL + Room
 *   transactions serialize row mutations safely, and nested calls (e.g. Sync -> CatalogRepository)
 *   never deadlock.
 * - Exclusive operations ([runExclusiveRestore], [runExclusiveMigrationBlocking],
 *   [tryRunMaintenance]) never overlap with each other or with any shared operation.
 * - [runExclusiveRestore] sets `restorePending = true` before draining active shared operations,
 *   preventing new writers from starting while active writers finish safely.
 * - Every counter/flag is guaranteed to be released inside `finally`.
 * - Active backup/restore staging files can be registered via [protectFile] / [unprotectFile]
 *   so background cleanup can never delete an in-use artifact.
 */
object DatabaseRecoveryGate {
  const val DEFAULT_DRAIN_TIMEOUT_MS = 3_000L
  private const val DRAIN_POLL_INTERVAL_MS = 10L

  private val stateMutex = Mutex()
  private val operationLock = Any()

  private var activeCheckoutCount: Int = 0
  private var activeSyncCount: Int = 0
  private var activeWriterCount: Int = 0
  private var activeExportSnapshotCount: Int = 0
  private var activeMaintenance: Boolean = false
  private var activeRestore: Boolean = false
  private var restorePending: Boolean = false
  private var activeMigration: Boolean = false
  private val protectedFilePaths = HashSet<String>()

  private val _state = MutableStateFlow(RecoveryGateState.IDLE)
  val state: StateFlow<RecoveryGateState> = _state.asStateFlow()

  @Volatile
  var lastGateEventMessage: String? = null
    private set

  fun isExclusiveRecoveryActive(): Boolean = synchronized(operationLock) {
    activeRestore || restorePending || activeMigration
  }

  fun isCheckoutBlocked(): Boolean = synchronized(operationLock) {
    activeRestore || restorePending || activeMigration
  }

  fun isBusy(): Boolean = synchronized(operationLock) {
    hasActiveSharedLocked() || activeMaintenance || activeRestore || restorePending || activeMigration
  }

  fun currentState(): RecoveryGateState = _state.value

  fun activeSharedCount(): Int = synchronized(operationLock) {
    activeCheckoutCount + activeSyncCount + activeWriterCount + activeExportSnapshotCount
  }

  fun protectFile(file: File) {
    val path = canonicalOrAbsolutePath(file)
    synchronized(operationLock) {
      protectedFilePaths.add(path)
    }
  }

  fun unprotectFile(file: File) {
    val path = canonicalOrAbsolutePath(file)
    synchronized(operationLock) {
      protectedFilePaths.remove(path)
    }
  }

  fun isProtectedFile(file: File): Boolean {
    val path = canonicalOrAbsolutePath(file)
    return synchronized(operationLock) {
      protectedFilePaths.contains(path)
    }
  }

  /**
   * Attempts to run a general Room write operation (cart, catalog, staff/shift).
   * Fails fast when restore, restore-drain, migration, or maintenance is active.
   * Nested calls within an active checkout or sync are permitted and never deadlock.
   */
  suspend fun <T> runWithWriteAccess(block: suspend () -> T): T? {
    val entered = synchronized(operationLock) {
      if (isBlockedForSharedLocked()) {
        false
      } else {
        activeWriterCount++
        updateStateLocked()
        true
      }
    }
    if (!entered) {
      lastGateEventMessage = "Database write deferred while maintenance or recovery is active."
      return null
    }
    return try {
      block()
    } finally {
      synchronized(operationLock) {
        activeWriterCount = (activeWriterCount - 1).coerceAtLeast(0)
        updateStateLocked()
      }
    }
  }

  /**
   * Attempts to run a checkout finalization block. Fails fast when restore, restore-drain,
   * migration, or maintenance holds the database.
   */
  suspend fun <T> runWithCheckoutAccess(block: suspend () -> T): T? {
    val entered = synchronized(operationLock) {
      if (isBlockedForSharedLocked()) {
        false
      } else {
        activeCheckoutCount++
        updateStateLocked()
        true
      }
    }
    if (!entered) {
      lastGateEventMessage = "Checkout deferred while database maintenance or recovery is active."
      return null
    }
    return try {
      block()
    } finally {
      synchronized(operationLock) {
        activeCheckoutCount = (activeCheckoutCount - 1).coerceAtLeast(0)
        updateStateLocked()
      }
    }
  }

  /**
   * Attempts to run an Owner sync cycle. Returns `null` if restore, migration, or maintenance
   * currently holds the database so sync can retry cleanly later without racing.
   */
  suspend fun <T> runWithSyncAccess(block: suspend () -> T): T? {
    val entered = synchronized(operationLock) {
      if (isBlockedForSharedLocked()) {
        false
      } else {
        activeSyncCount++
        updateStateLocked()
        true
      }
    }
    if (!entered) {
      lastGateEventMessage = "Sync skipped while database maintenance or recovery is active."
      return null
    }
    return try {
      block()
    } finally {
      synchronized(operationLock) {
        activeSyncCount = (activeSyncCount - 1).coerceAtLeast(0)
        updateStateLocked()
      }
    }
  }

  /**
   * Protects ONLY the brief WAL checkpoint + snapshot copy phase of backup export.
   * Refuses entry during exclusive restore, restore-drain, migration, or maintenance so
   * exports always capture a consistent, non-racing database snapshot.
   */
  suspend fun <T> runWithExportSnapshotAccess(block: suspend () -> T): T? {
    val entered = synchronized(operationLock) {
      if (isBlockedForSharedLocked()) {
        false
      } else {
        activeExportSnapshotCount++
        updateStateLocked()
        true
      }
    }
    if (!entered) {
      lastGateEventMessage = "Backup export snapshot deferred while maintenance or recovery is active."
      return null
    }
    return try {
      block()
    } finally {
      synchronized(operationLock) {
        activeExportSnapshotCount = (activeExportSnapshotCount - 1).coerceAtLeast(0)
        updateStateLocked()
      }
    }
  }

  /**
   * Attempts to enter non-destructive background maintenance (`PRAGMA optimize`, passive WAL
   * checkpoint, stale temp cleanup, safe outbox metadata pruning). Defers cleanly if any shared
   * or exclusive operation is active.
   */
  suspend fun <T> tryRunMaintenance(block: suspend () -> T): T? {
    val entered = synchronized(operationLock) {
      if (hasActiveSharedLocked() || activeMaintenance || activeRestore || restorePending || activeMigration) {
        false
      } else {
        activeMaintenance = true
        updateStateLocked()
        true
      }
    }
    if (!entered) return null
    return try {
      block()
    } finally {
      synchronized(operationLock) {
        activeMaintenance = false
        updateStateLocked()
      }
    }
  }

  /**
   * Serializes exclusive database restore operations.
   * Immediately blocks new shared writers (`restorePending = true`), waits briefly (up to
   * [drainTimeoutMs]) for active writers to finish cleanly, then acquires exclusive restore mode.
   * Returns `null` if active operations do not drain before the timeout or maintenance/migration
   * is active.
   */
  suspend fun <T> runExclusiveRestore(
    drainTimeoutMs: Long = DEFAULT_DRAIN_TIMEOUT_MS,
    block: suspend () -> T,
  ): T? {
    return stateMutex.withLock {
      val canDrain = synchronized(operationLock) {
        if (activeMaintenance || activeRestore || activeMigration) {
          false
        } else {
          restorePending = true
          updateStateLocked()
          true
        }
      }
      if (!canDrain) {
        lastGateEventMessage = "Restore cannot start while maintenance or another recovery is active."
        return@withLock null
      }

      var acquired = false
      try {
        val deadlineMs = System.nanoTime() + (drainTimeoutMs.coerceAtLeast(0L) * 1_000_000L)
        while (true) {
          val idleNow = synchronized(operationLock) {
            if (!hasActiveSharedLocked() && !activeMaintenance && !activeMigration) {
              activeRestore = true
              restorePending = false
              updateStateLocked()
              true
            } else {
              false
            }
          }
          if (idleNow) {
            acquired = true
            break
          }
          if (System.nanoTime() >= deadlineMs) {
            break
          }
          delay(DRAIN_POLL_INTERVAL_MS)
        }
        if (!acquired) {
          lastGateEventMessage = "Restore cannot start while checkout, sync, or writes are still finishing."
          return@withLock null
        }
        block()
      } finally {
        synchronized(operationLock) {
          restorePending = false
          if (acquired) activeRestore = false
          updateStateLocked()
        }
      }
    }
  }

  /**
   * Blocking exclusive migration guard for synchronous Room startup/migration recovery.
   * Ensures [activeMigration] is set and cleared strictly inside `finally`.
   */
  fun <T> runExclusiveMigrationBlocking(block: () -> T): T {
    val entered = synchronized(operationLock) {
      if (activeRestore || activeMigration) {
        false
      } else {
        activeMigration = true
        updateStateLocked()
        true
      }
    }
    if (!entered) {
      throw IllegalStateException("Database migration cannot start while restore or another migration is active.")
    }
    return try {
      block()
    } finally {
      synchronized(operationLock) {
        activeMigration = false
        updateStateLocked()
      }
    }
  }

  /**
   * Resets internal state strictly for unit/Robolectric tests.
   */
  internal fun resetForTesting() {
    synchronized(operationLock) {
      activeCheckoutCount = 0
      activeSyncCount = 0
      activeWriterCount = 0
      activeExportSnapshotCount = 0
      activeMaintenance = false
      activeRestore = false
      restorePending = false
      activeMigration = false
      protectedFilePaths.clear()
      lastGateEventMessage = null
      updateStateLocked()
    }
  }

  private fun hasActiveSharedLocked(): Boolean =
    activeCheckoutCount > 0 || activeSyncCount > 0 || activeWriterCount > 0 || activeExportSnapshotCount > 0

  private fun isBlockedForSharedLocked(): Boolean =
    activeRestore || restorePending || activeMigration || activeMaintenance

  private fun updateStateLocked() {
    _state.value = when {
      activeRestore || restorePending -> RecoveryGateState.RESTORE_ACTIVE
      activeMigration -> RecoveryGateState.MIGRATION_ACTIVE
      activeMaintenance -> RecoveryGateState.MAINTENANCE_ACTIVE
      activeExportSnapshotCount > 0 -> RecoveryGateState.EXPORT_SNAPSHOT_ACTIVE
      activeCheckoutCount > 0 -> RecoveryGateState.CHECKOUT_ACTIVE
      activeSyncCount > 0 -> RecoveryGateState.SYNC_ACTIVE
      activeWriterCount > 0 -> RecoveryGateState.WRITER_ACTIVE
      else -> RecoveryGateState.IDLE
    }
  }

  private fun canonicalOrAbsolutePath(file: File): String =
    runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}
