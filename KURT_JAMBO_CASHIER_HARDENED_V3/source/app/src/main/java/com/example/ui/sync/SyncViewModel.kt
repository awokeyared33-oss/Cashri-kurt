package com.example.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sync.OwnerSyncCoordinator
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2IdentityStore
import com.example.data.sync.v2.OwnerV2PairingParseResult
import com.example.data.sync.v2.OwnerV2QrPairing
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.sync.BusinessIdentityCheck
import com.example.domain.sync.BusinessIdentityVerifier
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncDisplayState
import com.example.domain.sync.OwnerAuthStatus
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerLiveConnectionState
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
  val liveConnectionState: OwnerLiveConnectionState = OwnerLiveConnectionState.PAIRING_REQUIRED,
  val hasLiveConnectionFeed: Boolean = false,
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
  val ownerDeviceStatus: OwnerV2DeviceStatus = OwnerV2DeviceStatus.NOT_PAIRED,
  val pairedHostDisplay: String? = null,
  val isQrScannerVisible: Boolean = false,
  val isManualPairingMode: Boolean = false,
  val manualHost: String = "",
  val manualPort: String = "8089",
  val manualBusinessId: String = "",
  val manualPublicKey: String = "",
  val manualPairingToken: String = "",
  val manualOwnerPin: String = "",
  val pairingConflictMessage: String? = null,
  val pendingConflictPayload: String? = null,
) {
  val canSyncNow: Boolean
    get() = isSyncContractConfigured &&
      !isDebugPreviewSession &&
      verificationStatus == BusinessVerificationStatus.VERIFIED &&
      ownerDeviceStatus != OwnerV2DeviceStatus.PENDING_APPROVAL &&
      ownerDeviceStatus != OwnerV2DeviceStatus.REVOKED &&
      (
        connectionStatus == OwnerConnectionStatus.CONNECTED ||
          (hasLiveConnectionFeed &&
            liveConnectionState != OwnerLiveConnectionState.PAIRING_REQUIRED &&
            pairedBusinessId != null)
        ) &&
      !isSyncing

  val canRetryFailed: Boolean
    get() = canSyncNow && counts.failedCount > 0

  val canUnpair: Boolean
    get() = (pairedBusinessId != null || ownerDeviceStatus != OwnerV2DeviceStatus.NOT_PAIRED) && !isSyncing

  val canSubmitPairing: Boolean
    get() = isPairingContractConfigured &&
      !isDebugPreviewSession &&
      !isPairingInProgress &&
      if (isManualPairingMode) {
        manualHost.isNotBlank() &&
          manualBusinessId.isNotBlank() &&
          manualPublicKey.isNotBlank() &&
          (manualPairingToken.isNotBlank() || manualOwnerPin.isNotBlank())
      } else {
        pairingPayloadInput.isNotBlank()
      }
}

/**
 * ViewModel for the Batch 7 Sync tab.
 * Never fabricates connection status, sync timestamps, or Owner acknowledgments.
 */
class SyncViewModel(
  private val coordinator: OwnerSyncCoordinator,
  private val activeSession: CashierSession?,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val ownerV2IdentityStore: OwnerV2IdentityStore? = null,
  private val liveConnectionStateFlow: StateFlow<OwnerLiveConnectionState>? = null,
  private val onManualSyncResult: ((SyncRunResult) -> Unit)? = null,
  private val onPairingStateChanged: (() -> Unit)? = null,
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
      liveConnectionState = liveConnectionStateFlow?.value ?: OwnerLiveConnectionState.PAIRING_REQUIRED,
      hasLiveConnectionFeed = liveConnectionStateFlow != null,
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

    liveConnectionStateFlow?.let { flow ->
      viewModelScope.launch {
        flow.collect { liveState ->
          _uiState.update { current ->
            val updatedConn = when {
              current.isPairingInProgress -> OwnerConnectionStatus.PAIRING_IN_PROGRESS
              liveState == OwnerLiveConnectionState.CONNECTED &&
                current.verificationStatus == BusinessVerificationStatus.VERIFIED ->
                OwnerConnectionStatus.CONNECTED
              liveState == OwnerLiveConnectionState.AUTHENTICATION_FAILED ->
                OwnerConnectionStatus.AUTH_EXPIRED
              liveState == OwnerLiveConnectionState.PAIRING_REQUIRED ->
                OwnerConnectionStatus.NOT_CONNECTED
              else -> OwnerConnectionStatus.CONNECTION_UNAVAILABLE
            }
            current.copy(
              liveConnectionState = liveState,
              connectionStatus = updatedConn,
            )
          }
        }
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
            val live = liveConnectionStateFlow?.value
            val resolvedStatus = when {
              !coordinator.isSyncContractConfigured -> OwnerConnectionStatus.CONNECTION_UNAVAILABLE
              liveConnectionStateFlow != null && live != OwnerLiveConnectionState.CONNECTED ->
                OwnerConnectionStatus.CONNECTION_UNAVAILABLE
              else -> OwnerConnectionStatus.CONNECTED
            }
            Triple(
              resolvedStatus,
              BusinessVerificationStatus.VERIFIED,
              OwnerAuthStatus.AUTHENTICATED,
            )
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

    val v2Cfg = ownerV2IdentityStore?.loadConfig()
    val hostDisplay = v2Cfg?.takeIf { it.ownerHost.isNotBlank() }?.let { "${it.ownerHost}:${it.ownerPort}" }
    val v2Status = v2Cfg?.deviceStatus ?: when {
      record?.isRevoked == true -> OwnerV2DeviceStatus.REVOKED
      record != null && record.verificationStatus == BusinessVerificationStatus.VERIFIED ->
        OwnerV2DeviceStatus.APPROVED
      else -> OwnerV2DeviceStatus.NOT_PAIRED
    }
    val derivedLiveState = liveConnectionStateFlow?.value ?: when {
      connStatus == OwnerConnectionStatus.CONNECTED -> OwnerLiveConnectionState.CONNECTED
      connStatus == OwnerConnectionStatus.PAIRING_IN_PROGRESS -> OwnerLiveConnectionState.CONNECTING
      connStatus == OwnerConnectionStatus.AUTH_EXPIRED ||
        connStatus == OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED ||
        connStatus == OwnerConnectionStatus.PAIRING_REJECTED ||
        v2Status == OwnerV2DeviceStatus.REVOKED -> OwnerLiveConnectionState.AUTHENTICATION_FAILED
      record == null || v2Status == OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerLiveConnectionState.PAIRING_REQUIRED
      else -> OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED
    }

    _uiState.update { current ->
      current.copy(
        connectionStatus = if (current.isPairingInProgress) {
          OwnerConnectionStatus.PAIRING_IN_PROGRESS
        } else {
          connStatus
        },
        liveConnectionState = derivedLiveState,
        verificationStatus = verStatus,
        authStatus = authStatus,
        catalogSyncState = if (current.isSyncing) {
          CatalogSyncDisplayState.SYNCING
        } else {
          resolveInitialCatalogState(meta.lastCatalogSyncEpochMs)
        },
        pairedBusinessId = record?.pairedBusinessId ?: v2Cfg?.businessId?.takeIf { it.isNotBlank() },
        pairedBusinessName = record?.pairedBusinessName ?: v2Cfg?.businessName?.takeIf { it.isNotBlank() },
        ownerDeviceStatus = v2Status,
        pairedHostDisplay = hostDisplay,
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
        isManualPairingMode = false,
        manualBusinessId = it.activeBusinessId.orEmpty(),
        statusFeedback = null,
      )
    }
  }

  fun onDismissPairingDialog() {
    _uiState.update {
      it.copy(
        isPairingDialogVisible = false,
        isQrScannerVisible = false,
        pairingPayloadInput = "",
        manualPairingToken = "",
        manualOwnerPin = "",
      )
    }
  }

  fun onOpenQrScanner() {
    _uiState.update { it.copy(isQrScannerVisible = true, statusFeedback = null) }
  }

  fun onDismissQrScanner() {
    _uiState.update { it.copy(isQrScannerVisible = false) }
  }

  fun onQrCodeScanned(qrContent: String) {
    val clean = qrContent.trim()
    _uiState.update {
      it.copy(
        isQrScannerVisible = false,
        isManualPairingMode = false,
        pairingPayloadInput = clean,
      )
    }
    if (clean.isNotEmpty()) {
      submitPairingPayload(clean)
    }
  }

  fun onSetManualPairingMode(enabled: Boolean) {
    _uiState.update {
      it.copy(
        isManualPairingMode = enabled,
        statusFeedback = null,
        isFeedbackError = false,
      )
    }
  }

  fun onManualHostChange(value: String) = _uiState.update { it.copy(manualHost = value) }
  fun onManualPortChange(value: String) = _uiState.update { it.copy(manualPort = value) }
  fun onManualBusinessIdChange(value: String) = _uiState.update { it.copy(manualBusinessId = value) }
  fun onManualPublicKeyChange(value: String) = _uiState.update { it.copy(manualPublicKey = value) }
  fun onManualPairingTokenChange(value: String) = _uiState.update { it.copy(manualPairingToken = value) }
  fun onManualOwnerPinChange(value: String) = _uiState.update { it.copy(manualOwnerPin = value) }

  fun onPairingPayloadChange(value: String) {
    _uiState.update { it.copy(pairingPayloadInput = value) }
  }

  fun onConfirmReplaceExistingOwner() {
    val pending = _uiState.value.pendingConflictPayload ?: return
    _uiState.update { it.copy(pairingConflictMessage = null, pendingConflictPayload = null) }
    val replacedPayload = when (val p = OwnerV2QrPairing.parsePairingPayload(pending)) {
      is OwnerV2PairingParseResult.Valid ->
        OwnerV2QrPairing.encodeManualPayloadJson(p.data.copy(allowReplaceExistingOwner = true))
      is OwnerV2PairingParseResult.ConflictExistingOwner ->
        OwnerV2QrPairing.encodeManualPayloadJson(p.data.copy(allowReplaceExistingOwner = true))
      is OwnerV2PairingParseResult.Invalid -> pending
    }
    submitPairingPayload(replacedPayload)
  }

  fun onDismissConflictDialog() {
    _uiState.update { it.copy(pairingConflictMessage = null, pendingConflictPayload = null) }
  }

  fun onCheckApprovalStatus() {
    val session = activeSession ?: return
    if (isDebugPreview || !coordinator.isPairingContractConfigured || _uiState.value.isPairingInProgress) return
    viewModelScope.launch {
      _uiState.update { it.copy(isPairingInProgress = true, statusFeedback = null, isFeedbackError = false) }
      val result = coordinator.checkApprovalStatus(session)
      if (result == null) {
        _uiState.update { it.copy(isPairingInProgress = false) }
        return@launch
      }
      applyPairingResult(result, originalPayload = "")
    }
  }

  fun onSubmitPairing() {
    val current = _uiState.value
    val payload = if (current.isManualPairingMode) {
      val parsed = OwnerV2QrPairing.fromManualFields(
        host = current.manualHost,
        portRaw = current.manualPort,
        businessId = current.manualBusinessId,
        ownerPublicKey = current.manualPublicKey,
        pairingToken = current.manualPairingToken,
        ownerPin = current.manualOwnerPin,
      )
      when (parsed) {
        is OwnerV2PairingParseResult.Valid -> OwnerV2QrPairing.encodeManualPayloadJson(parsed.data)
        is OwnerV2PairingParseResult.ConflictExistingOwner -> OwnerV2QrPairing.encodeManualPayloadJson(parsed.data)
        is OwnerV2PairingParseResult.Invalid -> {
          _uiState.update { it.copy(statusFeedback = parsed.reason, isFeedbackError = true) }
          return
        }
      }
    } else {
      current.pairingPayloadInput.trim()
    }
    submitPairingPayload(payload)
  }

  private fun submitPairingPayload(payload: String) {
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
      applyPairingResult(result, originalPayload = payload)
    }
  }

  private fun applyPairingResult(result: OwnerPairingResult, originalPayload: String) {
    val v2Cfg = ownerV2IdentityStore?.loadConfig()
    val hostDisplay = v2Cfg?.takeIf { it.ownerHost.isNotBlank() }?.let { "${it.ownerHost}:${it.ownerPort}" }
    _uiState.update { current ->
      when (result) {
        is OwnerPairingResult.Paired -> current.copy(
          isPairingInProgress = false,
          isPairingDialogVisible = false,
          pairingPayloadInput = "",
          manualPairingToken = "",
          manualOwnerPin = "",
          ownerDeviceStatus = OwnerV2DeviceStatus.APPROVED,
          pairedHostDisplay = hostDisplay ?: current.pairedHostDisplay,
          connectionStatus = if (coordinator.isSyncContractConfigured) {
            OwnerConnectionStatus.CONNECTED
          } else {
            OwnerConnectionStatus.CONNECTION_UNAVAILABLE
          },
          verificationStatus = BusinessVerificationStatus.VERIFIED,
          pairedBusinessId = result.pairingRecord.pairedBusinessId,
          pairedBusinessName = result.pairingRecord.pairedBusinessName,
          statusFeedback = "Owner pairing verified over encrypted LAN v2.",
          isFeedbackError = false,
        )
        is OwnerPairingResult.PendingApproval -> current.copy(
          isPairingInProgress = false,
          isPairingDialogVisible = false,
          pairingPayloadInput = "",
          manualPairingToken = "",
          manualOwnerPin = "",
          ownerDeviceStatus = OwnerV2DeviceStatus.PENDING_APPROVAL,
          pairedHostDisplay = hostDisplay ?: current.pairedHostDisplay,
          pairedBusinessId = result.businessId.ifBlank { current.pairedBusinessId },
          pairedBusinessName = result.businessName.ifBlank { current.pairedBusinessName },
          connectionStatus = OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
          statusFeedback = result.statusMessage,
          isFeedbackError = false,
        )
        is OwnerPairingResult.Conflict -> current.copy(
          isPairingInProgress = false,
          isPairingDialogVisible = false,
          pairingConflictMessage = result.message,
          pendingConflictPayload = originalPayload.ifBlank { null },
          statusFeedback = result.message,
          isFeedbackError = true,
        )
        is OwnerPairingResult.InProgress -> current.copy(
          isPairingInProgress = true,
          connectionStatus = OwnerConnectionStatus.PAIRING_IN_PROGRESS,
          statusFeedback = result.statusMessage,
          isFeedbackError = false,
        )
        is OwnerPairingResult.Rejected -> current.copy(
          isPairingInProgress = false,
          ownerDeviceStatus = v2Cfg?.deviceStatus ?: current.ownerDeviceStatus,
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
    onPairingStateChanged?.invoke()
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
      onPairingStateChanged?.invoke()
      _uiState.update {
        it.copy(
          liveConnectionState = OwnerLiveConnectionState.PAIRING_REQUIRED,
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
      onManualSyncResult?.invoke(result)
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
    private val ownerV2IdentityStore: OwnerV2IdentityStore? = null,
    private val liveConnectionStateFlow: StateFlow<OwnerLiveConnectionState>? = null,
    private val onManualSyncResult: ((SyncRunResult) -> Unit)? = null,
    private val onPairingStateChanged: (() -> Unit)? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
      SyncViewModel(
        coordinator = coordinator,
        activeSession = activeSession,
        ownerV2IdentityStore = ownerV2IdentityStore,
        liveConnectionStateFlow = liveConnectionStateFlow,
        onManualSyncResult = onManualSyncResult,
        onPairingStateChanged = onPairingStateChanged,
      ) as T
  }
}
