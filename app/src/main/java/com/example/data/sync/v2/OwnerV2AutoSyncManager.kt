package com.example.data.sync.v2

import com.example.data.sync.OwnerSyncCoordinator
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.sync.SyncRunResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Lifecycle-aware, battery-friendly automatic reconnection & two-way sync orchestrator.
 *
 * Guarantees:
 * - Single serialized in-flight job (zero duplicate concurrent sync runs).
 * - Invalidates only stale cached transport session state on network switch/loss; never wipes
 *   pinned Owner identity, businessId, or device approval.
 * - Bounded exponential backoff with jitter on transient failures (max 5 attempts per outage).
 * - Zero continuous polling loops and zero unnecessary foreground services.
 * - Stops immediately on auth expiration, revocation, business mismatch, or debug preview sessions.
 */
class OwnerV2AutoSyncManager(
  private val scope: CoroutineScope,
  private val identityStore: OwnerV2IdentityStore,
  private val syncCoordinator: OwnerSyncCoordinator,
  private val sessionProvider: () -> CashierSession?,
  private val onInvalidateCachedSession: () -> Unit = {},
  private val diagnostics: OwnerV2SyncDiagnostics = OwnerV2SyncDiagnostics.default,
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val maxRetryAttempts: Int = DEFAULT_MAX_RETRY_ATTEMPTS,
  private val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
  private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
  private val minForegroundIntervalMs: Long = DEFAULT_MIN_FOREGROUND_INTERVAL_MS,
  private val jitterFactorProvider: () -> Double = { Random.nextDouble(0.8, 1.2) },
  private val delayFn: suspend (Long) -> Unit = { delay(it) },
) {
  private val jobLock = Any()
  private val running = AtomicBoolean(false)
  private val reconnectRequested = AtomicBoolean(false)
  private val retryAttempt = AtomicInteger(0)
  private var activeJob: Job? = null
  @Volatile
  private var lastAttemptEpochMs: Long = 0L

  /**
   * Called when Wi-Fi / LAN becomes available or switches networks (hotspot <-> router).
   * Invalidates stale session cache only, resets outage retry counter, and launches one sync.
   */
  fun onNetworkChanged() {
    onInvalidateCachedSession()
    retryAttempt.set(0)
    diagnostics.record(
      SyncDiagnosticStage.DEVICE_SESSION_STATE,
      true,
      "Local network changed; invalidated cached session and scheduled auto-sync.",
    )
    if (running.get()) {
      reconnectRequested.set(true)
      return
    }
    cancelScheduledJobOnly()
    triggerSingleSync(forceImmediate = true)
  }

  /**
   * Called when the active local Wi-Fi / Ethernet network disconnects.
   */
  fun onNetworkLost() {
    onInvalidateCachedSession()
    reconnectRequested.set(false)
    cancelPendingRetries()
    diagnostics.record(
      SyncDiagnosticStage.DEVICE_SESSION_STATE,
      false,
      "Local network lost; cleared stale session and paused retries.",
    )
  }

  /**
   * Called on Activity start/resume to resume pending uploads & catalog pull after app restart
   * or background return without spamming on rapid lifecycle flaps.
   */
  fun onAppForegrounded() {
    val now = clockMs()
    if (lastAttemptEpochMs > 0L && now - lastAttemptEpochMs < minForegroundIntervalMs) {
      return
    }
    retryAttempt.set(0)
    triggerSingleSync(forceImmediate = true)
  }

  fun cancelPendingRetries() {
    synchronized(jobLock) {
      activeJob?.cancel()
      activeJob = null
    }
  }

  private fun cancelScheduledJobOnly() {
    synchronized(jobLock) {
      if (!running.get()) {
        activeJob?.cancel()
        activeJob = null
      }
    }
  }

  fun triggerSingleSync(forceImmediate: Boolean = false) {
    if (currentEligibleSession() == null) return
    synchronized(jobLock) {
      if (running.get()) return
      if (!forceImmediate && activeJob?.isActive == true) return
      activeJob?.cancel()
      activeJob = scope.launch(dispatcher) {
        executeWithBoundedBackoff()
      }
    }
  }

  private suspend fun executeWithBoundedBackoff() {
    if (!running.compareAndSet(false, true)) return
    try {
      while (true) {
        reconnectRequested.set(false)
        val activeSession = currentEligibleSession() ?: break
        lastAttemptEpochMs = clockMs()
        val result = runCatching {
          syncCoordinator.retryFailed(activeSession)
        }.getOrElse { ex ->
          SyncRunResult.PartialFailure(
            acceptedCount = 0,
            failedCount = 1,
            rejectedCount = 0,
            message = ex.message ?: "Auto-sync interrupted.",
          )
        }

        if (reconnectRequested.compareAndSet(true, false)) {
          retryAttempt.set(0)
          continue
        }

        when (result) {
          is SyncRunResult.Completed -> {
            retryAttempt.set(0)
            break
          }

          is SyncRunResult.AuthRequired,
          is SyncRunResult.BusinessVerificationFailed,
          is SyncRunResult.BlockedDebugSession,
          -> {
            retryAttempt.set(0)
            break
          }

          SyncRunResult.AlreadyRunning -> break

          is SyncRunResult.Unavailable,
          is SyncRunResult.PartialFailure,
          -> {
            // Stop retrying if Owner pairing was revoked/unpaired while running.
            if (currentEligibleSession() == null) break
            // Do not spin endlessly on permanent owner rejections with 0 transient failures.
            if (result is SyncRunResult.PartialFailure && result.failedCount == 0 && result.rejectedCount > 0) {
              retryAttempt.set(0)
              break
            }
            val attempt = retryAttempt.incrementAndGet()
            if (attempt > maxRetryAttempts) {
              diagnostics.record(
                SyncDiagnosticStage.UI_REFRESH_COMPLETE,
                false,
                "Auto-sync stopped after $maxRetryAttempts bounded retries.",
              )
              break
            }
            val delayMs = computeBackoffWithJitterMs(attempt)
            diagnostics.record(
              SyncDiagnosticStage.TCP_HTTP_CONNECT,
              false,
              "Transient sync failure; retry $attempt/$maxRetryAttempts in ${delayMs}ms",
            )
            delayFn(delayMs)
          }
        }
      }
    } finally {
      running.set(false)
    }
  }

  private fun currentEligibleSession(): CashierSession? {
    val active = sessionProvider() ?: return null
    if (active.source != SessionSource.OWNER_AUTHENTICATED) return null
    if (active.businessId.isNullOrBlank()) return null
    val cfg = identityStore.loadConfig()
    if (!cfg.hasPinnedOwner || cfg.deviceStatus != OwnerV2DeviceStatus.APPROVED) return null
    return active
  }

  internal fun computeBackoffWithJitterMs(attempt: Int): Long {
    if (attempt <= 0) return 0L
    val shift = (attempt - 1).coerceIn(0, 10)
    val multiplier = 1L shl shift
    val base = if (baseBackoffMs > Long.MAX_VALUE / multiplier) maxBackoffMs else baseBackoffMs * multiplier
    val capped = base.coerceAtMost(maxBackoffMs)
    val jittered = (capped.toDouble() * jitterFactorProvider().coerceIn(0.5, 1.5)).toLong()
    return jittered.coerceIn(1L, maxBackoffMs)
  }

  companion object {
    const val DEFAULT_MAX_RETRY_ATTEMPTS = 5
    const val DEFAULT_BASE_BACKOFF_MS = 5_000L
    const val DEFAULT_MAX_BACKOFF_MS = 80_000L
    const val DEFAULT_MIN_FOREGROUND_INTERVAL_MS = 10_000L
  }
}
