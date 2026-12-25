package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.domain.cart.CartLineItem
import com.example.domain.cart.CartMutationResult
import com.example.domain.cart.CartSnapshot
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.catalog.ProductModifierGroup
import com.example.domain.catalog.ProductModifierOption
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.finance.TaxConfiguration
import com.example.ui.cart.CartUiState
import com.example.ui.screens.CartScreen
import com.example.ui.screens.ProductDetailsScreen
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class KJBatch4CartAndUiTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var database: KurtJamboDatabase
  private lateinit var cartRepository: RoomCartRepository

  private val bizA = "biz_alpha"
  private val bizB = "biz_beta"

  private val burger = CatalogProduct(
    id = "prod_burger",
    businessId = bizA,
    categoryId = "cat_food",
    categoryName = "Food",
    name = "Burger",
    code = "KJ-001",
    description = "Grilled beef burger.",
    unitPriceMinor = MoneyFormatter.majorToMinor(400),
    isAvailable = true,
    isActive = true,
    modifierGroups = listOf(
      ProductModifierGroup(
        id = "size",
        name = "Size",
        isRequired = true,
        allowMultiple = false,
        options = listOf(
          ProductModifierOption("reg", "Regular", 0L),
          ProductModifierOption("lrg", "Large", 10_000L),
        ),
      ),
      ProductModifierGroup(
        id = "addons",
        name = "Add-ons",
        isRequired = false,
        allowMultiple = true,
        options = listOf(
          ProductModifierOption("cheese", "Extra Cheese", 5_000L),
          ProductModifierOption("bacon", "Beef Bacon", 8_000L),
        ),
      ),
    ),
  )

  private val water = CatalogProduct(
    id = "prod_water",
    businessId = bizA,
    categoryId = "cat_drinks",
    categoryName = "Drinks",
    name = "Cold Water",
    unitPriceMinor = MoneyFormatter.majorToMinor(30),
    isAvailable = true,
    isActive = true,
    trackStock = true,
    stockQuantity = 3,
  )

  private val soldOut = CatalogProduct(
    id = "prod_salmon",
    businessId = bizA,
    categoryId = "cat_food",
    categoryName = "Food",
    name = "Grilled Salmon",
    unitPriceMinor = MoneyFormatter.majorToMinor(620),
    isAvailable = false,
    isActive = true,
  )

  @Before
  fun setup() {
    database = Room.inMemoryDatabaseBuilder(
      ApplicationProvider.getApplicationContext(),
      KurtJamboDatabase::class.java,
    )
      .allowMainThreadQueries()
      .build()
    cartRepository = RoomCartRepository(
      cartDao = database.cartDao(),
      ioDispatcher = Dispatchers.Unconfined,
      taxConfiguration = TaxConfiguration.Unconfigured,
    )
  }

  @After
  fun tearDown() {
    database.close()
  }

  @Test
  fun `room cart persists restores and enforces business isolation`() = runBlocking {
    cartRepository.bindBusiness(bizA)
    val added = cartRepository.addConfiguredProduct(
      product = burger,
      activeBusinessId = bizA,
      quantity = 2,
      selectedOptions = listOf(
        SelectedProductOption("size", "Size", "reg", "Regular", 0L),
      ),
    )
    assertTrue(added is CartMutationResult.Success)
    assertEquals(2, cartRepository.totalItemCount.value)

    // Simulate process restart with brand-new repository sharing same DB
    val restartedRepo = RoomCartRepository(
      cartDao = database.cartDao(),
      ioDispatcher = Dispatchers.Unconfined,
    )
    restartedRepo.bindBusiness(bizA)
    assertEquals(1, restartedRepo.snapshot.value.items.size)
    assertEquals(2, restartedRepo.totalItemCount.value)
    assertEquals("Regular", restartedRepo.snapshot.value.items.first().configurationSummary)

    // Switching to business B must NEVER expose business A's cart
    restartedRepo.bindBusiness(bizB)
    assertTrue(restartedRepo.snapshot.value.items.isEmpty())
    assertEquals(0, restartedRepo.totalItemCount.value)
  }

  @Test
  fun `different modifier configurations stay separate while identical sets merge`() = runBlocking {
    cartRepository.bindBusiness(bizA)
    val regCheese = listOf(
      SelectedProductOption("size", "Size", "reg", "Regular", 0L),
      SelectedProductOption("addons", "Add-ons", "cheese", "Extra Cheese", 5_000L),
    )
    val regCheeseReversed = regCheese.reversed()
    val largeBacon = listOf(
      SelectedProductOption("size", "Size", "lrg", "Large", 10_000L),
      SelectedProductOption("addons", "Add-ons", "bacon", "Beef Bacon", 8_000L),
    )

    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1, selectedOptions = regCheese)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 2, selectedOptions = regCheeseReversed)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1, selectedOptions = largeBacon)

    val lines = cartRepository.snapshot.value.items
    assertEquals(2, lines.size)
    assertEquals(4, cartRepository.totalItemCount.value)

    val regLine = lines.first { it.configurationSummary.contains("Regular") }
    val lrgLine = lines.first { it.configurationSummary.contains("Large") }
    assertEquals(3, regLine.quantity)
    assertEquals(45_000L, regLine.capturedUnitPriceMinor) // 400 + 50
    assertEquals(135_000L, regLine.lineTotalMinor)
    assertEquals(1, lrgLine.quantity)
    assertEquals(58_000L, lrgLine.capturedUnitPriceMinor) // 400 + 100 + 80
  }

  @Test
  fun `quantity increase decrease remove clear and stock limits work safely`() = runBlocking {
    cartRepository.bindBusiness(bizA)
    val res = cartRepository.addConfiguredProduct(water, bizA, quantity = 1) as CartMutationResult.Success
    val lineId = res.lineId!!

    // Decrease from 1 must reject (cannot become 0 for active line)
    val decBlocked = cartRepository.decreaseLineQuantity(lineId)
    assertTrue(decBlocked is CartMutationResult.InvalidQuantity)

    // Increase up to tracked stock (3) succeeds; exceeding (4) fails
    assertTrue(cartRepository.increaseLineQuantity(lineId) is CartMutationResult.Success)
    assertTrue(cartRepository.increaseLineQuantity(lineId) is CartMutationResult.Success)
    assertTrue(cartRepository.increaseLineQuantity(lineId) is CartMutationResult.InsufficientStock)
    assertEquals(3, cartRepository.totalItemCount.value)

    // Decrease from 3 -> 2
    assertTrue(cartRepository.decreaseLineQuantity(lineId) is CartMutationResult.Success)
    assertEquals(2, cartRepository.totalItemCount.value)

    // Remove line
    assertTrue(cartRepository.removeLine(lineId) is CartMutationResult.Success)
    assertTrue(cartRepository.snapshot.value.items.isEmpty())

    // Add again and clear cart
    cartRepository.addConfiguredProduct(water, bizA, quantity = 1)
    assertTrue(cartRepository.clearCartForBusiness(bizA) is CartMutationResult.Success)
    assertEquals(0, cartRepository.totalItemCount.value)
  }

  @Test
  fun `unavailable product and catalog price changes are handled honestly`() = runBlocking {
    cartRepository.bindBusiness(bizA)
    assertTrue(cartRepository.addConfiguredProduct(soldOut, bizA, 1) is CartMutationResult.Unavailable)

    cartRepository.addConfiguredProduct(water, bizA, 1)
    val lineId = cartRepository.snapshot.value.items.first().lineId

    // Catalog price rises from 30 -> 45 ETB: captured price must NOT silently change!
    val updatedWater = water.copy(unitPriceMinor = MoneyFormatter.majorToMinor(45))
    cartRepository.reconcileWithCatalog(bizA, listOf(updatedWater))
    val afterRefresh = cartRepository.snapshot.value.items.first()
    assertEquals(3_000L, afterRefresh.capturedBasePriceMinor)
    assertEquals(4_500L, afterRefresh.currentCatalogPriceMinor)
    assertTrue(afterRefresh.hasPriceChange)

    // Explicit acceptance updates captured price
    assertTrue(cartRepository.acceptCatalogPriceUpdate(lineId) is CartMutationResult.Success)
    val afterAccept = cartRepository.snapshot.value.items.first()
    assertEquals(4_500L, afterAccept.capturedBasePriceMinor)
    assertFalse(afterAccept.hasPriceChange)
  }

  @Test
  fun `product details screen enforces required options and calculates line total`() {
    var addedQty = 0
    var addedOptions: List<SelectedProductOption> = emptyList()

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        ProductDetailsScreen(
          product = burger,
          onBack = {},
          onAddToCart = { qty, opts ->
            addedQty = qty
            addedOptions = opts
          },
        )
      }
    }
    composeTestRule.waitForIdle()

    // Required Size group not selected yet -> Add disabled
    composeTestRule.onNodeWithTag("product_details_add_button").assertIsNotEnabled()

    // Select Large (+100 ETB) and Extra Cheese (+50 ETB) and increase qty to 2
    composeTestRule.onNodeWithTag("modifier_option_size_lrg").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("modifier_option_addons_cheese").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("product_details_qty_increase").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Unit = 400 + 100 + 50 = 550; Qty = 2 -> Total = 1,100 ETB
    composeTestRule.onNodeWithText("1,100 ETB").assertIsDisplayed()
    composeTestRule.onNodeWithTag("product_details_add_button").performClick()
    assertEquals(2, addedQty)
    assertEquals(2, addedOptions.size)
  }

  @Test
  fun `cart screen shows unconfigured tax warning blocks unsafe checkout and opens confirm dialogs`() {
    val lineItem = CartLineItem(
      lineId = "line_1",
      cartId = "cart_$bizA",
      businessId = bizA,
      productId = water.id,
      productName = water.name,
      categoryName = water.categoryName,
      currencyCode = "ETB",
      capturedBasePriceMinor = 3_000L,
      currentCatalogPriceMinor = 4_500L, // price changed
      quantity = 2,
      isAvailableInCatalog = true,
    )
    val snapshot = CartSnapshot(
      businessId = bizA,
      cartId = "cart_$bizA",
      items = listOf(lineItem),
      taxConfiguration = TaxConfiguration.Unconfigured,
    )

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        CartScreen(
          uiState = CartUiState(snapshot = snapshot),
          onBackToSales = {},
          onIncreaseQuantity = {},
          onDecreaseQuantity = {},
          onRequestRemove = {},
          onConfirmRemove = {},
          onDismissRemoveDialog = {},
          onRequestClearCart = {},
          onConfirmClearCart = {},
          onDismissClearDialog = {},
          onAcceptPriceUpdate = {},
          onRetryPersistence = {},
          onCheckoutClick = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("cart_config_incomplete_banner").assertIsDisplayed()
    composeTestRule.onNodeWithText("Not Configured").assertIsDisplayed()
    composeTestRule.onNodeWithTag("cart_accept_price_line_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("cart_checkout_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("cart_summary_grand_total_value").assertIsDisplayed()
  }

  @Test
  fun `empty cart screen renders honest empty state`() {
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        CartScreen(
          uiState = CartUiState(snapshot = CartSnapshot(businessId = bizA)),
          onBackToSales = {},
          onIncreaseQuantity = {},
          onDecreaseQuantity = {},
          onRequestRemove = {},
          onConfirmRemove = {},
          onDismissRemoveDialog = {},
          onRequestClearCart = {},
          onConfirmClearCart = {},
          onDismissClearDialog = {},
          onAcceptPriceUpdate = {},
          onRetryPersistence = {},
          onCheckoutClick = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("cart_empty_state").assertIsDisplayed()
    composeTestRule.onNodeWithText("Your Cart Is Empty").assertIsDisplayed()
  }

  @Test
  fun `unavailable item in cart shows warning and blocks checkout`() {
    val lineItem = CartLineItem(
      lineId = "line_unavail",
      cartId = "cart_$bizA",
      businessId = bizA,
      productId = soldOut.id,
      productName = soldOut.name,
      categoryName = soldOut.categoryName,
      currencyCode = "ETB",
      capturedBasePriceMinor = 62_000L,
      quantity = 1,
      isAvailableInCatalog = false,
    )
    val snapshot = CartSnapshot(
      businessId = bizA,
      cartId = "cart_$bizA",
      items = listOf(lineItem),
      taxConfiguration = TaxConfiguration.ZeroTax,
    )

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        CartScreen(
          uiState = CartUiState(snapshot = snapshot),
          onBackToSales = {},
          onIncreaseQuantity = {},
          onDecreaseQuantity = {},
          onRequestRemove = {},
          onConfirmRemove = {},
          onDismissRemoveDialog = {},
          onRequestClearCart = {},
          onConfirmClearCart = {},
          onDismissClearDialog = {},
          onAcceptPriceUpdate = {},
          onRetryPersistence = {},
          onCheckoutClick = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("cart_item_unavailable_line_unavail").assertIsDisplayed()
    composeTestRule.onNodeWithTag("cart_checkout_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("cart_checkout_blocked_reason").assertIsDisplayed()
  }

  @Test
  fun `cart confirmation dialogs trigger confirm callbacks for remove and clear`() {
    var removedConfirmed = false
    var clearConfirmed = false
    val lineItem = CartLineItem(
      lineId = "line_1",
      cartId = "cart_$bizA",
      businessId = bizA,
      productId = water.id,
      productName = water.name,
      categoryName = water.categoryName,
      currencyCode = "ETB",
      capturedBasePriceMinor = 3_000L,
      quantity = 1,
    )

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        CartScreen(
          uiState = CartUiState(
            snapshot = CartSnapshot(businessId = bizA, items = listOf(lineItem)),
            pendingRemoveLine = lineItem,
          ),
          onBackToSales = {},
          onIncreaseQuantity = {},
          onDecreaseQuantity = {},
          onRequestRemove = {},
          onConfirmRemove = { removedConfirmed = true },
          onDismissRemoveDialog = {},
          onRequestClearCart = {},
          onConfirmClearCart = { clearConfirmed = true },
          onDismissClearDialog = {},
          onAcceptPriceUpdate = {},
          onRetryPersistence = {},
          onCheckoutClick = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("kj_confirmation_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("dialog_confirm_button").performClick()
    assertTrue(removedConfirmed)
    assertFalse(clearConfirmed)
  }

  @Test
  fun `migration 1 to 2 creates cart tables and preserves existing v1 catalog schema`() {
    val db = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
      androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(
        ApplicationProvider.getApplicationContext(),
      )
        .name(null) // in-memory SQLite
        .callback(
          object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
              db.execSQL(
                "CREATE TABLE products (id TEXT NOT NULL PRIMARY KEY, businessId TEXT NOT NULL, name TEXT NOT NULL)",
              )
              db.execSQL("INSERT INTO products (id, businessId, name) VALUES ('p1', '$bizA', 'Burger')")
            }

            override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
          },
        )
        .build(),
    ).writableDatabase

    KurtJamboDatabase.MIGRATION_1_2.migrate(db)

    // Existing v1 row preserved
    db.query("SELECT name FROM products WHERE id = 'p1'").use { cursor ->
      assertTrue(cursor.moveToFirst())
      assertEquals("Burger", cursor.getString(0))
    }

    // New v2 cart tables exist and accept writes
    db.execSQL(
      "INSERT INTO cart_headers (cartId, businessId, currencyCode, createdAtEpochMs, updatedAtEpochMs) VALUES ('c1', '$bizA', 'ETB', 1, 1)",
    )
    db.query("SELECT COUNT(*) FROM cart_headers").use { cursor ->
      assertTrue(cursor.moveToFirst())
      assertEquals(1, cursor.getInt(0))
    }
    db.query("SELECT COUNT(*) FROM cart_items").use { cursor ->
      assertTrue(cursor.moveToFirst())
      assertEquals(0, cursor.getInt(0))
    }
    db.close()
  }
}
