package com.example.data.cart

import com.example.data.local.CartDao
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.LocalCartHeaderEntity
import com.example.data.local.LocalCartItemEntity
import com.example.data.security.FinancialConfigStorage
import com.example.domain.cart.CartAddResult
import com.example.domain.cart.CartItemDraft
import com.example.domain.cart.CartLineItem
import com.example.domain.cart.CartMutationResult
import com.example.domain.cart.CartRepository
import com.example.domain.cart.CartSnapshot
import com.example.domain.cart.SelectedOptionsCodec
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Room-backed, business-isolated cart repository for Batch 4.
 *
 * Guarantees:
 * - Cart survives ordinary navigation, process recreation, and app restart for the same business.
 * - Switching businesses immediately isolates and clears the previous business's visible cart.
 * - All Room reads/writes execute strictly off the main thread via [ioDispatcher].
 * - Captured prices are preserved on catalog refresh; cashiers must explicitly accept price changes.
 * - Tax configuration remains honestly [TaxConfiguration.Unconfigured] until Owner contracts exist.
 * - Persistence failures are surfaced via [CartSnapshot.persistenceError] rather than hidden.
 */
class RoomCartRepository(
  private val cartDao: CartDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  private val taxConfiguration: TaxConfiguration = TaxConfiguration.Unconfigured,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val financialConfigStorage: FinancialConfigStorage? = null,
  private val recoveryGate: DatabaseRecoveryGate = DatabaseRecoveryGate,
) : CartRepository {

  private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
  private val mutex = Mutex()
  private val stateLock = Any()

  @Volatile
  private var activeBusinessId: String = ""

  @Volatile
  private var activeCurrencyConfig: CurrencyConfig = currencyConfig

  @Volatile
  private var activeTaxConfiguration: TaxConfiguration = taxConfiguration

  @Volatile
  private var activeRoundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP

  @Volatile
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
    val trimmed = businessId.trim()
    if (trimmed.isBlank()) return
    mutex.withLock {
      if (activeBusinessId != trimmed) return
      activeCurrencyConfig = currencyConfig
      activeTaxConfiguration = taxConfiguration
      activeRoundingMode = roundingMode
      activeCurrencySymbol = currencySymbol.trim().ifBlank { currencyConfig.code }
      publishSnapshot(
        _snapshot.value.copy(
          currencyConfig = activeCurrencyConfig,
          taxConfiguration = activeTaxConfiguration,
          roundingMode = activeRoundingMode,
          currencySymbol = activeCurrencySymbol,
        ),
      )
    }
  }

  private fun loadPersistedFinancialConfigLocked(businessId: String) {
    val persisted = financialConfigStorage?.load(businessId)
    if (persisted != null) {
      activeCurrencyConfig = persisted.currencyConfig
      activeTaxConfiguration = persisted.toTaxConfiguration()
      activeRoundingMode = persisted.roundingMode
      activeCurrencySymbol = persisted.currencySymbol.trim().ifBlank { persisted.currencyConfig.code }
    } else {
      activeCurrencyConfig = currencyConfig
      activeTaxConfiguration = taxConfiguration
      activeRoundingMode = FinancialRoundingMode.HALF_UP
      activeCurrencySymbol = currencyConfig.code
    }
  }

  override suspend fun bindBusiness(businessId: String) {
    mutex.withLock {
      val trimmed = businessId.trim()
      if (trimmed.isBlank()) {
        activeBusinessId = ""
        activeCurrencyConfig = currencyConfig
        activeTaxConfiguration = taxConfiguration
        activeRoundingMode = FinancialRoundingMode.HALF_UP
        activeCurrencySymbol = currencyConfig.code
        publishSnapshot(
          CartSnapshot(
            businessId = "",
            cartId = "",
            items = emptyList(),
            currencyConfig = activeCurrencyConfig,
            taxConfiguration = activeTaxConfiguration,
            roundingMode = activeRoundingMode,
            currencySymbol = activeCurrencySymbol,
          ),
        )
        return
      }
      if (activeBusinessId == trimmed && !_snapshot.value.isRestoring && _snapshot.value.persistenceError == null) {
        return
      }
      activeBusinessId = trimmed
      loadPersistedFinancialConfigLocked(trimmed)
      publishSnapshot(
        CartSnapshot(
          businessId = trimmed,
          cartId = cartIdFor(trimmed),
          items = emptyList(),
          currencyConfig = activeCurrencyConfig,
          taxConfiguration = activeTaxConfiguration,
          roundingMode = activeRoundingMode,
          currencySymbol = activeCurrencySymbol,
          isRestoring = true,
        ),
      )
      restoreFromDatabaseLocked(trimmed)
    }
  }

  override suspend fun retryRestore() {
    mutex.withLock {
      val currentBiz = activeBusinessId
      if (currentBiz.isBlank()) return
      publishSnapshot(_snapshot.value.copy(isRestoring = true, persistenceError = null))
      restoreFromDatabaseLocked(currentBiz)
    }
  }

  override suspend fun refreshFromDatabase() {
    mutex.withLock {
      val currentBiz = activeBusinessId
      if (currentBiz.isBlank()) return
      try {
        val entities = recoveryGate.runWithWriteAccess {
          withContext(ioDispatcher) {
            cartDao.getItemsForBusiness(currentBiz)
          }
        } ?: run {
          publishSnapshot(
            _snapshot.value.copy(
              persistenceError = "Database is temporarily busy with maintenance or recovery.",
            ),
          )
          return
        }
        publishSnapshot(
          CartSnapshot(
            businessId = currentBiz,
            cartId = cartIdFor(currentBiz),
            items = entities.map { it.toDomain() },
            currencyConfig = activeCurrencyConfig,
            taxConfiguration = activeTaxConfiguration,
            roundingMode = activeRoundingMode,
            currencySymbol = activeCurrencySymbol,
            activeDiscount = DiscountSpec.None,
            isRestoring = false,
            persistenceError = null,
          ),
        )
      } catch (e: Exception) {
        publishSnapshot(
          _snapshot.value.copy(
            persistenceError = e.message ?: "Unable to refresh cart state.",
          ),
        )
      }
    }
  }

  private suspend fun restoreFromDatabaseLocked(businessId: String) {
    try {
      val entities = recoveryGate.runWithWriteAccess {
        withContext(ioDispatcher) {
          cartDao.getItemsForBusiness(businessId)
        }
      } ?: run {
        publishSnapshot(
          _snapshot.value.copy(
            businessId = businessId,
            cartId = cartIdFor(businessId),
            isRestoring = false,
            persistenceError = "Database is temporarily busy with maintenance or recovery.",
          ),
        )
        return
      }
      val restoredItems = entities.map { it.toDomain() }
      val mergedItems = synchronized(stateLock) {
        val current = if (_snapshot.value.businessId == businessId) _snapshot.value.items else emptyList()
        if (current.isEmpty()) {
          restoredItems
        } else {
          (restoredItems.associateBy { it.lineId } + current.associateBy { it.lineId })
            .values
            .sortedWith(compareBy({ it.createdAtEpochMs }, { it.lineId }))
        }
      }
      publishSnapshot(
        CartSnapshot(
          businessId = businessId,
          cartId = cartIdFor(businessId),
          items = mergedItems,
          currencyConfig = activeCurrencyConfig,
          taxConfiguration = activeTaxConfiguration,
          roundingMode = activeRoundingMode,
          currencySymbol = activeCurrencySymbol,
          activeDiscount = DiscountSpec.None,
          isRestoring = false,
          persistenceError = null,
        ),
      )
    } catch (e: Exception) {
      publishSnapshot(
        _snapshot.value.copy(
          businessId = businessId,
          cartId = cartIdFor(businessId),
          isRestoring = false,
          persistenceError = e.message ?: "Unable to restore saved cart.",
        ),
      )
    }
  }

  override fun addProduct(product: CatalogProduct, activeBusinessId: String): CartAddResult {
    if (activeBusinessId.isBlank() || product.businessId != activeBusinessId) {
      return CartAddResult.BusinessMismatch
    }
    if (!product.canAddToCart) {
      return CartAddResult.Unavailable(product.name)
    }
    if (product.unitPriceMinor < 0L) {
      return CartAddResult.Unavailable(product.name)
    }
    if (recoveryGate.isExclusiveRecoveryActive()) {
      return CartAddResult.Unavailable("${product.name} (database recovery in progress)")
    }

    val optimistic = synchronized(stateLock) {
      if (this.activeBusinessId.isNotBlank() && this.activeBusinessId != activeBusinessId) {
        // Isolate immediately on business transition
        this.activeBusinessId = activeBusinessId
        loadPersistedFinancialConfigLocked(activeBusinessId)
        publishSnapshotLocked(
          CartSnapshot(
            businessId = activeBusinessId,
            cartId = cartIdFor(activeBusinessId),
            items = emptyList(),
            currencyConfig = activeCurrencyConfig,
            taxConfiguration = activeTaxConfiguration,
            roundingMode = activeRoundingMode,
            currencySymbol = activeCurrencySymbol,
          ),
        )
      } else if (this.activeBusinessId.isBlank()) {
        this.activeBusinessId = activeBusinessId
        loadPersistedFinancialConfigLocked(activeBusinessId)
      }

      val now = clockMs()
      val configKey = ""
      val lineId = CartLineItem.computeLineId(activeBusinessId, product.id, configKey)
      val currentList = _snapshot.value.items.toMutableList()
      val existingIndex = currentList.indexOfFirst { it.lineId == lineId }
      if (existingIndex < 0 && currentList.size >= CartDao.MAX_CART_LINES) {
        return CartAddResult.Unavailable(
          "${product.name} (cart limit of ${CartDao.MAX_CART_LINES} distinct lines reached)",
        )
      }
      val nextQty = if (existingIndex >= 0) currentList[existingIndex].quantity + 1 else 1
      if (nextQty <= 0 || nextQty > FinancialEngine.MAX_LINE_QUANTITY) {
        return CartAddResult.Unavailable(product.name)
      }
      if (product.trackStock && product.stockQuantity != null && nextQty > product.stockQuantity) {
        return CartAddResult.Unavailable(product.name)
      }
      val unitCheck = FinancialEngine.calculateLineSubtotal(product.unitPriceMinor, nextQty)
      if (unitCheck.isFailure) {
        return CartAddResult.Unavailable(product.name)
      }

      val updatedLine = if (existingIndex >= 0) {
        currentList[existingIndex].copy(
          quantity = nextQty,
          isAvailableInCatalog = product.isAvailable && product.isActive,
          trackStock = product.trackStock,
          stockQuantity = product.stockQuantity,
          currentCatalogPriceMinor = product.unitPriceMinor,
          updatedAtEpochMs = now,
        ).also { currentList[existingIndex] = it }
      } else {
        CartLineItem(
          lineId = lineId,
          cartId = cartIdFor(activeBusinessId),
          businessId = activeBusinessId,
          productId = product.id,
          productName = product.name,
          categoryName = product.categoryName,
          currencyCode = product.currencyCode,
          imageResName = product.imageResName,
          selectedOptions = emptyList(),
          configurationKey = configKey,
          capturedBasePriceMinor = product.unitPriceMinor,
          capturedOptionsDeltaMinor = 0L,
          currentCatalogPriceMinor = product.unitPriceMinor,
          quantity = 1,
          isAvailableInCatalog = product.isAvailable && product.isActive,
          trackStock = product.trackStock,
          stockQuantity = product.stockQuantity,
          isTaxable = product.isTaxable,
          createdAtEpochMs = now,
          updatedAtEpochMs = now,
        ).also { currentList.add(it) }
      }

      val nextSnapshot = _snapshot.value.copy(
        businessId = activeBusinessId,
        cartId = cartIdFor(activeBusinessId),
        items = currentList.toList(),
        persistenceError = null,
      )
      publishSnapshotLocked(nextSnapshot)
      updatedLine to nextSnapshot.totalItemCount
    }

    val (lineToPersist, totalCount) = optimistic
    scope.launch {
      mutex.withLock {
        persistLineSafely(lineToPersist)
      }
    }

    return CartAddResult.Added(
      productName = product.name,
      newQuantity = lineToPersist.quantity,
      totalItemCount = totalCount,
    )
  }

  override suspend fun addConfiguredProduct(
    product: CatalogProduct,
    activeBusinessId: String,
    quantity: Int,
    selectedOptions: List<SelectedProductOption>,
  ): CartMutationResult = mutex.withLock {
    if (activeBusinessId.isBlank() || product.businessId != activeBusinessId) {
      return@withLock CartMutationResult.BusinessMismatch
    }
    if (product.unitPriceMinor < 0L) {
      return@withLock CartMutationResult.NegativePrice("Product price cannot be negative.")
    }
    if (!product.isAvailable || !product.isActive || product.isOutOfStock) {
      return@withLock CartMutationResult.Unavailable(product.name)
    }
    if (quantity <= 0 || quantity > FinancialEngine.MAX_LINE_QUANTITY) {
      return@withLock CartMutationResult.InvalidQuantity(
        "Quantity must be between 1 and ${FinancialEngine.MAX_LINE_QUANTITY}.",
      )
    }

    val validationError = validateOptionsAgainstProduct(product, selectedOptions)
    if (validationError != null) {
      return@withLock validationError
    }

    if (this.activeBusinessId != activeBusinessId) {
      this.activeBusinessId = activeBusinessId
      loadPersistedFinancialConfigLocked(activeBusinessId)
      restoreFromDatabaseLocked(activeBusinessId)
    }

    val optionsDelta = try {
      selectedOptions.fold(0L) { acc, opt ->
        FinancialEngine.safeAdd(acc, opt.priceDeltaMinor)
      }
    } catch (_: ArithmeticException) {
      return@withLock CartMutationResult.Overflow
    }

    val capturedUnitPrice = try {
      FinancialEngine.safeAdd(product.unitPriceMinor, optionsDelta)
    } catch (_: ArithmeticException) {
      return@withLock CartMutationResult.Overflow
    }
    if (capturedUnitPrice < 0L) {
      return@withLock CartMutationResult.NegativePrice("Resulting unit price cannot be negative.")
    }

    val configKey = SelectedProductOption.canonicalKey(selectedOptions)
    val lineId = CartLineItem.computeLineId(activeBusinessId, product.id, configKey)
    val now = clockMs()
    val currentList = _snapshot.value.items.toMutableList()
    val existingIndex = currentList.indexOfFirst { it.lineId == lineId }
    if (existingIndex < 0 && currentList.size >= CartDao.MAX_CART_LINES) {
      return@withLock CartMutationResult.CartFull(CartDao.MAX_CART_LINES)
    }

    val existingQty = if (existingIndex >= 0) currentList[existingIndex].quantity else 0
    val nextQty = existingQty.toLong() + quantity.toLong()
    if (nextQty > FinancialEngine.MAX_LINE_QUANTITY) {
      return@withLock CartMutationResult.InvalidQuantity(
        "Maximum quantity per line is ${FinancialEngine.MAX_LINE_QUANTITY}.",
      )
    }
    if (product.trackStock && product.stockQuantity != null && nextQty > product.stockQuantity) {
      return@withLock CartMutationResult.InsufficientStock(product.name, product.stockQuantity)
    }

    val finalQty = nextQty.toInt()
    if (FinancialEngine.calculateLineSubtotal(capturedUnitPrice, finalQty).isFailure) {
      return@withLock CartMutationResult.Overflow
    }

    val line = if (existingIndex >= 0) {
      currentList[existingIndex].copy(
        quantity = finalQty,
        isAvailableInCatalog = product.isAvailable && product.isActive,
        trackStock = product.trackStock,
        stockQuantity = product.stockQuantity,
        currentCatalogPriceMinor = product.unitPriceMinor,
        updatedAtEpochMs = now,
      ).also { currentList[existingIndex] = it }
    } else {
      CartLineItem(
        lineId = lineId,
        cartId = cartIdFor(activeBusinessId),
        businessId = activeBusinessId,
        productId = product.id,
        productName = product.name,
        categoryName = product.categoryName,
        currencyCode = product.currencyCode,
        imageResName = product.imageResName,
        selectedOptions = selectedOptions.sortedWith(compareBy({ it.groupId }, { it.optionId })),
        configurationKey = configKey,
        capturedBasePriceMinor = product.unitPriceMinor,
        capturedOptionsDeltaMinor = optionsDelta,
        currentCatalogPriceMinor = product.unitPriceMinor,
        quantity = finalQty,
        isAvailableInCatalog = product.isAvailable && product.isActive,
        trackStock = product.trackStock,
        stockQuantity = product.stockQuantity,
        isTaxable = product.isTaxable,
        createdAtEpochMs = now,
        updatedAtEpochMs = now,
      ).also { currentList.add(it) }
    }

    val persisted = persistLineSafely(line)
    if (!persisted) {
      return@withLock CartMutationResult.PersistenceError(
        _snapshot.value.persistenceError ?: "Unable to save cart item.",
      )
    }

    val nextSnapshot = _snapshot.value.copy(
      businessId = activeBusinessId,
      cartId = cartIdFor(activeBusinessId),
      items = currentList.toList(),
      persistenceError = null,
    )
    publishSnapshot(nextSnapshot)
    CartMutationResult.Success(
      lineId = line.lineId,
      newQuantity = finalQty,
      totalItemCount = nextSnapshot.totalItemCount,
    )
  }

  override suspend fun setLineQuantity(lineId: String, quantity: Int): CartMutationResult =
    mutex.withLock {
      if (quantity <= 0 || quantity > FinancialEngine.MAX_LINE_QUANTITY) {
        return@withLock CartMutationResult.InvalidQuantity(
          "Quantity must be between 1 and ${FinancialEngine.MAX_LINE_QUANTITY}.",
        )
      }
      val currentList = _snapshot.value.items.toMutableList()
      val index = currentList.indexOfFirst { it.lineId == lineId && it.businessId == activeBusinessId }
      if (index < 0) return@withLock CartMutationResult.LineNotFound

      val existing = currentList[index]
      if (existing.trackStock && existing.stockQuantity != null && quantity > existing.stockQuantity) {
        return@withLock CartMutationResult.InsufficientStock(
          existing.productName,
          existing.stockQuantity.coerceAtLeast(0),
        )
      }
      if (FinancialEngine.calculateLineSubtotal(existing.capturedUnitPriceMinor, quantity).isFailure) {
        return@withLock CartMutationResult.Overflow
      }

      val updated = existing.copy(quantity = quantity, updatedAtEpochMs = clockMs())
      if (!persistLineSafely(updated)) {
        return@withLock CartMutationResult.PersistenceError(
          _snapshot.value.persistenceError ?: "Unable to update cart quantity.",
        )
      }
      currentList[index] = updated
      val nextSnapshot = _snapshot.value.copy(items = currentList.toList(), persistenceError = null)
      publishSnapshot(nextSnapshot)
      CartMutationResult.Success(lineId, quantity, nextSnapshot.totalItemCount)
    }

  override suspend fun increaseLineQuantity(lineId: String): CartMutationResult {
    val current = _snapshot.value.items.firstOrNull { it.lineId == lineId }
      ?: return CartMutationResult.LineNotFound
    if (current.quantity >= FinancialEngine.MAX_LINE_QUANTITY) {
      return CartMutationResult.InvalidQuantity(
        "Maximum quantity per line is ${FinancialEngine.MAX_LINE_QUANTITY}.",
      )
    }
    return setLineQuantity(lineId, current.quantity + 1)
  }

  override suspend fun decreaseLineQuantity(lineId: String): CartMutationResult {
    val current = _snapshot.value.items.firstOrNull { it.lineId == lineId }
      ?: return CartMutationResult.LineNotFound
    if (current.quantity <= 1) {
      return CartMutationResult.InvalidQuantity("Quantity cannot become zero for an active cart line.")
    }
    return setLineQuantity(lineId, current.quantity - 1)
  }

  override suspend fun removeLine(lineId: String): CartMutationResult = mutex.withLock {
    val currentList = _snapshot.value.items.toMutableList()
    val index = currentList.indexOfFirst { it.lineId == lineId && it.businessId == activeBusinessId }
    if (index < 0) return@withLock CartMutationResult.LineNotFound

    try {
      val deleted = recoveryGate.runWithWriteAccess {
        withContext(ioDispatcher) {
          cartDao.deleteItem(activeBusinessId, lineId)
        }
      }
      if (deleted == null) {
        val msg = "Database is temporarily busy with maintenance or recovery."
        publishSnapshot(_snapshot.value.copy(persistenceError = msg))
        return@withLock CartMutationResult.PersistenceError(msg)
      }
    } catch (e: Exception) {
      val msg = e.message ?: "Unable to remove item from saved cart."
      publishSnapshot(_snapshot.value.copy(persistenceError = msg))
      return@withLock CartMutationResult.PersistenceError(msg)
    }

    currentList.removeAt(index)
    val nextSnapshot = _snapshot.value.copy(items = currentList.toList(), persistenceError = null)
    publishSnapshot(nextSnapshot)
    CartMutationResult.Success(lineId = lineId, newQuantity = 0, totalItemCount = nextSnapshot.totalItemCount)
  }

  override suspend fun clearCartForBusiness(businessId: String): CartMutationResult = mutex.withLock {
    val targetBiz = businessId.ifBlank { activeBusinessId }
    if (targetBiz.isBlank()) {
      publishSnapshot(_snapshot.value.copy(items = emptyList(), persistenceError = null))
      return@withLock CartMutationResult.Success()
    }
    try {
      val cleared = recoveryGate.runWithWriteAccess {
        withContext(ioDispatcher) {
          cartDao.clearBusinessCart(targetBiz)
        }
      }
      if (cleared == null) {
        val msg = "Database is temporarily busy with maintenance or recovery."
        publishSnapshot(_snapshot.value.copy(persistenceError = msg))
        return@withLock CartMutationResult.PersistenceError(msg)
      }
    } catch (e: Exception) {
      val msg = e.message ?: "Unable to clear saved cart."
      publishSnapshot(_snapshot.value.copy(persistenceError = msg))
      return@withLock CartMutationResult.PersistenceError(msg)
    }
    if (targetBiz == activeBusinessId) {
      publishSnapshot(
        _snapshot.value.copy(
          items = emptyList(),
          activeDiscount = DiscountSpec.None,
          persistenceError = null,
        ),
      )
    }
    CartMutationResult.Success(totalItemCount = 0)
  }

  override fun clear() {
    val bizToClear = activeBusinessId
    synchronized(stateLock) {
      publishSnapshotLocked(
        CartSnapshot(
          businessId = bizToClear,
          cartId = if (bizToClear.isNotBlank()) cartIdFor(bizToClear) else "",
          items = emptyList(),
          currencyConfig = activeCurrencyConfig,
          taxConfiguration = activeTaxConfiguration,
          roundingMode = activeRoundingMode,
          currencySymbol = activeCurrencySymbol,
        ),
      )
    }
    if (bizToClear.isNotBlank()) {
      scope.launch {
        mutex.withLock {
          try {
            val cleared = recoveryGate.runWithWriteAccess {
              withContext(ioDispatcher) {
                cartDao.clearBusinessCart(bizToClear)
              }
            }
            if (cleared == null && activeBusinessId == bizToClear) {
              publishSnapshot(
                _snapshot.value.copy(
                  persistenceError = "Unable to clear saved cart while database maintenance or recovery is active.",
                ),
              )
            }
          } catch (e: Exception) {
            if (activeBusinessId == bizToClear) {
              publishSnapshot(
                _snapshot.value.copy(
                  persistenceError = e.message ?: "Unable to clear saved cart from database.",
                ),
              )
            }
          }
        }
      }
    }
  }

  override suspend fun acceptCatalogPriceUpdate(lineId: String): CartMutationResult = mutex.withLock {
    val currentList = _snapshot.value.items.toMutableList()
    val index = currentList.indexOfFirst { it.lineId == lineId && it.businessId == activeBusinessId }
    if (index < 0) return@withLock CartMutationResult.LineNotFound

    val existing = currentList[index]
    val newCatalogBase = existing.currentCatalogPriceMinor
      ?: return@withLock CartMutationResult.InvalidConfiguration("No updated catalog price available.")
    if (newCatalogBase < 0L) {
      return@withLock CartMutationResult.NegativePrice("Catalog price cannot be negative.")
    }

    val updated = existing.copy(
      capturedBasePriceMinor = newCatalogBase,
      updatedAtEpochMs = clockMs(),
    )
    if (!persistLineSafely(updated)) {
      return@withLock CartMutationResult.PersistenceError(
        _snapshot.value.persistenceError ?: "Unable to update captured price.",
      )
    }
    currentList[index] = updated
    val nextSnapshot = _snapshot.value.copy(items = currentList.toList(), persistenceError = null)
    publishSnapshot(nextSnapshot)
    CartMutationResult.Success(lineId, updated.quantity, nextSnapshot.totalItemCount)
  }

  override suspend fun reconcileWithCatalog(businessId: String, products: List<CatalogProduct>) {
    mutex.withLock {
      if (businessId.isBlank() || businessId != activeBusinessId) return
      val currentItems = _snapshot.value.items
      if (currentItems.isEmpty()) return

      val catalogById = products.filter { it.businessId == businessId }.associateBy { it.id }
      var changed = false
      val now = clockMs()
      val updatedItems = currentItems.map { item ->
        val latest = catalogById[item.productId]
        if (latest == null) {
          item
        } else {
          val nextAvailable = latest.isAvailable && latest.isActive
          val nextPrice = latest.unitPriceMinor
          val nextTrack = latest.trackStock
          val nextStock = latest.stockQuantity
          val nextTaxable = latest.isTaxable
          if (item.isAvailableInCatalog != nextAvailable ||
            item.currentCatalogPriceMinor != nextPrice ||
            item.trackStock != nextTrack ||
            item.stockQuantity != nextStock ||
            item.isTaxable != nextTaxable
          ) {
            changed = true
            item.copy(
              isAvailableInCatalog = nextAvailable,
              currentCatalogPriceMinor = nextPrice,
              trackStock = nextTrack,
              stockQuantity = nextStock,
              isTaxable = nextTaxable,
              updatedAtEpochMs = now,
            )
          } else {
            item
          }
        }
      }

      if (!changed) return
      try {
        val synced = recoveryGate.runWithWriteAccess {
          withContext(ioDispatcher) {
            cartDao.upsertItems(updatedItems.map { it.toEntity() })
          }
        }
        if (synced == null) {
          publishSnapshot(
            _snapshot.value.copy(persistenceError = "Unable to sync cart metadata while recovery is active."),
          )
        } else {
          publishSnapshot(_snapshot.value.copy(items = updatedItems, persistenceError = null))
        }
      } catch (e: Exception) {
        publishSnapshot(
          _snapshot.value.copy(persistenceError = e.message ?: "Unable to sync cart metadata."),
        )
      }
    }
  }

  override suspend fun updateLineConfiguration(
    lineId: String,
    product: CatalogProduct,
    selectedOptions: List<SelectedProductOption>,
  ): CartMutationResult = mutex.withLock {
    if (activeBusinessId.isBlank() || product.businessId != activeBusinessId) {
      return@withLock CartMutationResult.BusinessMismatch
    }
    val currentList = _snapshot.value.items.toMutableList()
    val index = currentList.indexOfFirst { it.lineId == lineId && it.businessId == activeBusinessId }
    if (index < 0) return@withLock CartMutationResult.LineNotFound

    val validationError = validateOptionsAgainstProduct(product, selectedOptions)
    if (validationError != null) return@withLock validationError

    val existing = currentList[index]
    val newKey = SelectedProductOption.canonicalKey(selectedOptions)
    val newLineId = CartLineItem.computeLineId(activeBusinessId, product.id, newKey)
    val newOptionsDelta = try {
      selectedOptions.fold(0L) { acc, opt -> FinancialEngine.safeAdd(acc, opt.priceDeltaMinor) }
    } catch (_: ArithmeticException) {
      return@withLock CartMutationResult.Overflow
    }

    val now = clockMs()
    val targetExistingIndex = currentList.indexOfFirst { it.lineId == newLineId && it.lineId != lineId }
    val mergedQty = if (targetExistingIndex >= 0) {
      currentList[targetExistingIndex].quantity + existing.quantity
    } else {
      existing.quantity
    }
    if (mergedQty > FinancialEngine.MAX_LINE_QUANTITY) {
      return@withLock CartMutationResult.InvalidQuantity(
        "Maximum quantity per line is ${FinancialEngine.MAX_LINE_QUANTITY}.",
      )
    }

    val updatedItem = existing.copy(
      lineId = newLineId,
      selectedOptions = selectedOptions.sortedWith(compareBy({ it.groupId }, { it.optionId })),
      configurationKey = newKey,
      capturedOptionsDeltaMinor = newOptionsDelta,
      quantity = mergedQty,
      updatedAtEpochMs = now,
    )

    try {
      val replaced = recoveryGate.runWithWriteAccess {
        withContext(ioDispatcher) {
          cartDao.replaceLineConfiguration(
            businessId = activeBusinessId,
            oldLineId = lineId,
            header = LocalCartHeaderEntity(
              cartId = cartIdFor(activeBusinessId),
              businessId = activeBusinessId,
              currencyCode = activeCurrencyConfig.code,
              createdAtEpochMs = existing.createdAtEpochMs,
              updatedAtEpochMs = now,
            ),
            newItem = updatedItem.toEntity(),
          )
        }
      }
      if (replaced == null) {
        val msg = "Database is temporarily busy with maintenance or recovery."
        publishSnapshot(_snapshot.value.copy(persistenceError = msg))
        return@withLock CartMutationResult.PersistenceError(msg)
      }
    } catch (e: Exception) {
      val msg = e.message ?: "Unable to update product configuration."
      publishSnapshot(_snapshot.value.copy(persistenceError = msg))
      return@withLock CartMutationResult.PersistenceError(msg)
    }

    if (targetExistingIndex >= 0) {
      currentList[targetExistingIndex] = updatedItem
      currentList.removeAt(index)
    } else {
      currentList[index] = updatedItem
    }
    val nextSnapshot = _snapshot.value.copy(items = currentList.toList(), persistenceError = null)
    publishSnapshot(nextSnapshot)
    CartMutationResult.Success(newLineId, mergedQty, nextSnapshot.totalItemCount)
  }

  private suspend fun persistLineSafely(line: CartLineItem): Boolean {
    return try {
      val now = clockMs()
      val saved = recoveryGate.runWithWriteAccess {
        withContext(ioDispatcher) {
          cartDao.upsertHeaderAndItem(
            header = LocalCartHeaderEntity(
              cartId = line.cartId,
              businessId = line.businessId,
              currencyCode = line.currencyCode,
              createdAtEpochMs = line.createdAtEpochMs,
              updatedAtEpochMs = now,
            ),
            item = line.toEntity(),
          )
        }
      }
      if (saved == null) {
        publishSnapshot(
          _snapshot.value.copy(
            persistenceError = "Database is temporarily busy with maintenance or recovery. Cart change kept in memory only.",
          ),
        )
        false
      } else {
        true
      }
    } catch (e: Exception) {
      publishSnapshot(
        _snapshot.value.copy(persistenceError = e.message ?: "Unable to persist cart changes."),
      )
      false
    }
  }

  private fun validateOptionsAgainstProduct(
    product: CatalogProduct,
    selectedOptions: List<SelectedProductOption>,
  ): CartMutationResult? {
    if (selectedOptions.isEmpty() && product.modifierGroups.none { it.isRequired }) {
      return null
    }
    val groupsById = product.modifierGroups.associateBy { it.id }
    for (selected in selectedOptions) {
      val group = groupsById[selected.groupId]
        ?: return CartMutationResult.InvalidConfiguration("Option group '${selected.groupName}' is not supported.")
      val option = group.options.firstOrNull { it.id == selected.optionId }
        ?: return CartMutationResult.InvalidConfiguration("Option '${selected.optionName}' is not valid.")
      if (!option.isAvailable) {
        return CartMutationResult.Unavailable(option.name)
      }
    }
    for (group in product.modifierGroups) {
      val count = selectedOptions.count { it.groupId == group.id }
      if (group.isRequired && count == 0) {
        return CartMutationResult.InvalidConfiguration("Please select an option for ${group.name}.")
      }
      if (!group.allowMultiple && count > 1) {
        return CartMutationResult.InvalidConfiguration("Only one option may be selected for ${group.name}.")
      }
    }
    return null
  }

  private fun publishSnapshot(snapshot: CartSnapshot) {
    synchronized(stateLock) {
      publishSnapshotLocked(snapshot)
    }
  }

  private fun publishSnapshotLocked(snapshot: CartSnapshot) {
    _snapshot.value = snapshot
    _items.value = snapshot.items.map { it.toDraft() }
    _totalItemCount.value = snapshot.totalItemCount
  }

  private fun cartIdFor(businessId: String): String = "cart_$businessId"

  private fun CartLineItem.toEntity() = LocalCartItemEntity(
    lineId = lineId,
    cartId = cartId,
    businessId = businessId,
    productId = productId,
    productName = productName,
    categoryName = categoryName,
    currencyCode = currencyCode,
    imageResName = imageResName,
    configurationKey = configurationKey,
    encodedSelectedOptions = SelectedOptionsCodec.encode(selectedOptions),
    capturedBasePriceMinor = capturedBasePriceMinor,
    capturedOptionsDeltaMinor = capturedOptionsDeltaMinor,
    currentCatalogPriceMinor = currentCatalogPriceMinor,
    quantity = quantity,
    isAvailableInCatalog = isAvailableInCatalog,
    trackStock = trackStock,
    stockQuantity = stockQuantity,
    isTaxable = isTaxable,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
  )

  private fun LocalCartItemEntity.toDomain() = CartLineItem(
    lineId = lineId,
    cartId = cartId,
    businessId = businessId,
    productId = productId,
    productName = productName,
    categoryName = categoryName,
    currencyCode = currencyCode,
    imageResName = imageResName,
    selectedOptions = SelectedOptionsCodec.decode(encodedSelectedOptions),
    configurationKey = configurationKey,
    capturedBasePriceMinor = capturedBasePriceMinor,
    capturedOptionsDeltaMinor = capturedOptionsDeltaMinor,
    currentCatalogPriceMinor = currentCatalogPriceMinor,
    quantity = quantity,
    isAvailableInCatalog = isAvailableInCatalog,
    trackStock = trackStock,
    stockQuantity = stockQuantity,
    isTaxable = isTaxable,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
  )
}
