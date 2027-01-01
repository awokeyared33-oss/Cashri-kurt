package com.example.domain.finance

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Authoritative tax policy supplied by Kurt & Jambo Owner catalog sync.
 * Explicitly distinguishes [UNCONFIGURED] from [ZERO_TAX] (0%) and [CONFIGURED] (explicit rate/mode).
 */
enum class TaxPolicy {
  UNCONFIGURED,
  ZERO_TAX,
  CONFIGURED,
  ;

  companion object {
    fun fromWireOrNull(raw: String?): TaxPolicy? {
      val normalized = raw?.trim()?.uppercase(Locale.US).orEmpty()
      if (normalized.isEmpty()) return null
      return entries.firstOrNull { it.name == normalized }
    }
  }
}

/**
 * Authoritative business-scoped financial configuration received from Kurt & Jambo Owner.
 *
 * Persisted encrypted on-device so cashiers never manually configure tax or rounding rules and
 * offline sales remain valid across app restarts. Fails closed ([TaxConfiguration.Unconfigured])
 * whenever [financialConfigComplete] is false or any required policy field is missing/invalid.
 */
data class AuthoritativeFinancialConfig(
  val businessId: String,
  val currencyCode: String,
  val currencySymbol: String,
  val currencyFractionDigits: Int,
  val taxPolicy: TaxPolicy,
  val discountPolicy: String? = null,
  val roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
  val taxMode: TaxMode? = null,
  val taxRateBasisPoints: Int? = null,
  val taxCalculationMode: String? = null,
  val financialConfigComplete: Boolean = false,
  val updatedAtEpochMs: Long = 0L,
) {
  val currencyConfig: CurrencyConfig
    get() = CurrencyConfig(
      code = currencyCode.trim().ifBlank { CurrencyConfig.ETB.code },
      fractionDigits = currencyFractionDigits.coerceIn(0, CurrencyConfig.MAX_FRACTION_DIGITS),
    )

  /**
   * Resolves to [TaxConfiguration] ONLY when [financialConfigComplete] is true and every required
   * field for [taxPolicy] is present and valid. Never invents tax rates or bypasses validation.
   */
  fun toTaxConfiguration(): TaxConfiguration {
    if (!financialConfigComplete) return TaxConfiguration.Unconfigured
    if (currencyCode.isBlank()) return TaxConfiguration.Unconfigured
    if (currencyFractionDigits !in 0..CurrencyConfig.MAX_FRACTION_DIGITS) {
      return TaxConfiguration.Unconfigured
    }
    return when (taxPolicy) {
      TaxPolicy.UNCONFIGURED -> TaxConfiguration.Unconfigured

      TaxPolicy.ZERO_TAX -> {
        val bps = taxRateBasisPoints
        if (bps != null && bps != 0) {
          TaxConfiguration.Unconfigured
        } else {
          TaxConfiguration.ZeroTax
        }
      }

      TaxPolicy.CONFIGURED -> {
        val bps = taxRateBasisPoints ?: return TaxConfiguration.Unconfigured
        if (bps !in 0..FinancialEngine.BASIS_POINTS_DENOMINATOR.toInt()) {
          return TaxConfiguration.Unconfigured
        }
        val resolvedMode = taxMode ?: return TaxConfiguration.Unconfigured
        val applyAfterDiscount = parseApplyAfterDiscountOrNull(
          taxCalculationMode = taxCalculationMode,
          taxMode = resolvedMode,
        ) ?: return TaxConfiguration.Unconfigured
        TaxConfiguration.Configured(
          rateBasisPoints = bps,
          mode = resolvedMode,
          applyAfterDiscount = applyAfterDiscount,
          roundingMode = roundingMode,
          label = "Tax",
        )
      }
    }
  }

  val isCompleteForCheckout: Boolean
    get() = financialConfigComplete && toTaxConfiguration() !is TaxConfiguration.Unconfigured

  companion object {
    fun parseRoundingModeOrNull(raw: String?): FinancialRoundingMode? {
      val normalized = raw?.trim()?.uppercase(Locale.US).orEmpty()
      if (normalized.isEmpty()) return null
      return FinancialRoundingMode.entries.firstOrNull { it.name == normalized }
    }

    fun parseTaxModeOrNull(raw: String?): TaxMode? {
      val normalized = raw?.trim()?.uppercase(Locale.US).orEmpty()
      if (normalized.isEmpty()) return null
      return when (normalized) {
        "EXCLUSIVE", "TAX_EXCLUSIVE", "ADD_ON", "EXCL" -> TaxMode.EXCLUSIVE
        "INCLUSIVE", "TAX_INCLUSIVE", "INCLUDED", "INCL" -> TaxMode.INCLUSIVE
        else -> null
      }
    }

    /**
     * Converts Owner's explicit decimal `taxRate` (0.0..1.0) to integer basis points (0..10_000)
     * using exact [BigDecimal] arithmetic (HALF_UP). Returns null if invalid or out of range.
     */
    fun taxRateDoubleToBasisPointsOrNull(taxRate: Double): Int? {
      if (!taxRate.isFinite() || taxRate < 0.0 || taxRate > 1.0) return null
      return try {
        val bps = BigDecimal.valueOf(taxRate)
          .multiply(BigDecimal.valueOf(FinancialEngine.BASIS_POINTS_DENOMINATOR))
          .setScale(0, RoundingMode.HALF_UP)
          .intValueExact()
        bps.takeIf { it in 0..FinancialEngine.BASIS_POINTS_DENOMINATOR.toInt() }
      } catch (_: ArithmeticException) {
        null
      }
    }

    /**
     * Maps Owner's `taxCalculationMode` wire value to `applyAfterDiscount`.
     * Fails closed (returns null) if it contradicts [taxMode] or is genuinely unrecognized.
     */
    fun parseApplyAfterDiscountOrNull(
      taxCalculationMode: String?,
      taxMode: TaxMode,
    ): Boolean? {
      val normalized = taxCalculationMode?.trim()?.uppercase(Locale.US).orEmpty()
      return when (normalized) {
        "",
        "AFTER_DISCOUNT",
        "POST_DISCOUNT",
        "NET_OF_DISCOUNT",
        "TAX_AFTER_DISCOUNT",
        "STANDARD",
        "ORDER_LEVEL",
        "ORDER_SUBTOTAL",
        "SUBTOTAL",
        "LINE_ITEM",
        "ITEM_LEVEL",
        -> true
        "BEFORE_DISCOUNT",
        "PRE_DISCOUNT",
        "GROSS",
        "TAX_BEFORE_DISCOUNT",
        -> false
        "EXCLUSIVE", "TAX_EXCLUSIVE" -> if (taxMode == TaxMode.EXCLUSIVE) true else null
        "INCLUSIVE", "TAX_INCLUSIVE" -> if (taxMode == TaxMode.INCLUSIVE) true else null
        else -> null
      }
    }

    /**
     * Builds a validated [AuthoritativeFinancialConfig] from Owner catalog wire fields.
     *
     * Rules:
     * - Never invents tax rates or forces `financialConfigComplete = true` when omitted/false.
     * - Returns `null` for legacy payloads that omit BOTH `taxPolicy` and `financialConfigComplete`
     *   (preserving fail-closed behavior until Owner sends explicit financial configuration).
     * - Validates `taxPolicy`, `roundingMode`, `currencyFractionDigits`, `taxMode`,
     *   `taxRateBasisPoints`, `taxCalculationMode`, and consistency with `taxRate`.
     * - For `ZERO_TAX`, requires zero tax rate (rejects contradicting non-zero `taxRate` / bps).
     * - For `CONFIGURED`, prefers exact integer `taxRateBasisPoints`; validates it matches `taxRate`
     *   within 1 bps when both are supplied; derives bps from Owner's explicit `taxRate` only when
     *   `taxRateBasisPoints` is omitted.
     */
    fun fromCatalogWireOrNull(
      businessId: String,
      currencyCode: String,
      currencySymbol: String,
      currencyFractionDigits: Int?,
      taxPolicyRaw: String?,
      discountPolicyRaw: String?,
      roundingModeRaw: String?,
      taxModeRaw: String?,
      taxRateBasisPoints: Int?,
      taxCalculationModeRaw: String?,
      financialConfigCompleteRaw: Boolean?,
      legacyTaxRate: Double,
      updatedAtEpochMs: Long,
    ): AuthoritativeFinancialConfig? {
      val cleanBiz = businessId.trim()
      if (cleanBiz.isEmpty()) return null

      // Legacy Owner catalog payload with no new financial configuration fields at all.
      val hasNewConfigFields = taxPolicyRaw != null ||
        financialConfigCompleteRaw != null ||
        roundingModeRaw != null ||
        currencyFractionDigits != null ||
        taxModeRaw != null ||
        taxRateBasisPoints != null ||
        taxCalculationModeRaw != null ||
        discountPolicyRaw != null
      if (!hasNewConfigFields) return null

      val cleanCurrencyCode = currencyCode.trim().ifBlank { return null }
      val cleanCurrencySymbol = currencySymbol.trim().ifBlank { cleanCurrencyCode }
      val cleanDiscountPolicy = discountPolicyRaw?.trim()?.takeIf { it.isNotEmpty() }
      val cleanCalcMode = taxCalculationModeRaw?.trim()?.takeIf { it.isNotEmpty() }

      val parsedRounding = if (roundingModeRaw.isNullOrBlank()) {
        FinancialRoundingMode.HALF_UP
      } else {
        parseRoundingModeOrNull(roundingModeRaw) ?: return incompleteConfig(
          businessId = cleanBiz,
          currencyCode = cleanCurrencyCode,
          currencySymbol = cleanCurrencySymbol,
          currencyFractionDigits = currencyFractionDigits?.takeIf { it in 0..CurrencyConfig.MAX_FRACTION_DIGITS } ?: 2,
          discountPolicy = cleanDiscountPolicy,
          updatedAtEpochMs = updatedAtEpochMs,
        )
      }

      val resolvedFractionDigits = when (currencyFractionDigits) {
        null -> 2
        in 0..CurrencyConfig.MAX_FRACTION_DIGITS -> currencyFractionDigits
        else -> return incompleteConfig(
          businessId = cleanBiz,
          currencyCode = cleanCurrencyCode,
          currencySymbol = cleanCurrencySymbol,
          currencyFractionDigits = 2,
          discountPolicy = cleanDiscountPolicy,
          updatedAtEpochMs = updatedAtEpochMs,
        )
      }

      // If Owner explicitly says configuration is incomplete, persist that fail-closed state.
      if (financialConfigCompleteRaw == false) {
        return AuthoritativeFinancialConfig(
          businessId = cleanBiz,
          currencyCode = cleanCurrencyCode,
          currencySymbol = cleanCurrencySymbol,
          currencyFractionDigits = resolvedFractionDigits,
          taxPolicy = TaxPolicy.fromWireOrNull(taxPolicyRaw) ?: TaxPolicy.UNCONFIGURED,
          discountPolicy = cleanDiscountPolicy,
          roundingMode = parsedRounding,
          taxMode = parseTaxModeOrNull(taxModeRaw),
          taxRateBasisPoints = taxRateBasisPoints,
          taxCalculationMode = cleanCalcMode,
          financialConfigComplete = false,
          updatedAtEpochMs = updatedAtEpochMs,
        )
      }

      val parsedPolicy = TaxPolicy.fromWireOrNull(taxPolicyRaw) ?: return incompleteConfig(
        businessId = cleanBiz,
        currencyCode = cleanCurrencyCode,
        currencySymbol = cleanCurrencySymbol,
        currencyFractionDigits = resolvedFractionDigits,
        discountPolicy = cleanDiscountPolicy,
        updatedAtEpochMs = updatedAtEpochMs,
      )

      val legacyRateBps = taxRateDoubleToBasisPointsOrNull(legacyTaxRate)

      return when (parsedPolicy) {
        TaxPolicy.UNCONFIGURED -> incompleteConfig(
          businessId = cleanBiz,
          currencyCode = cleanCurrencyCode,
          currencySymbol = cleanCurrencySymbol,
          currencyFractionDigits = resolvedFractionDigits,
          discountPolicy = cleanDiscountPolicy,
          updatedAtEpochMs = updatedAtEpochMs,
        )

        TaxPolicy.ZERO_TAX -> {
          val contradictingBps = taxRateBasisPoints != null && taxRateBasisPoints != 0
          val contradictingLegacyRate = legacyRateBps != null && legacyRateBps != 0
          if (contradictingBps || contradictingLegacyRate) {
            return incompleteConfig(
              businessId = cleanBiz,
              currencyCode = cleanCurrencyCode,
              currencySymbol = cleanCurrencySymbol,
              currencyFractionDigits = resolvedFractionDigits,
              discountPolicy = cleanDiscountPolicy,
              updatedAtEpochMs = updatedAtEpochMs,
            )
          }
          // When Owner explicitly marks financialConfigComplete=true (or sends ZERO_TAX with
          // omitted flag and 0 rate), honor ZERO_TAX without inventing a rate.
          val isComplete = financialConfigCompleteRaw == true
          AuthoritativeFinancialConfig(
            businessId = cleanBiz,
            currencyCode = cleanCurrencyCode,
            currencySymbol = cleanCurrencySymbol,
            currencyFractionDigits = resolvedFractionDigits,
            taxPolicy = TaxPolicy.ZERO_TAX,
            discountPolicy = cleanDiscountPolicy,
            roundingMode = parsedRounding,
            taxMode = null,
            taxRateBasisPoints = 0,
            taxCalculationMode = cleanCalcMode,
            financialConfigComplete = isComplete,
            updatedAtEpochMs = updatedAtEpochMs,
          )
        }

        TaxPolicy.CONFIGURED -> {
          val resolvedBps = when {
            taxRateBasisPoints != null -> {
              if (taxRateBasisPoints !in 0..FinancialEngine.BASIS_POINTS_DENOMINATOR.toInt()) {
                return incompleteConfig(
                  businessId = cleanBiz,
                  currencyCode = cleanCurrencyCode,
                  currencySymbol = cleanCurrencySymbol,
                  currencyFractionDigits = resolvedFractionDigits,
                  discountPolicy = cleanDiscountPolicy,
                  updatedAtEpochMs = updatedAtEpochMs,
                )
              }
              // Cross-check against legacyTaxRate when both are supplied (allow 1 bps rounding tolerance).
              if (legacyRateBps != null && kotlin.math.abs(legacyRateBps - taxRateBasisPoints) > 1 && legacyRateBps != 0) {
                return incompleteConfig(
                  businessId = cleanBiz,
                  currencyCode = cleanCurrencyCode,
                  currencySymbol = cleanCurrencySymbol,
                  currencyFractionDigits = resolvedFractionDigits,
                  discountPolicy = cleanDiscountPolicy,
                  updatedAtEpochMs = updatedAtEpochMs,
                )
              }
              taxRateBasisPoints
            }
            legacyRateBps != null && legacyRateBps > 0 -> legacyRateBps
            else -> return incompleteConfig(
              businessId = cleanBiz,
              currencyCode = cleanCurrencyCode,
              currencySymbol = cleanCurrencySymbol,
              currencyFractionDigits = resolvedFractionDigits,
              discountPolicy = cleanDiscountPolicy,
              updatedAtEpochMs = updatedAtEpochMs,
            )
          }

          val resolvedTaxMode = parseTaxModeOrNull(taxModeRaw) ?: return incompleteConfig(
            businessId = cleanBiz,
            currencyCode = cleanCurrencyCode,
            currencySymbol = cleanCurrencySymbol,
            currencyFractionDigits = resolvedFractionDigits,
            discountPolicy = cleanDiscountPolicy,
            updatedAtEpochMs = updatedAtEpochMs,
          )

          if (parseApplyAfterDiscountOrNull(cleanCalcMode, resolvedTaxMode) == null) {
            return incompleteConfig(
              businessId = cleanBiz,
              currencyCode = cleanCurrencyCode,
              currencySymbol = cleanCurrencySymbol,
              currencyFractionDigits = resolvedFractionDigits,
              discountPolicy = cleanDiscountPolicy,
              updatedAtEpochMs = updatedAtEpochMs,
            )
          }

          val isComplete = financialConfigCompleteRaw == true
          AuthoritativeFinancialConfig(
            businessId = cleanBiz,
            currencyCode = cleanCurrencyCode,
            currencySymbol = cleanCurrencySymbol,
            currencyFractionDigits = resolvedFractionDigits,
            taxPolicy = TaxPolicy.CONFIGURED,
            discountPolicy = cleanDiscountPolicy,
            roundingMode = parsedRounding,
            taxMode = resolvedTaxMode,
            taxRateBasisPoints = resolvedBps,
            taxCalculationMode = cleanCalcMode,
            financialConfigComplete = isComplete,
            updatedAtEpochMs = updatedAtEpochMs,
          )
        }
      }
    }

    private fun incompleteConfig(
      businessId: String,
      currencyCode: String,
      currencySymbol: String,
      currencyFractionDigits: Int,
      discountPolicy: String?,
      updatedAtEpochMs: Long,
    ): AuthoritativeFinancialConfig = AuthoritativeFinancialConfig(
      businessId = businessId,
      currencyCode = currencyCode,
      currencySymbol = currencySymbol,
      currencyFractionDigits = currencyFractionDigits,
      taxPolicy = TaxPolicy.UNCONFIGURED,
      discountPolicy = discountPolicy,
      roundingMode = FinancialRoundingMode.HALF_UP,
      taxMode = null,
      taxRateBasisPoints = null,
      taxCalculationMode = null,
      financialConfigComplete = false,
      updatedAtEpochMs = updatedAtEpochMs,
    )
  }
}
