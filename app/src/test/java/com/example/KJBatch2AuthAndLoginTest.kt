package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.example.data.auth.CashierAuthRepository
import com.example.data.auth.FailClosedOwnerAuthRepository
import com.example.data.auth.LoginInputValidator
import com.example.data.auth.SessionManager
import com.example.data.security.InMemorySessionStorage
import com.example.data.security.PinHashVerifier
import com.example.domain.auth.AuthResult
import com.example.domain.auth.CashierSession
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.LoginValidationError
import com.example.domain.auth.SessionPolicy
import com.example.domain.auth.SessionSource
import com.example.domain.auth.SessionState
import com.example.ui.auth.LoginAuthError
import com.example.ui.auth.LoginViewModel
import com.example.ui.navigation.KJAppRoot
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeAuthRepository(
  var connectionState: LoginConnectionState = LoginConnectionState.CONNECTED,
  var nextResult: suspend (String, CharArray) -> AuthResult = { _, _ -> AuthResult.AuthUnavailable },
) : CashierAuthRepository {
  override fun currentConnectionState(): LoginConnectionState = connectionState

  override suspend fun authenticate(cashierId: String, pin: CharArray): AuthResult {
    return try {
      nextResult(cashierId, pin)
    } finally {
      pin.fill('\u0000')
    }
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJBatch2AuthAndLoginTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val testDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `input validation rejects empty and malformed credentials`() {
    assertEquals(LoginValidationError.EMPTY_CASHIER_ID, LoginInputValidator.validateCashierId(""))
    assertEquals(LoginValidationError.EMPTY_CASHIER_ID, LoginInputValidator.validateCashierId("   "))
    assertEquals(LoginValidationError.INVALID_CASHIER_ID, LoginInputValidator.validateCashierId("a"))
    assertEquals(LoginValidationError.INVALID_CASHIER_ID, LoginInputValidator.validateCashierId("bad id!"))
    assertNull(LoginInputValidator.validateCashierId("KJ001"))

    assertEquals(LoginValidationError.EMPTY_PIN, LoginInputValidator.validatePin(""))
    assertEquals(LoginValidationError.PIN_NOT_NUMERIC, LoginInputValidator.validatePin("12a4"))
    assertEquals(LoginValidationError.PIN_TOO_SHORT, LoginInputValidator.validatePin("123"))
    assertEquals(LoginValidationError.PIN_TOO_LONG, LoginInputValidator.validatePin("123456789"))
    assertNull(LoginInputValidator.validatePin("1234"))
    assertNull(LoginInputValidator.validatePin("12345678"))
  }

  @Test
  fun `pin hashing verifies valid pin, rejects wrong pin, and redacts toString`() {
    val hashed = PinHashVerifier.hashPin("4829".toCharArray())
    assertFalse(hashed.toString().contains("4829"))
    assertFalse(hashed.hashHex.contains("4829"))
    assertTrue(PinHashVerifier.verifyPin("4829".toCharArray(), hashed))
    assertFalse(PinHashVerifier.verifyPin("0000".toCharArray(), hashed))
  }

  @Test
  fun `default fail closed repository reports auth unavailable and clears pin buffer`() = runTest {
    val repo = FailClosedOwnerAuthRepository()
    assertEquals(LoginConnectionState.AUTH_NOT_CONFIGURED, repo.currentConnectionState())
    val pin = "1234".toCharArray()
    val result = repo.authenticate("KJ001", pin)
    assertEquals(AuthResult.AuthUnavailable, result)
    assertTrue("Expected PIN buffer zeroed after auth", pin.all { it == '\u0000' })
  }

  @Test
  fun `pin visibility toggle and loading state redact pin from ui state`() = runTest {
    val deferred = CompletableDeferred<AuthResult>()
    val repo = FakeAuthRepository(
      nextResult = { _, _ -> deferred.await() },
    )
    val manager = SessionManager(
      authRepository = repo,
      sessionStorage = InMemorySessionStorage(),
      isDebugBuild = false,
      clockMs = { 1_000L },
    )
    manager.restoreSession()

    val vm = LoginViewModel(manager)
    assertFalse(vm.uiState.value.isPinVisible)
    vm.onTogglePinVisibility()
    assertTrue(vm.uiState.value.isPinVisible)

    vm.onCashierIdChange("KJ001")
    vm.onPinChange("4321")
    assertFalse(vm.uiState.value.toString().contains("4321"))

    vm.submitLogin()
    // Immediately enters loading and wipes raw PIN from UI state
    assertTrue(vm.uiState.value.isSubmitting)
    assertEquals("", vm.uiState.value.pin)
    assertFalse(vm.uiState.value.isPinVisible)

    deferred.complete(AuthResult.InvalidCredentials)
    advanceUntilIdle()
    assertFalse(vm.uiState.value.isSubmitting)
    assertEquals(LoginAuthError.INVALID_CREDENTIALS, vm.uiState.value.authError)
  }

  @Test
  fun `authentication success persists session, restart restores it, expiry clears it`() = runTest {
    var now = 10_000L
    val storage = InMemorySessionStorage()
    val policy = object : SessionPolicy {
      override val maxSessionDurationMs: Long = 5_000L
    }
    val validSession = CashierSession(
      sessionId = "sess-1",
      cashierId = "KJ-AUTH-1",
      displayName = "Verified Cashier",
      businessId = "BIZ-01",
      role = "Cashier",
      source = SessionSource.OWNER_AUTHENTICATED,
      authenticatedAtEpochMs = now,
      expiresAtEpochMs = null,
    )
    val repo = FakeAuthRepository(
      nextResult = { _, _ -> AuthResult.Success(validSession) },
    )

    val manager = SessionManager(repo, storage, policy, isDebugBuild = false, clockMs = { now })
    manager.restoreSession()
    assertEquals(SessionState.Unauthenticated, manager.sessionState.value)

    val signInResult = manager.signIn("KJ-AUTH-1", "9876".toCharArray())
    assertTrue(signInResult is AuthResult.Success)
    assertTrue(manager.sessionState.value is SessionState.Authenticated)
    assertNotNull(storage.load())

    // Simulated app restart before expiry restores session
    val restartedBeforeExpiry = SessionManager(repo, storage, policy, isDebugBuild = false, clockMs = { 12_000L })
    restartedBeforeExpiry.restoreSession()
    assertTrue(restartedBeforeExpiry.sessionState.value is SessionState.Authenticated)

    // Simulated app restart after expiry clears session and reports Expired
    now = 16_000L
    val restartedAfterExpiry = SessionManager(repo, storage, policy, isDebugBuild = false, clockMs = { now })
    restartedAfterExpiry.restoreSession()
    assertTrue(restartedAfterExpiry.sessionState.value is SessionState.Expired)
    assertNull(storage.load())
  }

  @Test
  fun `debug preview session is blocked in release mode and cannot authorize owner sync`() {
    val storage = InMemorySessionStorage()
    val repo = FailClosedOwnerAuthRepository()

    // Release build blocks debug preview start
    val releaseManager = SessionManager(repo, storage, isDebugBuild = false)
    assertFalse(releaseManager.startDebugPreviewSession())
    assertNotEquals(SessionSource.DEBUG_PREVIEW, storage.load()?.source)

    // Debug build creates clearly marked non-production session
    val debugManager = SessionManager(repo, storage, isDebugBuild = true)
    assertTrue(debugManager.startDebugPreviewSession())
    val state = debugManager.sessionState.value as SessionState.Authenticated
    assertTrue(state.session.isDevelopmentSession)
    assertFalse(state.session.canAuthorizeOwnerSync)

    // Persisted debug session is rejected if restored by a release build
    val releaseRestart = SessionManager(repo, storage, isDebugBuild = false)
    releaseRestart.restoreSession()
    assertTrue(releaseRestart.sessionState.value is SessionState.Invalid)
    assertNull(storage.load())
  }

  private fun advanceAndWait() {
    testDispatcher.scheduler.advanceUntilIdle()
    composeTestRule.waitForIdle()
  }

  @Test
  fun `protected navigation shows login first, allows validation errors, hides debug button in release, and logs out`() {
    val storage = InMemorySessionStorage()
    val manager = SessionManager(
      authRepository = FailClosedOwnerAuthRepository(),
      sessionStorage = storage,
      isDebugBuild = false,
    )
    manager.restoreSession()

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        KJAppRoot(sessionManager = manager, showDebugQuickAccess = false)
      }
    }
    advanceAndWait()

    // Protected Sales screen is not displayed before login
    composeTestRule.onNodeWithTag("screen_login").assertIsDisplayed()
    composeTestRule.onNodeWithTag("screen_sales").assertDoesNotExist()
    composeTestRule.onNodeWithTag("login_debug_preview_button").assertDoesNotExist()

    // Empty login submit shows inline validation errors
    composeTestRule.onNodeWithTag("login_submit_button").performScrollTo().performClick()
    advanceAndWait()
    composeTestRule.onNodeWithTag("login_cashier_id_error").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("login_pin_error").performScrollTo().assertIsDisplayed()

    // Valid format against unconfigured Owner auth shows honest unavailable banner
    composeTestRule.onNodeWithTag("login_cashier_id_input").performScrollTo().performTextInput("KJ001")
    composeTestRule.onNodeWithTag("login_pin_input").performScrollTo().performTextInput("1234")
    advanceAndWait()
    composeTestRule.onNodeWithTag("login_submit_button").performScrollTo().performClick()
    advanceAndWait()
    composeTestRule.onNodeWithTag("login_feedback_banner").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("screen_sales").assertDoesNotExist()
  }

  @Test
  fun `debug preview enters sales and logout confirmation clears session back to login`() {
    val storage = InMemorySessionStorage()
    val manager = SessionManager(
      authRepository = FailClosedOwnerAuthRepository(),
      sessionStorage = storage,
      isDebugBuild = true,
    )
    manager.restoreSession()

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        KJAppRoot(sessionManager = manager, showDebugQuickAccess = true)
      }
    }
    advanceAndWait()

    composeTestRule.onNodeWithTag("login_debug_preview_button").performScrollTo().assertIsDisplayed().performClick()
    advanceAndWait()

    // Enters Sales screen after debug preview access
    composeTestRule.onNodeWithTag("screen_sales").assertIsDisplayed()

    // Switch to Profile and trigger logout confirmation (scroll to footer so button clears floating nav tray)
    composeTestRule.onNodeWithTag("nav_item_profile").performClick()
    advanceAndWait()
    composeTestRule.onNodeWithText("Debug Access Only").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("v1.0 | Kurt & Jambo Restaurant").performScrollTo()
    advanceAndWait()
    composeTestRule.onNodeWithTag("profile_logout_button").performClick()
    advanceAndWait()
    composeTestRule.onNodeWithTag("kj_confirmation_dialog").assertIsDisplayed()

    // Confirm logout returns to Login and clears storage
    composeTestRule.onNodeWithTag("dialog_confirm_button").performClick()
    advanceAndWait()
    composeTestRule.onNodeWithTag("screen_login").assertIsDisplayed()
    assertNull(storage.load())
  }
}
