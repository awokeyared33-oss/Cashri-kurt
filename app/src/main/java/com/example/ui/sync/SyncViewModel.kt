package com.example.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sync.OwnerSyncCoordinator
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.sync.BusinessIdentityCheck
import com.example.domain.sync.BusinessIdentityVerifier
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncDisplayState
import com.example.domain.sync.OwnerAuthStatus
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.SyncCountsSnapshot
import com.example.domain.sync.SyncRunResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SyncUiState(
  val connectionStatus: OwnerConnectionStatus = OwnerConnectionStatus.NOT_CONNECTED,
  val verificationStatus: BusinessVerificationStatus = BusinessVerificationStatus.UNVERIFIED,
  val authStatus: OwnerAuthStatus = OwnerAuthStatus.UNCONFIGURED,
  val catalogSyncState: CatalogSyncDisplayState = CatalogSyncDisplayState.UNAVAILABLE,
  val isPairingContractConfigured: Boolean = false,
  val isSyncContractConfigured: Boolean = false,
  val unavailableReason: String? = null,
  val isDebugPreviewSession: Boolean = false,
  val activeBusinessId: String? = null,
  val pairedBusinessId: String? = null,
  val pairedBusinessName: String? = null,
  val counts: SyncCountsSnapshot = SyncCountsSnapshot(),
  val lastSuccessfulSyncEpochMs: Long? = null,
  val lastCatalogSyncEpochMs: Long? = null,
  val lastErrorSummary: String? = null,
  val statusFeedback: String? = null,
  val isFeedbackError: Boolean = false,
  val isSyncing: Boolean = false,
  val isPairingInProgress: Boolean = false,
  val isPairingDialogVisible: Boolean = false,
  val isUnpairDialogVisible: Boolean = false,
  val pairingPayloadInput: String = "",
) {
  val canSyncNow: Boolean
    get() = isSyncContractConfigured &&
      !isDebugPreviewSession &&
      connectionStatus == OwnerConnectionStatus.CONNECTED &&
      !isSyncing

  val canRetryFailed: Boolean
    get() = canSyncNow && counts.failedCount > 0

  val canUnpair: Boolean
    get() = pairedBusinessId != null && !isSyncing

  val canSubmitPairing: Boolean
    get() = isPairingContractConfigured &&
      !isDebugPreviewSession &&
      !isPairingInProgress &&
      pairingPayloadInput.isNotBlank()
}

/**
 * ViewModel for the Batch 7 Sync tab.
 * Never fabricates connection status, sync timestamps, or Owner acknowledgments.
 */
class SyncViewModel(
  private val coordinator: OwnerSyncCoordinator,
  private val activeSession: CashierSession?,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

  private val businessId = activeSession?.businessId?.trim().orEmpty()
  private val isDebugPreview = activeSession?.source == SessionSource.DEBUG_PREVIEW

  private val _uiState = MutableStateFlow(
    SyncUiState(
      isPairingContractConfigured = coordinator.isPairingContractConfigured,
      isSyncContractConfigured = coordinator.isSyncContractConfigured,
      unavailableReason = coordinator.unavailableContractReason,
      isDebugPreviewSession = isDebugPreview,
      activeBusinessId = businessId.ifBlank { null },
      authStatus = resolveInitialAuthStatus(),
      catalogSyncState = resolveInitialCatalogState(lastCatalogSyncMs = null),
    ),
  )
  val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

  init {
    viewModelScope.launch {
      if (businessId.isNotBlank()) {
        runCatching { coordinator.recoverStaleEntries(businessId) }
      }
      val loaded = runCatching { coordinator.loadSnapshot() }.getOrDefault(OwnerPairingSnapshot())
      applySnapshot(loaded)
    }

    viewModelScope.launch {
      coordinator.observeSnapshot()
        .catch { /* keep existing honest state on read failure */ }
        .collect { snapshot ->
          applySnapshot(snapshot)
        }
    }

    if (businessId.isNotBlank()) {
      viewModelScope.launch {
        coordinator.observeCounts(businessId)
          .catch { /* keep zero/previous counts safely */ }
          .collect { counts ->
            _uiState.update { it.copy(counts = counts) }
          }
      }
    }
  }

  private fun resolveInitialAuthStatus(): OwnerAuthStatus = when {
    activeSession == null -> OwnerAuthStatus.SIGNED_OUT
    isDebugPreview -> OwnerAuthStatus.DEBUG_PREVIEW_BLOCKED
    activeSession.expiresAtEpochMs != null && clockMs() >= activeSession.expiresAtEpochMs ->
      OwnerAuthStatus.EXPIRED
    !coordinator.isPairingContractConfigured && !coordinator.isSyncContractConfigured ->
      OwnerAuthStatus.UNCONFIGURED
    else -> OwnerAuthStatus.AUTHENTICATED
  }

  private fun resolveInitialCatalogState(lastCatalogSyncMs: Long?): CatalogSyncDisplayState = when {
    isDebugPreview -> CatalogSyncDisplayState.BLOCKED_DEBUG
    !coordinator.isSyncContractConfigured -> CatalogSyncDisplayState.UNAVAILABLE
    lastCatalogSyncMs != null -> CatalogSyncDisplayState.SYNCED
    else -> CatalogSyncDisplayState.NOT_SYNCED
  }

  private fun applySnapshot(snapshot: OwnerPairingSnapshot) {
    val now = clockMs()
    val record = snapshot.pairingRecord
    val meta = snapshot.syncMetadata

    val (connStatus, verStatus, authStatus) = when {
      activeSession == null -> Triple(
        OwnerConnectionStatus.NOT_CONNECTED,
        BusinessVerificationStatus.UNVERIFIED,
        OwnerAuthStatus.SIGNED_OUT,
      )
      isDebugPreview -> Triple(
        OwnerConnectionStatus.NOT_CONNECTED,
        BusinessVerificationStatus.UNVERIFIED,
        OwnerAuthStatus.DEBUG_PREVIEW_BLOCKED,
      )
      record == null -> {
        val status = if (!coordinator.isPairingContractConfigured) {
          OwnerConnectionStatus.NOT_CONNECTED
        } else {
          OwnerConnectionStatus.NOT_CONNECTED
        }
        Triple(
          status,
          BusinessVerificationStatus.UNVERIFIED,
          if (!coordinator.isPairingContractConfigured) {
            OwnerAuthStatus.UNCONFIGURED
          } else {
            OwnerAuthStatus.AUTHENTICATED
          },
        )
      }
      else -> {
        when (val check = BusinessIdentityVerifier.verifyForSync(activeSession, record, now)) {
          is BusinessIdentityCheck.Verified -> {
            if (!coordinator.isSyncContractConfigured) {
              Triple(
                OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
                BusinessVerificationStatus.VERIFIED,
                OwnerAuthStatus.AUTHENTICATED,
              )
            } else {
              Triple(
                OwnerConnectionStatus.CONNECTED,
                BusinessVerificationStatus.VERIFIED,
                OwnerAuthStatus.AUTHENTICATED,
              )
            }
          }
          is BusinessIdentityCheck.Rejected -> Triple(
            check.status,
            check.verificationStatus,
            if (check.status == OwnerConnectionStatus.AUTH_EXPIRED) {
              OwnerAuthStatus.EXPIRED
            } else {
              OwnerAuthStatus.AUTHENTICATED
            },
          )
        }
      }
    }

    _uiState.update { current ->
      current.copy(
        connectionStatus = if (current.isPairingInProgress) {
          OwnerConnectionStatus.PAIRING_IN_PROGRESS
        } else {
          connStatus
        },
        verificationStatus = verStatus,
        authStatus = authStatus,
        catalogSyncState = if (current.isSyncing) {
          CatalogSyncDisplayState.SYNCING
        } else {
          resolveInitialCatalogState(meta.lastCatalogSyncEpochMs)
        },
        pairedBusinessId = record?.pairedBusinessId,
        pairedBusinessName = record?.pairedBusinessName,
        lastSuccessfulSyncEpochMs = meta.lastSuccessfulSyncEpochMs,
        lastCatalogSyncEpochMs = meta.lastCatalogSyncEpochMs,
        lastErrorSummary = meta.lastSyncErrorSummary,
      )
    }
  }

  fun onOpenPairingDialog() {
    _uiState.update {
      it.copy(
        isPairingDialogVisible = true,
        pairingPayloadInput = "",
        statusFeedback = null,
      )
    }
  }

  fun onDismissPairingDialog() {
    _uiState.update {
      it.copy(
        isPairingDialogVisible = false,
        pairingPayloadInput = "",
      )
    }
  }

  fun onPairingPayloadChange(value: String) {
    _uiState.update { it.copy(pairingPayloadInput = value) }
  }

  fun onSubmitPairing() {
    val payload = _uiState.value.pairingPayloadInput.trim()
    val session = activeSession
    if (!coordinator.isPairingContractConfigured ||
      isDebugPreview ||
      session == null ||
      session.source != SessionSource.OWNER_AUTHENTICATED ||
      session.cashierId.isBlank()
    ) {
      return
    }
    if (session.expiresAtEpochMs != null && clockMs() >= session.expiresAtEpochMs) {
      _uiState.update {
        it.copy(
          connectionStatus = OwnerConnectionStatus.AUTH_EXPIRED,
          authStatus = OwnerAuthStatus.EXPIRED,
          statusFeedback = "Your cashier session has expired. Please sign in again.",
          isFeedbackError = true,
        )
      }
      return
    }
    if (payload.isEmpty()) return

    viewModelScope.launch {
      _uiState.update {
        it.copy(
          isPairingInProgress = true,
          connectionStatus = OwnerConnectionStatus.PAIRING_IN_PROGRESS,
          statusFeedback = null,
          isFeedbackError = false,
        )
      }
      val result = coordinator.pairWithOwner(session, payload)
      _uiState.update { current ->
        when (result) {
          is OwnerPairingResult.Paired -> current.copy(
            isPairingInProgress = false,
            isPairingDialogVisible = false,
            pairingPayloadInput = "",
            connectionStatus = if (coordinator.isSyncContractConfigured) {
              OwnerConnectionStatus.CONNECTED
            } else {
              OwnerConnectionStatus.CONNECTION_UNAVAILABLE
            },
            verificationStatus = BusinessVerificationStatus.VERIFIED,
            pairedBusinessId = result.pairingRecord.pairedBusinessId,
            pairedBusinessName = result.pairingRecord.pairedBusinessName,
            statusFeedback = "Owner pairing verified.",
            isFeedbackError = false,
          )
          is OwnerPairingResult.InProgress -> current.copy(
            isPairingInProgress = true,
            connectionStatus = OwnerConnectionStatus.PAIRING_IN_PROGRESS,
            statusFeedback = result.statusMessage,
            isFeedbackError = false,
          )
          is OwnerPairingResult.Rejected -> current.copy(
            isPairingInProgress = false,
            connectionStatus = OwnerConnectionStatus.PAIRING_REJECTED,
            statusFeedback = result.reason,
            isFeedbackError = true,
          )
          is OwnerPairingResult.BusinessVerificationFailed -> current.copy(
            isPairingInProgress = false,
            connectionStatus = OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
            verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
            statusFeedback = result.reason,
            isFeedbackError = true,
          )
          is OwnerPairingResult.AuthExpired -> current.copy(
            isPairingInProgress = false,
            connectionStatus = OwnerConnectionStatus.AUTH_EXPIRED,
            authStatus = OwnerAuthStatus.EXPIRED,
            statusFeedback = result.reason,
            isFeedbackError = true,
          )
          is OwnerPairingResult.Unavailable -> current.copy(
            isPairingInProgress = false,
            connectionStatus = OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
            statusFeedback = result.reason,
            isFeedbackError = true,
          )
        }
      }
    }
  }

  fun onRequestUnpair() {
    _uiState.update { it.copy(isUnpairDialogVisible = true) }
  }

  fun onDismissUnpairDialog() {
    _uiState.update { it.copy(isUnpairDialogVisible = false) }
  }

  fun onConfirmUnpair() {
    viewModelScope.launch {
      _uiState.update { it.copy(isUnpairDialogVisible = false) }
      coordinator.unpair(activeSession)
      _uiState.update {
        it.copy(
          statusFeedback = "Disconnected from Owner.",
          isFeedbackError = false,
        )
      }
    }
  }

  fun onSyncNow() {
    runSync(includeFailedRetry = false)
  }

  fun onRetryFailed() {
    runSync(includeFailedRetry = true)
  }

  fun clearFeedback() {
    _uiState.update { it.copy(statusFeedback = null, isFeedbackError = false) }
  }

  private fun runSync(includeFailedRetry: Boolean) {
    if (_uiState.value.isSyncing) return
    viewModelScope.launch {
      _uiState.update {
        it.copy(
          isSyncing = true,
          catalogSyncState = if (coordinator.isSyncContractConfigured && !isDebugPreview) {
            CatalogSyncDisplayState.SYNCING
          } else {
            it.catalogSyncState
          },
          statusFeedback = null,
          isFeedbackError = false,
        )
      }
      val result = if (includeFailedRetry) {
        coordinator.retryFailed(activeSession)
      } else {
        coordinator.syncNow(activeSession)
      }
      _uiState.update { current ->
        when (result) {
          is SyncRunResult.Completed -> {
            val totalAccepted = result.acceptedCount + result.duplicateAcceptedCount
            current.copy(
              isSyncing = false,
              lastSuccessfulSyncEpochMs = result.syncedAtEpochMs,
              lastErrorSummary = null,
              catalogSyncState = CatalogSyncDisplayState.SYNCED,
              statusFeedback = if (totalAccepted == 0 && result.catalogUpdatedCount == 0) {
                "Everything is up to date."
              } else {
                "Synced $totalAccepted sale(s), ${result.catalogUpdatedCount} catalog item(s)."
              },
              isFeedbackError = false,
            )
          }
          is SyncRunResult.PartialFailure -> current.copy(
            isSyncing = false,
            lastErrorSummary = result.message,
            catalogSyncState = CatalogSyncDisplayState.FAILED,
            statusFeedback = result.message,
            isFeedbackError = true,
          )
          is SyncRunResult.Unavailable -> current.copy(
            isSyncing = false,
            catalogSyncState = CatalogSyncDisplayState.UNAVAILABLE,
            statusFeedback = result.reason,
            isFeedbackError = false,
          )
          is SyncRunResult.AuthRequired -> current.copy(
            isSyncing = false,
            connectionStatus = OwnerConnectionStatus.AUTH_EXPIRED,
            authStatus = OwnerAuthStatus.EXPIRED,
            statusFeedback = result.reason,
            isFeedbackError = true,
          )
          is SyncRunResult.BusinessVerificationFailed -> current.copy(
            isSyncing = false,
            connectionStatus = OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
            verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
            statusFeedback = result.reason,
            isFeedbackError = true,
          )
          is SyncRunResult.BlockedDebugSession -> current.copy(
            isSyncing = false,
            catalogSyncState = CatalogSyncDisplayState.BLOCKED_DEBUG,
            statusFeedback = result.reason,
            isFeedbackError = false,
          )
          SyncRunResult.AlreadyRunning -> current.copy(isSyncing = false)
        }
      }
    }
  }

  class Factory(
    private val coordinator: OwnerSyncCoordinator,
    private val activeSession: CashierSession?,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
      SyncViewModel(coordinator = coordinator, activeSession = activeSession) as T
  }
}
