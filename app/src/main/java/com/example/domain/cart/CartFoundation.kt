package com.example.domain.cart

import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import kotlinx.coroutines.flow.StateFlow

/**
 * Minimal Batch 3 cart item draft kept as a clean interface boundary for the full Batch 4 cart engine.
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
 * Clean cart integration contract consumed by Batch 3 Sales and extended in Batch 4 Cart.
 */
interface CartRepository {
  val items: StateFlow<List<CartItemDraft>>
  val totalItemCount: StateFlow<Int>

  fun addProduct(product: CatalogProduct, activeBusinessId: String): CartAddResult
  fun clear()
}
