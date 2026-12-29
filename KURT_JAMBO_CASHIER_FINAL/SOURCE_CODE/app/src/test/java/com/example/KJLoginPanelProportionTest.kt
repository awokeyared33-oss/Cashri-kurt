package com.example

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.height
import com.example.ui.auth.LoginUiState
import com.example.ui.screens.LoginScreen
import com.example.ui.theme.KurtJamboCashierTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJLoginPanelProportionTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun assertWavePanelProportion(
    screenHeightDp: Float,
    minFraction: Float,
    maxFraction: Float,
    label: String,
  ) {
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        LoginScreen(
          uiState = LoginUiState(),
          onCashierIdChange = {},
          onPinChange = {},
          onTogglePinVisibility = {},
          onSubmitLogin = {},
          onDebugPreviewAccess = {},
          showDebugQuickAccess = false,
        )
      }
    }
    composeTestRule.waitForIdle()

    val upperHeight = composeTestRule.onNodeWithTag("login_upper_header").getUnclippedBoundsInRoot().height
    val waveHeight = composeTestRule.onNodeWithTag("login_wave_panel").getUnclippedBoundsInRoot().height
    val footerHeight = composeTestRule.onNodeWithTag("login_footer").getUnclippedBoundsInRoot().height
    val fraction = waveHeight.value / screenHeightDp

    println("PROPORTION_CHECK $label -> upper=$upperHeight wave=$waveHeight footer=$footerHeight fraction=$fraction")

    assertTrue(
      "$label: expected wave panel fraction ($fraction, wave=$waveHeight / screen=${screenHeightDp}dp) " +
        "between $minFraction and $maxFraction (upper=$upperHeight, footer=$footerHeight)",
      fraction in minFraction..maxFraction,
    )

    // Ensure key controls exist and remain reachable on every screen size
    composeTestRule.onNodeWithTag("login_cashier_id_input").performScrollTo()
    composeTestRule.onNodeWithTag("login_pin_input").performScrollTo()
    composeTestRule.onNodeWithTag("login_submit_button").performScrollTo()
    composeTestRule.onNodeWithTag("login_connection_status").performScrollTo()
  }

  @Test
  @Config(sdk = [36], qualifiers = "w320dp-h568dp-hdpi")
  fun `small 4_5 inch phone keeps blue wave panel dominant without clipping`() {
    assertWavePanelProportion(
      screenHeightDp = 568f,
      minFraction = 0.60f,
      maxFraction = 0.86f,
      label = "4.5-inch (320x568dp)",
    )
  }

  @Test
  @Config(sdk = [36], qualifiers = "w360dp-h640dp-xhdpi")
  fun `standard 5 inch phone keeps blue wave panel in 55 to 76 percent range`() {
    assertWavePanelProportion(
      screenHeightDp = 640f,
      minFraction = 0.55f,
      maxFraction = 0.76f,
      label = "5-inch (360x640dp)",
    )
  }

  @Test
  @Config(sdk = [36], qualifiers = "w393dp-h852dp-xxhdpi")
  fun `modern 6 inch phone keeps blue wave panel in 55 to 65 percent range`() {
    assertWavePanelProportion(
      screenHeightDp = 852f,
      minFraction = 0.55f,
      maxFraction = 0.65f,
      label = "6-inch (393x852dp)",
    )
  }

  @Test
  @Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
  fun `larger phone keeps blue wave panel in 55 to 65 percent range`() {
    assertWavePanelProportion(
      screenHeightDp = 915f,
      minFraction = 0.55f,
      maxFraction = 0.65f,
      label = "Large phone (412x915dp)",
    )
  }
}
