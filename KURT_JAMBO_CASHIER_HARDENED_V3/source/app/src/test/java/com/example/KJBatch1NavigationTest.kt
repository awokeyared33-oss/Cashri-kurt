package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.navigation.KJAppShell
import com.example.ui.navigation.KJDestination
import com.example.ui.theme.KJColors
import com.example.ui.theme.KurtJamboCashierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJBatch1NavigationTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `app starts on sales screen and hides hello android placeholder`() {
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        KJAppShell()
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Hello Android!").assertDoesNotExist()
    composeTestRule.onNodeWithTag("screen_sales").assertIsDisplayed()
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_SALES}").assertIsSelected()
    composeTestRule.onNodeWithTag("nav_active_badge_${KJDestination.ROUTE_SALES}").assertIsDisplayed()
  }

  @Test
  fun `all five destinations navigate and move raised active circular badge`() {
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        KJAppShell()
      }
    }
    composeTestRule.waitForIdle()

    val salesBadgeX = composeTestRule
      .onNodeWithTag("nav_active_badge_${KJDestination.ROUTE_SALES}")
      .getUnclippedBoundsInRoot()
      .left

    // Tap Cart
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_CART}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("screen_cart").assertIsDisplayed()
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_CART}").assertIsSelected()
    val cartBadgeX = composeTestRule
      .onNodeWithTag("nav_active_badge_${KJDestination.ROUTE_CART}")
      .getUnclippedBoundsInRoot()
      .left
    assertTrue("Expected Cart badge ($cartBadgeX) to move right of Sales badge ($salesBadgeX)", cartBadgeX > salesBadgeX)

    // Tap Orders
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_ORDERS}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("screen_orders").assertIsDisplayed()
    val ordersBadgeX = composeTestRule
      .onNodeWithTag("nav_active_badge_${KJDestination.ROUTE_ORDERS}")
      .getUnclippedBoundsInRoot()
      .left
    assertTrue("Expected Orders badge ($ordersBadgeX) to move right of Cart badge ($cartBadgeX)", ordersBadgeX > cartBadgeX)

    // Tap Sync
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_SYNC}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("screen_sync").assertIsDisplayed()
    val syncBadgeX = composeTestRule
      .onNodeWithTag("nav_active_badge_${KJDestination.ROUTE_SYNC}")
      .getUnclippedBoundsInRoot()
      .left
    assertTrue("Expected Sync badge ($syncBadgeX) to move right of Orders badge ($ordersBadgeX)", syncBadgeX > ordersBadgeX)

    // Tap Profile
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_PROFILE}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("screen_profile").assertIsDisplayed()
    composeTestRule.onNodeWithText("CASHIER").assertIsDisplayed()
    val profileBadgeX = composeTestRule
      .onNodeWithTag("nav_active_badge_${KJDestination.ROUTE_PROFILE}")
      .getUnclippedBoundsInRoot()
      .left
    assertTrue("Expected Profile badge ($profileBadgeX) to move right of Sync badge ($syncBadgeX)", profileBadgeX > syncBadgeX)

    // Return to Sales
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_SALES}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("screen_sales").assertIsDisplayed()
  }

  @Test
  fun `brand theme locks exact Kurt and Jambo colors without dynamic override`() {
    var observedPrimary: androidx.compose.ui.graphics.Color? = null
    var observedBackground: androidx.compose.ui.graphics.Color? = null
    var observedSecondary: androidx.compose.ui.graphics.Color? = null

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        observedPrimary = MaterialTheme.colorScheme.primary
        observedBackground = MaterialTheme.colorScheme.background
        observedSecondary = MaterialTheme.colorScheme.secondary
      }
    }
    composeTestRule.waitForIdle()

    assertEquals(KJColors.PrimaryBlue, observedPrimary)
    assertEquals(KJColors.Background, observedBackground)
    assertEquals(KJColors.SecondaryBlue, observedSecondary)
  }
}
