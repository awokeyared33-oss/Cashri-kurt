package com.example.domain.auth

/**
 * Origin of the active cashier session.
 * [DEBUG_PREVIEW] sessions are strictly restricted to debug builds and MUST never authorize
 * production Owner synchronization or financial authority.
 */
enum class SessionSource {
  OWNER_AUTHENTICATED,
  LOCAL_STAFF_AUTHENTICATED,
  DEBUG_PREVIEW,
}

/**
 * Authenticated session snapshot. Intentionally holds ZERO PIN or raw credential fields.
 */
data class CashierSession(
  val sessionId: String,
  val cashierId: String,
  val displayName: String,
  val businessId: String?,
  val role: String,
  val source: SessionSource,
  val authenticatedAtEpochMs: Long,
  val expiresAtEpochMs: Long?,
  val credentialVersion: Int = 0,
  val verifiedAtMs: Long? = null,
) {
  val isDevelopmentSession: Boolean
    get() = source == SessionSource.DEBUG_PREVIEW

  val isWaiterSession: Boolean
    get() = role.trim().equals("WAITER", ignoreCase = true) ||
      role.trim().equals("SERVER", ignoreCase = true)

  val canSettleSales: Boolean
    get() = !isWaiterSession

  val canAuthorizeOwnerSync: Boolean
    get() = source == SessionSource.OWNER_AUTHENTICATED && !businessId.isNullOrBlank() && !isWaiterSession
}

/**
 * Configurable session policy contract.
 * Missing Owner contract policy defaults to null (no fabricated TTL).
 */
interface SessionPolicy {
  /** Maximum session duration in milliseconds, or null when not defined by Owner contract. */
  val maxSessionDurationMs: Long?
}

object UnspecifiedOwnerSessionPolicy : SessionPolicy {
  override val maxSessionDurationMs: Long? = null
}

/**
 * Top-level application session lifecycle state.
 */
sealed class SessionState {
  data object Loading : SessionState()
  data object Unauthenticated : SessionState()
  data class Authenticated(val session: CashierSession) : SessionState()
  data class Expired(val messageKey: SessionMessage = SessionMessage.SESSION_EXPIRED) : SessionState()
  data class Invalid(val messageKey: SessionMessage = SessionMessage.SESSION_INVALID) : SessionState()
}

enum class SessionMessage {
  SESSION_EXPIRED,
  SESSION_INVALID,
}

/**
 * Honest connectivity/availability status surfaced on the login screen.
 */
enum class LoginConnectionState {
  AUTH_NOT_CONFIGURED,
  CONNECTION_UNAVAILABLE,
  CONNECTED,
}

/**
 * Non-sensitive authentication outcomes returned by [com.example.data.auth.CashierAuthRepository].
 */
sealed class AuthResult {
  data class Success(val session: CashierSession) : AuthResult()
  data object InvalidCredentials : AuthResult()
  data object AccountUnavailable : AuthResult()
  data class RateLimited(val retryAfterSeconds: Int = 0) : AuthResult()
  data object ConnectionUnavailable : AuthResult()
  data object AuthUnavailable : AuthResult()
}

enum class LoginValidationError {
  EMPTY_CASHIER_ID,
  INVALID_CASHIER_ID,
  EMPTY_PIN,
  PIN_NOT_NUMERIC,
  PIN_TOO_SHORT,
  PIN_TOO_LONG,
}
