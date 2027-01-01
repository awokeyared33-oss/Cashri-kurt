package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalSaleSummaryEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.SaleDao
import com.example.data.payment.RoomSaleRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.cart.CartSnapshot
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.CashTenderError
import com.example.domain.payment.CashTenderValidationResult
import com.example.domain.payment.CashTenderValidator
import com.example.domain.payment.FailClosedExternalPaymentGateway
import com.example.domain.payment.LocalTransactionReference
import com.example.domain.payment.PaymentGatewayOutcome
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStateTransitions
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.receipt.ReceiptFormatter
import com.example.domain.receipt.ReceiptPrintResult
import com.example.domain.receipt.ReceiptPrinter
import com.example.domain.receipt.UnconfiguredReceiptPrinter
import com.example.ui.checkout.CheckoutUiState
import com.example.ui.checkout.CheckoutViewModel
import com.example.ui.components.KJReceiptPreviewDialog
import com.example.ui.screens.CheckoutScreen
import com.example.ui.screens.SaleSuccessScreen
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class KJBatch5PaymentAndSaleTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var database: KurtJamboDatabase
  private lateinit var cartRepository: RoomCartRepository
  private lateinit var saleRepository: RoomSaleRepository

  private val bizA = "biz_alpha"
  private val bizB = "biz_beta"
  private val fixedNow = 1_766_200_000_000L

  private val ownerSessionA = CashierSession(
    sessionId = "sess_a_1",
    cashierId = "CASH-01",
    displayName = "Mina Bekele",
    businessId = bizA,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow - 60_000L,
    expiresAtEpochMs = fixedNow + 3_600_000L,
  )

  private val debugSession = CashierSession(
    sessionId = "sess_dbg_1",
    cashierId = "DEV-01",
    displayName = "Debug Cashier",
    businessId = bizA,
    role = "CASHIER",
    source = SessionSource.DEBUG_PREVIEW,
    authenticatedAtEpochMs = fixedNow - 60_000L,
    expiresAtEpochMs = null,
  )

  private val expiredSession = ownerSessionA.copy(
    sessionId = "sess_exp",
    expiresAtEpochMs = fixedNow - 1_000L,
  )

  private val burger = CatalogProduct(
    id = "prod_burger",
    businessId = bizA,
    categoryId = "cat_food",
    categoryName = "Food",
    name = "Kurt Burger",
    code = "KJ-101",
    unitPriceMinor = 40_000L, // 400 ETB
    isAvailable = true,
    isActive = true,
    isTaxable = true,
  )

  private val juice = CatalogProduct(
    id = "prod_juice",
    businessId = bizA,
    categoryId = "cat_drinks",
    categoryName = "Drinks",
    name = "Mango Juice",
    code = "KJ-201",
    unitPriceMinor = 15_000L, // 150 ETB
    isAvailable = true,
    isActive = true,
    isTaxable = false,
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
      currencyConfig = CurrencyConfig.ETB,
      taxConfiguration = TaxConfiguration.ZeroTax,
      clockMs = { fixedNow },
    )
    saleRepository = RoomSaleRepository(
      saleDao = database.saleDao(),
      cartRepository = cartRepository,
      isDebugBuild = true,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )
  }

  @After
  fun tearDown() {
    database.close()
  }

  @Test
  fun cashTenderValidator_exactAndOverpaymentAndRejections() {
    val exact = CashTenderValidator.validate("550", 55_000L, CurrencyConfig.ETB)
    assertTrue(exact is CashTenderValidationResult.Valid)
    assertEquals(0L, (exact as CashTenderValidationResult.Valid).changeDueMinor)
    assertTrue(exact.isExact)

    val over = CashTenderValidator.validate("600.50", 55_000L, CurrencyConfig.ETB)
    assertTrue(over is CashTenderValidationResult.Valid)
    assertEquals(5_050L, (over as CashTenderValidationResult.Valid).changeDueMinor)
    assertFalse(over.isExact)

    val under = CashTenderValidator.validate("500", 55_000L, CurrencyConfig.ETB)
    assertTrue(under is CashTenderValidationResult.Invalid)
    assertEquals(CashTenderError.INSUFFICIENT, (under as CashTenderValidationResult.Invalid).error)
    assertEquals(5_000L, under.shortfallMinor)

    val neg = CashTenderValidator.validate("-10", 55_000L, CurrencyConfig.ETB)
    assertEquals(CashTenderError.NEGATIVE, (neg as CashTenderValidationResult.Invalid).error)

    val badPrecision = CashTenderValidator.validate("100.555", 55_000L, CurrencyConfig.ETB)
    assertEquals(CashTenderError.INVALID_PRECISION, (badPrecision as CashTenderValidationResult.Invalid).error)

    val zeroFrac = CurrencyConfig(code = "JPY", fractionDigits = 0)
    val jpyPrecision = CashTenderValidator.validate("100.5", 100L, zeroFrac)
    assertEquals(CashTenderError.INVALID_PRECISION, (jpyPrecision as CashTenderValidationResult.Invalid).error)

    val malformed = CashTenderValidator.validate("12..3", 100L, CurrencyConfig.ETB)
    assertEquals(CashTenderError.MALFORMED, (malformed as CashTenderValidationResult.Invalid).error)

    val empty = CashTenderValidator.validate("   ", 100L, CurrencyConfig.ETB)
    assertEquals(CashTenderError.EMPTY, (empty as CashTenderValidationResult.Invalid).error)

    val overflow = CashTenderValidator.validate("999999999999999999999", 100L, CurrencyConfig.ETB)
    assertEquals(CashTenderError.OVERFLOW, (overflow as CashTenderValidationResult.Invalid).error)
  }

  @Test
  fun quickCashAmounts_startWithExactAndAreSortedUnique() {
    val amounts = CashTenderValidator.quickCashAmounts(42_500L, CurrencyConfig.ETB)
    assertTrue(amounts.isNotEmpty())
    assertEquals(42_500L, amounts.first())
    assertEquals(amounts.distinct(), amounts)
    assertTrue(amounts.zipWithNext().all { (a, b) -> a < b })
  }

  @Test
  fun saleStateTransitions_enforceValidLifecycle() {
    assertTrue(SaleStateTransitions.canTransition(SaleStatus.DRAFT, SaleStatus.AWAITING_TENDER))
    assertTrue(SaleStateTransitions.canTransition(SaleStatus.FINALIZING, SaleStatus.PENDING_OWNER_SYNC))
    assertTrue(SaleStateTransitions.canTransition(SaleStatus.FINALIZING, SaleStatus.COMPLETED_LOCAL))
    assertFalse(SaleStateTransitions.canTransition(SaleStatus.DRAFT, SaleStatus.ACCEPTED_BY_OWNER))
    assertFalse(SaleStateTransitions.canTransition(SaleStatus.REJECTED_BY_OWNER, SaleStatus.COMPLETED_LOCAL))
  }

  @Test
  fun externalPaymentMethods_remainHonestlyUnavailable() = runBlocking {
    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    val items = cartRepository.snapshot.value.items

    for (method in PaymentMethod.entries.filter { it != PaymentMethod.CASH }) {
      val gatewayOutcome = FailClosedExternalPaymentGateway.checkAvailability(method)
      assertTrue(gatewayOutcome is PaymentGatewayOutcome.Unavailable)

      val result = saleRepository.finalizeCashSale(
        SaleFinalizationRequest(
          idempotencyKey = LocalTransactionReference.newIdempotencyKey(),
          activeSession = ownerSessionA,
          activeBusinessId = bizA,
          cartItems = items,
          currencyConfig = CurrencyConfig.ETB,
          taxConfiguration = TaxConfiguration.ZeroTax,
          paymentMethod = method,
          cashReceivedMinor = 100_000L,
        ),
      )
      assertTrue("Expected failure for $method", result is SaleFinalizationResult.Failure)
      assertEquals(
        SaleFinalizationFailureReason.PAYMENT_METHOD_UNAVAILABLE,
        (result as SaleFinalizationResult.Failure).reason,
      )
    }
    // Cart must remain untouched
    assertEquals(1, cartRepository.totalItemCount.value)
  }

  @Test
  fun unconfiguredTax_blocksFinalizationAndPreservesCart() = runBlocking {
    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    val items = cartRepository.snapshot.value.items

    val result = saleRepository.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = LocalTransactionReference.newIdempotencyKey(),
        activeSession = ownerSessionA,
        activeBusinessId = bizA,
        cartItems = items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.Unconfigured,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 50_000L,
      ),
    )

    assertTrue(result is SaleFinalizationResult.Failure)
    assertEquals(
      SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE,
      (result as SaleFinalizationResult.Failure).reason,
    )
    assertEquals(1, cartRepository.totalItemCount.value)
    assertTrue(database.saleDao().getRecentSales(bizA).isEmpty())
  }

  @Test
  fun atomicCashSale_exclusiveAndInclusiveTax_persistsAllTablesAndClearsCart() = runBlocking {
    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1) // 400 taxable
    cartRepository.addConfiguredProduct(juice, bizA, quantity = 1) // 150 non-taxable
    val items = cartRepository.snapshot.value.items

    // Exclusive 15% tax on 400 ETB = 60 ETB tax; grand total = 550 + 60 = 610 ETB (61_000L)
    val taxExclusive = TaxConfiguration.Configured(
      rateBasisPoints = 1_500,
      mode = TaxMode.EXCLUSIVE,
      roundingMode = FinancialRoundingMode.HALF_UP,
      label = "VAT",
    )
    val res = saleRepository.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-excl-1",
        activeSession = ownerSessionA,
        activeBusinessId = bizA,
        cartItems = items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = taxExclusive,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 70_000L,
      ),
    )
    assertTrue(res is SaleFinalizationResult.Success)
    val success = res as SaleFinalizationResult.Success
    assertFalse(success.wasDuplicate)
    assertEquals(55_000L, success.sale.subtotalMinor)
    assertEquals(6_000L, success.sale.taxAmountMinor)
    assertEquals(61_000L, success.sale.grandTotalMinor)
    assertEquals(70_000L, success.sale.payment.amountReceivedMinor)
    assertEquals(9_000L, success.sale.payment.changeDueMinor)
    assertEquals(SaleStatus.PENDING_OWNER_SYNC, success.sale.saleStatus)
    assertEquals(SyncOutboxStatus.PENDING, success.sale.syncStatus)
    assertTrue(success.sale.localReference.startsWith("KJ-LOC-"))

    // Active cart cleared atomically ONLY after commit
    assertEquals(0, cartRepository.totalItemCount.value)
    assertTrue(database.cartDao().getItemsForBusiness(bizA).isEmpty())
    assertNull(database.cartDao().getHeaderForBusiness(bizA))

    // All Room tables populated accurately including local_sale_records for Sales header
    assertEquals(1, database.saleDao().countPendingOutbox(bizA))
    assertEquals(2, database.saleDao().getSaleItems(bizA, success.sale.saleId).size)
    assertEquals(1, database.saleDao().getPaymentsForSale(bizA, success.sale.saleId).size)
    val todaySummary = database.catalogDao().observeDailySalesSummary(
      businessId = bizA,
      startOfDayEpochMs = fixedNow - 1_000L,
      endOfDayEpochMs = fixedNow + 86_400_000L,
    ).first()
    assertEquals(1, todaySummary.transactionCount)
    assertEquals(61_000L, todaySummary.totalAmountMinor)

    // Inclusive tax + fixed discount check
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    val items2 = cartRepository.snapshot.value.items
    val taxInclusive = TaxConfiguration.Configured(
      rateBasisPoints = 1_500,
      mode = TaxMode.INCLUSIVE,
      roundingMode = FinancialRoundingMode.HALF_UP,
      label = "VAT",
    )
    val res2 = saleRepository.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-incl-1",
        activeSession = ownerSessionA,
        activeBusinessId = bizA,
        cartItems = items2,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = taxInclusive,
        discountSpec = DiscountSpec.FixedMinor(5_000L, "Promo"),
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 35_000L,
      ),
    )
    assertTrue(res2 is SaleFinalizationResult.Success)
    val s2 = (res2 as SaleFinalizationResult.Success).sale
    assertEquals(40_000L, s2.subtotalMinor)
    assertEquals(5_000L, s2.discountAmountMinor)
    assertEquals(35_000L, s2.grandTotalMinor)
    assertEquals(0L, s2.payment.changeDueMinor)
    assertNotEquals(success.sale.localReference, s2.localReference)
  }

  @Test
  fun duplicateFinalization_isIdempotentAndPreservesSubsequentCart() = runBlocking {
    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    val firstItems = cartRepository.snapshot.value.items

    val req = SaleFinalizationRequest(
      idempotencyKey = "idem-dup-key",
      activeSession = ownerSessionA,
      activeBusinessId = bizA,
      cartItems = firstItems,
      currencyConfig = CurrencyConfig.ETB,
      taxConfiguration = TaxConfiguration.ZeroTax,
      paymentMethod = PaymentMethod.CASH,
      cashReceivedMinor = 50_000L,
    )

    val first = saleRepository.finalizeCashSale(req) as SaleFinalizationResult.Success
    assertFalse(first.wasDuplicate)

    // Cashier starts a brand-new order in the cart
    cartRepository.addConfiguredProduct(juice, bizA, quantity = 1)
    assertEquals(1, cartRepository.totalItemCount.value)

    // Retry of the first request must return existing sale and NOT touch the new cart
    val retry = saleRepository.finalizeCashSale(req) as SaleFinalizationResult.Success
    assertTrue(retry.wasDuplicate)
    assertEquals(first.sale.saleId, retry.sale.saleId)
    assertEquals(first.sale.localReference, retry.sale.localReference)
    assertEquals(1, database.saleDao().getRecentSales(bizA).size)
    assertEquals(1, cartRepository.totalItemCount.value)
  }

  @Test
  fun persistenceFailure_rollsBackAndPreservesActiveCart() = runBlocking {
    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    val items = cartRepository.snapshot.value.items

    val failingDao = object : SaleDao by database.saleDao() {
      override suspend fun finalizeSaleAtomically(
        sale: LocalSaleEntity,
        items: List<LocalSaleItemEntity>,
        payment: LocalPaymentEntity,
        saleSummary: LocalSaleSummaryEntity,
        outboxEntry: LocalSyncOutboxEntity,
        clearCart: Boolean,
      ): Boolean {
        throw RuntimeException("Simulated disk full error")
      }
    }
    val failingRepo = RoomSaleRepository(
      saleDao = failingDao,
      cartRepository = cartRepository,
      isDebugBuild = true,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )

    val result = failingRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-fail-1",
        activeSession = ownerSessionA,
        activeBusinessId = bizA,
        cartItems = items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 50_000L,
      ),
    )

    assertTrue(result is SaleFinalizationResult.Failure)
    assertEquals(
      SaleFinalizationFailureReason.PERSISTENCE_FAILED,
      (result as SaleFinalizationResult.Failure).reason,
    )
    // Cart stays completely intact
    assertEquals(1, cartRepository.totalItemCount.value)
    assertEquals(1, database.cartDao().getItemsForBusiness(bizA).size)
    assertTrue(database.saleDao().getRecentSales(bizA).isEmpty())
  }

  @Test
  fun sessionExpiry_debugBuildGuard_andBusinessIsolation() = runBlocking {
    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    val items = cartRepository.snapshot.value.items

    // Expired session rejected
    val expResult = saleRepository.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-exp",
        activeSession = expiredSession,
        activeBusinessId = bizA,
        cartItems = items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 50_000L,
      ),
    )
    assertEquals(
      SaleFinalizationFailureReason.EXPIRED_SESSION,
      (expResult as SaleFinalizationResult.Failure).reason,
    )

    // Debug preview blocked when isDebugBuild = false
    val releaseRepo = RoomSaleRepository(
      saleDao = database.saleDao(),
      cartRepository = cartRepository,
      isDebugBuild = false,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
    )
    val dbgBlocked = releaseRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-dbg-release",
        activeSession = debugSession,
        activeBusinessId = bizA,
        cartItems = items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 50_000L,
      ),
    )
    assertEquals(
      SaleFinalizationFailureReason.INVALID_SESSION,
      (dbgBlocked as SaleFinalizationResult.Failure).reason,
    )

    // Debug preview allowed in debug build, flagged BLOCKED_DEBUG_PREVIEW
    val dbgOk = saleRepository.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-dbg-ok",
        activeSession = debugSession,
        activeBusinessId = bizA,
        cartItems = items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 50_000L,
      ),
    ) as SaleFinalizationResult.Success
    assertEquals(SaleStatus.COMPLETED_LOCAL, dbgOk.sale.saleStatus)
    assertEquals(SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW, dbgOk.sale.syncStatus)
    assertEquals(0, database.saleDao().countPendingOutbox(bizA))

    // Business B cannot read Business A's finalized sale or receipt
    assertNull(saleRepository.getFinalizedSale(bizB, dbgOk.sale.saleId))
    assertNull(saleRepository.getReceiptForSale(bizB, dbgOk.sale.saleId))
    assertNotNull(saleRepository.getFinalizedSale(bizA, dbgOk.sale.saleId))
  }

  @Test
  fun receiptSnapshot_staysImmutableAfterCatalogChanges_andContainsNoSecrets() = runBlocking {
    database.catalogDao().upsertProducts(
      listOf(
        com.example.data.local.LocalProductEntity(
          id = burger.id,
          businessId = bizA,
          categoryId = burger.categoryId,
          categoryName = burger.categoryName,
          name = burger.name,
          code = burger.code,
          barcode = null,
          description = null,
          unitPriceMinor = burger.unitPriceMinor,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          updatedAtEpochMs = fixedNow,
        ),
      ),
    )

    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 2)
    val res = saleRepository.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-receipt-1",
        activeSession = ownerSessionA,
        activeBusinessId = bizA,
        cartItems = cartRepository.snapshot.value.items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 100_000L,
      ),
    ) as SaleFinalizationResult.Success

    // Mutate live catalog price and product name afterwards
    database.catalogDao().upsertProducts(
      listOf(
        com.example.data.local.LocalProductEntity(
          id = burger.id,
          businessId = bizA,
          categoryId = burger.categoryId,
          categoryName = burger.categoryName,
          name = "Renamed Super Burger",
          code = burger.code,
          barcode = null,
          description = null,
          unitPriceMinor = 99_900L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          updatedAtEpochMs = fixedNow + 60_000L,
        ),
      ),
    )

    // Reloaded receipt must strictly preserve original snapshot
    val reloaded = saleRepository.getReceiptForSale(bizA, res.sale.saleId)
    assertNotNull(reloaded)
    assertEquals("Kurt Burger", reloaded!!.items.first().productName)
    assertEquals(80_000L, reloaded.grandTotalMinor)
    assertEquals(20_000L, reloaded.changeDueMinor)

    val text = ReceiptFormatter.formatPlainText(reloaded)
    assertTrue(text.contains("Kurt Burger"))
    assertTrue(text.contains("800 ETB"))
    assertTrue(text.contains("200 ETB"))
    assertTrue(text.contains("Pending Owner Sync"))
    assertFalse(text.contains("Renamed Super Burger"))
    assertFalse(text.contains("999"))
    assertNull(reloaded.businessAddress)
    assertNull(reloaded.businessContact)
  }

  @Test
  fun printerFailure_doesNotReverseCompletedSale() = runBlocking {
    cartRepository.bindBusiness(bizA)
    cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    val failingPrinter = object : ReceiptPrinter {
      override val isConfigured: Boolean = true
      override suspend fun printReceipt(receipt: ReceiptDocument): ReceiptPrintResult =
        ReceiptPrintResult.Failed("Paper jam")
    }

    val vm = CheckoutViewModel(
      cartRepository = cartRepository,
      saleFinalizer = saleRepository,
      activeSession = ownerSessionA,
      receiptPrinter = failingPrinter,
    )
    vm.resetForNewCheckout()
    vm.onCashInputChanged("500")
    vm.onCompleteCashSale()
    val saleDeadline = System.currentTimeMillis() + 5_000L
    while (vm.uiState.value.completedSale == null && System.currentTimeMillis() < saleDeadline) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      Thread.sleep(10L)
    }

    val sale = vm.uiState.value.completedSale
    assertNotNull(
      "Expected completed sale, but error=${vm.uiState.value.finalizationError}, tender=${vm.uiState.value.tenderValidation}",
      sale,
    )
    vm.onPrintReceipt()
    val printDeadline = System.currentTimeMillis() + 5_000L
    while (vm.uiState.value.receiptFeedback == null && System.currentTimeMillis() < printDeadline) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      Thread.sleep(10L)
    }

    assertTrue(vm.uiState.value.isPrinterError)
    assertEquals("Paper jam", vm.uiState.value.receiptFeedback)
    // Sale remains safely saved in Room
    assertNotNull(saleRepository.getFinalizedSale(bizA, sale!!.saleId))
    // Default unconfigured printer also returns honest Unavailable result
    assertTrue(UnconfiguredReceiptPrinter.printReceipt(vm.uiState.value.receiptDocument!!) is ReceiptPrintResult.Unavailable)
  }

  @Test
  fun migration2To3_preservesExistingV2DataAndCreatesBatch5Tables() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val dbName = "migration_2_3_test.db"
    context.deleteDatabase(dbName)

    val factory = FrameworkSQLiteOpenHelperFactory()
    val callback = object : SupportSQLiteOpenHelper.Callback(2) {
      override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `product_categories` (
            `id` TEXT NOT NULL, `businessId` TEXT NOT NULL, `name` TEXT NOT NULL,
            `sortOrder` INTEGER NOT NULL, `isActive` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_product_categories_businessId_isActive_sortOrder` ON `product_categories` (`businessId`, `isActive`, `sortOrder`)",
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `products` (
            `id` TEXT NOT NULL, `businessId` TEXT NOT NULL, `categoryId` TEXT NOT NULL,
            `categoryName` TEXT NOT NULL, `name` TEXT NOT NULL, `code` TEXT, `barcode` TEXT,
            `description` TEXT, `unitPriceMinor` INTEGER NOT NULL, `currencyCode` TEXT NOT NULL,
            `imageResName` TEXT, `imageLocalPath` TEXT, `isAvailable` INTEGER NOT NULL,
            `isActive` INTEGER NOT NULL, `trackStock` INTEGER NOT NULL, `stockQuantity` INTEGER,
            `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_isActive_categoryId` ON `products` (`businessId`, `isActive`, `categoryId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_name` ON `products` (`businessId`, `name`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_code` ON `products` (`businessId`, `code`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_barcode` ON `products` (`businessId`, `barcode`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `local_sale_records` (
            `saleId` TEXT NOT NULL, `businessId` TEXT NOT NULL, `totalAmountMinor` INTEGER NOT NULL,
            `currencyCode` TEXT NOT NULL, `completedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`saleId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_sale_records_businessId_completedAtEpochMs` ON `local_sale_records` (`businessId`, `completedAtEpochMs`)")
        KurtJamboDatabase.MIGRATION_1_2.migrate(db)
        db.execSQL(
          "INSERT INTO local_sale_records VALUES ('old_sale_1', 'biz_alpha', 25000, 'ETB', 1766000000000)",
        )
        db.execSQL(
          "INSERT INTO cart_headers VALUES ('cart_biz_alpha', 'biz_alpha', 'ETB', 1766000000000, 1766000000000)",
        )
      }

      override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    val helper = factory.create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(callback)
        .build(),
    )
    helper.writableDatabase.close()

    val migratedDb = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbName)
      .addMigrations(
        KurtJamboDatabase.MIGRATION_1_2,
        KurtJamboDatabase.MIGRATION_2_3,
        KurtJamboDatabase.MIGRATION_3_4,
        KurtJamboDatabase.MIGRATION_4_5,
        KurtJamboDatabase.MIGRATION_5_6,
        KurtJamboDatabase.MIGRATION_6_7,
        KurtJamboDatabase.MIGRATION_7_8,
      )
      .allowMainThreadQueries()
      .build()

    runBlocking {
      val header = migratedDb.cartDao().getHeaderForBusiness(bizA)
      assertNotNull(header)
      assertEquals("cart_biz_alpha", header!!.cartId)
      val summary = migratedDb.catalogDao().observeDailySalesSummary(
        businessId = bizA,
        startOfDayEpochMs = 1_765_000_000_000L,
        endOfDayEpochMs = 1_767_000_000_000L,
      ).first()
      assertEquals(1, summary.transactionCount)
      assertEquals(25_000L, summary.totalAmountMinor)
      assertEquals(0, migratedDb.saleDao().countPendingOutbox(bizA))
    }

    migratedDb.close()
    context.deleteDatabase(dbName)
  }

  @Test
  fun checkoutScreen_quickCashAndUnavailableMethodAndCompleteButton() {
    val line = CartLineItem(
      lineId = "line_1",
      cartId = "cart_$bizA",
      businessId = bizA,
      productId = burger.id,
      productName = burger.name,
      categoryName = burger.categoryName,
      currencyCode = "ETB",
      capturedBasePriceMinor = 40_000L,
      quantity = 1,
    )
    val snapshot = CartSnapshot(
      businessId = bizA,
      cartId = "cart_$bizA",
      items = listOf(line),
      currencyConfig = CurrencyConfig.ETB,
      taxConfiguration = TaxConfiguration.ZeroTax,
    )
    var selectedMethodNotice: String? = null
    var completeClicked = false

    val validState = CheckoutUiState(
      cartSnapshot = snapshot,
      activeSession = ownerSessionA,
      activeBusinessId = bizA,
      cashInput = "500",
      tenderValidation = CashTenderValidator.validate("500", 40_000L, CurrencyConfig.ETB),
      quickCashAmounts = CashTenderValidator.quickCashAmounts(40_000L, CurrencyConfig.ETB),
      unavailableMethodNotice = selectedMethodNotice,
    )

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        CheckoutScreen(
          uiState = validState,
          onBack = {},
          onSelectMethod = { if (it != PaymentMethod.CASH) selectedMethodNotice = it.unavailableReason },
          onCashInputChanged = {},
          onQuickCashSelected = {},
          onClearCashInput = {},
          onCompleteCashSale = { completeClicked = true },
        )
      }
    }

    composeTestRule.onNodeWithTag("checkout_amount_due_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("checkout_change_due_value").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("100 ETB").assertIsDisplayed()
    composeTestRule.onNodeWithTag("payment_method_card").performScrollTo().performClick()
    assertNotNull(selectedMethodNotice)
    composeTestRule.onNodeWithTag("checkout_complete_button").assertIsEnabled().performClick()
    assertTrue(completeClicked)
  }

  @Test
  fun saleSuccessAndReceiptPreview_displayHonestStatusAndActions() {
    val line = CartLineItem(
      lineId = "line_1",
      cartId = "cart_$bizA",
      businessId = bizA,
      productId = burger.id,
      productName = burger.name,
      categoryName = burger.categoryName,
      currencyCode = "ETB",
      capturedBasePriceMinor = 40_000L,
      quantity = 1,
    )
    runBlocking {
      cartRepository.bindBusiness(bizA)
      cartRepository.addConfiguredProduct(burger, bizA, quantity = 1)
    }
    val success = runBlocking {
      saleRepository.finalizeCashSale(
        SaleFinalizationRequest(
          idempotencyKey = "idem-ui-success",
          activeSession = ownerSessionA,
          activeBusinessId = bizA,
          cartItems = listOf(line),
          currencyConfig = CurrencyConfig.ETB,
          taxConfiguration = TaxConfiguration.ZeroTax,
          paymentMethod = PaymentMethod.CASH,
          cashReceivedMinor = 50_000L,
        ),
      ) as SaleFinalizationResult.Success
    }

    var newSaleClicked = false
    var viewReceiptClicked = false

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        SaleSuccessScreen(
          sale = success.sale,
          wasDuplicate = false,
          isPrinting = false,
          feedbackMessage = null,
          isFeedbackError = false,
          onViewReceipt = { viewReceiptClicked = true },
          onPrintReceipt = {},
          onShareReceipt = {},
          onNewSale = { newSaleClicked = true },
        )
        KJReceiptPreviewDialog(
          receipt = success.receipt,
          onDismiss = {},
          onPrint = {},
          onShare = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("sale_success_sync_badge").assertIsDisplayed()
    composeTestRule.onNodeWithTag("receipt_preview_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("receipt_grand_total").assertIsDisplayed().assertTextEquals("400 ETB")
    assertFalse(newSaleClicked)
    assertFalse(viewReceiptClicked)
  }
}
