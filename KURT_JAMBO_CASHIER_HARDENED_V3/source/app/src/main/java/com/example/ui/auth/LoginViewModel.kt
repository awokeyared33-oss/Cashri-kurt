package com.example.ui.auth

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.auth.LoginInputValidator
import com.example.data.auth.SessionManager
import com.example.data.sync.v2.LocalNetworkState
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.data.sync.v2.OwnerV2NetworkHelper
import com.example.data.sync.v2.OwnerV2PairingData
import com.example.data.sync.v2.OwnerV2PreAuthPairingController
import com.example.data.sync.v2.PreAuthPairingOutcome
import com.example.domain.auth.AuthResult
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.LoginValidationError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * UI state for the Kurt & Jambo Cashier Login & Pre-Auth Owner QR Pairing screen.
 * Intentionally never persists PIN values across process death or logs credentials.
 */
data class LoginUiState(
  val cashierId: String = "",
  val pin: String = "",
  val isPinVisible: Boolean = false,
  val isSubmitting: Boolean = false,
  val cashierIdError: LoginValidationError? = null,
  val pinError: LoginValidationError? = null,
  val authError: LoginAuthError? = null,
  val rateLimitRetrySeconds: Int = 0,
  val connectionState: LoginConnectionState = LoginConnectionState.AUTH_NOT_CONFIGURED,
  val isQrScannerOpen: Boolean = false,
  val pairingUiState: LoginPairingUiState = LoginPairingUiState.Idle,
  val pairedBusinessName: String = "",
  val pairedHostPort: String = "",
  val pairingMessage: String? = null,
  val pairingErrorMessage: String? = null,
  val pendingPairingData: OwnerV2PairingData? = null,
  val localNetworkState: LocalNetworkState = LocalNetworkState.UNKNOWN,
  val conflictExistingBusinessId: String = "",
  val conflictIncomingBusinessId: String = "",
  val isDevicePaired: Boolean = false,
  val wifiSettingsError: Boolean = false,
) {
  val isSubmitEnabled: Boolean
    get() = !isSubmitting && cashierId.isNotBlank() && pin.isNotBlank()

  val isPairingBusy: Boolean
    get() = pairingUiState == LoginPairingUiState.CHECKING_NETWORK ||
      pairingUiState == LoginPairingUiState.PAIRING_IN_PROGRESS

  override fun toString(): String =
    "LoginUiState(cashierId=${cashierId.length}chars, pin=redacted, isPinVisible=$isPinVisible, " +
      "isSubmitting=$isSubmitting, cashierIdError=$cashierIdError, pinError=$pinError, " +
      "authError=$authError, connectionState=$connectionState, pairingUiState=$pairingUiState, " +
      "isDevicePaired=$isDevicePaired)"
}

enum class LoginAuthError {
  INVALID_CREDENTIALS,
  ACCOUNT_UNAVAILABLE,
  RATE_LIMITED,
  CONNECTION_UNAVAILABLE,
  AUTH_UNAVAILABLE,
}

enum class LoginPairingUiState {
  Idle,
  CHECKING_NETWORK,
  NETWORK_UNAVAILABLE,
  PAIRING_IN_PROGRESS,
  PENDING_APPROVAL,
  APPROVED,
  REJECTED,
  REVOKED,
  CONFLICT_EXISTING_OWNER,
  INVALID_QR,
}

class LoginViewModel(
  private val sessionManager: SessionManager,
  private val preAuthPairingController: OwnerV2PreAuthPairingController? = null,
  private val networkHelper: OwnerV2NetworkHelper? = null,
) : ViewModel() {

  private val _uiState = MutableStateFlow(initialState())
  val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

  private fun initialState(): LoginUiState {
    val cfg = preAuthPairingController?.loadCurrentState()
    return buildStateFromConfig(
      base = LoginUiState(connectionState = sessionManager.currentConnectionState()),
      cfg = cfg,
    )
  }

  private fun buildStateFromConfig(
    base: LoginUiState,
    cfg: OwnerV2ConnectionConfig?,
  ): LoginUiState {
    if (cfg == null || !cfg.hasPinnedOwner) {
      return base
    }
    val hostPort = "${cfg.ownerHost}:${cfg.ownerPort}"
    val mappedState = when (cfg.deviceStatus) {
      OwnerV2DeviceStatus.PENDING_APPROVAL -> LoginPairingUiState.PENDING_APPROVAL
      OwnerV2DeviceStatus.APPROVED -> LoginPairingUiState.APPROVED
      OwnerV2DeviceStatus.REJECTED -> LoginPairingUiState.REJECTED
      OwnerV2DeviceStatus.REVOKED -> LoginPairingUiState.REVOKED
      OwnerV2DeviceStatus.NOT_PAIRED -> LoginPairingUiState.Idle
    }
    return base.copy(
      pairingUiState = mappedState,
      pairedBusinessName = cfg.businessName.ifBlank { cfg.businessId },
      pairedHostPort = hostPort,
      pairingMessage = cfg.lastStatusMessage.takeIf { it.isNotBlank() },
      isDevicePaired = cfg.deviceStatus == OwnerV2DeviceStatus.APPROVED,
    )
  }

  fun onCashierIdChange(value: String) {
    val sanitized = value.take(24)
    _uiState.update {
      it.copy(
        cashierId = sanitized,
        cashierIdError = null,
        authError = null,
      )
    }
  }

  fun onPinChange(value: String) {
    val digitsOnly = value.filter { it.isDigit() }.take(LoginInputValidator.MAX_PIN_LENGTH)
    _uiState.update {
      it.copy(
        pin = digitsOnly,
        pinError = null,
        authError = null,
      )
    }
  }

  fun onTogglePinVisibility() {
    _uiState.update { it.copy(isPinVisible = !it.isPinVisible) }
  }

  fun onOpenQrScanner() {
    _uiState.update {
      it.copy(
        isQrScannerOpen = true,
        pairingErrorMessage = null,
        wifiSettingsError = false,
      )
    }
  }

  fun onDismissQrScanner() {
    _uiState.update { it.copy(isQrScannerOpen = false) }
  }

  fun onQrScanned(rawPayload: String) {
    _uiState.update {
      it.copy(
        isQrScannerOpen = false,
        pairingUiState = LoginPairingUiState.CHECKING_NETWORK,
        pairingErrorMessage = null,
        pairingMessage = null,
        wifiSettingsError = false,
      )
    }
    val controller = preAuthPairingController
    if (controller == null) {
      _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.INVALID_QR,
          pairingErrorMessage = "Owner pairing service is not initialized on this screen.",
        )
      }
      return
    }
    viewModelScope.launch {
      val outcome = controller.pairFromQr(rawPayload)
      applyPairingOutcome(outcome)
    }
  }

  fun onConfirmReplaceExistingOwner() {
    val pending = _uiState.value.pendingPairingData ?: return
    val controller = preAuthPairingController ?: return
    _uiState.update {
      it.copy(
        pairingUiState = LoginPairingUiState.PAIRING_IN_PROGRESS,
        pairingErrorMessage = null,
        conflictExistingBusinessId = "",
        conflictIncomingBusinessId = "",
      )
    }
    viewModelScope.launch {
      val outcome = controller.pairWithValidatedData(
        pending.copy(allowReplaceExistingOwner = true),
      )
      applyPairingOutcome(outcome)
    }
  }

  fun onCancelReplaceExistingOwner() {
    val cfg = preAuthPairingController?.loadCurrentState()
    _uiState.update {
      buildStateFromConfig(
        base = it.copy(
          pendingPairingData = null,
          conflictExistingBusinessId = "",
          conflictIncomingBusinessId = "",
          pairingUiState = LoginPairingUiState.Idle,
          pairingErrorMessage = null,
        ),
        cfg = cfg,
      )
    }
  }

  fun onRecheckNetworkAndPair() {
    val controller = preAuthPairingController ?: return
    val pending = _uiState.value.pendingPairingData
    _uiState.update {
      it.copy(
        pairingUiState = LoginPairingUiState.CHECKING_NETWORK,
        pairingErrorMessage = null,
        wifiSettingsError = false,
      )
    }
    viewModelScope.launch {
      val outcome = if (pending != null) {
        controller.pairWithValidatedData(pending)
      } else {
        controller.checkApprovalAndVerifySession()
      }
      applyPairingOutcome(outcome)
    }
  }

  fun onCheckApprovalStatus() {
    val controller = preAuthPairingController ?: return
    _uiState.update {
      it.copy(
        pairingUiState = LoginPairingUiState.CHECKING_NETWORK,
        pairingErrorMessage = null,
        wifiSettingsError = false,
      )
    }
    viewModelScope.launch {
      val outcome = controller.checkApprovalAndVerifySession()
      applyPairingOutcome(outcome)
    }
  }

  fun onOpenWifiSettings(context: Context) {
    val opened = networkHelper?.openWifiSettings(context) ?: false
    _uiState.update { it.copy(wifiSettingsError = !opened) }
  }

  fun onDismissPairingBanner() {
    _uiState.update {
      it.copy(
        pairingUiState = if (it.isDevicePaired) LoginPairingUiState.APPROVED else LoginPairingUiState.Idle,
        pairingErrorMessage = null,
        pendingPairingData = null,
        wifiSettingsError = false,
      )
    }
  }

  private fun applyPairingOutcome(outcome: PreAuthPairingOutcome) {
    when (outcome) {
      is PreAuthPairingOutcome.PendingApproval -> _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.PENDING_APPROVAL,
          pairedBusinessName = outcome.businessName.ifBlank { outcome.businessId },
          pairedHostPort = "${outcome.host}:${outcome.port}",
          pairingMessage = outcome.message,
          pairingErrorMessage = null,
          pendingPairingData = null,
          isDevicePaired = false,
        )
      }

      is PreAuthPairingOutcome.Approved -> _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.APPROVED,
          pairedBusinessName = outcome.businessName.ifBlank { outcome.businessId },
          pairedHostPort = "${outcome.host}:${outcome.port}",
          pairingMessage = outcome.message,
          pairingErrorMessage = null,
          pendingPairingData = null,
          isDevicePaired = true,
          connectionState = sessionManager.currentConnectionState(),
        )
      }

      is PreAuthPairingOutcome.Rejected -> _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.REJECTED,
          pairingErrorMessage = outcome.message,
          pairingMessage = null,
          pendingPairingData = null,
          isDevicePaired = false,
          connectionState = sessionManager.currentConnectionState(),
        )
      }

      is PreAuthPairingOutcome.Revoked -> _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.REVOKED,
          pairingErrorMessage = outcome.message,
          pairingMessage = null,
          pendingPairingData = null,
          isDevicePaired = false,
          connectionState = sessionManager.currentConnectionState(),
        )
      }

      is PreAuthPairingOutcome.NetworkUnavailable -> _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.NETWORK_UNAVAILABLE,
          pairingErrorMessage = outcome.message,
          pairingMessage = null,
          pairedHostPort = "${outcome.host}:${outcome.port}",
          pendingPairingData = outcome.data ?: it.pendingPairingData,
          localNetworkState = outcome.localNetworkState,
        )
      }

      is PreAuthPairingOutcome.ConflictExistingOwner -> _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.CONFLICT_EXISTING_OWNER,
          conflictExistingBusinessId = outcome.existingBusinessId,
          conflictIncomingBusinessId = outcome.incomingBusinessId,
          pendingPairingData = outcome.incomingData,
          pairingErrorMessage = null,
        )
      }

      is PreAuthPairingOutcome.InvalidQr -> _uiState.update {
        it.copy(
          pairingUiState = LoginPairingUiState.INVALID_QR,
          pairingErrorMessage = outcome.message,
          pairingMessage = null,
          pendingPairingData = null,
        )
      }
    }
  }

  fun submitLogin() {
    val current = _uiState.value
    if (current.isSubmitting) return

    val idError = LoginInputValidator.validateCashierId(current.cashierId)
    val pinError = LoginInputValidator.validatePin(current.pin)
    if (idError != null || pinError != null) {
      _uiState.update {
        it.copy(
          cashierIdError = idError,
          pinError = pinError,
          authError = null,
        )
      }
      return
    }

    val pinBuffer = current.pin.toCharArray()
    val submittedId = current.cashierId.trim()

    _uiState.update {
      it.copy(
        isSubmitting = true,
        cashierIdError = null,
        pinError = null,
        authError = null,
        pin = "",
        isPinVisible = false,
      )
    }

    viewModelScope.launch {
      val result = sessionManager.signIn(submittedId, pinBuffer)
      val error = when (result) {
        is AuthResult.Success -> null
        AuthResult.InvalidCredentials -> LoginAuthError.INVALID_CREDENTIALS
        AuthResult.AccountUnavailable -> LoginAuthError.ACCOUNT_UNAVAILABLE
        is AuthResult.RateLimited -> LoginAuthError.RATE_LIMITED
        AuthResult.ConnectionUnavailable -> LoginAuthError.CONNECTION_UNAVAILABLE
        AuthResult.AuthUnavailable -> LoginAuthError.AUTH_UNAVAILABLE
      }
      val retrySeconds = (result as? AuthResult.RateLimited)?.retryAfterSeconds ?: 0
      _uiState.update {
        it.copy(
          isSubmitting = false,
          authError = error,
          rateLimitRetrySeconds = retrySeconds,
          connectionState = sessionManager.currentConnectionState(),
        )
      }
    }
  }

  fun onDebugPreviewAccessClick() {
    sessionManager.startDebugPreviewSession()
  }

  fun clearPinAndErrors() {
    val cfg = preAuthPairingController?.loadCurrentState()
    _uiState.update {
      val cleared = it.copy(
        pin = "",
        isPinVisible = false,
        cashierIdError = null,
        pinError = null,
        authError = null,
      )
      if (it.pairingUiState == LoginPairingUiState.Idle && cfg != null && cfg.hasPinnedOwner) {
        buildStateFromConfig(cleared, cfg)
      } else {
        cleared
      }
    }
  }

  class Factory(
    private val sessionManager: SessionManager,
    private val preAuthPairingController: OwnerV2PreAuthPairingController? = null,
    private val networkHelper: OwnerV2NetworkHelper? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return LoginViewModel(
        sessionManager = sessionManager,
        preAuthPairingController = preAuthPairingController,
        networkHelper = networkHelper,
      ) as T
    }
  }
}
