package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.RoomCatalogRepository
import com.example.data.local.RoomSalesSummaryRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.payment.SaleFinalizerRepository
import com.example.data.security.InMemoryFinancialConfigStorage
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.receipt.ReceiptDocument
import com.example.ui.components.KJProductPreviewDialog
import com.example.ui.sales.SalesFeedbackEvent
import com.example.ui.sales.SalesViewModel
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFix2ThreeClickSellTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val mainDispatcher = StandardTestDispatcher()
  private lateinit var db: KurtJamboDatabase
  private lateinit var catalogRepo: RoomCatalogRepository
  private lateinit var summaryRepo: RoomSalesSummaryRepository
  private lateinit var cartRepo: InMemoryCartRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var financialConfigStorage: InMemoryFinancialConfigStorage

  private val bizId = "biz_fix2"
  private val catFood = CatalogCategory("cat_food", bizId, "Food", 1, isActive = true)
  private val sampleProduct = CatalogProduct(
    id = "prod_kitfo",
    businessId = bizId,
    categoryId = catFood.id,
    categoryName = catFood.name,
    name = "Kitfo",
    unitPriceMinor = 45_000L,
    currencyCode = "ETB",
    isAvailable = true,
    trackStock = true,
    stockQuantity = 5,
    isTaxable = true,
  )

  @Before
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    db = Room.inMemoryDatabaseBuilder(ctx, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .setQueryExecutor { it.run() }
      .setTransactionExecutor { it.run() }
      .build()
    catalogRepo = RoomCatalogRepository(db.catalogDao())
    summaryRepo = RoomSalesSummaryRepository(db.catalogDao(), saleDao = db.saleDao())
    financialConfigStorage = InMemoryFinancialConfigStorage()
    financialConfigStorage.save(
      AuthoritativeFinancialConfig(
        businessId = bizId,
        currencyCode = "ETB",
        currencySymbol = "ETB",
        currencyFractionDigits = 2,
        taxPolicy = com.example.domain.finance.TaxPolicy.CONFIGURED,
        roundingMode = FinancialRoundingMode.HALF_UP,
        taxMode = TaxMode.EXCLUSIVE,
        taxRateBasisPoints = 1500,
        financialConfigComplete = true,
        updatedAtEpochMs = 1_000L,
      ),
    )
    cartRepo = InMemoryCartRepository(
      currencyConfig = CurrencyConfig.ETB,
      taxConfiguration = TaxConfiguration.Configured(rateBasisPoints = 1500, mode = TaxMode.EXCLUSIVE, label = "VAT"),
    )
    saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = cartRepo,
      ioDispatcher = mainDispatcher,
    )
    runBlocking {
      catalogRepo.saveCatalog(listOf(catFood), listOf(sampleProduct), 1_000L)
    }
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  private fun ownerSession(): CashierSession = CashierSession(
    sessionId = "sess_fix2",
    cashierId = "c_10",
    displayName = "Hanna",
    businessId = bizId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = 1_000L,
    expiresAtEpochMs = null,
  )

  @Test
  fun threeClickSell_selectQtySell_commitsSalePaymentAndOutboxOfflineWithoutTouchingCart() = runTest(mainDispatcher) {
    // Seed an unrelated multi-item cart line to prove Quick Sell does NOT wipe it!
    cartRepo.addProduct(sampleProduct, bizId)
    assertEquals(1, cartRepo.totalItemCount.value)

    val saleCompletedCalls = AtomicInteger(0)
    val vm = SalesViewModel(
      catalogRepository = catalogRepo,
      salesSummaryRepository = summaryRepo,
      cartRepository = cartRepo,
      activeSession = ownerSession(),
      saleFinalizer = saleRepo,
      financialConfigStorage = financialConfigStorage,
      onSaleCompleted = { saleCompletedCalls.incrementAndGet() },
    )
    val events = mutableListOf<SalesFeedbackEvent>()
    val collector = launch { vm.feedbackEvents.collect { events.add(it) } }
    advanceUntilIdle()

    // Click 1: select product
    vm.onProductClicked(sampleProduct)
    assertNotNull(vm.uiState.value.previewProduct)
    assertEquals(1, vm.uiState.value.quickSellQuantity)

    // Click 2: increase quantity to 2
    vm.onQuickSellQuantityChange(2)
    assertEquals(2, vm.uiState.value.quickSellQuantity)
    // 2 * 450.00 = 900.00 subtotal + 15% VAT (135.00) = 1035.00 -> 103500 minor
    assertEquals(103_500L, vm.uiState.value.quickSellBreakdown?.grandTotalMinor)
    assertTrue(vm.uiState.value.canSubmitQuickSell)

    // Click 3: SELL (double-tap simulated!)
    vm.onQuickSellSubmit()
    vm.onQuickSellSubmit()
    advanceUntilIdle()

    assertNull("Unexpected quickSellError: ${vm.uiState.value.quickSellError}", vm.uiState.value.previewProduct)
    assertEquals(1, saleCompletedCalls.get())
    assertEquals(1, events.filterIsInstance<SalesFeedbackEvent.QuickSaleCompleted>().size)
    // Existing multi-item cart stays intact
    assertEquals(1, cartRepo.totalItemCount.value)

    val recentSales = saleRepo.getRecentSales(bizId, 10)
    assertEquals(1, recentSales.size)
    val sale = recentSales.first()
    assertEquals(90_000L, sale.subtotalMinor)
    assertEquals(13_500L, sale.taxAmountMinor)
    assertEquals(103_500L, sale.grandTotalMinor)
    assertEquals(SyncOutboxStatus.PENDING.name, db.saleDao().getOutboxEntryForSale(bizId, sale.saleId)!!.status)
    val payment = saleRepo.getFinalizedSale(bizId, sale.saleId)!!.payment
    assertEquals(PaymentMethod.CASH, payment.method)
    assertEquals(103_500L, payment.amountReceivedMinor)
    assertEquals(0L, payment.changeDueMinor)

    collector.cancel()
  }

  @Test
  fun quickSell_rejectsInvalidQtyAndInsufficientStock() = runTest(mainDispatcher) {
    val vm = SalesViewModel(
      catalogRepository = catalogRepo,
      salesSummaryRepository = summaryRepo,
      cartRepository = cartRepo,
      activeSession = ownerSession(),
      saleFinalizer = saleRepo,
      financialConfigStorage = financialConfigStorage,
    )
    advanceUntilIdle()

    vm.onProductClicked(sampleProduct)
    vm.onQuickSellQuantityChange(0)
    assertFalse(vm.uiState.value.canSubmitQuickSell)
    assertNotNull(vm.uiState.value.quickSellError)

    vm.onQuickSellQuantityChange(6) // stockQuantity is 5
    assertFalse(vm.uiState.value.canSubmitQuickSell)
    assertTrue(vm.uiState.value.quickSellError!!.contains("5"))

    vm.onQuickSellSubmit()
    advanceUntilIdle()
    assertEquals(0, saleRepo.getRecentSales(bizId, 10).size)
  }

  @Test
  fun quickSell_optionalCashTenderComputesChangeAndBlocksShortfall() = runTest(mainDispatcher) {
    val vm = SalesViewModel(
      catalogRepository = catalogRepo,
      salesSummaryRepository = summaryRepo,
      cartRepository = cartRepo,
      activeSession = ownerSession(),
      saleFinalizer = saleRepo,
      financialConfigStorage = financialConfigStorage,
    )
    advanceUntilIdle()

    vm.onProductClicked(sampleProduct)
    // 1 * 450.00 + 15% VAT = 517.50 (51750 minor)
    vm.onQuickSellCashInputChange("500.00")
    assertFalse(vm.uiState.value.canSubmitQuickSell)
    assertNotNull(vm.uiState.value.quickSellError)

    vm.onQuickSellCashInputChange("600.00")
    assertTrue(vm.uiState.value.canSubmitQuickSell)
    assertEquals(8_250L, vm.uiState.value.quickSellChangeDueMinor) // 600.00 - 517.50 = 82.50
  }

  @Test
  fun quickSell_dbFailureKeepsDialogOpenAndShowsError() = runTest(mainDispatcher) {
    val failingFinalizer = object : SaleFinalizerRepository {
      override suspend fun finalizeCashSale(request: SaleFinalizationRequest): SaleFinalizationResult =
        SaleFinalizationResult.Failure(
          SaleFinalizationFailureReason.PERSISTENCE_FAILED,
          "Disk full while saving sale.",
        )
      override suspend fun getFinalizedSale(businessId: String, saleId: String): FinalizedSale? = null
      override suspend fun getReceiptForSale(businessId: String, saleId: String): ReceiptDocument? = null
      override suspend fun getRecentSales(businessId: String, limit: Int) = emptyList<com.example.data.local.LocalSaleEntity>()
      override suspend fun countPendingOutbox(businessId: String): Int = 0
    }
    val vm = SalesViewModel(
      catalogRepository = catalogRepo,
      salesSummaryRepository = summaryRepo,
      cartRepository = cartRepo,
      activeSession = ownerSession(),
      saleFinalizer = failingFinalizer,
      financialConfigStorage = financialConfigStorage,
    )
    advanceUntilIdle()

    vm.onProductClicked(sampleProduct)
    vm.onQuickSellSubmit()
    advanceUntilIdle()

    assertNotNull("Dialog must remain open on persistence failure", vm.uiState.value.previewProduct)
    assertFalse(vm.uiState.value.isQuickSellSubmitting)
    assertEquals("Disk full while saving sale.", vm.uiState.value.quickSellError)
  }

  @Test
  fun quickSellDialogUi_showsQtyStepperSellButtonAndKeepsAddToCart() {
    val qtyState = androidx.compose.runtime.mutableIntStateOf(1)
    val sellClicksState = androidx.compose.runtime.mutableIntStateOf(0)
    composeRule.setContent {
      KurtJamboCashierTheme {
        KJProductPreviewDialog(
          product = sampleProduct,
          onAddToCart = {},
          onDismiss = {},
          quickSellEnabled = true,
          quickSellQuantity = qtyState.intValue,
          quickSellFormattedTotal = "517.50",
          quickSellCurrencySymbol = "ETB",
          quickSellIsConfigComplete = true,
          canSubmitQuickSell = true,
          onQuickSellQuantityChange = { qtyState.intValue = it },
          onQuickSellCashInputChange = {},
          onQuickSellSubmit = { sellClicksState.intValue++ },
        )
      }
    }
    composeRule.onNodeWithTag("product_preview_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("quick_sell_qty_dec").performScrollTo().assertIsNotEnabled()
    composeRule.onNodeWithTag("quick_sell_qty_inc").performScrollTo().assertIsEnabled().performClick()
    composeRule.onNodeWithTag("quick_sell_submit_button").performScrollTo().assertIsEnabled().performClick()
    composeRule.onNodeWithTag("product_preview_add_button").performScrollTo().assertIsDisplayed()
    assertEquals(2, qtyState.intValue)
    assertEquals(1, sellClicksState.intValue)
  }
}
