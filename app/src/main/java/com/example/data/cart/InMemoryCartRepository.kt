package com.example.data.cart

import com.example.domain.cart.CartAddResult
import com.example.domain.cart.CartItemDraft
import com.example.domain.cart.CartRepository
import com.example.domain.catalog.CatalogProduct
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Minimal thread-safe cart foundation for Batch 3.
 * Supports adding available products, incrementing duplicate item quantity, blocking unavailable
 * products, and enforcing business isolation. Batch 4 will extend this into the full cart engine.
 */
class InMemoryCartRepository : CartRepository {
  private val lock = Any()
  private val _items = MutableStateFlow<List<CartItemDraft>>(emptyList())
  override val items: StateFlow<List<CartItemDraft>> = _items.asStateFlow()

  private val _totalItemCount = MutableStateFlow(0)
  override val totalItemCount: StateFlow<Int> = _totalItemCount.asStateFlow()

  override fun addProduct(product: CatalogProduct, activeBusinessId: String): CartAddResult {
    if (activeBusinessId.isBlank() || product.businessId != activeBusinessId) {
      return CartAddResult.BusinessMismatch
    }
    if (!product.canAddToCart) {
      return CartAddResult.Unavailable(product.name)
    }

    synchronized(lock) {
      val current = _items.value.toMutableList()
      val existingIndex = current.indexOfFirst {
        it.productId == product.id && it.businessId == activeBusinessId
      }
      val newQuantity = if (existingIndex >= 0) {
        val existing = current[existingIndex]
        val nextQty = existing.quantity + 1
        current[existingIndex] = existing.copy(quantity = nextQty)
        nextQty
      } else {
        current.add(
          CartItemDraft(
            productId = product.id,
            businessId = product.businessId,
            name = product.name,
            categoryName = product.categoryName,
            unitPriceMinor = product.unitPriceMinor,
            currencyCode = product.currencyCode,
            quantity = 1,
            imageResName = product.imageResName,
          ),
        )
        1
      }
      val nextTotal = current.sumOf { it.quantity }
      _items.value = current.toList()
      _totalItemCount.value = nextTotal
      return CartAddResult.Added(
        productName = product.name,
        newQuantity = newQuantity,
        totalItemCount = nextTotal,
      )
    }
  }

  override fun clear() {
    synchronized(lock) {
      _items.value = emptyList()
      _totalItemCount.value = 0
    }
  }
}
