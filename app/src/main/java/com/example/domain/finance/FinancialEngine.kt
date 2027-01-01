package com.example.domain.finance

import java.math.BigInteger

/**
 * Authoritative currency precision specification.
 * Defaults to ETB with 2 fractional digits (100 minor units = 1 ETB), while allowing future
 * Owner contracts to supply different currencies or precisions without rewriting calculations.
 */
data class CurrencyConfig(
  val code: String = "ETB",
  val fractionDigits: Int = 2,
) {
  init {
    require(code.isNotBlank()) { "Currency code must not be blank" }
    require(fractionDigits in 0..MAX_FRACTION_DIGITS) {
      "Currency fractionDigits must be between 0 and $MAX_FRACTION_DIGITS"
    }
  }

  val minorUnitsPerMajor: Long
    get() {
      var result = 1L
      repeat(fractionDigits) { result *= 10L }
      return result
    }

  companion object {
    const val MAX_FRACTION_DIGITS: Int = 6
    val ETB: CurrencyConfig = CurrencyConfig(code = "ETB", fractionDigits = 2)
  }
}

/**
 * Explicit, deterministic rounding modes for integer minor-unit division.
 */
enum class FinancialRoundingMode {
  /** Round away from zero when remainder is exactly half (standard commercial rounding). */
  HALF_UP,

  /** Round toward nearest even value when remainder is exactly half (bankers' rounding). */
  HALF_EVEN,

  /** Round toward zero when remainder is exactly half. */
  HALF_DOWN,

  /** Truncate toward zero (never round up). */
  DOWN,

  /** Always round away from zero when remainder is non-zero. */
  UP,
}

/**
 * Whether a configured tax rate is added on top of prices (EXCLUSIVE) or already embedded (INCLUSIVE).
 */
enum class TaxMode {
  EXCLUSIVE,
  INCLUSIVE,
}

/**
 * Authoritative tax policy contract.
 * Explicitly distinguishes [Unconfigured] (Owner contract not yet supplied) from [ZeroTax] (explicit 0%).
 */
sealed class TaxConfiguration {
  /** Owner tax and rounding contract has not been supplied yet. Never invent a production rate. */
  data object Unconfigured : TaxConfiguration()

  /** Authoritative 0% tax rule (distinct from unconfigured tax). */
  data object ZeroTax : TaxConfiguration()

  /**
   * Authoritative configured tax policy.
   * [rateBasisPoints] uses integer basis points (100 bps = 1%, 1500 bps = 15%, range 0..10_000).
   */
  data class Configured(
    val rateBasisPoints: Int,
    val mode: TaxMode = TaxMode.EXCLUSIVE,
    val applyAfterDiscount: Boolean = true,
    val roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
    val label: String = "Tax",
  ) : TaxConfiguration() {
    val formattedRatePercent: String
      get() {
        val whole = rateBasisPoints / 100
        val frac = rateBasisPoints % 100
        return if (frac == 0) {
          "$whole%"
        } else {
          "$whole.${frac.toString().padStart(2, '0').trimEnd('0')}%"
        }
      }
  }
}

/**
 * Discount calculation specification using integer minor units or basis points.
 * Authorization to expose/apply discounts in production UI is gated separately by [DiscountAuthorizationPolicy].
 */
sealed class DiscountSpec {
  data object None : DiscountSpec()

  /** Fixed integer minor-unit discount. */
  data class FixedMinor(
    val amountMinor: Long,
    val label: String? = null,
  ) : DiscountSpec()

  /** Percentage discount expressed in basis points (100 bps = 1%, 10_000 bps = 100%). */
  data class PercentageBps(
    val basisPoints: Int,
    val label: String? = null,
    val roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
  ) : DiscountSpec()
}

/**
 * Fail-closed discount authorization boundary.
 * Until the Owner role/permission contract defines who may grant discounts, UI must not expose
 * unauthorized discount actions as active production controls.
 */
sealed class DiscountAuthorizationPolicy {
  data object Unconfigured : DiscountAuthorizationPolicy()
  data class Authorized(val maxPercentageBps: Int, val maxFixedMinor: Long?) : DiscountAuthorizationPolicy()
}

/**
 * Single validated input line passed to [FinancialEngine].
 */
data class FinancialLineInput(
  val lineId: String,
  val unitPriceMinor: Long,
  val quantity: Int,
  val currencyCode: String,
  val isTaxable: Boolean = true,
  val discountEligible: Boolean = true,
  val isWeightBased: Boolean = false,
  val weightGrams: Long? = null,
)

/**
 * Deterministic calculated output for a single line item.
 */
data class FinancialLineBreakdown(
  val lineId: String,
  val unitPriceMinor: Long,
  val quantity: Int,
  val lineSubtotalMinor: Long,
  val isTaxable: Boolean,
  val discountEligible: Boolean,
  val discountAllocationMinor: Long = 0L,
  val taxAllocationMinor: Long = 0L,
  val finalLineTotalMinor: Long = lineSubtotalMinor,
  val isWeightBased: Boolean = false,
  val weightGrams: Long? = null,
)

/**
 * Complete deterministic order financial breakdown in integer minor units.
 *
 * Explicit calculation order:
 * 1. Validate currency config and every line (non-negative price, positive quantity, matching currency).
 * 2. Calculate each line subtotal (`unitPriceMinor * quantity`) with overflow-safe arithmetic.
 * 3. Sum cart [subtotalMinor], [discountEligibleSubtotalMinor], [taxableSubtotalMinor], and
 *    [taxableAndDiscountEligibleSubtotalMinor] (exact intersection of taxable & discount-eligible).
 * 4. Validate and compute [discountAmountMinor] (reject negative, > eligible subtotal, invalid bps).
 * 5. Compute [afterDiscountMinor] = `subtotalMinor - discountAmountMinor`.
 * 6. Deterministically allocate [discountAmountMinor] across eligible lines using largest-remainder
 *    [BigInteger] arithmetic. Fail closed for fixed discounts spanning mixed taxable/exempt lines
 *    when tax applies after discount (`UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`).
 * 7. Determine [taxableBaseMinor] strictly from taxable lines minus taxable-line discounts.
 * 8. Compute [taxAmountMinor] (`null` when [TaxConfiguration.Unconfigured], `0L` when [TaxConfiguration.ZeroTax]).
 * 9. Deterministically allocate [taxAmountMinor] across taxable lines so allocations sum strictly to
 *    order totals, then compute [grandTotalMinor].
 */
data class OrderFinancialBreakdown(
  val currencyConfig: CurrencyConfig,
  val lineBreakdowns: List<FinancialLineBreakdown>,
  val subtotalMinor: Long,
  val discountEligibleSubtotalMinor: Long,
  val discountAmountMinor: Long,
  val afterDiscountMinor: Long,
  val taxableBaseMinor: Long,
  val taxAmountMinor: Long?,
  val grandTotalMinor: Long,
  val taxConfiguration: TaxConfiguration,
  val discountSpec: DiscountSpec,
  val roundingModeUsed: FinancialRoundingMode,
  val taxableAndDiscountEligibleSubtotalMinor: Long = 0L,
) {
  /** True only when authoritative tax rules have been explicitly provided (ZeroTax or Configured). */
  val isTaxConfigured: Boolean
    get() = taxConfiguration !is TaxConfiguration.Unconfigured

  /** True when the calculation is safe for authoritative checkout commitment. */
  val isConfigurationComplete: Boolean
    get() = isTaxConfigured
}

enum class FinancialError {
  NEGATIVE_PRICE,
  INVALID_QUANTITY,
  CURRENCY_MISMATCH,
  ARITHMETIC_OVERFLOW,
  NEGATIVE_DISCOUNT,
  DISCOUNT_EXCEEDS_SUBTOTAL,
  INVALID_PERCENTAGE_RANGE,
  INVALID_TAX_RATE,
  INVALID_CURRENCY_CONFIG,
  UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION,
}

enum class BreakdownMismatchField {
  CURRENCY_CONFIG,
  TAX_CONFIGURATION,
  DISCOUNT_SPEC,
  ROUNDING_MODE,
  LINE_COUNT,
  LINE_DETAILS,
  SUBTOTAL,
  DISCOUNT_ELIGIBLE_SUBTOTAL,
  TAXABLE_AND_DISCOUNT_ELIGIBLE_SUBTOTAL,
  DISCOUNT_AMOUNT,
  AFTER_DISCOUNT,
  TAXABLE_BASE,
  TAX_AMOUNT,
  GRAND_TOTAL,
  INTERNAL_INCONSISTENCY,
}

sealed class BreakdownValidationResult {
  data object Valid : BreakdownValidationResult()
  data class Mismatch(
    val field: BreakdownMismatchField,
    val message: String,
  ) : BreakdownValidationResult()
}

sealed class FinancialCalculationResult {
  data class Success(val breakdown: OrderFinancialBreakdown) : FinancialCalculationResult()
  data class Failure(val error: FinancialError, val message: String) : FinancialCalculationResult()
}

/**
 * Centralized, deterministic integer minor-unit financial calculation engine.
 * Strictly forbids Float/Double arithmetic and guards all operations against Long overflow.
 */
object FinancialEngine {
  const val BASIS_POINTS_DENOMINATOR: Long = 10_000L
  const val MAX_LINE_QUANTITY: Int = 10_000
  const val GRAMS_PER_KG: Long = 1_000L
  const val MAX_WEIGHT_GRAMS: Long = 1_000_000L // 1,000 kg per line hard cap

  /**
   * Exact integer minor-unit subtotal for a weight-based item priced per 1 kg (1,000 grams).
   * Uses [BigInteger] division so fractional weights (e.g. 2.5 kg = 2500 g) never touch Float/Double.
   */
  fun calculateWeightedLineSubtotal(
    unitPriceMinorPerKg: Long,
    quantity: Int,
    weightGrams: Long,
    roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
  ): Result<Long> {
    if (unitPriceMinorPerKg < 0L) {
      return Result.failure(FinancialException(FinancialError.NEGATIVE_PRICE, "Unit price cannot be negative."))
    }
    if (quantity <= 0 || quantity > MAX_LINE_QUANTITY) {
      return Result.failure(
        FinancialException(
          FinancialError.INVALID_QUANTITY,
          "Quantity must be between 1 and $MAX_LINE_QUANTITY.",
        ),
      )
    }
    if (weightGrams <= 0L || weightGrams > MAX_WEIGHT_GRAMS) {
      return Result.failure(
        FinancialException(
          FinancialError.INVALID_QUANTITY,
          "Weight must be between 1 g and ${MAX_WEIGHT_GRAMS} g.",
        ),
      )
    }
    return try {
      val totalGrams = safeMultiply(weightGrams, quantity.toLong())
      Result.success(
        multiplyDivideRounded(
          value = unitPriceMinorPerKg,
          multiplier = totalGrams,
          divisor = GRAMS_PER_KG,
          roundingMode = roundingMode,
        ),
      )
    } catch (e: ArithmeticException) {
      Result.failure(FinancialException(FinancialError.ARITHMETIC_OVERFLOW, "Weighted line subtotal overflow."))
    }
  }

  fun calculateLineSubtotal(
    unitPriceMinor: Long,
    quantity: Int,
  ): Result<Long> {
    if (unitPriceMinor < 0L) {
      return Result.failure(FinancialException(FinancialError.NEGATIVE_PRICE, "Unit price cannot be negative."))
    }
    if (quantity <= 0 || quantity > MAX_LINE_QUANTITY) {
      return Result.failure(
        FinancialException(
          FinancialError.INVALID_QUANTITY,
          "Quantity must be between 1 and $MAX_LINE_QUANTITY.",
        ),
      )
    }
    return try {
      Result.success(safeMultiply(unitPriceMinor, quantity.toLong()))
    } catch (e: ArithmeticException) {
      Result.failure(FinancialException(FinancialError.ARITHMETIC_OVERFLOW, "Line subtotal overflow."))
    }
  }

  fun calculateOrder(
    lines: List<FinancialLineInput>,
    currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
    discount: DiscountSpec = DiscountSpec.None,
    taxConfiguration: TaxConfiguration = TaxConfiguration.Unconfigured,
    defaultRoundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
  ): FinancialCalculationResult {
    return try {
      if (currencyConfig.code.isBlank() || currencyConfig.fractionDigits !in 0..CurrencyConfig.MAX_FRACTION_DIGITS) {
        throw FinancialException(FinancialError.INVALID_CURRENCY_CONFIG, "Invalid currency configuration.")
      }

      if (taxConfiguration is TaxConfiguration.Configured &&
        taxConfiguration.rateBasisPoints !in 0..BASIS_POINTS_DENOMINATOR.toInt()
      ) {
        throw FinancialException(
          FinancialError.INVALID_TAX_RATE,
          "Tax rate must be between 0 and 100% (0..10000 basis points).",
        )
      }

      val activeRoundingMode = when (taxConfiguration) {
        is TaxConfiguration.Configured -> taxConfiguration.roundingMode
        TaxConfiguration.ZeroTax, TaxConfiguration.Unconfigured -> when (discount) {
          is DiscountSpec.PercentageBps -> discount.roundingMode
          else -> defaultRoundingMode
        }
      }

      val lineSubtotals = LongArray(lines.size)
      var subtotalMinor = 0L
      var discountEligibleSubtotalMinor = 0L
      var taxableSubtotalMinor = 0L
      var taxableAndDiscountEligibleSubtotalMinor = 0L

      for (i in lines.indices) {
        val line = lines[i]
        if (line.currencyCode != currencyConfig.code) {
          throw FinancialException(
            FinancialError.CURRENCY_MISMATCH,
            "Line currency ${line.currencyCode} does not match order currency ${currencyConfig.code}.",
          )
        }
        if (line.unitPriceMinor < 0L) {
          throw FinancialException(
            FinancialError.NEGATIVE_PRICE,
            "Line ${line.lineId} has a negative unit price.",
          )
        }
        if (line.quantity <= 0 || line.quantity > MAX_LINE_QUANTITY) {
          throw FinancialException(
            FinancialError.INVALID_QUANTITY,
            "Line ${line.lineId} quantity must be between 1 and $MAX_LINE_QUANTITY.",
          )
        }

        val lineSubtotal = if (line.isWeightBased) {
          val grams = line.weightGrams
            ?: throw FinancialException(
              FinancialError.INVALID_QUANTITY,
              "Line ${line.lineId} is weight-based but missing weightGrams.",
            )
          if (grams <= 0L || grams > MAX_WEIGHT_GRAMS) {
            throw FinancialException(
              FinancialError.INVALID_QUANTITY,
              "Line ${line.lineId} weight must be between 1 g and ${MAX_WEIGHT_GRAMS} g.",
            )
          }
          val totalGrams = safeMultiply(grams, line.quantity.toLong())
          multiplyDivideRounded(
            value = line.unitPriceMinor,
            multiplier = totalGrams,
            divisor = GRAMS_PER_KG,
            roundingMode = activeRoundingMode,
          )
        } else {
          safeMultiply(line.unitPriceMinor, line.quantity.toLong())
        }
        lineSubtotals[i] = lineSubtotal
        subtotalMinor = safeAdd(subtotalMinor, lineSubtotal)
        if (line.discountEligible) {
          discountEligibleSubtotalMinor = safeAdd(discountEligibleSubtotalMinor, lineSubtotal)
        }
        if (line.isTaxable) {
          taxableSubtotalMinor = safeAdd(taxableSubtotalMinor, lineSubtotal)
        }
        if (line.isTaxable && line.discountEligible) {
          taxableAndDiscountEligibleSubtotalMinor = safeAdd(taxableAndDiscountEligibleSubtotalMinor, lineSubtotal)
        }
      }

      val discountAmountMinor = computeDiscount(
        discount = discount,
        eligibleSubtotalMinor = discountEligibleSubtotalMinor,
      )

      val afterDiscountMinor = safeSubtract(subtotalMinor, discountAmountMinor)
      if (afterDiscountMinor < 0L) {
        throw FinancialException(
          FinancialError.DISCOUNT_EXCEEDS_SUBTOTAL,
          "Discount cannot exceed order subtotal.",
        )
      }

      // KJ-FIN-002 fail-closed gate: apportioning a fixed voucher across BOTH taxable-eligible
      // and tax-exempt-eligible lines when tax applies after discount is an unapproved tax policy.
      val isMixedTaxableDiscountOverlap =
        taxableAndDiscountEligibleSubtotalMinor > 0L &&
          taxableAndDiscountEligibleSubtotalMinor < discountEligibleSubtotalMinor
      if (
        taxConfiguration is TaxConfiguration.Configured &&
        taxConfiguration.rateBasisPoints > 0 &&
        taxConfiguration.applyAfterDiscount &&
        discount is DiscountSpec.FixedMinor &&
        discountAmountMinor > 0L &&
        isMixedTaxableDiscountOverlap
      ) {
        throw FinancialException(
          FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION,
          "Fixed discounts spanning both taxable and tax-exempt lines require an approved allocation policy.",
        )
      }

      // Deterministic largest-remainder line-level discount allocation across eligible lines.
      val discountWeights = LongArray(lines.size) { i ->
        if (lines[i].discountEligible) lineSubtotals[i] else 0L
      }
      val lineDiscountAllocations = allocateProportionallyLargestRemainder(
        totalMinor = discountAmountMinor,
        weights = discountWeights,
      )

      var taxableLinesDiscountMinor = 0L
      val lineTaxableBases = LongArray(lines.size)
      for (i in lines.indices) {
        if (lines[i].isTaxable) {
          val discountedLineBase = if (taxConfiguration is TaxConfiguration.Configured &&
            !taxConfiguration.applyAfterDiscount
          ) {
            lineSubtotals[i]
          } else {
            val discOnLine = lineDiscountAllocations[i]
            taxableLinesDiscountMinor = safeAdd(taxableLinesDiscountMinor, discOnLine)
            safeSubtract(lineSubtotals[i], discOnLine)
          }
          lineTaxableBases[i] = discountedLineBase
        } else {
          lineTaxableBases[i] = 0L
        }
      }

      val (taxableBaseMinor, taxAmountMinor, grandTotalMinor) = when (taxConfiguration) {
        TaxConfiguration.Unconfigured -> {
          val base = taxableSubtotalMinor
          Triple(base, null, afterDiscountMinor)
        }

        TaxConfiguration.ZeroTax -> {
          Triple(taxableSubtotalMinor, 0L, afterDiscountMinor)
        }

        is TaxConfiguration.Configured -> {
          val taxableBase = computeTaxableBase(
            taxableSubtotalMinor = taxableSubtotalMinor,
            taxableLinesDiscountMinor = taxableLinesDiscountMinor,
            applyAfterDiscount = taxConfiguration.applyAfterDiscount,
          )
          val taxMinor = when (taxConfiguration.mode) {
            TaxMode.EXCLUSIVE -> multiplyDivideRounded(
              value = taxableBase,
              multiplier = taxConfiguration.rateBasisPoints.toLong(),
              divisor = BASIS_POINTS_DENOMINATOR,
              roundingMode = taxConfiguration.roundingMode,
            )

            TaxMode.INCLUSIVE -> {
              val net = multiplyDivideRounded(
                value = taxableBase,
                multiplier = BASIS_POINTS_DENOMINATOR,
                divisor = BASIS_POINTS_DENOMINATOR + taxConfiguration.rateBasisPoints.toLong(),
                roundingMode = taxConfiguration.roundingMode,
              )
              safeSubtract(taxableBase, net)
            }
          }
          val grand = when (taxConfiguration.mode) {
            TaxMode.EXCLUSIVE -> safeAdd(afterDiscountMinor, taxMinor)
            TaxMode.INCLUSIVE -> afterDiscountMinor
          }
          Triple(taxableBase, taxMinor, grand)
        }
      }

      // Deterministic largest-remainder line-level tax allocation across taxable lines.
      val lineTaxAllocations = if (taxAmountMinor != null && taxAmountMinor > 0L) {
        allocateProportionallyLargestRemainder(
          totalMinor = taxAmountMinor,
          weights = lineTaxableBases,
        )
      } else {
        LongArray(lines.size)
      }

      val lineBreakdowns = ArrayList<FinancialLineBreakdown>(lines.size)
      for (i in lines.indices) {
        val line = lines[i]
        val lineSubtotal = lineSubtotals[i]
        val lineDiscount = lineDiscountAllocations[i]
        val lineTax = lineTaxAllocations[i]
        val netLine = safeSubtract(lineSubtotal, lineDiscount)
        val finalLineTotal = if (taxConfiguration is TaxConfiguration.Configured &&
          taxConfiguration.mode == TaxMode.EXCLUSIVE
        ) {
          safeAdd(netLine, lineTax)
        } else {
          netLine
        }
        lineBreakdowns.add(
          FinancialLineBreakdown(
            lineId = line.lineId,
            unitPriceMinor = line.unitPriceMinor,
            quantity = line.quantity,
            lineSubtotalMinor = lineSubtotal,
            isTaxable = line.isTaxable,
            discountEligible = line.discountEligible,
            discountAllocationMinor = lineDiscount,
            taxAllocationMinor = lineTax,
            finalLineTotalMinor = finalLineTotal,
            isWeightBased = line.isWeightBased,
            weightGrams = line.weightGrams,
          ),
        )
      }

      FinancialCalculationResult.Success(
        OrderFinancialBreakdown(
          currencyConfig = currencyConfig,
          lineBreakdowns = lineBreakdowns,
          subtotalMinor = subtotalMinor,
          discountEligibleSubtotalMinor = discountEligibleSubtotalMinor,
          discountAmountMinor = discountAmountMinor,
          afterDiscountMinor = afterDiscountMinor,
          taxableBaseMinor = taxableBaseMinor,
          taxAmountMinor = taxAmountMinor,
          grandTotalMinor = grandTotalMinor,
          taxConfiguration = taxConfiguration,
          discountSpec = discount,
          roundingModeUsed = activeRoundingMode,
          taxableAndDiscountEligibleSubtotalMinor = taxableAndDiscountEligibleSubtotalMinor,
        ),
      )
    } catch (e: FinancialException) {
      FinancialCalculationResult.Failure(e.error, e.message ?: "Financial calculation error.")
    } catch (e: ArithmeticException) {
      FinancialCalculationResult.Failure(
        FinancialError.ARITHMETIC_OVERFLOW,
        "Financial arithmetic overflow detected.",
      )
    }
  }

  /**
   * Validates internal arithmetic consistency of an [OrderFinancialBreakdown] (KJ-FIN-003).
   */
  fun validateBreakdownConsistency(breakdown: OrderFinancialBreakdown): BreakdownValidationResult {
    return try {
      if (breakdown.subtotalMinor < 0L ||
        breakdown.discountEligibleSubtotalMinor < 0L ||
        breakdown.taxableAndDiscountEligibleSubtotalMinor < 0L ||
        breakdown.discountAmountMinor < 0L ||
        breakdown.afterDiscountMinor < 0L ||
        breakdown.taxableBaseMinor < 0L ||
        breakdown.grandTotalMinor < 0L
      ) {
        return BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.INTERNAL_INCONSISTENCY,
          "Breakdown contains negative monetary values.",
        )
      }
      if (breakdown.discountEligibleSubtotalMinor > breakdown.subtotalMinor) {
        return BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.INTERNAL_INCONSISTENCY,
          "Discount-eligible subtotal exceeds order subtotal.",
        )
      }
      if (breakdown.taxableAndDiscountEligibleSubtotalMinor > breakdown.discountEligibleSubtotalMinor) {
        return BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.INTERNAL_INCONSISTENCY,
          "Taxable/discount-eligible intersection exceeds eligible subtotal.",
        )
      }
      if (safeSubtract(breakdown.subtotalMinor, breakdown.discountAmountMinor) != breakdown.afterDiscountMinor) {
        return BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.INTERNAL_INCONSISTENCY,
          "afterDiscountMinor does not equal subtotalMinor - discountAmountMinor.",
        )
      }

      var sumSubtotal = 0L
      var sumDiscount = 0L
      var sumTax = 0L
      var sumFinal = 0L
      for (line in breakdown.lineBreakdowns) {
        if (line.unitPriceMinor < 0L || line.quantity <= 0 ||
          line.lineSubtotalMinor < 0L || line.discountAllocationMinor < 0L ||
          line.taxAllocationMinor < 0L || line.finalLineTotalMinor < 0L
        ) {
          return BreakdownValidationResult.Mismatch(
            BreakdownMismatchField.INTERNAL_INCONSISTENCY,
            "Line ${line.lineId} contains negative or invalid values.",
          )
        }
        sumSubtotal = safeAdd(sumSubtotal, line.lineSubtotalMinor)
        sumDiscount = safeAdd(sumDiscount, line.discountAllocationMinor)
        sumTax = safeAdd(sumTax, line.taxAllocationMinor)
        sumFinal = safeAdd(sumFinal, line.finalLineTotalMinor)
      }
      if (sumSubtotal != breakdown.subtotalMinor ||
        sumDiscount != breakdown.discountAmountMinor ||
        sumTax != (breakdown.taxAmountMinor ?: 0L) ||
        sumFinal != breakdown.grandTotalMinor
      ) {
        return BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.INTERNAL_INCONSISTENCY,
          "Line-level totals do not sum strictly to order breakdown totals.",
        )
      }

      val expectedGrand = when (val tax = breakdown.taxConfiguration) {
        TaxConfiguration.Unconfigured -> {
          if (breakdown.taxAmountMinor != null) {
            return BreakdownValidationResult.Mismatch(
              BreakdownMismatchField.INTERNAL_INCONSISTENCY,
              "Unconfigured tax breakdown must have null taxAmountMinor.",
            )
          }
          breakdown.afterDiscountMinor
        }
        TaxConfiguration.ZeroTax -> {
          if (breakdown.taxAmountMinor != 0L) {
            return BreakdownValidationResult.Mismatch(
              BreakdownMismatchField.INTERNAL_INCONSISTENCY,
              "ZeroTax breakdown must have 0 taxAmountMinor.",
            )
          }
          breakdown.afterDiscountMinor
        }
        is TaxConfiguration.Configured -> {
          val taxMinor = breakdown.taxAmountMinor
            ?: return BreakdownValidationResult.Mismatch(
              BreakdownMismatchField.INTERNAL_INCONSISTENCY,
              "Configured tax breakdown must have non-null taxAmountMinor.",
            )
          if (taxMinor < 0L) {
            return BreakdownValidationResult.Mismatch(
              BreakdownMismatchField.INTERNAL_INCONSISTENCY,
              "Configured tax breakdown cannot have negative taxAmountMinor.",
            )
          }
          when (tax.mode) {
            TaxMode.EXCLUSIVE -> safeAdd(breakdown.afterDiscountMinor, taxMinor)
            TaxMode.INCLUSIVE -> breakdown.afterDiscountMinor
          }
        }
      }
      if (expectedGrand != breakdown.grandTotalMinor) {
        return BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.INTERNAL_INCONSISTENCY,
          "grandTotalMinor does not match afterDiscountMinor and tax configuration.",
        )
      }
      BreakdownValidationResult.Valid
    } catch (e: ArithmeticException) {
      BreakdownValidationResult.Mismatch(
        BreakdownMismatchField.INTERNAL_INCONSISTENCY,
        "Arithmetic overflow while validating breakdown.",
      )
    }
  }

  /**
   * Verifies that every financially relevant field in [expected] matches [actual] exactly and
   * that both breakdowns are internally consistent (KJ-FIN-003).
   */
  fun validateExpectedBreakdown(
    expected: OrderFinancialBreakdown,
    actual: OrderFinancialBreakdown,
  ): BreakdownValidationResult {
    val expectedCheck = validateBreakdownConsistency(expected)
    if (expectedCheck is BreakdownValidationResult.Mismatch) return expectedCheck
    val actualCheck = validateBreakdownConsistency(actual)
    if (actualCheck is BreakdownValidationResult.Mismatch) return actualCheck

    return when {
      expected.currencyConfig != actual.currencyConfig ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.CURRENCY_CONFIG, "Order currency changed.")
      expected.taxConfiguration != actual.taxConfiguration ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.TAX_CONFIGURATION, "Tax configuration changed.")
      expected.discountSpec != actual.discountSpec ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.DISCOUNT_SPEC, "Discount specification changed.")
      expected.roundingModeUsed != actual.roundingModeUsed ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.ROUNDING_MODE, "Rounding mode changed.")
      expected.lineBreakdowns.size != actual.lineBreakdowns.size ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.LINE_COUNT, "Order line count changed.")
      expected.lineBreakdowns != actual.lineBreakdowns ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.LINE_DETAILS, "Order line breakdown changed.")
      expected.subtotalMinor != actual.subtotalMinor ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.SUBTOTAL, "Order subtotal changed.")
      expected.discountEligibleSubtotalMinor != actual.discountEligibleSubtotalMinor ->
        BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.DISCOUNT_ELIGIBLE_SUBTOTAL,
          "Discount-eligible subtotal changed.",
        )
      expected.taxableAndDiscountEligibleSubtotalMinor != actual.taxableAndDiscountEligibleSubtotalMinor ->
        BreakdownValidationResult.Mismatch(
          BreakdownMismatchField.TAXABLE_AND_DISCOUNT_ELIGIBLE_SUBTOTAL,
          "Taxable discount-eligible intersection changed.",
        )
      expected.discountAmountMinor != actual.discountAmountMinor ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.DISCOUNT_AMOUNT, "Order discount amount changed.")
      expected.afterDiscountMinor != actual.afterDiscountMinor ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.AFTER_DISCOUNT, "Order after-discount total changed.")
      expected.taxableBaseMinor != actual.taxableBaseMinor ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.TAXABLE_BASE, "Order taxable base changed.")
      expected.taxAmountMinor != actual.taxAmountMinor ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.TAX_AMOUNT, "Order tax amount changed.")
      expected.grandTotalMinor != actual.grandTotalMinor ->
        BreakdownValidationResult.Mismatch(BreakdownMismatchField.GRAND_TOTAL, "Order grand total changed.")
      else -> BreakdownValidationResult.Valid
    }
  }

  /**
   * Deterministically distributes [totalMinor] proportionally across [weights] using exact
   * [BigInteger] division and largest-remainder tie-breaking (earliest index wins ties).
   * Guarantees `result.sum() == totalMinor` when `totalMinor > 0` and `weights.sum() > 0`.
   */
  fun allocateProportionallyLargestRemainder(
    totalMinor: Long,
    weights: LongArray,
  ): LongArray {
    val result = LongArray(weights.size)
    if (totalMinor == 0L || weights.isEmpty()) return result
    require(totalMinor > 0L) { "Allocation total must be non-negative" }

    var totalWeight = BigInteger.ZERO
    for (w in weights) {
      require(w >= 0L) { "Allocation weights must be non-negative" }
      totalWeight = totalWeight.add(BigInteger.valueOf(w))
    }
    if (totalWeight == BigInteger.ZERO) return result

    val totalBig = BigInteger.valueOf(totalMinor)
    val remainders = Array<BigInteger>(weights.size) { BigInteger.ZERO }
    var assigned = 0L

    for (i in weights.indices) {
      if (weights[i] == 0L) continue
      val divRem = totalBig.multiply(BigInteger.valueOf(weights[i])).divideAndRemainder(totalWeight)
      val baseShare = divRem[0]
      if (baseShare.compareTo(BIG_LONG_MAX) > 0) {
        throw ArithmeticException("Allocation share exceeds Long range")
      }
      result[i] = baseShare.toLong()
      remainders[i] = divRem[1]
      assigned = safeAdd(assigned, result[i])
    }

    var residual = safeSubtract(totalMinor, assigned)
    if (residual > 0L) {
      val candidateIndices = weights.indices
        .filter { weights[it] > 0L }
        .sortedWith(compareByDescending<Int> { remainders[it] }.thenBy { it })
      var cursor = 0
      while (residual > 0L) {
        val idx = candidateIndices[cursor % candidateIndices.size]
        result[idx] = safeAdd(result[idx], 1L)
        residual--
        cursor++
      }
    }
    return result
  }

  /**
   * Pure deterministic integer helper for calculating a prorated partial refund amount from a
   * persisted line's [finalLineTotalMinor]. Strictly caps refunds at remaining unrefunded balance
   * so cumulative partial refunds can never exceed [finalLineTotalMinor].
   * Does NOT implement or authorize a refund workflow (Contract C10 remains unapproved).
   */
  fun calculateCappedLineRefundMinor(
    finalLineTotalMinor: Long,
    originalQuantity: Int,
    alreadyRefundedQuantity: Int,
    refundQuantity: Int,
    alreadyRefundedMinor: Long,
  ): Long {
    require(finalLineTotalMinor >= 0L) { "finalLineTotalMinor must be non-negative" }
    require(originalQuantity > 0) { "originalQuantity must be positive" }
    require(alreadyRefundedQuantity >= 0) { "alreadyRefundedQuantity must be non-negative" }
    require(refundQuantity > 0) { "refundQuantity must be positive" }
    require(alreadyRefundedMinor in 0L..finalLineTotalMinor) { "alreadyRefundedMinor out of range" }
    val newRefundedQty = safeAdd(alreadyRefundedQuantity.toLong(), refundQuantity.toLong())
    require(newRefundedQty <= originalQuantity.toLong()) { "Refund quantity exceeds remaining quantity" }

    val remainingMinor = safeSubtract(finalLineTotalMinor, alreadyRefundedMinor)
    if (newRefundedQty == originalQuantity.toLong()) {
      return remainingMinor
    }
    val targetCumulative = multiplyDivideRounded(
      value = finalLineTotalMinor,
      multiplier = newRefundedQty,
      divisor = originalQuantity.toLong(),
      roundingMode = FinancialRoundingMode.HALF_UP,
    )
    return safeSubtract(targetCumulative, alreadyRefundedMinor).coerceIn(0L, remainingMinor)
  }

  private fun computeDiscount(
    discount: DiscountSpec,
    eligibleSubtotalMinor: Long,
  ): Long = when (discount) {
    DiscountSpec.None -> 0L

    is DiscountSpec.FixedMinor -> {
      if (discount.amountMinor < 0L) {
        throw FinancialException(FinancialError.NEGATIVE_DISCOUNT, "Discount amount cannot be negative.")
      }
      if (discount.amountMinor > eligibleSubtotalMinor) {
        throw FinancialException(
          FinancialError.DISCOUNT_EXCEEDS_SUBTOTAL,
          "Fixed discount exceeds eligible subtotal.",
        )
      }
      discount.amountMinor
    }

    is DiscountSpec.PercentageBps -> {
      if (discount.basisPoints < 0 || discount.basisPoints > BASIS_POINTS_DENOMINATOR.toInt()) {
        throw FinancialException(
          FinancialError.INVALID_PERCENTAGE_RANGE,
          "Percentage discount must be between 0% and 100% (0..10000 basis points).",
        )
      }
      if (eligibleSubtotalMinor == 0L || discount.basisPoints == 0) {
        0L
      } else {
        multiplyDivideRounded(
          value = eligibleSubtotalMinor,
          multiplier = discount.basisPoints.toLong(),
          divisor = BASIS_POINTS_DENOMINATOR,
          roundingMode = discount.roundingMode,
        ).coerceAtMost(eligibleSubtotalMinor)
      }
    }
  }

  /**
   * Computes taxable base solely from taxable lines and the discount actually allocated to those
   * taxable lines (eliminates the KJ-FIN-002 disjoint-subset and equal-sum shortcut defects).
   */
  private fun computeTaxableBase(
    taxableSubtotalMinor: Long,
    taxableLinesDiscountMinor: Long,
    applyAfterDiscount: Boolean,
  ): Long {
    if (!applyAfterDiscount || taxableLinesDiscountMinor == 0L || taxableSubtotalMinor == 0L) {
      return taxableSubtotalMinor
    }
    return safeSubtract(taxableSubtotalMinor, taxableLinesDiscountMinor.coerceIn(0L, taxableSubtotalMinor))
  }

  fun safeAdd(a: Long, b: Long): Long {
    val result = a + b
    // Standard two's-complement overflow check compatible with API 24+
    if (((a xor result) and (b xor result)) < 0L) {
      throw ArithmeticException("Long addition overflow")
    }
    return result
  }

  fun safeSubtract(a: Long, b: Long): Long {
    val result = a - b
    if (((a xor b) and (a xor result)) < 0L) {
      throw ArithmeticException("Long subtraction overflow")
    }
    return result
  }

  fun safeMultiply(a: Long, b: Long): Long {
    if (a == 0L || b == 0L) return 0L
    val result = a * b
    if (result / a != b) {
      throw ArithmeticException("Long multiplication overflow")
    }
    return result
  }

  /**
   * Computes `(value * multiplier) / divisor` using exact [BigInteger] intermediate arithmetic
   * so large amounts never overflow silently, then converts strictly back to [Long].
   */
  fun multiplyDivideRounded(
    value: Long,
    multiplier: Long,
    divisor: Long,
    roundingMode: FinancialRoundingMode,
  ): Long {
    require(divisor > 0L) { "Divisor must be strictly positive" }
    val num = BigInteger.valueOf(value).multiply(BigInteger.valueOf(multiplier))
    val den = BigInteger.valueOf(divisor)
    val divRem = num.divideAndRemainder(den)
    var quotient = divRem[0]
    val remainder = divRem[1]

    if (remainder != BigInteger.ZERO) {
      val isNegative = num.signum() < 0
      val absRemTimesTwo = remainder.abs().shiftLeft(1)
      val cmp = absRemTimesTwo.compareTo(den)
      val increment = when (roundingMode) {
        FinancialRoundingMode.DOWN -> false
        FinancialRoundingMode.UP -> true
        FinancialRoundingMode.HALF_UP -> cmp >= 0
        FinancialRoundingMode.HALF_DOWN -> cmp > 0
        FinancialRoundingMode.HALF_EVEN -> when {
          cmp > 0 -> true
          cmp < 0 -> false
          else -> quotient.abs().testBit(0)
        }
      }
      if (increment) {
        quotient = if (isNegative) quotient.subtract(BigInteger.ONE) else quotient.add(BigInteger.ONE)
      }
    }

    if (quotient.compareTo(BIG_LONG_MAX) > 0 || quotient.compareTo(BIG_LONG_MIN) < 0) {
      throw ArithmeticException("Result exceeds Long range")
    }
    return quotient.toLong()
  }

  private val BIG_LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE)
  private val BIG_LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE)

  private class FinancialException(
    val error: FinancialError,
    message: String,
  ) : RuntimeException(message)
}
