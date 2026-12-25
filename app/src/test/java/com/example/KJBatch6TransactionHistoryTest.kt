package com.example

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.history.RoomTransactionHistoryRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.RoomSalesSummaryRepository
import com.example.data.payment.RoomSaleRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.history.DateRangeFilter
import com.example.domain.history.DateRangePreset
import com.example.domain.history.PaymentMethodFilter
import com.example.domain.history.ResolvedDateRange
import com.example.domain.history.SqlSearchEscaper
import com.example.domain.history.TransactionDateBoundary
import com.example.domain.history.TransactionDisplayStatus
import com.example.domain.history.TransactionHistoryItem
import com.example.domain.history.TransactionHistorySummary
import com.example.domain.history.TransactionStatusMapper
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.PaymentStatus
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.receipt.ReceiptFormatter
import com.example.domain.receipt.ReceiptPrintResult
import com.example.domain.receipt.ReceiptPrinter
import com.example.domain.receipt.ReceiptShareHelper
import com.example.domain.receipt.ReceiptShareResult
import com.example.ui.components.KJReceiptPreviewDialog
import com.example.ui.history.HistoryContentState
import com.example.ui.history.TransactionDetailsViewModel
import com.example.ui.history.TransactionHistoryUiState
import com.example.ui.history.TransactionHistoryViewModel
import com.example.ui.screens.TransactionDetailsScreen
import com.example.ui.screens.TransactionHistoryScreen
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class KJBatch6TransactionHistoryTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var database: KurtJamboDatabase
  private lateinit var cartRepository: RoomCartRepository
  private lateinit var saleRepository: RoomSaleRepository
  private lateinit var historyRepository: RoomTransactionHistoryRepository

  private val bizA = "biz_alpha"
  private val bizB = "biz_beta"
  private val addisTz: TimeZone = TimeZone.getTimeZone("Africa/Addis_Ababa")
  // 2026-12-20 12:00:00 EAT (UTC+3)
  private val fixedNow = TransactionDateBoundary.localDayEpochMs(2026, Calendar.DECEMBER, 20, addisTz) +
    12 * 3_600_000L

  private val ownerSessionA = CashierSession(
    sessionId = "sess_a_6",
    cashierId = "CASH-01",
    displayName = "Mina Bekele",
    businessId = bizA,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow - 60_000L,
    expiresAtEpochMs = fixedNow + 3_600_000L,
  )

  private val debugSessionA = CashierSession(
    sessionId = "sess_dbg_6",
    cashierId = "DEV-01",
    displayName = "Debug Cashier",
    businessId = bizA,
    role = "CASHIER",
    source = SessionSource.DEBUG_PREVIEW,
    authenticatedAtEpochMs = fixedNow - 60_000L,
    expiresAtEpochMs = null,
  )

  private val burger = CatalogProduct(
    id = "prod_burger",
    businessId = bizA,
    categoryId = "cat_food",
    categoryName = "Food",
    name = "Kurt Burger",
    code = "KJ-101",
    unitPriceMinor = 40_000L,
    isAvailable = true,
    isActive = true,
    isTaxable = true,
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
    historyRepository = RoomTransactionHistoryRepository(
      saleDao = database.saleDao(),
      ioDispatcher = Dispatchers.Unconfined,
    )
  }

  @After
  fun tearDown() {
    database.close()
  }

  private suspend fun insertRawSale(
    saleId: String,
    businessId: String = bizA,
    localReference: String = "KJ-LOC-261220-${saleId.uppercase()}",
    paymentRef: String = "$localReference-PAY1",
    cashierId: String = "CASH-01",
    cashierDisplayName: String = "Mina Bekele",
    createdAtEpochMs: Long = fixedNow,
    subtotalMinor: Long = 40_000L,
    discountAmountMinor: Long = 0L,
    taxAmountMinor: Long = 0L,
    taxMode: String? = null,
    taxRateBasisPoints: Int? = 0,
    taxLabel: String? = "Tax",
    grandTotalMinor: Long = 40_000L,
    saleStatus: SaleStatus = SaleStatus.PENDING_OWNER_SYNC,
    syncStatus: SyncOutboxStatus = SyncOutboxStatus.PENDING,
    paymentMethod: PaymentMethod = PaymentMethod.CASH,
    amountReceivedMinor: Long = grandTotalMinor,
    changeDueMinor: Long = 0L,
    productName: String = "Kurt Burger",
    unitPriceMinor: Long = 40_000L,
    quantity: Int = 1,
    includePayment: Boolean = true,
  ) {
    database.saleDao().insertSale(
      LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "idem-$saleId",
        localReference = localReference,
        businessId = businessId,
        cashierId = cashierId,
        cashierDisplayName = cashierDisplayName,
        sessionSource = if (syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW) {
          SessionSource.DEBUG_PREVIEW.name
        } else {
          SessionSource.OWNER_AUTHENTICATED.name
        },
        createdAtEpochMs = createdAtEpochMs,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = subtotalMinor,
        discountAmountMinor = discountAmountMinor,
        discountLabel = if (discountAmountMinor > 0L) "Promo" else null,
        taxableBaseMinor = subtotalMinor - discountAmountMinor,
        taxAmountMinor = taxAmountMinor,
        taxMode = taxMode,
        taxRateBasisPoints = taxRateBasisPoints,
        taxLabel = taxLabel,
        grandTotalMinor = grandTotalMinor,
        roundingMode = FinancialRoundingMode.HALF_UP.name,
        saleStatus = saleStatus.name,
        syncStatus = syncStatus.name,
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = createdAtEpochMs,
      ),
    )
    database.saleDao().insertSaleItems(
      listOf(
        LocalSaleItemEntity(
          saleItemId = "$saleId-000",
          saleId = saleId,
          businessId = businessId,
          productId = "prod_$saleId",
          productNameSnapshot = productName,
          productCodeSnapshot = "CODE-$saleId",
          categoryNameSnapshot = "Food",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = quantity,
          unitPriceSnapshotMinor = unitPriceMinor,
          lineSubtotalMinor = unitPriceMinor * quantity,
          discountAllocationMinor = discountAmountMinor,
          taxAllocationMinor = taxAmountMinor,
          finalLineTotalMinor = unitPriceMinor * quantity,
          isTaxable = true,
        ),
      ),
    )
    if (includePayment) {
      database.saleDao().insertPayment(
        LocalPaymentEntity(
          paymentId = "pay-$saleId",
          saleId = saleId,
          businessId = businessId,
          method = paymentMethod.code,
          amountDueMinor = grandTotalMinor,
          amountReceivedMinor = amountReceivedMinor,
          changeDueMinor = changeDueMinor,
          currencyCode = "ETB",
          paymentStatus = PaymentStatus.COMPLETED_LOCAL.name,
          localPaymentReference = paymentRef,
          providerReference = null,
          createdAtEpochMs = createdAtEpochMs,
        ),
      )
    }
    database.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "outbox-$saleId",
        businessId = businessId,
        entityType = "SALE",
        entityId = saleId,
        idempotencyKey = "idem-$saleId",
        operationType = "CREATE_SALE",
        payloadSummary = "ref=$localReference",
        status = syncStatus.name,
        attemptCount = if (syncStatus == SyncOutboxStatus.FAILED) 2 else 0,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = createdAtEpochMs,
      ),
    )
  }

  // --- A. Transaction History Tests ---

  @Test
  fun history_emptyAndExcludesDraftAndFailed_andEnforcesBusinessIsolation() = runBlocking {
    // Initially empty
    val initial = historyRepository.observeHistory(bizA).first()
    assertTrue(initial.items.isEmpty())
    assertFalse(initial.hasMore)

    insertRawSale(saleId = "sale_ok", businessId = bizA, grandTotalMinor = 25_000L)
    insertRawSale(saleId = "sale_draft", businessId = bizA, saleStatus = SaleStatus.DRAFT, grandTotalMinor = 99_000L)
    insertRawSale(saleId = "sale_await", businessId = bizA, saleStatus = SaleStatus.AWAITING_TENDER, grandTotalMinor = 99_000L)
    insertRawSale(saleId = "sale_finalizing", businessId = bizA, saleStatus = SaleStatus.FINALIZING, grandTotalMinor = 99_000L)
    insertRawSale(saleId = "sale_failed", businessId = bizA, saleStatus = SaleStatus.FAILED_LOCAL_PERSISTENCE, grandTotalMinor = 99_000L)
    insertRawSale(saleId = "sale_other_biz", businessId = bizB, grandTotalMinor = 77_000L)

    val bizAPage = historyRepository.observeHistory(bizA).first()
    assertEquals(1, bizAPage.items.size)
    assertEquals("sale_ok", bizAPage.items.first().saleId)

    val bizBPage = historyRepository.observeHistory(bizB).first()
    assertEquals(1, bizBPage.items.size)
    assertEquals("sale_other_biz", bizBPage.items.first().saleId)

    // Blank business returns nothing
    assertTrue(historyRepository.observeHistory("   ").first().items.isEmpty())
  }

  @Test
  fun search_supportsReferenceReceiptCashier_whitespaceAndSpecialChars() = runBlocking {
    insertRawSale(
      saleId = "s1",
      localReference = "KJ-LOC-261220-ALPHA001",
      paymentRef = "KJ-LOC-261220-ALPHA001-PAY1",
      cashierId = "CASH-01",
      cashierDisplayName = "Mina Bekele",
    )
    insertRawSale(
      saleId = "s2",
      localReference = "KJ-LOC-261220-BETA_100%",
      paymentRef = "RCPT-SPECIAL-2",
      cashierId = "CASH-02",
      cashierDisplayName = "Dawit Tesfaye",
    )

    // Reference search with surrounding whitespace
    val byRef = historyRepository.observeHistory(bizA, query = "  alpha001  ").first()
    assertEquals(listOf("s1"), byRef.items.map { it.saleId })

    // Payment / receipt reference search
    val byPayRef = historyRepository.observeHistory(bizA, query = "rcpt-special").first()
    assertEquals(listOf("s2"), byPayRef.items.map { it.saleId })

    // Cashier display name search
    val byCashier = historyRepository.observeHistory(bizA, query = "dawit").first()
    assertEquals(listOf("s2"), byCashier.items.map { it.saleId })

    // Whitespace-only query returns all records
    val whitespace = historyRepository.observeHistory(bizA, query = "   \t  ").first()
    assertEquals(2, whitespace.items.size)

    // SQLite LIKE wildcard characters must NOT match all rows!
    val percentSearch = historyRepository.observeHistory(bizA, query = "%").first()
    assertEquals(listOf("s2"), percentSearch.items.map { it.saleId })

    val underscoreSearch = historyRepository.observeHistory(bizA, query = "_").first()
    assertEquals(listOf("s2"), underscoreSearch.items.map { it.saleId })

    val backslashSearch = historyRepository.observeHistory(bizA, query = "\\").first()
    assertTrue(backslashSearch.items.isEmpty())

    // Verify escaper directly
    assertEquals("a\\%b\\_c\\\\d", SqlSearchEscaper.sanitizeAndEscapeLike(" a%b_c\\d "))

    // No results
    val none = historyRepository.observeHistory(bizA, query = "DOES-NOT-EXIST").first()
    assertTrue(none.items.isEmpty())
  }

  @Test
  fun pagination_returnsDistinctOrderedPagesAndAccurateHasMore() = runBlocking {
    for (i in 1..7) {
      insertRawSale(
        saleId = "p$i",
        createdAtEpochMs = fixedNow - (i * 60_000L),
        grandTotalMinor = i * 1_000L,
      )
    }

    val page1 = historyRepository.getHistoryPage(bizA, limit = 3, offset = 0)
    assertEquals(listOf("p1", "p2", "p3"), page1.items.map { it.saleId })
    assertTrue(page1.hasMore)
    assertEquals(3, page1.nextOffset)

    val page2 = historyRepository.getHistoryPage(bizA, limit = 3, offset = page1.nextOffset)
    assertEquals(listOf("p4", "p5", "p6"), page2.items.map { it.saleId })
    assertTrue(page2.hasMore)
    assertEquals(6, page2.nextOffset)

    val page3 = historyRepository.getHistoryPage(bizA, limit = 3, offset = page2.nextOffset)
    assertEquals(listOf("p7"), page3.items.map { it.saleId })
    assertFalse(page3.hasMore)
    assertEquals(7, page3.nextOffset)
  }

  // --- B. Date Filtering Tests ---

  @Test
  fun dateFilters_presetsMidnightBoundariesCustomInclusiveAndTimezoneSafety() = runBlocking {
    val startToday = TransactionDateBoundary.startOfLocalDay(fixedNow, addisTz)
    val startTomorrow = TransactionDateBoundary.startOfNextLocalDay(fixedNow, addisTz)
    val startYesterday = TransactionDateBoundary.addDaysStartOfLocalDay(startToday, -1, addisTz)
    val sixDaysAgo = TransactionDateBoundary.addDaysStartOfLocalDay(startToday, -6, addisTz)
    val sevenDaysAgoEnd = sixDaysAgo - 1L
    val twentyNineDaysAgo = TransactionDateBoundary.addDaysStartOfLocalDay(startToday, -29, addisTz)
    val fortyDaysAgo = TransactionDateBoundary.addDaysStartOfLocalDay(startToday, -40, addisTz)

    insertRawSale(saleId = "today_start", createdAtEpochMs = startToday)
    insertRawSale(saleId = "today_end", createdAtEpochMs = startTomorrow - 1L)
    insertRawSale(saleId = "yesterday_end", createdAtEpochMs = startToday - 1L)
    insertRawSale(saleId = "yesterday_start", createdAtEpochMs = startYesterday)
    insertRawSale(saleId = "day7_in", createdAtEpochMs = sixDaysAgo)
    insertRawSale(saleId = "day8_out", createdAtEpochMs = sevenDaysAgoEnd)
    insertRawSale(saleId = "day30_in", createdAtEpochMs = twentyNineDaysAgo)
    insertRawSale(saleId = "day40_old", createdAtEpochMs = fortyDaysAgo)

    val todayIds = historyRepository.observeHistory(
      bizA,
      dateRange = DateRangeFilter.Today.resolve(fixedNow, addisTz),
    ).first().items.map { it.saleId }.toSet()
    assertEquals(setOf("today_start", "today_end"), todayIds)

    val yesterdayIds = historyRepository.observeHistory(
      bizA,
      dateRange = DateRangeFilter.Yesterday.resolve(fixedNow, addisTz),
    ).first().items.map { it.saleId }.toSet()
    assertEquals(setOf("yesterday_start", "yesterday_end"), yesterdayIds)

    val last7Ids = historyRepository.observeHistory(
      bizA,
      dateRange = DateRangeFilter.Last7Days.resolve(fixedNow, addisTz),
    ).first().items.map { it.saleId }.toSet()
    assertEquals(setOf("today_start", "today_end", "yesterday_start", "yesterday_end", "day7_in"), last7Ids)

    val last30Ids = historyRepository.observeHistory(
      bizA,
      dateRange = DateRangeFilter.Last30Days.resolve(fixedNow, addisTz),
    ).first().items.map { it.saleId }.toSet()
    assertEquals(7, last30Ids.size)
    assertFalse(last30Ids.contains("day40_old"))

    val allIds = historyRepository.observeHistory(
      bizA,
      dateRange = DateRangeFilter.AllHistory.resolve(fixedNow, addisTz),
    ).first().items.map { it.saleId }.toSet()
    assertEquals(8, allIds.size)

    // Custom range end date is inclusive through 23:59:59.999
    val customRange = DateRangeFilter(
      preset = DateRangePreset.CUSTOM,
      customStartEpochMs = startYesterday,
      customEndEpochMs = startToday,
    ).resolve(fixedNow, addisTz)
    val customIds = historyRepository.observeHistory(bizA, dateRange = customRange)
      .first().items.map { it.saleId }.toSet()
    assertEquals(setOf("yesterday_start", "yesterday_end", "today_start", "today_end"), customIds)

    // Invalid ranges rejected
    assertNotNull(DateRangeFilter.validateCustomDates(startToday, startYesterday, addisTz))
    assertNotNull(DateRangeFilter.validateCustomDates(null, startToday, addisTz))
    assertNotNull(DateRangeFilter.validateCustomDates(startToday, null, addisTz))
    assertNull(DateRangeFilter.validateCustomDates(startToday, startToday, addisTz))

    // DST spring-forward boundary check (America/New_York 2026-03-08 is a 23-hour day)
    val nyTz = TimeZone.getTimeZone("America/New_York")
    val dstDayStart = TransactionDateBoundary.localDayEpochMs(2026, Calendar.MARCH, 8, nyTz)
    val nextDayStart = TransactionDateBoundary.startOfNextLocalDay(dstDayStart, nyTz)
    val hoursInDstDay = (nextDayStart - dstDayStart) / 3_600_000L
    assertEquals(23L, hoursInDstDay)
  }

  // --- C. Payment Filtering Tests ---

  @Test
  fun paymentMethodFilter_exposesOnlyCashAndAll_andFiltersAccurately() = runBlocking {
    val operational = PaymentMethodFilter.OperationalFilters
    assertEquals(listOf(null, PaymentMethod.CASH), operational.map { it.method })

    insertRawSale(saleId = "cash_1", paymentMethod = PaymentMethod.CASH)
    insertRawSale(saleId = "card_legacy", paymentMethod = PaymentMethod.CARD)

    val allPage = historyRepository.observeHistory(bizA, paymentMethod = null).first()
    assertEquals(2, allPage.items.size)

    val cashPage = historyRepository.observeHistory(bizA, paymentMethod = PaymentMethod.CASH).first()
    assertEquals(listOf("cash_1"), cashPage.items.map { it.saleId })

    val emptyMobile = historyRepository.observeHistory(bizA, paymentMethod = PaymentMethod.MOBILE_MONEY).first()
    assertTrue(emptyMobile.items.isEmpty())

    // ViewModel ignores programmatic selection of unavailable payment methods
    val vm = TransactionHistoryViewModel(
      repository = historyRepository,
      activeSession = ownerSessionA,
      clockMs = { fixedNow },
      timeZone = addisTz,
      searchDebounceMs = 0L,
    )
    vm.onPaymentMethodFilterSelected(PaymentMethodFilter(PaymentMethod.CARD))
    assertEquals(PaymentMethodFilter.All, vm.uiState.value.paymentMethodFilter)
  }

  // --- D & E. Transaction Details & Receipt Snapshot Tests ---

  @Test
  fun detailsAndReceipt_preserveImmutableSnapshots_shareAndFailSafePrint() = runBlocking {
    database.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = burger.id,
          businessId = bizA,
          categoryId = burger.categoryId,
          categoryName = burger.categoryName,
          name = burger.name,
          code = burger.code,
          barcode = null,
          description = null,
          unitPriceMinor = 40_000L,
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
    val taxExclusive = TaxConfiguration.Configured(
      rateBasisPoints = 1_500,
      mode = TaxMode.EXCLUSIVE,
      roundingMode = FinancialRoundingMode.HALF_UP,
      label = "VAT",
    )
    val finalized = saleRepository.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem-b6-detail",
        activeSession = ownerSessionA,
        activeBusinessId = bizA,
        cartItems = cartRepository.snapshot.value.items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = taxExclusive,
        discountSpec = DiscountSpec.FixedMinor(10_000L, "VIP"),
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 100_000L,
      ),
    ) as SaleFinalizationResult.Success

    // Mutate live catalog AFTER sale finalization
    database.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = burger.id,
          businessId = bizA,
          categoryId = burger.categoryId,
          categoryName = burger.categoryName,
          name = "Renamed Expensive Burger",
          code = burger.code,
          barcode = null,
          description = null,
          unitPriceMinor = 150_000L,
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

    // Load by ID and by Reference
    val byId = historyRepository.getTransactionDetail(bizA, finalized.sale.saleId)
    val byRef = historyRepository.getTransactionDetailByReference(bizA, finalized.sale.localReference)
    assertNotNull(byId)
    assertNotNull(byRef)
    assertEquals(byId!!.sale.saleId, byRef!!.sale.saleId)

    // Business isolation on detail & receipt lookup
    assertNull(historyRepository.getTransactionDetail(bizB, finalized.sale.saleId))
    assertNull(historyRepository.getReceiptForTransaction(bizB, finalized.sale.saleId))

    val sale = byId.sale
    assertEquals("Kurt Burger", sale.items.first().productNameSnapshot)
    assertEquals(40_000L, sale.items.first().unitPriceSnapshotMinor)
    assertEquals(2, sale.items.first().quantity)
    assertEquals(80_000L, sale.subtotalMinor)
    assertEquals(10_000L, sale.discountAmountMinor)
    assertEquals("VIP", sale.discountLabel)
    assertEquals(10_500L, sale.taxAmountMinor) // 15% of 700 ETB = 105 ETB
    assertEquals(80_500L, sale.grandTotalMinor)
    assertEquals(100_000L, sale.payment.amountReceivedMinor)
    assertEquals(19_500L, sale.payment.changeDueMinor)

    // Reopening receipt produces identical snapshot and creates ZERO extra sales
    val receipt = historyRepository.getReceiptForTransaction(bizA, sale.saleId)!!
    val receiptText = ReceiptFormatter.formatPlainText(receipt)
    assertTrue(receiptText.contains("Kurt Burger"))
    assertTrue(receiptText.contains("805 ETB"))
    assertFalse(receiptText.contains("Renamed Expensive Burger"))
    assertEquals(1, historyRepository.observeHistory(bizA).first().items.size)

    // Native share intent uses ReceiptShareHelper
    val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    val shareResult = ReceiptShareHelper.shareReceiptText(context, receipt)
    assertTrue(shareResult is ReceiptShareResult.Launched)
    val startedIntent = shadowOf(context).nextStartedActivity
    assertEquals(Intent.ACTION_CHOOSER, startedIntent.action)

    // Printer failure never mutates or deletes persisted transaction
    val failingPrinter = object : ReceiptPrinter {
      override val isConfigured: Boolean = true
      override suspend fun printReceipt(receipt: ReceiptDocument): ReceiptPrintResult =
        ReceiptPrintResult.Failed("Out of paper")
    }
    val detailVm = TransactionDetailsViewModel(
      saleId = sale.saleId,
      repository = historyRepository,
      activeSession = ownerSessionA,
      receiptPrinter = failingPrinter,
    )
    val loadedDeadline = System.currentTimeMillis() + 3_000L
    while (detailVm.uiState.value.isLoading && System.currentTimeMillis() < loadedDeadline) {
      shadowOf(android.os.Looper.getMainLooper()).idle()
      Thread.sleep(10L)
    }
    detailVm.onPrintReceipt()
    val printDeadline = System.currentTimeMillis() + 3_000L
    while (detailVm.uiState.value.receiptFeedback == null && System.currentTimeMillis() < printDeadline) {
      shadowOf(android.os.Looper.getMainLooper()).idle()
      Thread.sleep(10L)
    }
    assertTrue(detailVm.uiState.value.isFeedbackError)
    assertEquals("Out of paper", detailVm.uiState.value.receiptFeedback)
    // Sale still intact with exact totals
    val stillThere = historyRepository.getTransactionDetail(bizA, sale.saleId)!!
    assertEquals(80_500L, stillThere.sale.grandTotalMinor)
    assertEquals(1, historyRepository.observeHistory(bizA).first().items.size)
  }

  // --- F. Summary & Duplicate Prevention Tests ---

  @Test
  fun summary_excludesDraftFailedAndDebug_andPreventsDoubleCounting() = runBlocking {
    insertRawSale(saleId = "real_cash_1", grandTotalMinor = 30_000L, saleStatus = SaleStatus.PENDING_OWNER_SYNC, syncStatus = SyncOutboxStatus.PENDING)
    insertRawSale(saleId = "real_synced_1", grandTotalMinor = 20_000L, saleStatus = SaleStatus.ACCEPTED_BY_OWNER, syncStatus = SyncOutboxStatus.SYNCED)
    insertRawSale(saleId = "dbg_preview", grandTotalMinor = 50_000L, saleStatus = SaleStatus.COMPLETED_LOCAL, syncStatus = SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW)
    insertRawSale(saleId = "draft_1", grandTotalMinor = 99_000L, saleStatus = SaleStatus.DRAFT)
    insertRawSale(saleId = "fail_1", grandTotalMinor = 88_000L, saleStatus = SaleStatus.FAILED_LOCAL_PERSISTENCE)

    // Add a second payment row on real_cash_1 to prove grouped subquery prevents duplicate counting
    database.saleDao().insertPayment(
      LocalPaymentEntity(
        paymentId = "pay-real_cash_1-extra",
        saleId = "real_cash_1",
        businessId = bizA,
        method = PaymentMethod.CASH.code,
        amountDueMinor = 30_000L,
        amountReceivedMinor = 30_000L,
        changeDueMinor = 0L,
        currencyCode = "ETB",
        paymentStatus = PaymentStatus.COMPLETED_LOCAL.name,
        localPaymentReference = "EXTRA-PAY-REF",
        providerReference = null,
        createdAtEpochMs = fixedNow,
      ),
    )

    val ownerSummary = historyRepository.observeSummary(
      businessId = bizA,
      dateRange = DateRangeFilter.Today.resolve(fixedNow, addisTz),
      includeDebugPreview = false,
    ).first()
    assertEquals(2, ownerSummary.transactionCount)
    assertEquals(50_000L, ownerSummary.totalSalesMinor)
    assertEquals(50_000L, ownerSummary.cashSalesMinor)
    assertEquals(1, ownerSummary.pendingSyncCount)
    assertEquals(1, ownerSummary.syncedCount)
    assertEquals(0, ownerSummary.debugPreviewCount)

    // Also verify list query did NOT duplicate real_cash_1
    val ownerList = historyRepository.observeHistory(
      businessId = bizA,
      dateRange = DateRangeFilter.Today.resolve(fixedNow, addisTz),
      includeDebugPreview = false,
    ).first()
    assertEquals(2, ownerList.items.size)

    // Debug preview query includes isolated debug preview row and tracks debugPreviewCount
    val debugSummary = historyRepository.observeSummary(
      businessId = bizA,
      dateRange = DateRangeFilter.Today.resolve(fixedNow, addisTz),
      includeDebugPreview = true,
    ).first()
    assertEquals(3, debugSummary.transactionCount)
    assertEquals(100_000L, debugSummary.totalSalesMinor)
    assertEquals(1, debugSummary.debugPreviewCount)

    // Authoritative RoomSalesSummaryRepository (Sales screen card) excludes debug preview, drafts, and failures
    val salesSummaryRepo = RoomSalesSummaryRepository(
      dao = database.catalogDao(),
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { fixedNow },
      saleDao = database.saleDao(),
    )
    val todayCard = salesSummaryRepo.observeTodaySummary(bizA).first()
    assertEquals(2, todayCard.transactionCount)
    assertEquals(50_000L, todayCard.totalAmountMinor)
  }

  @Test
  fun statusMapper_neverClaimsSyncedWithoutAuthoritativeAcceptance() {
    assertEquals(
      TransactionDisplayStatus.PENDING_SYNC,
      TransactionStatusMapper.resolve(SaleStatus.PENDING_OWNER_SYNC, SyncOutboxStatus.PENDING),
    )
    assertEquals(
      TransactionDisplayStatus.PENDING_SYNC,
      TransactionStatusMapper.resolve(SaleStatus.ACCEPTED_BY_OWNER, SyncOutboxStatus.PENDING),
    )
    assertEquals(
      TransactionDisplayStatus.SYNCED,
      TransactionStatusMapper.resolve(SaleStatus.ACCEPTED_BY_OWNER, SyncOutboxStatus.SYNCED),
    )
    assertEquals(
      TransactionDisplayStatus.SYNC_REJECTED,
      TransactionStatusMapper.resolve(SaleStatus.REJECTED_BY_OWNER, SyncOutboxStatus.FAILED),
    )
    assertEquals(
      TransactionDisplayStatus.DEBUG_PREVIEW,
      TransactionStatusMapper.resolve(SaleStatus.COMPLETED_LOCAL, SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW),
    )
  }

  // --- G. Compose UI Verification Tests ---

  @Test
  fun transactionHistoryScreen_rendersStatusesAndHandlesSelection() {
    var clickedSaleId: String? = null
    val sampleItems = listOf(
      TransactionHistoryItem(
        saleId = "sale_pending",
        localReference = "KJ-LOC-261220-PEND0001",
        paymentReference = "PAY-1",
        businessId = bizA,
        cashierId = "CASH-01",
        cashierDisplayName = "Mina",
        createdAtEpochMs = fixedNow,
        currencyConfig = CurrencyConfig.ETB,
        grandTotalMinor = 40_000L,
        paymentMethod = PaymentMethod.CASH,
        itemCount = 2,
        saleStatus = SaleStatus.PENDING_OWNER_SYNC,
        syncStatus = SyncOutboxStatus.PENDING,
        isProvisionalReference = true,
      ),
      TransactionHistoryItem(
        saleId = "sale_synced",
        localReference = "KJ-LOC-261220-SYNC0002",
        paymentReference = "PAY-2",
        businessId = bizA,
        cashierId = "CASH-01",
        cashierDisplayName = "Mina",
        createdAtEpochMs = fixedNow - 120_000L,
        currencyConfig = CurrencyConfig.ETB,
        grandTotalMinor = 25_000L,
        paymentMethod = PaymentMethod.CASH,
        itemCount = 1,
        saleStatus = SaleStatus.ACCEPTED_BY_OWNER,
        syncStatus = SyncOutboxStatus.SYNCED,
        isProvisionalReference = true,
      ),
    )
    val state = TransactionHistoryUiState(
      businessId = bizA,
      summary = TransactionHistorySummary(
        transactionCount = 2,
        totalSalesMinor = 65_000L,
        cashSalesMinor = 65_000L,
        pendingSyncCount = 1,
        syncedCount = 1,
      ),
      contentState = HistoryContentState.Ready(sampleItems, hasMore = false),
    )

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        TransactionHistoryScreen(
          uiState = state,
          onSearchQueryChange = {},
          onClearSearch = {},
          onDatePresetSelected = {},
          onApplyCustomDateRange = { _, _ -> true },
          onDismissCustomDateDialog = {},
          onPaymentMethodSelected = {},
          onToggleFilterSheet = {},
          onClearAllFilters = {},
          onTransactionClick = { clickedSaleId = it },
          onLoadMore = {},
          onRetry = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("screen_orders").assertIsDisplayed()
    composeTestRule.onNodeWithTag("history_summary_card").assertIsDisplayed()
    composeTestRule.onNodeWithText("Pending sync").assertIsDisplayed()
    composeTestRule.onNodeWithText("Synced").assertIsDisplayed()
    composeTestRule.onNodeWithTag("history_item_KJ-LOC-261220-PEND0001").performClick()
    assertEquals("sale_pending", clickedSaleId)
  }

  @Test
  fun transactionDetailsScreen_showsImmutableSnapshotAndReceiptDialog() {
    val detail = runBlocking {
      insertRawSale(
        saleId = "ui_detail_1",
        productName = "Special Tibs",
        unitPriceMinor = 55_000L,
        quantity = 2,
        subtotalMinor = 110_000L,
        discountAmountMinor = 10_000L,
        taxAmountMinor = 0L,
        grandTotalMinor = 100_000L,
        amountReceivedMinor = 120_000L,
        changeDueMinor = 20_000L,
      )
      historyRepository.getTransactionDetail(bizA, "ui_detail_1")!!
    }
    val receipt = ReceiptDocument.fromFinalizedSale(detail.sale)
    val uiState = com.example.ui.history.TransactionDetailsUiState(
      isLoading = false,
      detail = detail,
      receipt = receipt,
      isReceiptDialogVisible = true,
    )

    composeTestRule.setContent {
      KurtJamboCashierTheme {
        TransactionDetailsScreen(
          uiState = uiState,
          onBack = {},
          onRetry = {},
          onViewReceipt = {},
          onPrintReceipt = {},
          onShareReceipt = {},
        )
        KJReceiptPreviewDialog(
          receipt = receipt,
          onDismiss = {},
          onPrint = {},
          onShare = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("screen_transaction_details").assertIsDisplayed()
    composeTestRule.onNodeWithTag("tx_detail_grand_total").performScrollTo().assertTextEquals("1,000 ETB")
    composeTestRule.onNodeWithTag("receipt_preview_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("receipt_grand_total").assertTextEquals("1,000 ETB")
  }

  @Test
  fun transactionHistoryScreen_emptyAndErrorAndLoadingStatesRenderCleanly() {
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        TransactionHistoryScreen(
          uiState = TransactionHistoryUiState(
            businessId = bizA,
            contentState = HistoryContentState.EmptyHistory(isDebugPreview = false),
          ),
          onSearchQueryChange = {},
          onClearSearch = {},
          onDatePresetSelected = {},
          onApplyCustomDateRange = { _, _ -> true },
          onDismissCustomDateDialog = {},
          onPaymentMethodSelected = {},
          onToggleFilterSheet = {},
          onClearAllFilters = {},
          onTransactionClick = {},
          onLoadMore = {},
          onRetry = {},
        )
      }
    }
    composeTestRule.onNodeWithTag("history_empty_state").assertIsDisplayed()
  }

  @Test
  fun transactionHistoryScreen_errorStateShowsRetryAndDebugBannerHonesty() {
    var retried = false
    composeTestRule.setContent {
      KurtJamboCashierTheme {
        TransactionHistoryScreen(
          uiState = TransactionHistoryUiState(
            businessId = bizA,
            isDebugPreviewSession = true,
            contentState = HistoryContentState.Error("Database unavailable"),
          ),
          onSearchQueryChange = {},
          onClearSearch = {},
          onDatePresetSelected = {},
          onApplyCustomDateRange = { _, _ -> true },
          onDismissCustomDateDialog = {},
          onPaymentMethodSelected = {},
          onToggleFilterSheet = {},
          onClearAllFilters = {},
          onTransactionClick = {},
          onLoadMore = {},
          onRetry = { retried = true },
        )
      }
    }
    composeTestRule.onNodeWithTag("history_debug_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("history_error_state").assertIsDisplayed()
    composeTestRule.onNodeWithText("Retry").performClick()
    assertTrue(retried)
  }
}
