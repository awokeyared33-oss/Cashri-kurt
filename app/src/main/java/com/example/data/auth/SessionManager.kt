package com.example.data.auth

import com.example.BuildConfig
import com.example.data.security.SessionStorage
import com.example.domain.auth.AuthResult
import com.example.domain.auth.CashierSession
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.SessionMessage
import com.example.domain.auth.SessionPolicy
import com.example.domain.auth.SessionSource
import com.example.domain.auth.SessionState
import com.example.domain.auth.UnspecifiedOwnerSessionPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Coordinates authenticated cashier session lifecycle, expiry checks, restart restoration,
 * logout clearing, and strictly debug-gated preview access.
 */
class SessionManager(
  private val authRepository: CashierAuthRepository,
  private val sessionStorage: SessionStorage,
  private val sessionPolicy: SessionPolicy = UnspecifiedOwnerSessionPolicy,
  private val isDebugBuild: Boolean = BuildConfig.DEBUG,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  private val _sessionState = MutableStateFlow<SessionState>(SessionState.Loading)
  val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

  fun currentConnectionState(): LoginConnectionState = authRepository.currentConnectionState()

  /**
   * Restores persisted session metadata on app start/restart and enforces fail-closed validation.
   * Rejects persisted DEBUG_PREVIEW sessions in non-debug builds.
   */
  fun restoreSession() {
    val stored = sessionStorage.load()
    if (stored == null) {
      _sessionState.value = SessionState.Unauthenticated
      return
    }
    if (!isSessionValid(stored)) {
      val expired = stored.expiresAtEpochMs != null && clockMs() >= stored.expiresAtEpochMs
      sessionStorage.clear()
      _sessionState.value = if (expired) {
        SessionState.Expired(SessionMessage.SESSION_EXPIRED)
      } else {
        SessionState.Invalid(SessionMessage.SESSION_INVALID)
      }
      return
    }
    _sessionState.value = SessionState.Authenticated(stored)
  }

  suspend fun signIn(cashierId: String, pin: CharArray): AuthResult {
    return try {
      val result = authRepository.authenticate(cashierId.trim(), pin)
      if (result is AuthResult.Success) {
        val now = clockMs()
        val policyExpiry = sessionPolicy.maxSessionDurationMs?.let { now + it }
        val effectiveExpiry = result.session.expiresAtEpochMs ?: policyExpiry
        val finalized = result.session.copy(
          authenticatedAtEpochMs = now,
          expiresAtEpochMs = effectiveExpiry,
        )
        if (!isSessionValid(finalized)) {
          sessionStorage.clear()
          _sessionState.value = SessionState.Invalid(SessionMessage.SESSION_INVALID)
          return AuthResult.AccountUnavailable
        }
        sessionStorage.save(finalized)
        _sessionState.value = SessionState.Authenticated(finalized)
        AuthResult.Success(finalized)
      } else {
        result
      }
    } finally {
      pin.fill('\u0000')
    }
  }

  /**
   * Re-checks the active session (e.g., on foreground resume). Clears and flags expiration
   * if the configured policy or contract timestamp has passed.
   */
  fun verifyActiveSession() {
    val active = (_sessionState.value as? SessionState.Authenticated)?.session ?: return
    if (!isSessionValid(active)) {
      val expired = active.expiresAtEpochMs != null && clockMs() >= active.expiresAtEpochMs
      sessionStorage.clear()
      _sessionState.value = if (expired) {
        SessionState.Expired(SessionMessage.SESSION_EXPIRED)
      } else {
        SessionState.Invalid(SessionMessage.SESSION_INVALID)
      }
    }
  }

  /**
   * Development-only quick entry for inspecting protected screens in debug builds.
   * Strictly disabled in release builds, never creates a fake production cashier, and never
   * authorizes Owner synchronization.
   */
  fun startDebugPreviewSession(): Boolean {
    if (!isDebugBuild) return false
    val now = clockMs()
    val previewSession = CashierSession(
      sessionId = "debug-preview-${UUID.randomUUID()}",
      cashierId = "DEBUG-PREVIEW",
      displayName = "Development Preview",
      businessId = null,
      role = "Debug Access Only",
      source = SessionSource.DEBUG_PREVIEW,
      authenticatedAtEpochMs = now,
      expiresAtEpochMs = null,
    )
    sessionStorage.save(previewSession)
    _sessionState.value = SessionState.Authenticated(previewSession)
    return true
  }

  /**
   * Clears the active cashier session immediately so the next cashier must authenticate fresh.
   * Never leaves a previous cashier's session active during or after a failed switch.
   */
  fun prepareCashierSwitch() {
    logout()
  }

  /**
   * Safely switches cashier identity:
   * 1. Clears the previous cashier's active session immediately.
   * 2. Authenticates the next cashier through the configured [CashierAuthRepository].
   * 3. Validates session expiry, build mode, and business identity before persisting.
   * 4. Wipes the PIN buffer unconditionally in `finally`.
   *
   * On any failure, leaves the app in [SessionState.Unauthenticated] (fail-closed) so
   * the next cashier can never inherit the previous cashier's session.
   */
  suspend fun switchCashier(
    cashierId: String,
    pin: CharArray,
    expectedBusinessId: String? = null,
  ): AuthResult {
    return try {
      logout()
      val result = authRepository.authenticate(cashierId.trim(), pin)
      if (result is AuthResult.Success) {
        val next = result.session
        val cleanExpectedBiz = expectedBusinessId?.trim().orEmpty()
        if (cleanExpectedBiz.isNotBlank() && next.businessId?.trim() != cleanExpectedBiz) {
          sessionStorage.clear()
          _sessionState.value = SessionState.Invalid(SessionMessage.SESSION_INVALID)
          return AuthResult.AccountUnavailable
        }
        val now = clockMs()
        val policyExpiry = sessionPolicy.maxSessionDurationMs?.let { now + it }
        val effectiveExpiry = next.expiresAtEpochMs ?: policyExpiry
        val finalized = next.copy(
          authenticatedAtEpochMs = now,
          expiresAtEpochMs = effectiveExpiry,
        )
        if (!isSessionValid(finalized)) {
          sessionStorage.clear()
          _sessionState.value = SessionState.Invalid(SessionMessage.SESSION_INVALID)
          return AuthResult.AccountUnavailable
        }
        sessionStorage.save(finalized)
        _sessionState.value = SessionState.Authenticated(finalized)
        AuthResult.Success(finalized)
      } else {
        result
      }
    } finally {
      pin.fill('\u0000')
    }
  }

  /**
   * Activates a verified local Cashier or Waiter staff session (or remote Waiter session)
   * after PBKDF2-HMAC-SHA256 verification. Never accepts blank businessId or unknown role.
   */
  fun startAuthenticatedStaffSession(session: CashierSession): Boolean {
    if (session.source != SessionSource.LOCAL_STAFF_AUTHENTICATED) return false
    if (!isSessionValid(session)) return false
    sessionStorage.save(session)
    _sessionState.value = SessionState.Authenticated(session)
    return true
  }

  fun logout() {
    sessionStorage.clear()
    _sessionState.value = SessionState.Unauthenticated
  }

  private fun isSessionValid(session: CashierSession): Boolean {
    if (session.sessionId.isBlank() || session.cashierId.isBlank()) return false
    if (session.source == SessionSource.DEBUG_PREVIEW && !isDebugBuild) return false
    if ((session.source == SessionSource.OWNER_AUTHENTICATED ||
        session.source == SessionSource.LOCAL_STAFF_AUTHENTICATED) &&
      session.businessId.isNullOrBlank()
    ) {
      return false
    }
    if (session.source == SessionSource.LOCAL_STAFF_AUTHENTICATED) {
      val roleUpper = session.role.trim().uppercase()
      if (roleUpper != "CASHIER" && roleUpper != "WAITER") return false
    }
    val expiresAt = session.expiresAtEpochMs
    if (expiresAt != null && clockMs() >= expiresAt) return false
    return true
  }
}
