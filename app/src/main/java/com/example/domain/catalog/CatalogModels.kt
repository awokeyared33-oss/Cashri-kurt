package com.example.domain.catalog

import com.example.domain.finance.CurrencyConfig
import java.text.NumberFormat
import java.util.Locale

/**
 * Integer minor-unit currency helper (defaults to ETB where 1 ETB = 100 minor units).
 * Financial values strictly avoid Float / Double arithmetic.
 */
object MoneyFormatter {
  const val MINOR_UNITS_PER_MAJOR: Long = 100L
  const val DEFAULT_CURRENCY_CODE: String = "ETB"

  fun formatMinorUnits(
    amountMinor: Long,
    locale: Locale = Locale.US,
    currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  ): String {
    val safeNegative = amountMinor < 0L
    val absMinor = if (safeNegative) {
      if (amountMinor == Long.MIN_VALUE) Long.MAX_VALUE else -amountMinor
    } else {
      amountMinor
    }
    val divisor = currencyConfig.minorUnitsPerMajor
    val major = absMinor / divisor
    val minor = absMinor % divisor
    val groupedMajor = NumberFormat.getIntegerInstance(locale).apply {
      isGroupingUsed = true
    }.format(major)
    val sign = if (safeNegative) "-" else ""
    return if (currencyConfig.fractionDigits == 0 || minor == 0L) {
      "$sign$groupedMajor"
    } else {
      val paddedMinor = minor.toString().padStart(currencyConfig.fractionDigits, '0')
      "$sign$groupedMajor.$paddedMinor"
    }
  }

  fun majorToMinor(major: Long, currencyConfig: CurrencyConfig = CurrencyConfig.ETB): Long =
    major * currencyConfig.minorUnitsPerMajor
}

/**
 * Product variation / modifier option defined by an authoritative catalog source.
 * Do not invent options for products whose Owner catalog contract omits modifiers.
 */
data class ProductModifierOption(
  val id: String,
  val name: String,
  val priceDeltaMinor: Long = 0L,
  val isAvailable: Boolean = true,
)

/**
 * Product variation / modifier group (e.g., Size or Add-ons).
 */
data class ProductModifierGroup(
  val id: String,
  val name: String,
  val isRequired: Boolean = false,
  val allowMultiple: Boolean = false,
  val options: List<ProductModifierOption> = emptyList(),
)

/**
 * Captured selection of a supported product variation or modifier attached to a cart line.
 */
data class SelectedProductOption(
  val groupId: String,
  val groupName: String,
  val optionId: String,
  val optionName: String,
  val priceDeltaMinor: Long = 0L,
) {
  companion object {
    /**
     * Produces a canonical, order-independent configuration key so identical modifier sets merge
     * into the same cart line while differing configurations remain separate lines.
     */
    fun canonicalKey(options: List<SelectedProductOption>): String {
      if (options.isEmpty()) return ""
      return options
        .sortedWith(compareBy({ it.groupId }, { it.optionId }))
        .joinToString(separator = "|") { "${it.groupId}=${it.optionId}" }
    }

    fun summary(options: List<SelectedProductOption>): String {
      if (options.isEmpty()) return ""
      return options
        .sortedWith(compareBy({ it.groupName }, { it.optionName }))
        .joinToString(separator = " • ") { it.optionName }
    }
  }
}

/**
 * Distinguishes unknown stock from tracked stock and out-of-stock states honestly.
 */
sealed class ProductStockState {
  /** Authoritative stock tracking is disabled or stock quantity has not been provided. */
  data object Unknown : ProductStockState()

  /** Authoritative tracked stock is available with [quantity] units remaining. */
  data class Available(val quantity: Int) : ProductStockState()

  /** Authoritative tracked stock is exhausted (<= 0). */
  data object OutOfStock : ProductStockState()
}

/**
 * Business-scoped product category shown as horizontal filter chips on the Sales screen.
 */
data class CatalogCategory(
  val id: String,
  val businessId: String,
  val name: String,
  val sortOrder: Int,
  val isActive: Boolean,
)

/**
 * Business-scoped product item displayed in the Sales grid and Product Details screen.
 * [modifierGroups] defaults to empty because the current Owner catalog contract does not supply modifiers.
 */
data class CatalogProduct(
  val id: String,
  val businessId: String,
  val categoryId: String,
  val categoryName: String,
  val name: String,
  val code: String? = null,
  val barcode: String? = null,
  val description: String? = null,
  val unitPriceMinor: Long,
  val currencyCode: String = MoneyFormatter.DEFAULT_CURRENCY_CODE,
  val imageResName: String? = null,
  val imageLocalPath: String? = null,
  val isAvailable: Boolean = true,
  val isActive: Boolean = true,
  val trackStock: Boolean = false,
  val stockQuantity: Int? = null,
  val isTaxable: Boolean = true,
  val modifierGroups: List<ProductModifierGroup> = emptyList(),
  val updatedAtEpochMs: Long? = null,
  val costPriceMinor: Long? = null,
  val isWeightBased: Boolean = false,
  val unit: String = "PIECE",
) {
  val formattedPrice: String
    get() = MoneyFormatter.formatMinorUnits(unitPriceMinor)

  val stockState: ProductStockState
    get() = when {
      !trackStock || stockQuantity == null -> ProductStockState.Unknown
      stockQuantity <= 0 -> ProductStockState.OutOfStock
      else -> ProductStockState.Available(stockQuantity)
    }

  val isOutOfStock: Boolean
    get() = stockState is ProductStockState.OutOfStock

  val canAddToCart: Boolean
    get() = isActive && isAvailable && !isOutOfStock && unitPriceMinor >= 0L

  val maxOrderableQuantity: Int?
    get() = when (val state = stockState) {
      is ProductStockState.Available -> state.quantity
      ProductStockState.OutOfStock -> 0
      ProductStockState.Unknown -> null
    }
}

/**
 * Honest summary snapshot backed strictly by locally persisted completed sales for the active business.
 * Defaults to 0 ETB / 0 sales when no local sales have been recorded yet.
 */
data class SalesSummarySnapshot(
  val totalAmountMinor: Long = 0L,
  val transactionCount: Int = 0,
  val currencyCode: String = MoneyFormatter.DEFAULT_CURRENCY_CODE,
  val currencyFractionDigits: Int = 2,
  val hasMixedCurrencies: Boolean = false,
) {
  val formattedTotal: String
    get() = MoneyFormatter.formatMinorUnits(
      amountMinor = totalAmountMinor,
      currencyConfig = com.example.domain.finance.CurrencyConfig(
        code = currencyCode,
        fractionDigits = currencyFractionDigits,
      ),
    )
}

/**
 * Honest Owner catalog sync state contract. Remains disconnected until Batch 7 defines API contracts.
 */
enum class CatalogSyncStatus {
  LOCAL_ONLY,
  OWNER_DISCONNECTED,
  SYNCED,
}
