package com.example.data.sync.v2

import com.example.data.sync.OwnerSyncCoordinator
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.sync.OwnerLiveConnectionState
import com.example.domain.sync.SyncRunResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Lifecycle-aware, battery-friendly automatic reconnection & two-way sync orchestrator.
 *
 * Guarantees:
 * - Single serialized in-flight sync job (zero duplicate concurrent sync runs).
 * - Exposes truthful real-time [liveState] across all 7 [OwnerLiveConnectionState] values
 *   (never reports CONNECTED solely from a cached pairing record).
 * - Invalidates only stale cached transport session state on network switch/loss; never wipes
 *   pinned Owner identity, businessId, or device approval.
 * - Fast bounded exponential backoff with jitter on transient outages, plus lightweight
 *   foreground periodic reconciliation so late Owner startup / hotspot restarts reconnect
 *   automatically without pressing Sync Now.
 * - Zero background polling when stopped or when local network is absent.
 * - Stops immediately on revocation, permanent auth failure, business mismatch, or debug session.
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
  private val foregroundPollIntervalMs: Long = DEFAULT_FOREGROUND_POLL_INTERVAL_MS,
  private val jitterFactorProvider: () -> Double = { Random.nextDouble(0.8, 1.2) },
  private val delayFn: suspend (Long) -> Unit = { delay(it) },
  private val pollDelayFn: suspend (Long) -> Unit = { delay(it) },
) {
  private val jobLock = Any()
  private val running = AtomicBoolean(false)
  private val reconnectRequested = AtomicBoolean(false)
  private val retryAttempt = AtomicInteger(0)
  private var activeJob: Job? = null
  private var periodicJob: Job? = null

  @Volatile
  private var lastAttemptEpochMs: Long = 0L

  @Volatile
  private var isForegrounded: Boolean = false

  @Volatile
  private var isNetworkAvailable: Boolean = true

  @Volatile
  private var hasConfirmedLiveConnection: Boolean = false

  private val _liveState = MutableStateFlow(resolveIdleLiveState())
  val liveState: StateFlow<OwnerLiveConnectionState> = _liveState.asStateFlow()

  private val _isSyncing = MutableStateFlow(false)
  val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

  private val _lastSuccessfulSyncEpochMs = MutableStateFlow<Long?>(null)
  val lastSuccessfulSyncEpochMs: StateFlow<Long?> = _lastSuccessfulSyncEpochMs.asStateFlow()

  private val _lastErrorMessage = MutableStateFlow<String?>(null)
  val lastErrorMessage: StateFlow<String?> = _lastErrorMessage.asStateFlow()

  /**
   * Re-evaluates live connection state after pairing, unpairing, login, or logout without
   * falsely claiming [OwnerLiveConnectionState.CONNECTED].
   */
  fun refreshLiveStateFromStore() {
    if (running.get()) return
    val current = _liveState.value
    val next = resolveIdleLiveState(preserveAuthFailure = current == OwnerLiveConnectionState.AUTHENTICATION_FAILED)
    if (next == OwnerLiveConnectionState.PAIRING_REQUIRED) {
      hasConfirmedLiveConnection = false
      _lastErrorMessage.value = null
    }
    _liveState.value = next
  }

  /**
   * Called when Wi-Fi / LAN becomes available or switches networks (hotspot <-> router).
   * Invalidates stale session cache only, resets outage retry counter, and launches one sync.
   */
  fun onNetworkChanged() {
    isNetworkAvailable = true
    hasConfirmedLiveConnection = false
    onInvalidateCachedSession()
    retryAttempt.set(0)
    diagnostics.record(
      SyncDiagnosticStage.DEVICE_SESSION_STATE,
      true,
      "Local network changed; invalidated cached session and scheduled auto-sync.",
    )
    if (currentEligibleSession() == null) {
      _liveState.value = resolveIdleLiveState()
      return
    }
    _liveState.value = OwnerLiveConnectionState.RECONNECTING
    if (running.get()) {
      reconnectRequested.set(true)
      return
    }
    cancelScheduledJobOnly()
    triggerSingleSync(forceImmediate = true)
    if (isForegrounded) {
      ensurePeriodicForegroundLoop()
    }
  }

  /**
   * Called when the active local Wi-Fi / Ethernet network disconnects.
   */
  fun onNetworkLost() {
    isNetworkAvailable = false
    hasConfirmedLiveConnection = false
    onInvalidateCachedSession()
    reconnectRequested.set(false)
    cancelPendingRetries()
    _liveState.value = if (hasApprovedPairing()) {
      OwnerLiveConnectionState.NETWORK_UNAVAILABLE
    } else {
      resolveIdleLiveState()
    }
    diagnostics.record(
      SyncDiagnosticStage.DEVICE_SESSION_STATE,
      false,
      "Local network lost; cleared stale session and paused retries.",
    )
  }

  /**
   * Called on Activity start/resume to resume pending uploads & catalog pull after app restart
   * or background return, and to keep lightweight foreground periodic reconciliation running.
   */
  fun onAppForegrounded() {
    isForegrounded = true
    if (currentEligibleSession() == null) {
      _liveState.value = resolveIdleLiveState()
      return
    }
    if (!isNetworkAvailable) {
      _liveState.value = OwnerLiveConnectionState.NETWORK_UNAVAILABLE
      return
    }
    ensurePeriodicForegroundLoop()
    val now = clockMs()
    if (lastAttemptEpochMs > 0L && now - lastAttemptEpochMs < minForegroundIntervalMs) {
      return
    }
    retryAttempt.set(0)
    triggerSingleSync(forceImmediate = true)
  }

  /**
   * Called when the app moves to background (`onStop`) to cancel active retries and periodic polling.
   */
  fun cancelPendingRetries() {
    isForegrounded = false
    synchronized(jobLock) {
      activeJob?.cancel()
      activeJob = null
      periodicJob?.cancel()
      periodicJob = null
    }
    if (!running.get()) {
      _isSyncing.value = false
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

  private fun ensurePeriodicForegroundLoop() {
    if (foregroundPollIntervalMs <= 0L) return
    synchronized(jobLock) {
      if (periodicJob?.isActive == true) return
      periodicJob = scope.launch(dispatcher) {
        while (isActive && isForegrounded) {
          pollDelayFn(foregroundPollIntervalMs)
          if (!isActive || !isForegrounded) break
          if (!isNetworkAvailable) {
            _liveState.value = if (hasApprovedPairing()) {
              OwnerLiveConnectionState.NETWORK_UNAVAILABLE
            } else {
              resolveIdleLiveState()
            }
            continue
          }
          val cfg = identityStore.loadConfig()
          if (!cfg.hasPinnedOwner || cfg.deviceStatus != OwnerV2DeviceStatus.APPROVED) {
            _liveState.value = resolveIdleLiveState()
            break
          }
          if (currentEligibleSession() == null) {
            _liveState.value = resolveIdleLiveState()
            continue
          }
          if (!running.get()) {
            triggerSingleSync(forceImmediate = false)
          }
        }
      }
    }
  }

  fun triggerSingleSync(forceImmediate: Boolean = false) {
    if (currentEligibleSession() == null) {
      _liveState.value = resolveIdleLiveState()
      return
    }
    if (!isNetworkAvailable && !forceImmediate) {
      _liveState.value = OwnerLiveConnectionState.NETWORK_UNAVAILABLE
      return
    }
    synchronized(jobLock) {
      if (running.get()) return
      if (!forceImmediate && activeJob?.isActive == true) return
      activeJob?.cancel()
      activeJob = scope.launch(dispatcher) {
        executeWithBoundedBackoff()
      }
    }
  }

  /**
   * Allows manual sync callers (e.g., SyncViewModel) to mirror an explicit completed sync result
   * into the shared live connection state immediately.
   */
  fun recordManualSyncResult(result: SyncRunResult) {
    when (result) {
      is SyncRunResult.Completed -> {
        hasConfirmedLiveConnection = true
        retryAttempt.set(0)
        _lastSuccessfulSyncEpochMs.value = result.syncedAtEpochMs
        _lastErrorMessage.value = null
        _liveState.value = OwnerLiveConnectionState.CONNECTED
      }
      is SyncRunResult.AuthRequired,
      is SyncRunResult.BusinessVerificationFailed,
      -> {
        hasConfirmedLiveConnection = false
        _lastErrorMessage.value = when (result) {
          is SyncRunResult.AuthRequired -> result.reason
          is SyncRunResult.BusinessVerificationFailed -> result.reason
          else -> null
        }
        _liveState.value = if (hasApprovedPairing()) {
          OwnerLiveConnectionState.AUTHENTICATION_FAILED
        } else {
          OwnerLiveConnectionState.PAIRING_REQUIRED
        }
      }
      is SyncRunResult.PartialFailure -> {
        hasConfirmedLiveConnection = false
        _lastErrorMessage.value = result.message
        _liveState.value = if (isNetworkAvailable) {
          OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED
        } else {
          OwnerLiveConnectionState.NETWORK_UNAVAILABLE
        }
      }
      is SyncRunResult.Unavailable -> {
        hasConfirmedLiveConnection = false
        _lastErrorMessage.value = result.reason
        _liveState.value = resolveIdleLiveState()
      }
      is SyncRunResult.BlockedDebugSession -> {
        hasConfirmedLiveConnection = false
        _liveState.value = OwnerLiveConnectionState.PAIRING_REQUIRED
      }
      SyncRunResult.AlreadyRunning -> Unit
    }
  }

  private suspend fun executeWithBoundedBackoff() {
    if (!running.compareAndSet(false, true)) return
    _isSyncing.value = true
    try {
      while (true) {
        reconnectRequested.set(false)
        val activeSession = currentEligibleSession()
        if (activeSession == null) {
          hasConfirmedLiveConnection = false
          _liveState.value = resolveIdleLiveState()
          break
        }
        _liveState.value = if (hasConfirmedLiveConnection || retryAttempt.get() == 0) {
          OwnerLiveConnectionState.CONNECTING
        } else {
          OwnerLiveConnectionState.RECONNECTING
        }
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
            hasConfirmedLiveConnection = true
            _lastSuccessfulSyncEpochMs.value = result.syncedAtEpochMs
            _lastErrorMessage.value = null
            _liveState.value = OwnerLiveConnectionState.CONNECTED
            break
          }

          is SyncRunResult.AuthRequired -> {
            retryAttempt.set(0)
            hasConfirmedLiveConnection = false
            _lastErrorMessage.value = result.reason
            _liveState.value = if (hasApprovedPairing()) {
              OwnerLiveConnectionState.AUTHENTICATION_FAILED
            } else {
              OwnerLiveConnectionState.PAIRING_REQUIRED
            }
            break
          }

          is SyncRunResult.BusinessVerificationFailed -> {
            retryAttempt.set(0)
            hasConfirmedLiveConnection = false
            _lastErrorMessage.value = result.reason
            _liveState.value = OwnerLiveConnectionState.AUTHENTICATION_FAILED
            break
          }

          is SyncRunResult.BlockedDebugSession -> {
            retryAttempt.set(0)
            hasConfirmedLiveConnection = false
            _liveState.value = OwnerLiveConnectionState.PAIRING_REQUIRED
            break
          }

          SyncRunResult.AlreadyRunning -> break

          is SyncRunResult.Unavailable,
          is SyncRunResult.PartialFailure,
          -> {
            hasConfirmedLiveConnection = false
            val errorMsg = when (result) {
              is SyncRunResult.Unavailable -> result.reason
              is SyncRunResult.PartialFailure -> result.message
              else -> null
            }
            _lastErrorMessage.value = errorMsg

            // Stop retrying if Owner pairing was revoked/unpaired while running.
            if (currentEligibleSession() == null) {
              _liveState.value = resolveIdleLiveState()
              break
            }
            // Do not spin endlessly on permanent owner rejections with 0 transient failures.
            if (result is SyncRunResult.PartialFailure && result.failedCount == 0 && result.rejectedCount > 0) {
              retryAttempt.set(0)
              _liveState.value = OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED
              break
            }
            if (!isNetworkAvailable) {
              _liveState.value = OwnerLiveConnectionState.NETWORK_UNAVAILABLE
              break
            }
            val attempt = retryAttempt.incrementAndGet()
            if (attempt > maxRetryAttempts) {
              _liveState.value = OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED
              diagnostics.record(
                SyncDiagnosticStage.UI_REFRESH_COMPLETE,
                false,
                "Fast retry window exhausted ($maxRetryAttempts attempts); foreground periodic reconciliation will keep checking.",
              )
              break
            }
            val retryAfterSeconds = when (result) {
              is SyncRunResult.Unavailable -> result.retryAfterSeconds
              is SyncRunResult.PartialFailure -> result.retryAfterSeconds
              else -> null
            }
            val isRecovery = when (result) {
              is SyncRunResult.Unavailable -> result.isRecoveryInProgress
              is SyncRunResult.PartialFailure -> result.isRecoveryInProgress
              else -> false
            }
            val baseDelayMs = computeBackoffWithJitterMs(attempt)
            val delayMs = if (retryAfterSeconds != null && retryAfterSeconds > 0) {
              maxOf(baseDelayMs, retryAfterSeconds * 1_000L).coerceAtMost(maxBackoffMs)
            } else {
              baseDelayMs
            }
            _liveState.value = OwnerLiveConnectionState.RECONNECTING
            diagnostics.record(
              SyncDiagnosticStage.TCP_HTTP_CONNECT,
              false,
              if (isRecovery) {
                "Owner recovery in progress (503); retry $attempt/$maxRetryAttempts in ${delayMs}ms"
              } else {
                "Transient sync failure; retry $attempt/$maxRetryAttempts in ${delayMs}ms"
              },
            )
            delayFn(delayMs)
          }
        }
      }
    } finally {
      _isSyncing.value = false
      running.set(false)
    }
  }

  private fun hasApprovedPairing(): Boolean {
    val cfg = identityStore.loadConfig()
    return cfg.hasPinnedOwner && cfg.deviceStatus == OwnerV2DeviceStatus.APPROVED
  }

  private fun resolveIdleLiveState(preserveAuthFailure: Boolean = false): OwnerLiveConnectionState {
    val active = sessionProvider()
    if (active == null || active.source != SessionSource.OWNER_AUTHENTICATED || active.businessId.isNullOrBlank()) {
      return OwnerLiveConnectionState.PAIRING_REQUIRED
    }
    val cfg = identityStore.loadConfig()
    return when {
      !cfg.hasPinnedOwner || cfg.deviceStatus == OwnerV2DeviceStatus.NOT_PAIRED ->
        OwnerLiveConnectionState.PAIRING_REQUIRED
      cfg.deviceStatus == OwnerV2DeviceStatus.REVOKED ->
        OwnerLiveConnectionState.AUTHENTICATION_FAILED
      cfg.deviceStatus == OwnerV2DeviceStatus.PENDING_APPROVAL ->
        OwnerLiveConnectionState.PAIRING_REQUIRED
      preserveAuthFailure ->
        OwnerLiveConnectionState.AUTHENTICATION_FAILED
      !isNetworkAvailable ->
        OwnerLiveConnectionState.NETWORK_UNAVAILABLE
      hasConfirmedLiveConnection ->
        OwnerLiveConnectionState.CONNECTED
      else ->
        OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED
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
    const val DEFAULT_FOREGROUND_POLL_INTERVAL_MS = 30_000L
  }
}
