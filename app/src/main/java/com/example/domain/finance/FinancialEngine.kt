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
)

/**
 * Complete deterministic order financial breakdown in integer minor units.
 *
 * Explicit calculation order:
 * 1. Validate currency config and every line (non-negative price, positive quantity, matching currency).
 * 2. Calculate each line subtotal (`unitPriceMinor * quantity`) with overflow-safe arithmetic.
 * 3. Sum cart [subtotalMinor], [discountEligibleSubtotalMinor], and [taxableSubtotalMinor].
 * 4. Validate and compute [discountAmountMinor] (reject negative, > eligible subtotal, invalid bps).
 * 5. Compute [afterDiscountMinor] = `subtotalMinor - discountAmountMinor`.
 * 6. Determine [taxableBaseMinor] according to [TaxConfiguration] (`applyAfterDiscount` & per-line taxability).
 * 7. Compute [taxAmountMinor] (`null` when [TaxConfiguration.Unconfigured], `0L` when [TaxConfiguration.ZeroTax]).
 * 8. Compute [grandTotalMinor] (`afterDiscountMinor + taxAmountMinor` for exclusive tax; `afterDiscountMinor` otherwise).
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

      val lineBreakdowns = ArrayList<FinancialLineBreakdown>(lines.size)
      var subtotalMinor = 0L
      var discountEligibleSubtotalMinor = 0L
      var taxableSubtotalMinor = 0L

      for (line in lines) {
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

        val lineSubtotal = safeMultiply(line.unitPriceMinor, line.quantity.toLong())
        subtotalMinor = safeAdd(subtotalMinor, lineSubtotal)
        if (line.discountEligible) {
          discountEligibleSubtotalMinor = safeAdd(discountEligibleSubtotalMinor, lineSubtotal)
        }
        if (line.isTaxable) {
          taxableSubtotalMinor = safeAdd(taxableSubtotalMinor, lineSubtotal)
        }

        lineBreakdowns.add(
          FinancialLineBreakdown(
            lineId = line.lineId,
            unitPriceMinor = line.unitPriceMinor,
            quantity = line.quantity,
            lineSubtotalMinor = lineSubtotal,
            isTaxable = line.isTaxable,
            discountEligible = line.discountEligible,
          ),
        )
      }

      val activeRoundingMode = when (taxConfiguration) {
        is TaxConfiguration.Configured -> taxConfiguration.roundingMode
        TaxConfiguration.ZeroTax, TaxConfiguration.Unconfigured -> when (discount) {
          is DiscountSpec.PercentageBps -> discount.roundingMode
          else -> defaultRoundingMode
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
            discountEligibleSubtotalMinor = discountEligibleSubtotalMinor,
            discountAmountMinor = discountAmountMinor,
            applyAfterDiscount = taxConfiguration.applyAfterDiscount,
            roundingMode = taxConfiguration.roundingMode,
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

  private fun computeTaxableBase(
    taxableSubtotalMinor: Long,
    discountEligibleSubtotalMinor: Long,
    discountAmountMinor: Long,
    applyAfterDiscount: Boolean,
    roundingMode: FinancialRoundingMode,
  ): Long {
    if (!applyAfterDiscount || discountAmountMinor == 0L || taxableSubtotalMinor == 0L) {
      return taxableSubtotalMinor
    }
    if (discountEligibleSubtotalMinor <= 0L) {
      return taxableSubtotalMinor
    }
    val allocatedDiscount = if (taxableSubtotalMinor == discountEligibleSubtotalMinor) {
      discountAmountMinor
    } else {
      multiplyDivideRounded(
        value = discountAmountMinor,
        multiplier = taxableSubtotalMinor,
        divisor = discountEligibleSubtotalMinor,
        roundingMode = roundingMode,
      ).coerceIn(0L, taxableSubtotalMinor)
    }
    return safeSubtract(taxableSubtotalMinor, allocatedDiscount)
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
