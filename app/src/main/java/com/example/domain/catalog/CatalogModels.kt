package com.example.domain.catalog

import java.text.NumberFormat
import java.util.Locale

/**
 * Integer minor-unit currency helper (1 ETB = 100 minor units).
 * Financial values strictly avoid Float / Double arithmetic.
 */
object MoneyFormatter {
  const val MINOR_UNITS_PER_MAJOR: Long = 100L
  const val DEFAULT_CURRENCY_CODE: String = "ETB"

  fun formatMinorUnits(
    amountMinor: Long,
    locale: Locale = Locale.US,
  ): String {
    val safeNegative = amountMinor < 0L
    val absMinor = if (safeNegative) {
      if (amountMinor == Long.MIN_VALUE) Long.MAX_VALUE else -amountMinor
    } else {
      amountMinor
    }
    val major = absMinor / MINOR_UNITS_PER_MAJOR
    val minor = absMinor % MINOR_UNITS_PER_MAJOR
    val groupedMajor = NumberFormat.getIntegerInstance(locale).apply {
      isGroupingUsed = true
    }.format(major)
    val sign = if (safeNegative) "-" else ""
    return if (minor == 0L) {
      "$sign$groupedMajor"
    } else {
      val paddedMinor = minor.toString().padStart(2, '0')
      "$sign$groupedMajor.$paddedMinor"
    }
  }

  fun majorToMinor(major: Long): Long = major * MINOR_UNITS_PER_MAJOR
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
 * Business-scoped product item displayed in the Sales grid and lightweight detail preview.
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
) {
  val formattedPrice: String
    get() = MoneyFormatter.formatMinorUnits(unitPriceMinor)

  val isOutOfStock: Boolean
    get() = trackStock && stockQuantity != null && stockQuantity <= 0

  val canAddToCart: Boolean
    get() = isActive && isAvailable && !isOutOfStock
}

/**
 * Honest summary snapshot backed strictly by locally persisted completed sales for the active business.
 * Defaults to 0 ETB / 0 sales when no local sales have been recorded yet.
 */
data class SalesSummarySnapshot(
  val totalAmountMinor: Long = 0L,
  val transactionCount: Int = 0,
  val currencyCode: String = MoneyFormatter.DEFAULT_CURRENCY_CODE,
) {
  val formattedTotal: String
    get() = MoneyFormatter.formatMinorUnits(totalAmountMinor)
}

/**
 * Honest Owner catalog sync state contract. Remains disconnected until Batch 7 defines API contracts.
 */
enum class CatalogSyncStatus {
  LOCAL_ONLY,
  OWNER_DISCONNECTED,
  SYNCED,
}
