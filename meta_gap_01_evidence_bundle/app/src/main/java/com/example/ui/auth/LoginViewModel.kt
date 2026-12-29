package com.example.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.auth.LoginInputValidator
import com.example.data.auth.SessionManager
import com.example.domain.auth.AuthResult
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.LoginValidationError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * UI state for the Kurt & Jambo Cashier Login screen.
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
  val connectionState: LoginConnectionState = LoginConnectionState.AUTH_NOT_CONFIGURED,
) {
  val isSubmitEnabled: Boolean
    get() = !isSubmitting && cashierId.isNotBlank() && pin.isNotBlank()

  override fun toString(): String =
    "LoginUiState(cashierId=${cashierId.length}chars, pin=redacted, isPinVisible=$isPinVisible, " +
      "isSubmitting=$isSubmitting, cashierIdError=$cashierIdError, pinError=$pinError, " +
      "authError=$authError, connectionState=$connectionState)"
}

enum class LoginAuthError {
  INVALID_CREDENTIALS,
  ACCOUNT_UNAVAILABLE,
  CONNECTION_UNAVAILABLE,
  AUTH_UNAVAILABLE,
}

class LoginViewModel(
  private val sessionManager: SessionManager,
) : ViewModel() {

  private val _uiState = MutableStateFlow(
    LoginUiState(connectionState = sessionManager.currentConnectionState()),
  )
  val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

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
    // Allow numeric digits up to MAX_PIN_LENGTH + 1 so validation can clearly flag overly long input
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
        // Drop raw PIN string from state while authenticating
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
        AuthResult.ConnectionUnavailable -> LoginAuthError.CONNECTION_UNAVAILABLE
        AuthResult.AuthUnavailable -> LoginAuthError.AUTH_UNAVAILABLE
      }
      _uiState.update {
        it.copy(
          isSubmitting = false,
          authError = error,
          connectionState = sessionManager.currentConnectionState(),
        )
      }
    }
  }

  fun onDebugPreviewAccessClick() {
    sessionManager.startDebugPreviewSession()
  }

  fun clearPinAndErrors() {
    _uiState.update {
      it.copy(
        pin = "",
        isPinVisible = false,
        cashierIdError = null,
        pinError = null,
        authError = null,
      )
    }
  }

  class Factory(
    private val sessionManager: SessionManager,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return LoginViewModel(sessionManager) as T
    }
  }
}
