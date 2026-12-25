package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.catalog.CatalogSeedProvider
import com.example.data.local.CatalogRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.local.RoomSalesSummaryRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartAddResult
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.ui.navigation.KJAppShell
import com.example.ui.navigation.KJDestination
import com.example.ui.sales.SalesContentState
import com.example.ui.sales.SalesUiState
import com.example.ui.screens.SalesScreen
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class KJBatch3SalesCatalogTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var database: KurtJamboDatabase
  private lateinit var catalogRepository: RoomCatalogRepository
  private lateinit var summaryRepository: RoomSalesSummaryRepository
  private lateinit var cartRepository: InMemoryCartRepository

  private val bizA = "biz_alpha"
  private val bizB = "biz_beta"

  @Before
  fun setup() {
    database = Room.inMemoryDatabaseBuilder(
      ApplicationProvider.getApplicationContext(),
      KurtJamboDatabase::class.java,
    )
      .allowMainThreadQueries()
      .build()
    catalogRepository = RoomCatalogRepository(
      dao = database.catalogDao(),
      ioDispatcher = Dispatchers.Unconfined,
    )
    summaryRepository = RoomSalesSummaryRepository(
      dao = database.catalogDao(),
      ioDispatcher = Dispatchers.Unconfined,
    )
    cartRepository = InMemoryCartRepository()
  }

  @After
  fun tearDown() {
    database.close()
  }

  @Test
  fun `money formatter uses integer minor units without floating point`() {
    assertEquals("0", MoneyFormatter.formatMinorUnits(0L))
    assertEquals("400", MoneyFormatter.formatMinorUnits(40_000L))
    assertEquals("1,415", MoneyFormatter.formatMinorUnits(141_500L))
    assertEquals("12.50", MoneyFormatter.formatMinorUnits(1_250L))
    assertEquals(55_000L, MoneyFormatter.majorToMinor(550L))
  }

  @Test
  fun `room catalog returns business products and enforces business isolation`() = runBlocking {
    val catsA = CatalogSeedProvider.debugCategories(bizA)
    val prodsA = CatalogSeedProvider.debugProducts(bizA)
    val catsB = listOf(CatalogCategory("b_cat", bizB, "Special", 1, true))
    val prodsB = listOf(
      CatalogProduct(
        id = "b_prod_1",
        businessId = bizB,
        categoryId = "b_cat",
        categoryName = "Special",
        name = "Beta Exclusive Steak",
        unitPriceMinor = MoneyFormatter.majorToMinor(900),
      ),
    )

    catalogRepository.saveCatalog(catsA, prodsA)
    catalogRepository.saveCatalog(catsB, prodsB)

    val loadedA = catalogRepository.observeProducts(bizA).first()
    val loadedB = catalogRepository.observeProducts(bizB).first()

    assertEquals(prodsA.size, loadedA.size)
    assertTrue(loadedA.all { it.businessId == bizA })
    assertEquals(1, loadedB.size)
    assertEquals("Beta Exclusive Steak", loadedB.first().name)
  }

  @Test
  fun `search is case insensitive and filters by name code barcode and category`() = runBlocking {
    catalogRepository.saveCatalog(
      CatalogSeedProvider.debugCategories(bizA),
      CatalogSeedProvider.debugProducts(bizA),
    )

    val byMixedCase = catalogRepository.observeProducts(bizA, query = "bUrGeR").first()
    assertEquals(listOf("Burger"), byMixedCase.map { it.name })

    val byCode = catalogRepository.observeProducts(bizA, query = "kj-004").first()
    assertEquals(listOf("Fresh Juice"), byCode.map { it.name })

    val byBarcode = catalogRepository.observeProducts(bizA, query = "100002").first()
    assertEquals(listOf("Pizza"), byBarcode.map { it.name })

    val emptyMatch = catalogRepository.observeProducts(bizA, query = "nonexistent_dish").first()
    assertTrue(emptyMatch.isEmpty())
  }

  @Test
  fun `category filtering and all category return accurate subsets`() = runBlocking {
    val categories = CatalogSeedProvider.debugCategories(bizA)
    val products = CatalogSeedProvider.debugProducts(bizA)
    catalogRepository.saveCatalog(categories, products)

    val drinksCatId = "${bizA}_cat_drinks"
    val specialsCatId = "${bizA}_cat_specials"

    val drinksOnly = catalogRepository.observeProducts(bizA, categoryId = drinksCatId).first()
    assertEquals(3, drinksOnly.size)
    assertTrue(drinksOnly.all { it.categoryId == drinksCatId })

    val allItems = catalogRepository.observeProducts(bizA, categoryId = null).first()
    assertEquals(products.size, allItems.size)

    val emptyCategory = catalogRepository.observeProducts(bizA, categoryId = specialsCatId).first()
    assertTrue(emptyCategory.isEmpty())
  }

  @Test
  fun `available only filter hides unavailable and out of stock products`() = runBlocking {
    catalogRepository.saveCatalog(
      CatalogSeedProvider.debugCategories(bizA),
      CatalogSeedProvider.debugProducts(bizA),
    )

    val availableOnly = catalogRepository.observeProducts(bizA, availableOnly = true).first()
    assertTrue(availableOnly.none { it.name == "Grilled Salmon" })
    assertTrue(availableOnly.all { it.canAddToCart })
  }

  @Test
  fun `cart foundation increments duplicate item blocks unavailable and guards business mismatch`() {
    val prods = CatalogSeedProvider.debugProducts(bizA)
    val burger = prods.first { it.name == "Burger" }
    val salmon = prods.first { it.name == "Grilled Salmon" }

    val firstAdd = cartRepository.addProduct(burger, bizA)
    assertEquals(CartAddResult.Added("Burger", newQuantity = 1, totalItemCount = 1), firstAdd)

    val secondAdd = cartRepository.addProduct(burger, bizA)
    assertEquals(CartAddResult.Added("Burger", newQuantity = 2, totalItemCount = 2), secondAdd)
    assertEquals(1, cartRepository.items.value.size)
    assertEquals(2, cartRepository.totalItemCount.value)

    val unavailableAdd = cartRepository.addProduct(salmon, bizA)
    assertEquals(CartAddResult.Unavailable("Grilled Salmon"), unavailableAdd)
    assertEquals(2, cartRepository.totalItemCount.value)

    val mismatchAdd = cartRepository.addProduct(burger, bizB)
    assertEquals(CartAddResult.BusinessMismatch, mismatchAdd)
    assertEquals(2, cartRepository.totalItemCount.value)
  }

  @Test
  fun `empty catalog state displays honestly without fake products`() {
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        SalesScreen(
          uiState = SalesUiState(
            contentState = SalesContentState.EmptyCatalog(isDebugPreview = false),
          ),
          onSearchQueryChange = {},
          onClearSearch = {},
          onCategorySelected = {},
          onToggleFilterSheet = {},
          onAvailableOnlyChange = {},
          onProductClick = {},
          onDismissProductPreview = {},
          onAddToCart = {},
          onRetry = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("sales_empty_catalog_state").assertIsDisplayed()
    composeTestRule.onNodeWithText("No Products in Catalog").assertIsDisplayed()
    composeTestRule.onNodeWithText("0 ETB").assertIsDisplayed()
  }

  @Test
  fun `empty search state displays query message and clear action works`() {
    var cleared = false
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        SalesScreen(
          uiState = SalesUiState(
            searchQuery = "Sushi",
            totalCatalogCount = 8,
            contentState = SalesContentState.EmptySearch("Sushi"),
          ),
          onSearchQueryChange = {},
          onClearSearch = { cleared = true },
          onCategorySelected = {},
          onToggleFilterSheet = {},
          onAvailableOnlyChange = {},
          onProductClick = {},
          onDismissProductPreview = {},
          onAddToCart = {},
          onRetry = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("sales_empty_search_state").assertIsDisplayed()
    composeTestRule.onNodeWithText("Clear Search").performClick()
    assertTrue(cleared)
  }

  @Test
  fun `error state renders retry action`() {
    var retried = false

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        SalesScreen(
          uiState = SalesUiState(
            contentState = SalesContentState.Error("disk_error"),
          ),
          onSearchQueryChange = {},
          onClearSearch = {},
          onCategorySelected = {},
          onToggleFilterSheet = {},
          onAvailableOnlyChange = {},
          onProductClick = {},
          onDismissProductPreview = {},
          onAddToCart = {},
          onRetry = { retried = true },
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_error_state").assertIsDisplayed()
    composeTestRule.onNodeWithText("Retry").performClick()
    assertTrue(retried)
  }

  @Test
  fun `unavailable product card disables quick add button`() {
    val unavailableProduct = CatalogSeedProvider.debugProducts(bizA).first { !it.canAddToCart }

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        SalesScreen(
          uiState = SalesUiState(
            totalCatalogCount = 1,
            contentState = SalesContentState.Ready(listOf(unavailableProduct)),
          ),
          onSearchQueryChange = {},
          onClearSearch = {},
          onCategorySelected = {},
          onToggleFilterSheet = {},
          onAvailableOnlyChange = {},
          onProductClick = {},
          onDismissProductPreview = {},
          onAddToCart = {},
          onRetry = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_card_${unavailableProduct.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("product_add_${unavailableProduct.id}").assertIsNotEnabled()
  }

  @Test
  fun `sales app shell adds item updates cart badge and opens product preview`() {
    val session = CashierSession(
      sessionId = "sess_1",
      cashierId = "KJ001",
      displayName = "Dawit",
      businessId = bizA,
      role = "Cashier",
      source = SessionSource.OWNER_AUTHENTICATED,
      authenticatedAtEpochMs = 1000L,
      expiresAtEpochMs = null,
    )
    val categories = CatalogSeedProvider.debugCategories(bizA)
    val products = CatalogSeedProvider.debugProducts(bizA)
    val burger = products.first { it.name == "Burger" }

    val fakeRepo = object : CatalogRepository {
      override fun observeCategories(businessId: String): Flow<List<CatalogCategory>> =
        flowOf(categories)

      override fun observeProducts(
        businessId: String,
        categoryId: String?,
        query: String,
        availableOnly: Boolean,
      ): Flow<List<CatalogProduct>> = flowOf(products)

      override fun observeTotalProductCount(businessId: String): Flow<Int> = flowOf(products.size)

      override suspend fun saveCatalog(
        categories: List<CatalogCategory>,
        products: List<CatalogProduct>,
        updatedAtEpochMs: Long,
      ) = Unit

      override suspend fun clearCatalogForBusiness(businessId: String) = Unit
    }

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        KJAppShell(
          activeSession = session,
          catalogRepository = fakeRepo,
          salesSummaryRepository = summaryRepository,
          cartRepository = cartRepository,
        )
      }
    }
    composeTestRule.waitForIdle()

    // Scroll directly to Burger quick-add button and tap twice
    composeTestRule.onNodeWithTag("sales_product_grid")
      .performScrollToNode(hasTestTag("product_add_${burger.id}"))
    composeTestRule.onNodeWithTag("product_add_${burger.id}").performClick()
    composeTestRule.onNodeWithTag("product_add_${burger.id}").performClick()
    composeTestRule.waitForIdle()

    assertEquals(2, cartRepository.totalItemCount.value)
    composeTestRule.onNodeWithTag("nav_cart_badge", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()

    // Tap Burger card to open lightweight Product Details preview dialog
    composeTestRule.onNodeWithTag("product_card_${burger.id}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_preview_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("product_preview_add_button").performClick()
    composeTestRule.waitForIdle()

    assertEquals(3, cartRepository.totalItemCount.value)

    // Switch to Cart tab and confirm draft item bridge shows Burger x3
    composeTestRule.onNodeWithTag("nav_item_${KJDestination.ROUTE_CART}").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("cart_draft_item_${burger.id}").assertIsDisplayed()
    composeTestRule.onNodeWithTag("nav_cart_badge_active", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun `sales screen handles failing catalog stream gracefully`() {
    val failingRepo = object : CatalogRepository {
      override fun observeCategories(businessId: String): Flow<List<CatalogCategory>> =
        flow { throw IllegalStateException("sqlite_read_failed") }

      override fun observeProducts(
        businessId: String,
        categoryId: String?,
        query: String,
        availableOnly: Boolean,
      ): Flow<List<CatalogProduct>> = flow { throw IllegalStateException("sqlite_read_failed") }

      override fun observeTotalProductCount(businessId: String): Flow<Int> = flowOf(0)

      override suspend fun saveCatalog(
        categories: List<CatalogCategory>,
        products: List<CatalogProduct>,
        updatedAtEpochMs: Long,
      ) = Unit

      override suspend fun clearCatalogForBusiness(businessId: String) = Unit
    }

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        KJAppShell(
          activeSession = CashierSession(
            sessionId = "sess_err",
            cashierId = "KJ001",
            displayName = "Dawit",
            businessId = bizA,
            role = "Cashier",
            source = SessionSource.OWNER_AUTHENTICATED,
            authenticatedAtEpochMs = 1000L,
            expiresAtEpochMs = null,
          ),
          catalogRepository = failingRepo,
          salesSummaryRepository = summaryRepository,
          cartRepository = cartRepository,
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("sales_error_state").assertIsDisplayed()
  }
}
