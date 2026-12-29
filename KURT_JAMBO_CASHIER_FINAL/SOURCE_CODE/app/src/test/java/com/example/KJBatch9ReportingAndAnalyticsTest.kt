package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalShiftEntity
import com.example.data.reporting.RoomReportingRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.finance.CurrencyConfig
import com.example.domain.history.ResolvedDateRange
import com.example.domain.history.TransactionDateBoundary
import com.example.domain.reporting.CashierPerformanceItem
import com.example.domain.reporting.CsvEscaper
import com.example.domain.reporting.ProductPerformanceItem
import com.example.domain.reporting.ProductPerformanceSort
import com.example.domain.reporting.ReportDateBoundary
import com.example.domain.reporting.ReportDateFilter
import com.example.domain.reporting.ReportDatePreset
import com.example.domain.reporting.ReportExportFormat
import com.example.domain.reporting.ReportExportFormatter
import com.example.domain.reporting.ReportExportHeader
import com.example.domain.reporting.ReportSectionTab
import com.example.domain.reporting.ReportingMath
import com.example.domain.reporting.SalesPeriodSummary
import com.example.domain.reporting.TrendGranularity
import com.example.domain.staff.ShiftStatus
import com.example.ui.reporting.ReportsUiState
import com.example.ui.reporting.ReportsViewModel
import com.example.ui.screens.ReportsScreen
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJBatch9ReportingAndAnalyticsTest {

  @get:Rule
  val composeRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private lateinit var repo: RoomReportingRepository
  private val refSeq = AtomicInteger(1)

  private val bizA = "biz_alpha"
  private val bizB = "biz_beta"
  private val utc = TimeZone.getTimeZone("UTC")
  private val nyTz = TimeZone.getTimeZone("America/New_York")

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    repo = RoomReportingRepository(db.reportingDao())
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun utcMs(year: Int, monthZeroBased: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
    Calendar.getInstance(utc).apply {
      clear()
      set(year, monthZeroBased, day, hour, minute, 0)
    }.timeInMillis

  private suspend fun insertSale(
    businessId: String = bizA,
    saleId: String = "sale_${refSeq.getAndIncrement()}",
    cashierId: String = "csh_01",
    cashierDisplayName: String = "Hanna",
    sessionSource: String = "OWNER_AUTHENTICATED",
    createdAtEpochMs: Long = utcMs(2026, Calendar.DECEMBER, 15, 10, 0),
    grandTotalMinor: Long = 10_000L,
    currencyCode: String = "ETB",
    fractionDigits: Int = 2,
    saleStatus: String = "PENDING_OWNER_SYNC",
    syncStatus: String = "PENDING",
    paymentMethod: String = "CASH",
    extraDuplicatePayments: Int = 0,
    items: List<Triple<String, String, Pair<Int, Long>>> = emptyList(), // (productId, name, qty to unitPriceMinor)
  ) {
    val n = refSeq.getAndIncrement()
    db.saleDao().insertSale(
      LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "idem_$saleId",
        localReference = "KJ-LOC-261215-${n.toString().padStart(8, '0')}",
        businessId = businessId,
        cashierId = cashierId,
        cashierDisplayName = cashierDisplayName,
        sessionSource = sessionSource,
        createdAtEpochMs = createdAtEpochMs,
        currencyCode = currencyCode,
        currencyFractionDigits = fractionDigits,
        subtotalMinor = grandTotalMinor,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = grandTotalMinor,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = null,
        taxLabel = null,
        grandTotalMinor = grandTotalMinor,
        roundingMode = "HALF_UP",
        saleStatus = saleStatus,
        syncStatus = syncStatus,
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = createdAtEpochMs,
      ),
    )
    db.saleDao().insertPayment(
      LocalPaymentEntity(
        paymentId = "pay_${saleId}_0",
        saleId = saleId,
        businessId = businessId,
        method = paymentMethod,
        amountDueMinor = grandTotalMinor,
        amountReceivedMinor = grandTotalMinor,
        changeDueMinor = 0L,
        currencyCode = currencyCode,
        paymentStatus = "COMPLETED_LOCAL",
        localPaymentReference = "PAY-${saleId}-0",
        providerReference = null,
        createdAtEpochMs = createdAtEpochMs,
      ),
    )
    repeat(extraDuplicatePayments) { idx ->
      db.saleDao().insertPayment(
        LocalPaymentEntity(
          paymentId = "pay_${saleId}_dup_$idx",
          saleId = saleId,
          businessId = businessId,
          method = paymentMethod,
          amountDueMinor = grandTotalMinor,
          amountReceivedMinor = grandTotalMinor,
          changeDueMinor = 0L,
          currencyCode = currencyCode,
          paymentStatus = "COMPLETED_LOCAL",
          localPaymentReference = "PAY-${saleId}-DUP-$idx",
          providerReference = null,
          createdAtEpochMs = createdAtEpochMs,
        ),
      )
    }
    if (items.isNotEmpty()) {
      db.saleDao().insertSaleItems(
        items.mapIndexed { idx, (productId, name, qtyPrice) ->
          val (qty, unitPrice) = qtyPrice
          val lineTotal = unitPrice * qty
          LocalSaleItemEntity(
            saleItemId = "${saleId}_item_$idx",
            saleId = saleId,
            businessId = businessId,
            productId = productId,
            productNameSnapshot = name,
            productCodeSnapshot = "P-$productId",
            categoryNameSnapshot = "Food",
            configurationSummary = "",
            encodedSelectedOptions = "",
            quantity = qty,
            unitPriceSnapshotMinor = unitPrice,
            lineSubtotalMinor = lineTotal,
            discountAllocationMinor = 0L,
            taxAllocationMinor = 0L,
            finalLineTotalMinor = lineTotal,
            isTaxable = true,
          )
        },
      )
    }
  }

  private suspend fun insertShift(
    shiftId: String,
    businessId: String = bizA,
    cashierId: String = "csh_01",
    cashierDisplayNameSnapshot: String = "Hanna",
    sessionSource: String = "OWNER_AUTHENTICATED",
    status: String = "CLOSED",
    startedAtEpochMs: Long,
    endedAtEpochMs: Long?,
  ) {
    val n = refSeq.getAndIncrement()
    db.staffShiftDao().insertShift(
      LocalShiftEntity(
        shiftId = shiftId,
        localReference = "KJ-SHF-261215-${n.toString().padStart(8, '0')}",
        businessId = businessId,
        cashierId = cashierId,
        cashierDisplayNameSnapshot = cashierDisplayNameSnapshot,
        sessionSource = sessionSource,
        status = status,
        startedAtEpochMs = startedAtEpochMs,
        endedAtEpochMs = endedAtEpochMs,
        updatedAtEpochMs = endedAtEpochMs ?: startedAtEpochMs,
      ),
    )
  }

  @Test
  fun daily_weekly_and_monthly_sales_summaries_and_avg_ticket() = runBlocking {
    // 2 sales in Nov 2026, 3 sales across 2 weeks in Dec 2026
    insertSale(createdAtEpochMs = utcMs(2026, Calendar.NOVEMBER, 10, 9), grandTotalMinor = 5_000L)
    insertSale(createdAtEpochMs = utcMs(2026, Calendar.NOVEMBER, 20, 14), grandTotalMinor = 15_000L)
    insertSale(createdAtEpochMs = utcMs(2026, Calendar.DECEMBER, 1, 10), grandTotalMinor = 10_000L, saleStatus = "ACCEPTED_BY_OWNER", syncStatus = "SYNCED")
    insertSale(createdAtEpochMs = utcMs(2026, Calendar.DECEMBER, 14, 11), grandTotalMinor = 20_000L)
    insertSale(createdAtEpochMs = utcMs(2026, Calendar.DECEMBER, 14, 18), grandTotalMinor = 30_000L)

    val allRange = ResolvedDateRange(null, null)
    val summary = repo.getPeriodSummary(bizA, allRange)
    assertEquals(5, summary.transactionCount)
    assertEquals(80_000L, summary.grossSalesMinor)
    assertEquals(80_000L, summary.cashSalesMinor)
    assertEquals(16_000L, summary.averageTransactionValueMinor)
    assertEquals(4, summary.pendingSyncCount)
    assertEquals(1, summary.syncedCount)

    val dayTrend = repo.getSalesTrend(bizA, allRange, TrendGranularity.DAY, utc)
    assertEquals(4, dayTrend.buckets.size)
    assertEquals("2026-12-14", dayTrend.buckets.last().bucketKey)
    assertEquals(50_000L, dayTrend.buckets.last().grossSalesMinor)
    assertEquals(2, dayTrend.buckets.last().transactionCount)
    assertEquals(25_000L, dayTrend.buckets.last().averageTransactionValueMinor)

    val weekTrend = repo.getSalesTrend(bizA, allRange, TrendGranularity.WEEK, utc)
    assertEquals(4, weekTrend.buckets.size)
    assertEquals("2026-12-14", weekTrend.buckets.last().bucketKey) // Monday Dec 14, 2026

    val monthTrend = repo.getSalesTrend(bizA, allRange, TrendGranularity.MONTH, utc)
    assertEquals(2, monthTrend.buckets.size)
    assertEquals("2026-11", monthTrend.buckets[0].bucketKey)
    assertEquals(20_000L, monthTrend.buckets[0].grossSalesMinor)
    assertEquals("2026-12", monthTrend.buckets[1].bucketKey)
    assertEquals(60_000L, monthTrend.buckets[1].grossSalesMinor)

    // Verify THIS_MONTH & LAST_MONTH presets relative to Dec 15, 2026
    val nowDec15 = utcMs(2026, Calendar.DECEMBER, 15, 12)
    val thisMonth = repo.getPeriodSummary(bizA, ReportDateFilter.ThisMonth.resolve(nowDec15, utc))
    assertEquals(3, thisMonth.transactionCount)
    assertEquals(60_000L, thisMonth.grossSalesMinor)

    val lastMonth = repo.getPeriodSummary(bizA, ReportDateFilter.LastMonth.resolve(nowDec15, utc))
    assertEquals(2, lastMonth.transactionCount)
    assertEquals(20_000L, lastMonth.grossSalesMinor)
  }

  @Test
  fun custom_date_range_inclusive_boundaries_and_dst_safety() = runBlocking {
    // America/New_York spring forward: March 8, 2026 (23-hour local day)
    val springStart = TransactionDateBoundary.localDayEpochMs(2026, Calendar.MARCH, 8, nyTz)
    val springNext = TransactionDateBoundary.localDayEpochMs(2026, Calendar.MARCH, 9, nyTz)
    val springDayLengthHours = (springNext - springStart) / 3_600_000L
    assertEquals(23L, springDayLengthHours)

    // America/New_York fall back: Nov 1, 2026 (25-hour local day)
    val fallStart = TransactionDateBoundary.localDayEpochMs(2026, Calendar.NOVEMBER, 1, nyTz)
    val fallNext = TransactionDateBoundary.localDayEpochMs(2026, Calendar.NOVEMBER, 2, nyTz)
    val fallDayLengthHours = (fallNext - fallStart) / 3_600_000L
    assertEquals(25L, fallDayLengthHours)

    // Sale at 23:59:59 on Nov 1 (local NY) must be included in custom range [Nov 1, Nov 1]
    val endOfFallDay = fallNext - 1_000L
    insertSale(createdAtEpochMs = fallStart, grandTotalMinor = 1_000L)
    insertSale(createdAtEpochMs = endOfFallDay, grandTotalMinor = 2_000L)
    insertSale(createdAtEpochMs = fallNext, grandTotalMinor = 9_999L) // excluded (next day 00:00)

    val customRange = ReportDateBoundary.resolve(
      ReportDateFilter(
        preset = ReportDatePreset.CUSTOM,
        customStartEpochMs = fallStart + 3_600_000L,
        customEndEpochMs = fallStart + 7_200_000L,
      ),
      nowEpochMs = fallNext,
      timeZone = nyTz,
    )
    val res = repo.getPeriodSummary(bizA, customRange)
    assertEquals(2, res.transactionCount)
    assertEquals(3_000L, res.grossSalesMinor)
  }

  @Test
  fun duplicate_payments_business_isolation_debug_and_failed_exclusions() = runBlocking {
    // Valid sale with 2 duplicate payment rows -> MUST count once!
    insertSale(
      businessId = bizA,
      saleId = "valid_dup_pay",
      grandTotalMinor = 25_000L,
      extraDuplicatePayments = 2,
    )
    // Other business sale -> excluded
    insertSale(businessId = bizB, saleId = "other_biz", grandTotalMinor = 99_000L)
    // Debug preview sessionSource -> excluded
    insertSale(
      businessId = bizA,
      saleId = "debug_src",
      sessionSource = "DEBUG_PREVIEW",
      syncStatus = "BLOCKED_DEBUG_PREVIEW",
      grandTotalMinor = 88_000L,
    )
    // Owner sessionSource accidentally marked BLOCKED_DEBUG_PREVIEW -> excluded
    insertSale(
      businessId = bizA,
      saleId = "blocked_debug",
      sessionSource = "OWNER_AUTHENTICATED",
      syncStatus = "BLOCKED_DEBUG_PREVIEW",
      grandTotalMinor = 77_000L,
    )
    // Non-finalized / failed statuses -> excluded
    insertSale(businessId = bizA, saleId = "st_draft", saleStatus = "DRAFT", grandTotalMinor = 10_000L)
    insertSale(businessId = bizA, saleId = "st_await", saleStatus = "AWAITING_TENDER", grandTotalMinor = 10_000L)
    insertSale(businessId = bizA, saleId = "st_fin", saleStatus = "FINALIZING", grandTotalMinor = 10_000L)
    insertSale(businessId = bizA, saleId = "st_fail", saleStatus = "FAILED_LOCAL_PERSISTENCE", grandTotalMinor = 10_000L)

    val summary = repo.getPeriodSummary(bizA, ResolvedDateRange(null, null))
    assertEquals(1, summary.transactionCount)
    assertEquals(25_000L, summary.grossSalesMinor)
    assertEquals(25_000L, summary.cashSalesMinor)
    assertEquals(25_000L, summary.averageTransactionValueMinor)

    val exportRows = repo.getTransactionsForExport(bizA, ResolvedDateRange(null, null)).first
    assertEquals(1, exportRows.size)
  }

  @Test
  fun product_performance_uses_historical_snapshots_even_after_catalog_rename_or_delete() = runBlocking {
    // Seed catalog product and finalize sale
    db.catalogDao().upsertCategories(
      listOf(LocalProductCategoryEntity("cat_1", bizA, "Food", 0, true, 1000L)),
    )
    db.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = "p_burger",
          businessId = bizA,
          categoryId = "cat_1",
          categoryName = "Food",
          name = "Original Burger",
          code = "BRG-1",
          barcode = null,
          description = null,
          unitPriceMinor = 12_000L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          updatedAtEpochMs = 1000L,
        ),
      ),
    )

    insertSale(
      saleId = "s1",
      grandTotalMinor = 34_000L,
      items = listOf(
        Triple("p_burger", "Original Burger", 2 to 12_000L),
        Triple("p_juice", "Mango Juice", 1 to 10_000L),
      ),
    )
    insertSale(
      saleId = "s2",
      grandTotalMinor = 12_000L,
      items = listOf(Triple("p_burger", "Original Burger", 1 to 12_000L)),
    )

    // Delete live catalog product completely after sale
    db.catalogDao().clearProductsForBusiness(bizA)

    val best = repo.getProductPerformance(bizA, ResolvedDateRange(null, null), ProductPerformanceSort.BEST_SELLING)
    assertEquals(2, best.items.size)
    assertEquals("p_burger", best.items[0].productId)
    assertEquals("Original Burger", best.items[0].productNameSnapshot)
    assertEquals(3, best.items[0].quantitySold)
    assertEquals(36_000L, best.items[0].grossSalesMinor)
    assertEquals(2, best.items[0].transactionCount)

    val lowest = repo.getProductPerformance(bizA, ResolvedDateRange(null, null), ProductPerformanceSort.LOWEST_SELLING)
    assertEquals("p_juice", lowest.items[0].productId)
    assertEquals(1, lowest.items[0].quantitySold)
  }

  @Test
  fun cashier_and_shift_performance_preserve_snapshots_duration_and_isolation() = runBlocking {
    val startMs = utcMs(2026, Calendar.DECEMBER, 15, 8, 0)
    val endMs = utcMs(2026, Calendar.DECEMBER, 15, 16, 30) // 8h 30m
    insertShift("shf_1", cashierId = "csh_01", cashierDisplayNameSnapshot = "Hanna Original", startedAtEpochMs = startMs, endedAtEpochMs = endMs)
    insertShift("shf_dbg", cashierId = "csh_01", cashierDisplayNameSnapshot = "Debug User", sessionSource = "DEBUG_PREVIEW", startedAtEpochMs = startMs, endedAtEpochMs = endMs)
    insertShift("shf_inv", cashierId = "csh_02", cashierDisplayNameSnapshot = "Clock Drift", startedAtEpochMs = endMs, endedAtEpochMs = startMs)

    insertSale(
      saleId = "s_c1_a",
      cashierId = "csh_01",
      cashierDisplayName = "Hanna",
      createdAtEpochMs = startMs + 3_600_000L,
      grandTotalMinor = 15_000L,
      extraDuplicatePayments = 1,
    )
    insertSale(
      saleId = "s_c1_b",
      cashierId = "csh_01",
      cashierDisplayName = "Hanna",
      createdAtEpochMs = startMs + 7_200_000L,
      grandTotalMinor = 25_000L,
      saleStatus = "ACCEPTED_BY_OWNER",
      syncStatus = "SYNCED",
    )
    // Debug sale inside same window MUST be excluded from production shift & cashier report
    insertSale(
      saleId = "s_c1_dbg",
      cashierId = "csh_01",
      cashierDisplayName = "Debug User",
      sessionSource = "DEBUG_PREVIEW",
      syncStatus = "BLOCKED_DEBUG_PREVIEW",
      createdAtEpochMs = startMs + 4_000_000L,
      grandTotalMinor = 99_000L,
    )
    insertSale(
      saleId = "s_c2",
      cashierId = "csh_02",
      cashierDisplayName = "Dawit",
      createdAtEpochMs = startMs + 1_800_000L,
      grandTotalMinor = 10_000L,
    )

    val cashiers = repo.getCashierPerformance(bizA, ResolvedDateRange(null, null)).items
    assertEquals(2, cashiers.size)
    assertEquals("csh_01", cashiers[0].cashierId)
    assertEquals("Hanna", cashiers[0].cashierDisplayNameSnapshot)
    assertEquals(2, cashiers[0].transactionCount)
    assertEquals(40_000L, cashiers[0].grossSalesMinor)
    assertEquals(1, cashiers[0].pendingSyncCount)
    assertEquals(1, cashiers[0].syncedCount)

    val shifts = repo.getShiftPerformance(bizA, ResolvedDateRange(null, null)).items
    // Debug shift MUST be excluded
    assertEquals(2, shifts.size)
    val shf1 = shifts.first { it.shiftId == "shf_1" }
    assertEquals("Hanna Original", shf1.cashierDisplayNameSnapshot)
    assertEquals("8h 30m", shf1.durationFormatted)
    assertEquals(2, shf1.transactionCount)
    assertEquals(40_000L, shf1.grossSalesMinor)
    assertEquals(40_000L, shf1.cashSalesMinor)

    val shfInv = shifts.first { it.shiftId == "shf_inv" }
    assertNull(shfInv.durationFormatted) // inverted clock drift omitted safely
  }

  @Test
  fun csv_escaping_formula_neutralization_and_unicode_export() {
    assertEquals("\"Burger, \"\"Large\"\"\"", CsvEscaper.escapeText("Burger, \"Large\""))
    assertEquals("\"Line1\nLine2\"", CsvEscaper.escapeText("Line1\nLine2"))
    assertEquals("'=SUM(A1:A2)", CsvEscaper.escapeText("=SUM(A1:A2)"))
    assertEquals("'-cmd|calc", CsvEscaper.escapeText("-cmd|calc"))
    assertEquals("-500", CsvEscaper.escapeNumber(-500L))

    val header = ReportExportHeader(
      businessDisplayName = "Kurt & Jambo Restaurant",
      businessId = bizA,
      periodLabel = "Today",
      generatedAtEpochMs = utcMs(2026, Calendar.DECEMBER, 15, 12),
      timeZone = utc,
    )
    val csv = ReportExportFormatter.formatProductsCsv(
      header = header,
      products = listOf(
        ProductPerformanceItem(
          productId = "p1",
          productNameSnapshot = "ዶሮ ወጥ, \"Special\"\nHot",
          productCodeSnapshot = "DW-01",
          categoryNameSnapshot = "Traditional",
          quantitySold = 4,
          grossSalesMinor = 40_000L,
          transactionCount = 2,
          currencyConfig = CurrencyConfig.ETB,
        ),
      ),
    )
    assertTrue(csv.contains("\"ዶሮ ወጥ, \"\"Special\"\"\nHot\""))
    val bomBytes = ReportExportFormatter.toUtf8Bytes(csv, includeBomForSpreadsheet = true)
    val decoded = String(bomBytes, StandardCharsets.UTF_8)
    assertTrue(decoded.startsWith("\uFEFF"))
    assertTrue(decoded.contains("ዶሮ ወጥ"))
    assertFalse(decoded.contains("pin", ignoreCase = true))
    assertFalse(decoded.contains("token", ignoreCase = true))

    val textSummary = ReportExportFormatter.formatCashiersText(
      header = header,
      cashiers = listOf(
        CashierPerformanceItem("csh_01", "Hanna", 2, 20_000L, 20_000L, 10_000L, 1, 1),
      ),
    )
    assertTrue(textSummary.contains("Hanna (csh_01)"))
    assertTrue(textSummary.contains("Pending: 1"))
  }

  @Test
  fun large_history_pagination_and_trend_truncation_and_empty_state() = runBlocking {
    // Empty state check
    val emptySummary = repo.getPeriodSummary(bizA, ResolvedDateRange(null, null))
    assertEquals(0, emptySummary.transactionCount)
    assertEquals(0L, emptySummary.averageTransactionValueMinor)

    val base = utcMs(2026, Calendar.DECEMBER, 1, 9)
    // Insert 25 distinct sales & products to test pagination and trend truncation
    for (i in 1..25) {
      insertSale(
        saleId = "bulk_$i",
        createdAtEpochMs = base + i * 60_000L,
        grandTotalMinor = i * 1_000L,
        items = listOf(Triple("prod_$i", "Item $i", i to 1_000L)),
      )
    }

    val p1 = repo.getProductPerformance(bizA, ResolvedDateRange(null, null), limit = 10, offset = 0)
    assertEquals(10, p1.items.size)
    assertTrue(p1.hasMore)
    assertEquals(10, p1.nextOffset)

    val p3 = repo.getProductPerformance(bizA, ResolvedDateRange(null, null), limit = 10, offset = 20)
    assertEquals(5, p3.items.size)
    assertFalse(p3.hasMore)

    val truncatedTrend = repo.getSalesTrend(
      businessId = bizA,
      dateRange = ResolvedDateRange(null, null),
      granularity = TrendGranularity.DAY,
      timeZone = utc,
      maxSourceRows = 10,
    )
    assertTrue(truncatedTrend.isTruncated)
    assertEquals(10, truncatedTrend.buckets.sumOf { it.transactionCount })
  }

  @Test
  fun reports_screen_renders_tabs_and_debug_isolation_banner() {
    var selectedTab = ReportSectionTab.OVERVIEW
    composeRule.setContent {
      KurtJamboCashierTheme {
        ReportsScreen(
          uiState = ReportsUiState(
            businessId = "",
            isDebugPreviewSession = true,
            isLoading = false,
            selectedTab = selectedTab,
            periodSummary = SalesPeriodSummary(),
          ),
          onBack = {},
          onSectionSelected = { selectedTab = it },
          onDatePresetSelected = {},
          onApplyCustomDateRange = { _, _ -> true },
          onDismissCustomDateDialog = {},
          onGranularitySelected = {},
          onProductSortSelected = {},
          onLoadMoreProducts = {},
          onLoadMoreCashiers = {},
          onLoadMoreShifts = {},
          onRefresh = {},
          onOpenExportDialog = {},
          onDismissExportDialog = {},
          onBuildExportPayload = { _, _ -> null },
          onExportSaveResult = { _, _ -> },
        )
      }
    }
    composeRule.onNodeWithTag("screen_reports").assertIsDisplayed()
    composeRule.onNodeWithTag("reports_debug_banner").assertIsDisplayed()
    composeRule.onNodeWithTag("reports_export_button").assertIsNotEnabled()
    composeRule.onNodeWithText("Export Report").assertDoesNotExist()
    composeRule.onNodeWithTag("reports_tab_products").performClick()
    assertEquals(ReportSectionTab.PRODUCTS, selectedTab)
    composeRule.onNodeWithTag("reports_list").performScrollToNode(hasTestTag("reports_empty_state"))
    composeRule.onNodeWithTag("reports_empty_state").assertIsDisplayed()
  }

  @Test
  fun reports_viewmodel_debug_session_returns_empty_and_blocks_export() = runBlocking {
    insertSale(businessId = bizA, grandTotalMinor = 50_000L)
    val debugSession = CashierSession(
      sessionId = "dbg_1",
      cashierId = "dbg",
      displayName = "Debug",
      businessId = bizA,
      role = "Cashier",
      source = SessionSource.DEBUG_PREVIEW,
      authenticatedAtEpochMs = utcMs(2026, Calendar.DECEMBER, 15, 12),
      expiresAtEpochMs = null,
    )
    val vm = ReportsViewModel(repo, debugSession, clockMs = { utcMs(2026, Calendar.DECEMBER, 15, 12) }, timeZone = utc)
    assertTrue(vm.uiState.value.isDebugPreviewSession)
    assertEquals(0, vm.uiState.value.periodSummary.transactionCount)
    assertNull(vm.buildExportPayload(com.example.domain.reporting.ReportExportType.SALES_SUMMARY, ReportExportFormat.CSV))
    assertTrue(vm.uiState.value.isExportError)
  }

  @Test
  fun reporting_math_rounding_and_average_safety() {
    assertEquals(0L, ReportingMath.averageTransactionValueMinor(10_000L, 0))
    assertEquals(3_333L, ReportingMath.averageTransactionValueMinor(10_000L, 3))
    assertEquals(3_334L, ReportingMath.averageTransactionValueMinor(10_001L, 3))
    assertEquals(0L, ReportingMath.averageTransactionValueMinor(0L, 5))
    assertEquals("2h 15m", ReportingMath.formatShiftDuration(0L, 135 * 60_000L))
    assertEquals("45m", ReportingMath.formatShiftDuration(0L, 45 * 60_000L))
    assertEquals("< 1m", ReportingMath.formatShiftDuration(0L, 10_000L))
    assertNull(ReportingMath.formatShiftDuration(1_000L, 500L))
    assertNull(ReportingMath.formatShiftDuration(1_000L, null))
  }
}
