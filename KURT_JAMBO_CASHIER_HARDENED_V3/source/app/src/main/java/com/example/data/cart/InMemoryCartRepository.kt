package com.example.data.cart

import com.example.domain.cart.CartAddResult
import com.example.domain.cart.CartItemDraft
import com.example.domain.cart.CartLineItem
import com.example.domain.cart.CartMutationResult
import com.example.domain.cart.CartRepository
import com.example.domain.cart.CartSnapshot
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thread-safe in-memory cart repository used as a lightweight preview fallback and test double.
 * Production sessions in `MainActivity` use [RoomCartRepository] for process-restart recovery.
 */
class InMemoryCartRepository(
  private val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  private val taxConfiguration: TaxConfiguration = TaxConfiguration.Unconfigured,
) : CartRepository {
  private val lock = Any()
  private var activeBusinessId: String = ""
  private var activeCurrencyConfig: CurrencyConfig = currencyConfig
  private var activeTaxConfiguration: TaxConfiguration = taxConfiguration
  private var activeRoundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP
  private var activeCurrencySymbol: String = currencyConfig.code

  private val _snapshot = MutableStateFlow(
    CartSnapshot(
      currencyConfig = activeCurrencyConfig,
      taxConfiguration = activeTaxConfiguration,
      roundingMode = activeRoundingMode,
      currencySymbol = activeCurrencySymbol,
    ),
  )
  override val snapshot: StateFlow<CartSnapshot> = _snapshot.asStateFlow()

  private val _items = MutableStateFlow<List<CartItemDraft>>(emptyList())
  override val items: StateFlow<List<CartItemDraft>> = _items.asStateFlow()

  private val _totalItemCount = MutableStateFlow(0)
  override val totalItemCount: StateFlow<Int> = _totalItemCount.asStateFlow()

  override suspend fun applyFinancialConfig(
    businessId: String,
    currencyConfig: CurrencyConfig,
    taxConfiguration: TaxConfiguration,
    roundingMode: FinancialRoundingMode,
    currencySymbol: String,
  ) {
    synchronized(lock) {
      if (businessId.trim() != activeBusinessId) return
      activeCurrencyConfig = currencyConfig
      activeTaxConfiguration = taxConfiguration
      activeRoundingMode = roundingMode
      activeCurrencySymbol = currencySymbol.trim().ifBlank { currencyConfig.code }
      publish(
        _snapshot.value.copy(
          currencyConfig = activeCurrencyConfig,
          taxConfiguration = activeTaxConfiguration,
          roundingMode = activeRoundingMode,
          currencySymbol = activeCurrencySymbol,
        ),
      )
    }
  }

  override suspend fun bindBusiness(businessId: String) {
    synchronized(lock) {
      val trimmed = businessId.trim()
      if (activeBusinessId != trimmed) {
        activeBusinessId = trimmed
        publish(
          CartSnapshot(
            businessId = trimmed,
            cartId = if (trimmed.isNotBlank()) "mem_$trimmed" else "",
            items = emptyList(),
            currencyConfig = activeCurrencyConfig,
            taxConfiguration = activeTaxConfiguration,
            roundingMode = activeRoundingMode,
            currencySymbol = activeCurrencySymbol,
          ),
        )
      }
    }
  }

  override fun addProduct(product: CatalogProduct, activeBusinessId: String): CartAddResult {
    if (activeBusinessId.isBlank() || product.businessId != activeBusinessId) {
      return CartAddResult.BusinessMismatch
    }
    if (!product.canAddToCart) {
      return CartAddResult.Unavailable(product.name)
    }

    synchronized(lock) {
      if (this.activeBusinessId != activeBusinessId) {
        this.activeBusinessId = activeBusinessId
      }
      val lineId = CartLineItem.computeLineId(activeBusinessId, product.id, "")
      val current = _snapshot.value.items.toMutableList()
      val existingIndex = current.indexOfFirst { it.lineId == lineId }
      val newQuantity = if (existingIndex >= 0) {
        val existing = current[existingIndex]
        val nextQty = existing.quantity + 1
        if (nextQty > FinancialEngine.MAX_LINE_QUANTITY) {
          return CartAddResult.Unavailable(product.name)
        }
        if (product.trackStock && product.stockQuantity != null && nextQty > product.stockQuantity) {
          return CartAddResult.Unavailable(product.name)
        }
        current[existingIndex] = existing.copy(
          quantity = nextQty,
          currentCatalogPriceMinor = product.unitPriceMinor,
          updatedAtEpochMs = System.currentTimeMillis(),
        )
        nextQty
      } else {
        val now = System.currentTimeMillis()
        current.add(
          CartLineItem(
            lineId = lineId,
            cartId = "mem_$activeBusinessId",
            businessId = activeBusinessId,
            productId = product.id,
            productName = product.name,
            categoryName = product.categoryName,
            currencyCode = product.currencyCode,
            imageResName = product.imageResName,
            capturedBasePriceMinor = product.unitPriceMinor,
            currentCatalogPriceMinor = product.unitPriceMinor,
            quantity = 1,
            isAvailableInCatalog = product.isAvailable && product.isActive,
            trackStock = product.trackStock,
            stockQuantity = product.stockQuantity,
            isTaxable = product.isTaxable,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
          ),
        )
        1
      }
      val nextSnapshot = _snapshot.value.copy(
        businessId = activeBusinessId,
        cartId = "mem_$activeBusinessId",
        items = current.toList(),
      )
      publish(nextSnapshot)
      return CartAddResult.Added(
        productName = product.name,
        newQuantity = newQuantity,
        totalItemCount = nextSnapshot.totalItemCount,
      )
    }
  }

  override suspend fun addConfiguredProduct(
    product: CatalogProduct,
    activeBusinessId: String,
    quantity: Int,
    selectedOptions: List<SelectedProductOption>,
  ): CartMutationResult = synchronized(lock) {
    if (activeBusinessId.isBlank() || product.businessId != activeBusinessId) {
      return@synchronized CartMutationResult.BusinessMismatch
    }
    if (product.unitPriceMinor < 0L) {
      return@synchronized CartMutationResult.NegativePrice("Product price cannot be negative.")
    }
    if (!product.isAvailable || !product.isActive || product.isOutOfStock) {
      return@synchronized CartMutationResult.Unavailable(product.name)
    }
    if (quantity <= 0 || quantity > FinancialEngine.MAX_LINE_QUANTITY) {
      return@synchronized CartMutationResult.InvalidQuantity("Quantity must be between 1 and ${FinancialEngine.MAX_LINE_QUANTITY}.")
    }

    val delta = try {
      selectedOptions.fold(0L) { acc, opt -> FinancialEngine.safeAdd(acc, opt.priceDeltaMinor) }
    } catch (_: ArithmeticException) {
      return@synchronized CartMutationResult.Overflow
    }
    val key = SelectedProductOption.canonicalKey(selectedOptions)
    val lineId = CartLineItem.computeLineId(activeBusinessId, product.id, key)
    val current = _snapshot.value.items.toMutableList()
    val existingIndex = current.indexOfFirst { it.lineId == lineId }
    val nextQty = (if (existingIndex >= 0) current[existingIndex].quantity else 0) + quantity
    if (nextQty > FinancialEngine.MAX_LINE_QUANTITY) {
      return@synchronized CartMutationResult.InvalidQuantity("Maximum quantity per line is ${FinancialEngine.MAX_LINE_QUANTITY}.")
    }
    if (product.trackStock && product.stockQuantity != null && nextQty > product.stockQuantity) {
      return@synchronized CartMutationResult.InsufficientStock(product.name, product.stockQuantity)
    }
    val now = System.currentTimeMillis()
    if (existingIndex >= 0) {
      current[existingIndex] = current[existingIndex].copy(quantity = nextQty, updatedAtEpochMs = now)
    } else {
      current.add(
        CartLineItem(
          lineId = lineId,
          cartId = "mem_$activeBusinessId",
          businessId = activeBusinessId,
          productId = product.id,
          productName = product.name,
          categoryName = product.categoryName,
          currencyCode = product.currencyCode,
          imageResName = product.imageResName,
          selectedOptions = selectedOptions.sortedWith(compareBy({ it.groupId }, { it.optionId })),
          configurationKey = key,
          capturedBasePriceMinor = product.unitPriceMinor,
          capturedOptionsDeltaMinor = delta,
          currentCatalogPriceMinor = product.unitPriceMinor,
          quantity = nextQty,
          isAvailableInCatalog = product.isAvailable && product.isActive,
          trackStock = product.trackStock,
          stockQuantity = product.stockQuantity,
          isTaxable = product.isTaxable,
          createdAtEpochMs = now,
          updatedAtEpochMs = now,
        ),
      )
    }
    val nextSnapshot = _snapshot.value.copy(
      businessId = activeBusinessId,
      cartId = "mem_$activeBusinessId",
      items = current.toList(),
    )
    publish(nextSnapshot)
    CartMutationResult.Success(lineId, nextQty, nextSnapshot.totalItemCount)
  }

  override suspend fun setLineQuantity(lineId: String, quantity: Int): CartMutationResult =
    synchronized(lock) {
      if (quantity <= 0 || quantity > FinancialEngine.MAX_LINE_QUANTITY) {
        return@synchronized CartMutationResult.InvalidQuantity("Quantity must be between 1 and ${FinancialEngine.MAX_LINE_QUANTITY}.")
      }
      val current = _snapshot.value.items.toMutableList()
      val idx = current.indexOfFirst { it.lineId == lineId }
      if (idx < 0) return@synchronized CartMutationResult.LineNotFound
      val existing = current[idx]
      if (existing.trackStock && existing.stockQuantity != null && quantity > existing.stockQuantity) {
        return@synchronized CartMutationResult.InsufficientStock(existing.productName, existing.stockQuantity)
      }
      current[idx] = existing.copy(quantity = quantity, updatedAtEpochMs = System.currentTimeMillis())
      val nextSnapshot = _snapshot.value.copy(items = current.toList())
      publish(nextSnapshot)
      CartMutationResult.Success(lineId, quantity, nextSnapshot.totalItemCount)
    }

  override suspend fun increaseLineQuantity(lineId: String): CartMutationResult {
    val existing = _snapshot.value.items.firstOrNull { it.lineId == lineId }
      ?: return CartMutationResult.LineNotFound
    return setLineQuantity(lineId, existing.quantity + 1)
  }

  override suspend fun decreaseLineQuantity(lineId: String): CartMutationResult {
    val existing = _snapshot.value.items.firstOrNull { it.lineId == lineId }
      ?: return CartMutationResult.LineNotFound
    if (existing.quantity <= 1) {
      return CartMutationResult.InvalidQuantity("Quantity cannot become zero for an active cart line.")
    }
    return setLineQuantity(lineId, existing.quantity - 1)
  }

  override suspend fun removeLine(lineId: String): CartMutationResult = synchronized(lock) {
    val current = _snapshot.value.items.toMutableList()
    val idx = current.indexOfFirst { it.lineId == lineId }
    if (idx < 0) return@synchronized CartMutationResult.LineNotFound
    current.removeAt(idx)
    val nextSnapshot = _snapshot.value.copy(items = current.toList())
    publish(nextSnapshot)
    CartMutationResult.Success(lineId, 0, nextSnapshot.totalItemCount)
  }

  override suspend fun acceptCatalogPriceUpdate(lineId: String): CartMutationResult = synchronized(lock) {
    val current = _snapshot.value.items.toMutableList()
    val idx = current.indexOfFirst { it.lineId == lineId }
    if (idx < 0) return@synchronized CartMutationResult.LineNotFound
    val existing = current[idx]
    val newBase = existing.currentCatalogPriceMinor ?: return@synchronized CartMutationResult.InvalidConfiguration("No price update available.")
    current[idx] = existing.copy(capturedBasePriceMinor = newBase, updatedAtEpochMs = System.currentTimeMillis())
    val nextSnapshot = _snapshot.value.copy(items = current.toList())
    publish(nextSnapshot)
    CartMutationResult.Success(lineId, existing.quantity, nextSnapshot.totalItemCount)
  }

  override suspend fun reconcileWithCatalog(businessId: String, products: List<CatalogProduct>) {
    synchronized(lock) {
      if (businessId != activeBusinessId) return
      val map = products.associateBy { it.id }
      val updated = _snapshot.value.items.map { item ->
        val p = map[item.productId] ?: return@map item
        item.copy(
          isAvailableInCatalog = p.isAvailable && p.isActive,
          currentCatalogPriceMinor = p.unitPriceMinor,
          trackStock = p.trackStock,
          stockQuantity = p.stockQuantity,
          isTaxable = p.isTaxable,
        )
      }
      publish(_snapshot.value.copy(items = updated))
    }
  }

  override fun clear() {
    synchronized(lock) {
      publish(
        CartSnapshot(
          businessId = activeBusinessId,
          cartId = if (activeBusinessId.isNotBlank()) "mem_$activeBusinessId" else "",
          items = emptyList(),
          currencyConfig = activeCurrencyConfig,
          taxConfiguration = activeTaxConfiguration,
          roundingMode = activeRoundingMode,
          currencySymbol = activeCurrencySymbol,
        ),
      )
    }
  }

  private fun publish(next: CartSnapshot) {
    _snapshot.value = next
    _items.value = next.items.map { it.toDraft() }
    _totalItemCount.value = next.totalItemCount
  }
}
