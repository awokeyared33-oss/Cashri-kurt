package com.example.domain.cart

import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Compact cart item summary kept as a clean compatibility bridge between Sales and Cart.
 */
data class CartItemDraft(
  val productId: String,
  val businessId: String,
  val name: String,
  val categoryName: String,
  val unitPriceMinor: Long,
  val currencyCode: String,
  val quantity: Int,
  val imageResName: String? = null,
  val lineId: String = productId,
  val configurationSummary: String = "",
) {
  val formattedUnitPrice: String
    get() = MoneyFormatter.formatMinorUnits(unitPriceMinor)
}

/**
 * Explicit outcome returned when attempting to add a product from the Sales screen.
 */
sealed class CartAddResult {
  data class Added(
    val productName: String,
    val newQuantity: Int,
    val totalItemCount: Int,
  ) : CartAddResult()

  data class Unavailable(val productName: String) : CartAddResult()
  data object BusinessMismatch : CartAddResult()
}

/**
 * Cart repository contract shared by Batch 3 Sales and Batch 4 Product Details / Cart.
 */
interface CartRepository {
  val items: StateFlow<List<CartItemDraft>>
  val totalItemCount: StateFlow<Int>

  /** Full Batch 4 reactive cart snapshot (defaults to empty for lightweight legacy stubs). */
  val snapshot: StateFlow<CartSnapshot>
    get() = MutableStateFlow(CartSnapshot())

  fun addProduct(product: CatalogProduct, activeBusinessId: String): CartAddResult
  fun clear()

  suspend fun bindBusiness(businessId: String) = Unit

  suspend fun addConfiguredProduct(
    product: CatalogProduct,
    activeBusinessId: String,
    quantity: Int = 1,
    selectedOptions: List<SelectedProductOption> = emptyList(),
  ): CartMutationResult {
    if (quantity <= 0) return CartMutationResult.InvalidQuantity("Quantity must be at least 1.")
    var last: CartAddResult = CartAddResult.BusinessMismatch
    repeat(quantity) {
      last = addProduct(product, activeBusinessId)
      if (last !is CartAddResult.Added) {
        return when (last) {
          is CartAddResult.Unavailable -> CartMutationResult.Unavailable(product.name)
          CartAddResult.BusinessMismatch -> CartMutationResult.BusinessMismatch
          is CartAddResult.Added -> error("unreachable")
        }
      }
    }
    val added = last as CartAddResult.Added
    return CartMutationResult.Success(
      lineId = product.id,
      newQuantity = added.newQuantity,
      totalItemCount = added.totalItemCount,
    )
  }

  suspend fun setLineQuantity(lineId: String, quantity: Int): CartMutationResult =
    CartMutationResult.LineNotFound

  suspend fun increaseLineQuantity(lineId: String): CartMutationResult =
    CartMutationResult.LineNotFound

  suspend fun decreaseLineQuantity(lineId: String): CartMutationResult =
    CartMutationResult.LineNotFound

  suspend fun removeLine(lineId: String): CartMutationResult =
    CartMutationResult.LineNotFound

  suspend fun clearCartForBusiness(businessId: String): CartMutationResult {
    clear()
    return CartMutationResult.Success()
  }

  suspend fun acceptCatalogPriceUpdate(lineId: String): CartMutationResult =
    CartMutationResult.LineNotFound

  suspend fun reconcileWithCatalog(businessId: String, products: List<CatalogProduct>) = Unit

  suspend fun updateLineConfiguration(
    lineId: String,
    product: CatalogProduct,
    selectedOptions: List<SelectedProductOption>,
  ): CartMutationResult = CartMutationResult.LineNotFound

  suspend fun retryRestore() = Unit

  suspend fun refreshFromDatabase() = Unit

  suspend fun applyFinancialConfig(
    businessId: String,
    currencyConfig: CurrencyConfig,
    taxConfiguration: TaxConfiguration,
    roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
    currencySymbol: String = currencyConfig.code,
  ) = Unit
}
