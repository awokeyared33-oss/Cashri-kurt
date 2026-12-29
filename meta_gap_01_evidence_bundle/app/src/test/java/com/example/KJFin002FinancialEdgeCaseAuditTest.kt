package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.cart.RoomCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.payment.RoomSaleRepository
import com.example.data.reporting.RoomReportingRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialError
import com.example.domain.finance.FinancialLineInput
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.reporting.ReportDateBoundary
import com.example.domain.reporting.ReportDateFilter
import com.example.domain.reporting.ReportDatePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * Deterministic audit and qualification tests for KJ-FIN-002 (disjoint & partially overlapping
 * tax/discount subset behavior in FinancialEngine.computeTaxableBase).
 *
 * Documents exact reproduction outputs and proves that all four production fail-closed gates
 * prevent KJ-FIN-002 from being reachable in live Kurt & Jambo Cashier transactions today.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFin002FinancialEdgeCaseAuditTest {

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private val bizId = "biz_fin_audit"
  private val fixedNow = 1_765_800_000_000L
  private val utc: TimeZone = TimeZone.getTimeZone("UTC")

  private fun ownerSession() = CashierSession(
    sessionId = "sess_fin_1",
    cashierId = "cash_fin_1",
    displayName = "Audit Cashier",
    businessId = bizId,
    role = "Cashier",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow,
    expiresAtEpochMs = null,
  )

  private fun product(id: String, priceMinor: Long, isTaxable: Boolean = true) = CatalogProduct(
    id = id,
    businessId = bizId,
    categoryId = "cat_1",
    categoryName = "Menu",
    name = "Product $id",
    code = id.uppercase(),
    barcode = null,
    description = null,
    unitPriceMinor = priceMinor,
    currencyCode = "ETB",
    imageResName = null,
    imageLocalPath = null,
    isAvailable = true,
    isActive = true,
    trackStock = false,
    stockQuantity = null,
    isTaxable = isTaxable,
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun reproduce_kj_fin_002_disjoint_unequal_subsets_exclusive_tax() {
    // Line A: taxable=true, discountEligible=false, 1,000.00 ETB (100_000 minor)
    // Line B: taxable=false, discountEligible=true,    500.00 ETB ( 50_000 minor)
    // Discount: Fixed 500.00 ETB (applies solely to eligible Line B)
    // Tax: 15% EXCLUSIVE, applyAfterDiscount = true
    // Phase A fixed intersection math: taxableBase=100_000, tax=15_000, grandTotal=115_000
    val result = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("A", unitPriceMinor = 100_000L, quantity = 1, currencyCode = "ETB", isTaxable = true, discountEligible = false),
        FinancialLineInput("B", unitPriceMinor = 50_000L, quantity = 1, currencyCode = "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(amountMinor = 50_000L),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500,
        mode = TaxMode.EXCLUSIVE,
        applyAfterDiscount = true,
        roundingMode = FinancialRoundingMode.HALF_UP,
      ),
    ) as FinancialCalculationResult.Success

    val b = result.breakdown
    assertEquals(150_000L, b.subtotalMinor)
    assertEquals(50_000L, b.discountEligibleSubtotalMinor)
    assertEquals(0L, b.taxableAndDiscountEligibleSubtotalMinor)
    assertEquals(50_000L, b.discountAmountMinor)
    assertEquals(100_000L, b.afterDiscountMinor)
    assertEquals(100_000L, b.taxableBaseMinor)
    assertEquals(15_000L, b.taxAmountMinor)
    assertEquals(115_000L, b.grandTotalMinor)
    assertEquals(0L, b.lineBreakdowns[0].discountAllocationMinor)
    assertEquals(15_000L, b.lineBreakdowns[0].taxAllocationMinor)
    assertEquals(115_000L, b.lineBreakdowns[0].finalLineTotalMinor)
    assertEquals(50_000L, b.lineBreakdowns[1].discountAllocationMinor)
    assertEquals(0L, b.lineBreakdowns[1].taxAllocationMinor)
    assertEquals(0L, b.lineBreakdowns[1].finalLineTotalMinor)
  }

  @Test
  fun reproduce_kj_fin_002_disjoint_equal_subsets_hits_equality_shortcut() {
    // Line A: taxable=true, discountEligible=false, 500.00 ETB
    // Line B: taxable=false, discountEligible=true,  500.00 ETB
    // taxableSubtotalMinor == discountEligibleSubtotalMinor == 50_000L, yet subsets share ZERO lines.
    // Phase A fixed intersection math: taxableBase=50_000, tax(15%)=7_500, grandTotal=87_500
    val result = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("A", unitPriceMinor = 50_000L, quantity = 1, currencyCode = "ETB", isTaxable = true, discountEligible = false),
        FinancialLineInput("B", unitPriceMinor = 50_000L, quantity = 1, currencyCode = "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(amountMinor = 20_000L),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500,
        mode = TaxMode.EXCLUSIVE,
        applyAfterDiscount = true,
      ),
    ) as FinancialCalculationResult.Success

    assertEquals(0L, result.breakdown.taxableAndDiscountEligibleSubtotalMinor)
    assertEquals(80_000L, result.breakdown.afterDiscountMinor)
    assertEquals(50_000L, result.breakdown.taxableBaseMinor)
    assertEquals(7_500L, result.breakdown.taxAmountMinor)
    assertEquals(87_500L, result.breakdown.grandTotalMinor)
  }

  @Test
  fun reproduce_kj_fin_002_partial_overlap_and_inclusive_tax() {
    // A: taxable=true,  eligible=true,  100_000
    // B: taxable=true,  eligible=false, 100_000
    // C: taxable=false, eligible=true,  100_000
    // FixedMinor spanning BOTH taxable-eligible (A) and exempt-eligible (C) fails closed
    // instead of inventing an unapproved fixed-voucher allocation policy.
    val fixedFailure = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("A", 100_000L, 1, "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("B", 100_000L, 1, "ETB", isTaxable = true, discountEligible = false),
        FinancialLineInput("C", 100_000L, 1, "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(60_000L),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500,
        mode = TaxMode.INCLUSIVE,
        applyAfterDiscount = true,
      ),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION, fixedFailure.error)

    // PercentageBps (30%) applies the same rate to every eligible line (mathematically unambiguous):
    // Discount on A = 30_000, on C = 30_000 -> taxableBase = (100_000 + 100_000) - 30_000 = 170_000.
    val pctResult = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("A", 100_000L, 1, "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("B", 100_000L, 1, "ETB", isTaxable = true, discountEligible = false),
        FinancialLineInput("C", 100_000L, 1, "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.PercentageBps(3000),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500,
        mode = TaxMode.INCLUSIVE,
        applyAfterDiscount = true,
      ),
    ) as FinancialCalculationResult.Success

    assertEquals(100_000L, pctResult.breakdown.taxableAndDiscountEligibleSubtotalMinor)
    assertEquals(60_000L, pctResult.breakdown.discountAmountMinor)
    assertEquals(240_000L, pctResult.breakdown.afterDiscountMinor)
    assertEquals(240_000L, pctResult.breakdown.grandTotalMinor)
    assertEquals(170_000L, pctResult.breakdown.taxableBaseMinor)
  }

  @Test
  fun verify_apply_after_discount_false_is_unaffected_by_kj_fin_002() {
    val result = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("A", 100_000L, 1, "ETB", isTaxable = true, discountEligible = false),
        FinancialLineInput("B", 50_000L, 1, "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(50_000L),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500,
        mode = TaxMode.EXCLUSIVE,
        applyAfterDiscount = false,
      ),
    ) as FinancialCalculationResult.Success

    assertEquals(100_000L, result.breakdown.taxableBaseMinor)
    assertEquals(15_000L, result.breakdown.taxAmountMinor)
    assertEquals(115_000L, result.breakdown.grandTotalMinor)
  }

  @Test
  fun verify_production_fail_closed_gates_make_kj_fin_002_unreachable() = runBlocking {
    // Gate 1: RoomCartRepository defaults to TaxConfiguration.Unconfigured and DiscountSpec.None
    val roomCartRepo = RoomCartRepository(db.cartDao(), ioDispatcher = Dispatchers.Unconfined)
    roomCartRepo.bindBusiness(bizId)
    roomCartRepo.addProduct(product("taxable", 100_000L, isTaxable = true), bizId)
    roomCartRepo.addProduct(product("exempt", 50_000L, isTaxable = false), bizId)
    val snap = roomCartRepo.snapshot.value
    assertEquals(TaxConfiguration.Unconfigured, snap.taxConfiguration)
    assertEquals(DiscountSpec.None, snap.activeDiscount)
    assertFalse(snap.isFinancialConfigComplete)
    assertFalse(snap.canProceedToCheckout)

    val breakdown = (snap.financialResult as FinancialCalculationResult.Success).breakdown
    assertNull(breakdown.taxAmountMinor)
    assertEquals(0L, breakdown.discountAmountMinor)

    // Gate 2: CartLineItem.toFinancialLineInput() always sets discountEligible = true
    assertTrue(snap.items.isNotEmpty())
    assertTrue(snap.items.all { it.toFinancialLineInput().discountEligible })

    // Gate 3: SaleFinalizerRepository blocks finalizing any Unconfigured tax sale & preserves cart
    val saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = roomCartRepo,
      isDebugBuild = false,
      clockMs = { fixedNow },
    )
    val blockedResult = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem_unconfigured_gate",
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = snap.items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.Unconfigured,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 200_000L,
      ),
    )
    assertTrue(blockedResult is SaleFinalizationResult.Failure)
    assertEquals(
      SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE,
      (blockedResult as SaleFinalizationResult.Failure).reason,
    )
    assertEquals(2, db.cartDao().getItemsForBusiness(bizId).size)
    assertEquals(0, db.saleDao().getRecentSales(bizId).size)

    // Gate 4: InMemoryCartRepository also defaults to Unconfigured
    assertEquals(TaxConfiguration.Unconfigured, InMemoryCartRepository().snapshot.value.taxConfiguration)
  }

  @Test
  fun verify_zero_tax_end_to_end_consistency_and_line_allocation_fields() = runBlocking {
    val cartRepo = RoomCartRepository(
      cartDao = db.cartDao(),
      ioDispatcher = Dispatchers.Unconfined,
      taxConfiguration = TaxConfiguration.ZeroTax,
    )
    cartRepo.bindBusiness(bizId)
    cartRepo.addProduct(product("taxable", 100_000L, isTaxable = true), bizId)
    cartRepo.addProduct(product("exempt", 50_000L, isTaxable = false), bizId)

    val snap = roomCartRepoSnapshot(cartRepo)
    assertTrue(snap.isFinancialConfigComplete)
    assertTrue(snap.canProceedToCheckout)
    val cartBreakdown = (snap.financialResult as FinancialCalculationResult.Success).breakdown
    assertEquals(0L, cartBreakdown.taxAmountMinor)
    assertEquals(150_000L, cartBreakdown.grandTotalMinor)

    val saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = cartRepo,
      isDebugBuild = true,
      clockMs = { fixedNow },
    )
    val result = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem_zero_tax_e2e",
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = snap.items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        discountSpec = DiscountSpec.None,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 200_000L,
        expectedBreakdown = cartBreakdown,
      ),
    ) as SaleFinalizationResult.Success

    // Verify Cart == Sale == Receipt == Report == 150_000L
    assertEquals(150_000L, result.sale.grandTotalMinor)
    assertEquals(50_000L, result.sale.payment.changeDueMinor)
    assertEquals(150_000L, result.receipt.grandTotalMinor)
    assertEquals(0L, result.receipt.taxAmountMinor)

    // Verify persisted sale_items currently store 0L for line-level allocations
    val storedItems = db.saleDao().getSaleItems(bizId, result.sale.saleId)
    assertTrue(storedItems.all { it.discountAllocationMinor == 0L && it.taxAllocationMinor == 0L })

    val range = ReportDateBoundary.resolve(ReportDateFilter(ReportDatePreset.ALL_HISTORY), fixedNow, utc)
    val reportSummary = RoomReportingRepository(db.reportingDao()).getPeriodSummary(bizId, range)
    assertEquals(1, reportSummary.transactionCount)
    assertEquals(150_000L, reportSummary.grossSalesMinor)
    assertEquals(150_000L, reportSummary.cashSalesMinor)
  }

  private fun roomCartRepoSnapshot(repo: RoomCartRepository) = repo.snapshot.value

  @Test
  fun verify_boundary_cases_full_discount_zero_lines_and_overflow() {
    // Full 100% discount on all-eligible cart reduces taxable base to 0 cleanly
    val fullDiscount = FinancialEngine.calculateOrder(
      lines = listOf(FinancialLineInput("A", 25_000L, 2, "ETB", isTaxable = true, discountEligible = true)),
      discount = DiscountSpec.PercentageBps(10_000),
      taxConfiguration = TaxConfiguration.Configured(1500, TaxMode.EXCLUSIVE),
    ) as FinancialCalculationResult.Success
    assertEquals(50_000L, fullDiscount.breakdown.discountAmountMinor)
    assertEquals(0L, fullDiscount.breakdown.taxableBaseMinor)
    assertEquals(0L, fullDiscount.breakdown.taxAmountMinor)
    assertEquals(0L, fullDiscount.breakdown.grandTotalMinor)

    // Discount exceeding eligible subtotal is rejected (never silently clamped)
    val exceedsEligible = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("A", 100_000L, 1, "ETB", isTaxable = true, discountEligible = false),
        FinancialLineInput("B", 20_000L, 1, "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(25_000L),
      taxConfiguration = TaxConfiguration.ZeroTax,
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.DISCOUNT_EXCEEDS_SUBTOTAL, exceedsEligible.error)

    // Overflow rejected cleanly
    val overflow = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("A", Long.MAX_VALUE, 1, "ETB"),
        FinancialLineInput("B", 1L, 1, "ETB"),
      ),
      taxConfiguration = TaxConfiguration.ZeroTax,
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.ARITHMETIC_OVERFLOW, overflow.error)
  }
}
