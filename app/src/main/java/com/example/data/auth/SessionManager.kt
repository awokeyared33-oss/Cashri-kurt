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

  fun logout() {
    sessionStorage.clear()
    _sessionState.value = SessionState.Unauthenticated
  }

  private fun isSessionValid(session: CashierSession): Boolean {
    if (session.sessionId.isBlank() || session.cashierId.isBlank()) return false
    if (session.source == SessionSource.DEBUG_PREVIEW && !isDebugBuild) return false
    if (session.source == SessionSource.OWNER_AUTHENTICATED && session.businessId.isNullOrBlank()) {
      return false
    }
    val expiresAt = session.expiresAtEpochMs
    if (expiresAt != null && clockMs() >= expiresAt) return false
    return true
  }
}
