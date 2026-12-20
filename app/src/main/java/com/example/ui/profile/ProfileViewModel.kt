package com.example.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.staff.StaffAndShiftRepository
import com.example.data.sync.OwnerSyncCoordinator
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.staff.CashierAccessGuard
import com.example.domain.staff.CashierPermissionPolicy
import com.example.domain.staff.FailClosedPermissionPolicy
import com.example.domain.staff.PermissionCheckResult
import com.example.domain.staff.ProtectedOperation
import com.example.domain.staff.ShiftActionResult
import com.example.domain.staff.ShiftSummary
import com.example.domain.sync.BusinessIdentityCheck
import com.example.domain.sync.BusinessIdentityVerifier
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerPairingSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileUiState(
  val activeSession: CashierSession? = null,
  val businessVerificationStatus: BusinessVerificationStatus = BusinessVerificationStatus.UNVERIFIED,
  val ownerConnectionStatus: OwnerConnectionStatus = OwnerConnectionStatus.NOT_CONNECTED,
  val pairedBusinessName: String? = null,
  val activeShiftSummary: ShiftSummary? = null,
  val recentShifts: List<ShiftSummary> = emptyList(),
  val restrictedOperationsCount: Int = ProtectedOperation.entries.size,
  val isPermissionPolicyConfigured: Boolean = false,
  val isShiftBusy: Boolean = false,
  val isEndShiftDialogVisible: Boolean = false,
  val isSwitchCashierDialogVisible: Boolean = false,
  val isLogoutDialogVisible: Boolean = false,
  val isPermissionsDialogVisible: Boolean = false,
  val statusFeedback: String? = null,
  val isFeedbackError: Boolean = false,
) {
  val isDebugPreview: Boolean
    get() = activeSession?.source == SessionSource.DEBUG_PREVIEW

  val canStartShift: Boolean
    get() = activeSession != null && activeShiftSummary == null && !isShiftBusy

  val canEndShift: Boolean
    get() = activeSession != null && activeShiftSummary != null && !isShiftBusy
}

/**
 * ViewModel driving the upgraded Batch 8 Profile tab:
 * cashier identity, business verification, Owner connection status, shift lifecycle,
 * bounded shift history, fail-closed permission status, switch-cashier, and logout.
 */
class ProfileViewModel(
  private val staffAndShiftRepository: StaffAndShiftRepository,
  private val ownerSyncCoordinator: OwnerSyncCoordinator,
  private val activeSession: CashierSession?,
  private val permissionPolicy: CashierPermissionPolicy = FailClosedPermissionPolicy,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

  private val _uiState = MutableStateFlow(
    ProfileUiState(
      activeSession = activeSession,
      isPermissionPolicyConfigured = permissionPolicy.isOwnerPolicyConfigured,
      restrictedOperationsCount = computeRestrictedCount(),
    ),
  )
  val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

  init {
    if (activeSession != null && activeSession.source == SessionSource.OWNER_AUTHENTICATED) {
      viewModelScope.launch {
        runCatching { staffAndShiftRepository.recordAuthenticatedStaff(activeSession) }
      }
    }

    viewModelScope.launch {
      val snapshot = runCatching { ownerSyncCoordinator.loadSnapshot() }
        .getOrDefault(OwnerPairingSnapshot())
      applyOwnerSnapshot(snapshot)
    }

    viewModelScope.launch {
      ownerSyncCoordinator.observeSnapshot()
        .catch { /* keep existing honest status */ }
        .collect { snapshot -> applyOwnerSnapshot(snapshot) }
    }

    if (activeSession != null) {
      viewModelScope.launch {
        staffAndShiftRepository.observeActiveShiftSummary(activeSession)
          .catch { /* keep UI stable */ }
          .collect { summary ->
            _uiState.update { it.copy(activeShiftSummary = summary) }
          }
      }

      viewModelScope.launch {
        staffAndShiftRepository.observeRecentShiftSummaries(activeSession, limit = RECENT_SHIFT_LIMIT)
          .catch { /* keep UI stable */ }
          .collect { summaries ->
            _uiState.update { it.copy(recentShifts = summaries) }
          }
      }
    }
  }

  private fun computeRestrictedCount(): Int = ProtectedOperation.entries.count { op ->
    CashierAccessGuard.evaluate(permissionPolicy, activeSession, op, clockMs()) is PermissionCheckResult.Denied
  }

  private fun applyOwnerSnapshot(snapshot: OwnerPairingSnapshot) {
    val record = snapshot.pairingRecord
    val (connStatus, verStatus) = when {
      activeSession == null || activeSession.isDevelopmentSession || record == null ->
        OwnerConnectionStatus.NOT_CONNECTED to BusinessVerificationStatus.UNVERIFIED
      else -> {
        when (val check = BusinessIdentityVerifier.verifyForSync(activeSession, record, clockMs())) {
          is BusinessIdentityCheck.Verified -> {
            if (ownerSyncCoordinator.isSyncContractConfigured) {
              OwnerConnectionStatus.CONNECTED to BusinessVerificationStatus.VERIFIED
            } else {
              OwnerConnectionStatus.CONNECTION_UNAVAILABLE to BusinessVerificationStatus.VERIFIED
            }
          }
          is BusinessIdentityCheck.Rejected -> check.status to check.verificationStatus
        }
      }
    }
    _uiState.update {
      it.copy(
        ownerConnectionStatus = connStatus,
        businessVerificationStatus = verStatus,
        pairedBusinessName = record?.pairedBusinessName,
      )
    }
  }

  fun onStartShift() {
    if (_uiState.value.isShiftBusy) return
    viewModelScope.launch {
      _uiState.update { it.copy(isShiftBusy = true, statusFeedback = null, isFeedbackError = false) }
      val result = staffAndShiftRepository.startShift(activeSession)
      _uiState.update { current ->
        when (result) {
          is ShiftActionResult.Success -> current.copy(
            isShiftBusy = false,
            statusFeedback = "Shift ${result.shift.localReference} started.",
            isFeedbackError = false,
          )
          is ShiftActionResult.Failure -> current.copy(
            isShiftBusy = false,
            statusFeedback = result.message,
            isFeedbackError = true,
          )
        }
      }
    }
  }

  fun onRequestEndShift() {
    _uiState.update { it.copy(isEndShiftDialogVisible = true) }
  }

  fun onDismissEndShiftDialog() {
    _uiState.update { it.copy(isEndShiftDialogVisible = false) }
  }

  fun onConfirmEndShift() {
    val activeShiftId = _uiState.value.activeShiftSummary?.shift?.shiftId ?: return
    viewModelScope.launch {
      _uiState.update {
        it.copy(
          isEndShiftDialogVisible = false,
          isShiftBusy = true,
          statusFeedback = null,
          isFeedbackError = false,
        )
      }
      val result = staffAndShiftRepository.endShift(activeSession, activeShiftId)
      _uiState.update { current ->
        when (result) {
          is ShiftActionResult.Success -> current.copy(
            isShiftBusy = false,
            statusFeedback = "Shift ${result.shift.localReference} ended.",
            isFeedbackError = false,
          )
          is ShiftActionResult.Failure -> current.copy(
            isShiftBusy = false,
            statusFeedback = result.message,
            isFeedbackError = true,
          )
        }
      }
    }
  }

  fun onRequestSwitchCashier() {
    _uiState.update { it.copy(isSwitchCashierDialogVisible = true) }
  }

  fun onDismissSwitchCashierDialog() {
    _uiState.update { it.copy(isSwitchCashierDialogVisible = false) }
  }

  fun onRequestLogout() {
    _uiState.update { it.copy(isLogoutDialogVisible = true) }
  }

  fun onDismissLogoutDialog() {
    _uiState.update { it.copy(isLogoutDialogVisible = false) }
  }

  fun onOpenPermissionsDialog() {
    _uiState.update { it.copy(isPermissionsDialogVisible = true) }
  }

  fun onDismissPermissionsDialog() {
    _uiState.update { it.copy(isPermissionsDialogVisible = false) }
  }

  class Factory(
    private val staffAndShiftRepository: StaffAndShiftRepository,
    private val ownerSyncCoordinator: OwnerSyncCoordinator,
    private val activeSession: CashierSession?,
    private val permissionPolicy: CashierPermissionPolicy = FailClosedPermissionPolicy,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
      ProfileViewModel(
        staffAndShiftRepository = staffAndShiftRepository,
        ownerSyncCoordinator = ownerSyncCoordinator,
        activeSession = activeSession,
        permissionPolicy = permissionPolicy,
      ) as T
  }

  companion object {
    const val RECENT_SHIFT_LIMIT = 5
  }
}
