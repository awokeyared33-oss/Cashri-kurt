package com.example.domain.cart

import com.example.domain.catalog.MoneyFormatter
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialLineInput
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import java.security.MessageDigest

/**
 * Tracks differences between the price captured when a product was added to the cart
 * and the latest catalog price observed during refresh/sync.
 */
enum class PriceChangeStatus {
  UNCHANGED,
  INCREASED,
  DECREASED,
  PRODUCT_REMOVED,
}

/**
 * Rich, immutable domain representation of one active cashier cart line.
 * Two lines with the same product but different [selectedOptions] have distinct [lineId]s
 * and are never incorrectly merged.
 */
data class CartLineItem(
  val lineId: String,
  val cartId: String,
  val businessId: String,
  val productId: String,
  val productName: String,
  val categoryName: String,
  val currencyCode: String,
  val imageResName: String? = null,
  val selectedOptions: List<SelectedProductOption> = emptyList(),
  val configurationKey: String = SelectedProductOption.canonicalKey(selectedOptions),
  val capturedBasePriceMinor: Long,
  val capturedOptionsDeltaMinor: Long = 0L,
  val currentCatalogPriceMinor: Long? = null,
  val quantity: Int,
  val isAvailableInCatalog: Boolean = true,
  val trackStock: Boolean = false,
  val stockQuantity: Int? = null,
  val isTaxable: Boolean = true,
  val createdAtEpochMs: Long = 0L,
  val updatedAtEpochMs: Long = 0L,
  val isWeightBased: Boolean = false,
  val weightGrams: Long? = null,
  val weightLabel: String? = null,
) {
  val capturedUnitPriceMinor: Long
    get() = runCatching {
      FinancialEngine.safeAdd(capturedBasePriceMinor, capturedOptionsDeltaMinor)
    }.getOrDefault(Long.MAX_VALUE)

  val configurationSummary: String
    get() = SelectedProductOption.summary(selectedOptions)

  val lineTotalMinor: Long
    get() = if (isWeightBased && weightGrams != null && weightGrams > 0L) {
      FinancialEngine.calculateWeightedLineSubtotal(capturedUnitPriceMinor, quantity, weightGrams)
        .getOrDefault(0L)
    } else {
      FinancialEngine.calculateLineSubtotal(capturedUnitPriceMinor, quantity)
        .getOrDefault(0L)
    }

  val formattedUnitPrice: String
    get() = MoneyFormatter.formatMinorUnits(capturedUnitPriceMinor)

  val formattedLineTotal: String
    get() = MoneyFormatter.formatMinorUnits(lineTotalMinor)

  val formattedCurrentCatalogPrice: String?
    get() = currentCatalogPriceMinor?.let { MoneyFormatter.formatMinorUnits(it) }

  val priceChangeStatus: PriceChangeStatus
    get() = when {
      currentCatalogPriceMinor == null -> PriceChangeStatus.UNCHANGED
      currentCatalogPriceMinor > capturedBasePriceMinor -> PriceChangeStatus.INCREASED
      currentCatalogPriceMinor < capturedBasePriceMinor -> PriceChangeStatus.DECREASED
      else -> PriceChangeStatus.UNCHANGED
    }

  val hasPriceChange: Boolean
    get() = priceChangeStatus == PriceChangeStatus.INCREASED ||
      priceChangeStatus == PriceChangeStatus.DECREASED

  val isStockExceeded: Boolean
    get() = trackStock && stockQuantity != null && quantity > stockQuantity

  val isOutOfStock: Boolean
    get() = trackStock && stockQuantity != null && stockQuantity <= 0

  val isOrderable: Boolean
    get() = isAvailableInCatalog && !isOutOfStock && !isStockExceeded && capturedUnitPriceMinor >= 0L

  fun toFinancialLineInput(): FinancialLineInput = FinancialLineInput(
    lineId = lineId,
    unitPriceMinor = capturedUnitPriceMinor,
    quantity = quantity,
    currencyCode = currencyCode,
    isTaxable = isTaxable,
    isWeightBased = isWeightBased,
    weightGrams = weightGrams,
  )

  fun toDraft(): CartItemDraft = CartItemDraft(
    productId = productId,
    businessId = businessId,
    name = productName,
    categoryName = categoryName,
    unitPriceMinor = capturedUnitPriceMinor,
    currencyCode = currencyCode,
    quantity = quantity,
    imageResName = imageResName,
    lineId = lineId,
    configurationSummary = configurationSummary,
  )

  companion object {
    /**
     * Deterministic, collision-resistant cart line ID scoped to business + product + sorted modifiers.
     */
    fun computeLineId(
      businessId: String,
      productId: String,
      configurationKey: String,
    ): String {
      val raw = "$businessId::$productId::$configurationKey"
      val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
      return digest.take(12).joinToString("") { byte -> "%02x".format(byte) }
    }
  }
}

/**
 * Typed outcome for Batch 4 cart mutation operations.
 */
sealed class CartMutationResult {
  data class Success(
    val lineId: String? = null,
    val newQuantity: Int = 0,
    val totalItemCount: Int = 0,
  ) : CartMutationResult()

  data class Unavailable(val productName: String) : CartMutationResult()
  data class InsufficientStock(val productName: String, val available: Int) : CartMutationResult()
  data class InvalidQuantity(val message: String) : CartMutationResult()
  data class NegativePrice(val message: String) : CartMutationResult()
  data class InvalidConfiguration(val message: String) : CartMutationResult()
  data object Overflow : CartMutationResult()
  data class CartFull(val maxLines: Int = 200) : CartMutationResult()
  data object BusinessMismatch : CartMutationResult()
  data object LineNotFound : CartMutationResult()
  data class PersistenceError(val message: String) : CartMutationResult()
}

/**
 * Full reactive snapshot of the active business cart and its calculated financial breakdown.
 */
data class CartSnapshot(
  val businessId: String = "",
  val cartId: String = "",
  val items: List<CartLineItem> = emptyList(),
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  val taxConfiguration: TaxConfiguration = TaxConfiguration.Unconfigured,
  val activeDiscount: DiscountSpec = DiscountSpec.None,
  val isRestoring: Boolean = false,
  val persistenceError: String? = null,
  val roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
  val currencySymbol: String = currencyConfig.code,
) {
  val totalItemCount: Int
    get() = items.fold(0L) { acc, item -> acc + item.quantity }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

  val financialResult: FinancialCalculationResult
    get() = FinancialEngine.calculateOrder(
      lines = items.map { it.toFinancialLineInput() },
      currencyConfig = currencyConfig,
      discount = activeDiscount,
      taxConfiguration = taxConfiguration,
      defaultRoundingMode = roundingMode,
    )

  val hasUnavailableItems: Boolean
    get() = items.any { !it.isAvailableInCatalog || it.isOutOfStock }

  val hasStockIssues: Boolean
    get() = items.any { it.isStockExceeded }

  val hasPriceChanges: Boolean
    get() = items.any { it.hasPriceChange }

  val isFinancialConfigComplete: Boolean
    get() = taxConfiguration !is TaxConfiguration.Unconfigured

  val canProceedToCheckout: Boolean
    get() = items.isNotEmpty() &&
      persistenceError == null &&
      !hasUnavailableItems &&
      !hasStockIssues &&
      financialResult is FinancialCalculationResult.Success &&
      isFinancialConfigComplete
}
