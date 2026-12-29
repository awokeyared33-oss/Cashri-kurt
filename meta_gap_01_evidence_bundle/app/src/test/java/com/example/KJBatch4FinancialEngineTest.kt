package com.example

import com.example.domain.cart.SelectedOptionsCodec
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialError
import com.example.domain.finance.FinancialLineInput
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KJBatch4FinancialEngineTest {

  private fun line(
    id: String = "l1",
    priceMinor: Long,
    qty: Int = 1,
    currency: String = "ETB",
    isTaxable: Boolean = true,
    discountEligible: Boolean = true,
  ) = FinancialLineInput(
    lineId = id,
    unitPriceMinor = priceMinor,
    quantity = qty,
    currencyCode = currency,
    isTaxable = isTaxable,
    discountEligible = discountEligible,
  )

  @Test
  fun `empty cart calculates zero totals cleanly`() {
    val result = FinancialEngine.calculateOrder(
      lines = emptyList(),
      taxConfiguration = TaxConfiguration.Unconfigured,
    )
    assertTrue(result is FinancialCalculationResult.Success)
    val b = (result as FinancialCalculationResult.Success).breakdown
    assertEquals(0L, b.subtotalMinor)
    assertEquals(0L, b.discountAmountMinor)
    assertNull(b.taxAmountMinor)
    assertFalse(b.isTaxConfigured)
    assertEquals(0L, b.grandTotalMinor)
  }

  @Test
  fun `correct line subtotal and multi-line cart subtotal using minor units`() {
    val result = FinancialEngine.calculateOrder(
      lines = listOf(
        line("burger", priceMinor = 40_000L, qty = 2), // 800.00 ETB
        line("juice", priceMinor = 12_050L, qty = 3),  // 361.50 ETB
      ),
      taxConfiguration = TaxConfiguration.ZeroTax,
    ) as FinancialCalculationResult.Success

    val b = result.breakdown
    assertEquals(80_000L, b.lineBreakdowns[0].lineSubtotalMinor)
    assertEquals(36_150L, b.lineBreakdowns[1].lineSubtotalMinor)
    assertEquals(116_150L, b.subtotalMinor)
    assertEquals(0L, b.taxAmountMinor)
    assertTrue(b.isTaxConfigured)
    assertEquals(116_150L, b.grandTotalMinor)
  }

  @Test
  fun `fixed discount reduces subtotal and recalculates tax after discount`() {
    val result = FinancialEngine.calculateOrder(
      lines = listOf(line("p1", priceMinor = 100_000L, qty = 1)), // 1,000.00 ETB
      discount = DiscountSpec.FixedMinor(amountMinor = 20_000L, label = "Promo"),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500, // 15% test configuration (NOT hardcoded in production)
        mode = TaxMode.EXCLUSIVE,
        applyAfterDiscount = true,
        roundingMode = FinancialRoundingMode.HALF_UP,
      ),
    ) as FinancialCalculationResult.Success

    val b = result.breakdown
    assertEquals(100_000L, b.subtotalMinor)
    assertEquals(20_000L, b.discountAmountMinor)
    assertEquals(80_000L, b.afterDiscountMinor)
    assertEquals(80_000L, b.taxableBaseMinor)
    assertEquals(12_000L, b.taxAmountMinor) // 15% of 800.00 = 120.00
    assertEquals(92_000L, b.grandTotalMinor)
  }

  @Test
  fun `percentage discount calculates deterministically with basis points`() {
    val result = FinancialEngine.calculateOrder(
      lines = listOf(line("p1", priceMinor = 33_333L, qty = 1)),
      discount = DiscountSpec.PercentageBps(
        basisPoints = 1000, // 10%
        roundingMode = FinancialRoundingMode.HALF_UP,
      ),
      taxConfiguration = TaxConfiguration.ZeroTax,
    ) as FinancialCalculationResult.Success

    assertEquals(3_333L, result.breakdown.discountAmountMinor)
    assertEquals(30_000L, result.breakdown.grandTotalMinor)
  }

  @Test
  fun `tax before discount keeps pre-discount taxable base`() {
    val result = FinancialEngine.calculateOrder(
      lines = listOf(line("p1", priceMinor = 100_000L, qty = 1)),
      discount = DiscountSpec.FixedMinor(20_000L),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1000, // 10%
        mode = TaxMode.EXCLUSIVE,
        applyAfterDiscount = false,
      ),
    ) as FinancialCalculationResult.Success

    val b = result.breakdown
    assertEquals(100_000L, b.taxableBaseMinor)
    assertEquals(10_000L, b.taxAmountMinor)
    assertEquals(90_000L, b.grandTotalMinor) // (1000 - 200) + 100
  }

  @Test
  fun `inclusive tax extracts embedded tax without adding on top`() {
    val result = FinancialEngine.calculateOrder(
      lines = listOf(line("p1", priceMinor = 115_000L, qty = 1)), // 1,150.00 inclusive of 15%
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1500,
        mode = TaxMode.INCLUSIVE,
      ),
    ) as FinancialCalculationResult.Success

    val b = result.breakdown
    assertEquals(15_000L, b.taxAmountMinor)
    assertEquals(115_000L, b.grandTotalMinor)
  }

  @Test
  fun `non-taxable lines are excluded from taxable base`() {
    val result = FinancialEngine.calculateOrder(
      lines = listOf(
        line("taxable", priceMinor = 50_000L, isTaxable = true),
        line("exempt", priceMinor = 50_000L, isTaxable = false),
      ),
      taxConfiguration = TaxConfiguration.Configured(
        rateBasisPoints = 1000,
        mode = TaxMode.EXCLUSIVE,
      ),
    ) as FinancialCalculationResult.Success

    val b = result.breakdown
    assertEquals(100_000L, b.subtotalMinor)
    assertEquals(50_000L, b.taxableBaseMinor)
    assertEquals(5_000L, b.taxAmountMinor)
    assertEquals(105_000L, b.grandTotalMinor)
  }

  @Test
  fun `rounding modes are deterministic on exact half boundaries`() {
    // 105 * 50% = 52.5
    assertEquals(53L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.HALF_UP))
    assertEquals(52L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.HALF_DOWN))
    assertEquals(52L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.HALF_EVEN))
    // 107 * 50% = 53.5 -> HALF_EVEN rounds to 54
    assertEquals(54L, FinancialEngine.multiplyDivideRounded(107L, 5000L, 10_000L, FinancialRoundingMode.HALF_EVEN))
    assertEquals(52L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.DOWN))
    assertEquals(51L, FinancialEngine.multiplyDivideRounded(101L, 5000L, 10_000L, FinancialRoundingMode.UP))
  }

  @Test
  fun `zero price permitted while negative price is rejected`() {
    val freeItem = FinancialEngine.calculateOrder(
      lines = listOf(line("free_water", priceMinor = 0L, qty = 2)),
      taxConfiguration = TaxConfiguration.ZeroTax,
    )
    assertTrue(freeItem is FinancialCalculationResult.Success)
    assertEquals(0L, (freeItem as FinancialCalculationResult.Success).breakdown.grandTotalMinor)

    val negativeItem = FinancialEngine.calculateOrder(
      lines = listOf(line("bad", priceMinor = -100L, qty = 1)),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.NEGATIVE_PRICE, negativeItem.error)
  }

  @Test
  fun `negative zero and excessive quantities are rejected`() {
    val neg = FinancialEngine.calculateOrder(lines = listOf(line(priceMinor = 100L, qty = -1)))
    assertEquals(FinancialError.INVALID_QUANTITY, (neg as FinancialCalculationResult.Failure).error)

    val zero = FinancialEngine.calculateOrder(lines = listOf(line(priceMinor = 100L, qty = 0)))
    assertEquals(FinancialError.INVALID_QUANTITY, (zero as FinancialCalculationResult.Failure).error)

    val huge = FinancialEngine.calculateOrder(
      lines = listOf(line(priceMinor = 100L, qty = FinancialEngine.MAX_LINE_QUANTITY + 1)),
    )
    assertEquals(FinancialError.INVALID_QUANTITY, (huge as FinancialCalculationResult.Failure).error)
  }

  @Test
  fun `long arithmetic overflow is safely rejected`() {
    val overflowLine = FinancialEngine.calculateOrder(
      lines = listOf(line(priceMinor = Long.MAX_VALUE / 2 + 10L, qty = 2)),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.ARITHMETIC_OVERFLOW, overflowLine.error)

    val overflowSum = FinancialEngine.calculateOrder(
      lines = listOf(
        line("a", priceMinor = Long.MAX_VALUE - 5L, qty = 1),
        line("b", priceMinor = 10L, qty = 1),
      ),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.ARITHMETIC_OVERFLOW, overflowSum.error)
  }

  @Test
  fun `invalid discounts and invalid tax rates are rejected`() {
    val negDiscount = FinancialEngine.calculateOrder(
      lines = listOf(line(priceMinor = 10_000L)),
      discount = DiscountSpec.FixedMinor(-1L),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.NEGATIVE_DISCOUNT, negDiscount.error)

    val excessDiscount = FinancialEngine.calculateOrder(
      lines = listOf(line(priceMinor = 10_000L)),
      discount = DiscountSpec.FixedMinor(10_001L),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.DISCOUNT_EXCEEDS_SUBTOTAL, excessDiscount.error)

    val badPct = FinancialEngine.calculateOrder(
      lines = listOf(line(priceMinor = 10_000L)),
      discount = DiscountSpec.PercentageBps(10_001),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.INVALID_PERCENTAGE_RANGE, badPct.error)

    val badTax = FinancialEngine.calculateOrder(
      lines = listOf(line(priceMinor = 10_000L)),
      taxConfiguration = TaxConfiguration.Configured(rateBasisPoints = -100),
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.INVALID_TAX_RATE, badTax.error)
  }

  @Test
  fun `currency mismatch and custom precision formatting work accurately`() {
    val mismatch = FinancialEngine.calculateOrder(
      lines = listOf(line(priceMinor = 100L, currency = "USD")),
      currencyConfig = CurrencyConfig.ETB,
    ) as FinancialCalculationResult.Failure
    assertEquals(FinancialError.CURRENCY_MISMATCH, mismatch.error)

    val zeroDecimal = CurrencyConfig(code = "JPY", fractionDigits = 0)
    assertEquals("1,500", MoneyFormatter.formatMinorUnits(1500L, currencyConfig = zeroDecimal))
    val threeDecimal = CurrencyConfig(code = "BHD", fractionDigits = 3)
    assertEquals("12.050", MoneyFormatter.formatMinorUnits(12_050L, currencyConfig = threeDecimal))
  }

  @Test
  fun `selected options codec round trips cleanly including special characters`() {
    val options = listOf(
      SelectedProductOption("size", "Size", "lg", "Large (16\")", 10_000L),
      SelectedProductOption("extra", "Add-ons", "chz", "Extra Cheese \\ Double", 5_000L),
    )
    val encoded = SelectedOptionsCodec.encode(options)
    val decoded = SelectedOptionsCodec.decode(encoded)
    assertEquals(options.sortedBy { it.groupId }, decoded.sortedBy { it.groupId })
  }
}
