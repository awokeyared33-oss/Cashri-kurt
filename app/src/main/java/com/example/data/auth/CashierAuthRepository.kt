package com.example.data.auth

import com.example.domain.auth.AuthResult
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.LoginValidationError

/**
 * Clean authentication boundary ready to bind to the official Kurt & Jambo Owner protocol.
 * Never logs or persists raw PIN contents.
 */
interface CashierAuthRepository {
  /** Honest real-time authentication availability / connection state. */
  fun currentConnectionState(): LoginConnectionState

  /**
   * Attempts authentication using a trimmed cashier ID and a mutable [pin] buffer.
   * Implementations MUST wipe [pin] before returning.
   */
  suspend fun authenticate(cashierId: String, pin: CharArray): AuthResult
}

/**
 * Shared fail-closed validation rules for Cashier ID and numeric PIN inputs.
 */
object LoginInputValidator {
  const val MIN_PIN_LENGTH = 4
  const val MAX_PIN_LENGTH = 8
  private val CASHIER_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$")

  fun validateCashierId(rawId: String): LoginValidationError? {
    val trimmed = rawId.trim()
    return when {
      trimmed.isEmpty() -> LoginValidationError.EMPTY_CASHIER_ID
      !CASHIER_ID_REGEX.matches(trimmed) -> LoginValidationError.INVALID_CASHIER_ID
      else -> null
    }
  }

  fun validatePin(pin: String): LoginValidationError? = when {
    pin.isEmpty() -> LoginValidationError.EMPTY_PIN
    !pin.all { it.isDigit() } -> LoginValidationError.PIN_NOT_NUMERIC
    pin.length < MIN_PIN_LENGTH -> LoginValidationError.PIN_TOO_SHORT
    pin.length > MAX_PIN_LENGTH -> LoginValidationError.PIN_TOO_LONG
    else -> null
  }
}

/**
 * Production default repository used while official Kurt & Jambo Owner authentication contracts
 * are absent from the project. Strictly fails closed:
 * - Never accepts arbitrary IDs/PINs.
 * - Never fabricates production cashiers or Owner tokens.
 * - Always clears the PIN buffer in memory before returning.
 */
class FailClosedOwnerAuthRepository : CashierAuthRepository {
  override fun currentConnectionState(): LoginConnectionState =
    LoginConnectionState.AUTH_NOT_CONFIGURED

  override suspend fun authenticate(cashierId: String, pin: CharArray): AuthResult {
    return try {
      AuthResult.AuthUnavailable
    } finally {
      pin.fill('\u0000')
    }
  }
}
