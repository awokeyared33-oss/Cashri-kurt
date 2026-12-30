package com.example.ui.sales

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.CatalogSeedProvider
import com.example.data.local.CatalogRepository
import com.example.data.local.DisconnectedOwnerCatalogGateway
import com.example.data.local.OwnerCatalogGateway
import com.example.data.local.SalesSummaryRepository
import com.example.data.payment.SaleFinalizerRepository
import com.example.data.security.FinancialConfigStorage
import com.example.domain.auth.CashierSession
import com.example.domain.cart.CartAddResult
import com.example.domain.cart.CartLineItem
import com.example.domain.cart.CartMutationResult
import com.example.domain.cart.CartRepository
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.CatalogSyncStatus
import com.example.domain.catalog.SalesSummarySnapshot
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.OrderFinancialBreakdown
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.CashTenderValidationResult
import com.example.domain.payment.CashTenderValidator
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.sync.OwnerLiveConnectionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Explicit UI state for the Kurt & Jambo Cashier Sales / Home screen covering all States A–J.
 */
sealed class SalesContentState {
  data object Loading : SalesContentState()
  data class Error(val message: String?) : SalesContentState()
  data class EmptyCatalog(val isDebugPreview: Boolean) : SalesContentState()
  data class EmptySearch(val query: String) : SalesContentState()
  data class EmptyCategory(val categoryName: String) : SalesContentState()
  data class Ready(val products: List<CatalogProduct>) : SalesContentState()
}

data class SalesUiState(
  val displayName: String? = null,
  val businessId: String = "",
  val isDebugPreviewSession: Boolean = false,
  val isDebugSeedAvailable: Boolean = false,
  val syncStatus: CatalogSyncStatus = CatalogSyncStatus.OWNER_DISCONNECTED,
  val liveConnectionState: OwnerLiveConnectionState = OwnerLiveConnectionState.PAIRING_REQUIRED,
  val pendingSyncCount: Int = 0,
  val searchQuery: String = "",
  val selectedCategoryId: String? = null,
  val selectedCategoryName: String? = null,
  val availableOnly: Boolean = false,
  val isFilterSheetVisible: Boolean = false,
  val categories: List<CatalogCategory> = emptyList(),
  val totalCatalogCount: Int = 0,
  val summary: SalesSummarySnapshot = SalesSummarySnapshot(),
  val cartItemCount: Int = 0,
  val previewProduct: CatalogProduct? = null,
  val quickSellEnabled: Boolean = false,
  val quickSellQuantity: Int = 1,
  val quickSellCashInput: String = "",
  val quickSellCurrencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  val quickSellCurrencySymbol: String = CurrencyConfig.ETB.code,
  val quickSellBreakdown: OrderFinancialBreakdown? = null,
  val quickSellIsConfigComplete: Boolean = false,
  val quickSellChangeDueMinor: Long = 0L,
  val isQuickSellSubmitting: Boolean = false,
  val quickSellError: String? = null,
  val contentState: SalesContentState = SalesContentState.Loading,
) {
  val hasActiveFilter: Boolean
    get() = availableOnly

  val quickSellFormattedTotal: String
    get() = quickSellBreakdown?.let { MoneyFormatter.formatMinorUnits(it.grandTotalMinor) }
      ?: previewProduct?.let { product ->
        val safeQty = quickSellQuantity.coerceAtLeast(1)
        val minor = FinancialEngine.calculateLineSubtotal(product.unitPriceMinor, safeQty).getOrDefault(0L)
        MoneyFormatter.formatMinorUnits(minor)
      }.orEmpty()

  val quickSellFormattedChange: String
    get() = MoneyFormatter.formatMinorUnits(quickSellChangeDueMinor.coerceAtLeast(0L))

  val canSubmitQuickSell: Boolean
    get() {
      val product = previewProduct ?: return false
      if (!quickSellEnabled || isQuickSellSubmitting) return false
      if (!product.canAddToCart) return false
      if (quickSellQuantity <= 0 || quickSellQuantity > FinancialEngine.MAX_LINE_QUANTITY) return false
      if (product.trackStock && product.stockQuantity != null && quickSellQuantity > product.stockQuantity) return false
      if (!quickSellIsConfigComplete || quickSellBreakdown == null) return false
      if (quickSellError != null) return false
      return true
    }
}

sealed class SalesFeedbackEvent {
  data class ProductAdded(val productName: String, val newQuantity: Int) : SalesFeedbackEvent()
  data class ProductUnavailable(val productName: String) : SalesFeedbackEvent()
  data class QuickSaleCompleted(
    val sale: FinalizedSale,
    val receipt: ReceiptDocument,
    val productName: String,
    val quantity: Int,
    val wasDuplicate: Boolean = false,
  ) : SalesFeedbackEvent()
  data object BusinessMismatch : SalesFeedbackEvent()
}

private data class ResolvedQuickSellFinance(
  val currencyConfig: CurrencyConfig,
  val taxConfiguration: TaxConfiguration,
  val roundingMode: FinancialRoundingMode,
  val currencySymbol: String,
)

@OptIn(ExperimentalCoroutinesApi::class)
class SalesViewModel(
  private val catalogRepository: CatalogRepository,
  private val salesSummaryRepository: SalesSummaryRepository,
  private val cartRepository: CartRepository,
  private val activeSession: CashierSession?,
  private val ownerCatalogGateway: OwnerCatalogGateway = DisconnectedOwnerCatalogGateway,
  private val saleFinalizer: SaleFinalizerRepository? = null,
  private val financialConfigStorage: FinancialConfigStorage? = null,
  private val onSaleCompleted: (() -> Unit)? = null,
  private val liveConnectionStateFlow: StateFlow<OwnerLiveConnectionState>? = null,
  private val pendingSyncCountFlow: Flow<Int>? = null,
) : ViewModel() {

  private val activeBusinessId: String = when {
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported ->
      CatalogSeedProvider.DEBUG_PREVIEW_BUSINESS_ID
    else -> activeSession?.businessId.orEmpty()
  }

  private val isDebugPreviewSession: Boolean =
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported

  @Volatile
  private var quickSellInFlight = false

  private var quickSellIdempotencyKey: String = ""

  private data class FilterInputs(
    val query: String = "",
    val selectedCategoryId: String? = null,
    val availableOnly: Boolean = false,
    val retryNonce: Int = 0,
  )

  private val filterInputs = MutableStateFlow(FilterInputs())

  private val _uiState = MutableStateFlow(
    SalesUiState(
      displayName = activeSession?.displayName?.takeIf { it.isNotBlank() && !activeSession.isDevelopmentSession }
        ?: if (activeSession?.isDevelopmentSession == true) "Preview" else null,
      businessId = activeBusinessId,
      isDebugPreviewSession = isDebugPreviewSession,
      isDebugSeedAvailable = isDebugPreviewSession,
      syncStatus = ownerCatalogGateway.currentSyncStatus(),
      liveConnectionState = liveConnectionStateFlow?.value ?: OwnerLiveConnectionState.PAIRING_REQUIRED,
      cartItemCount = cartRepository.totalItemCount.value,
      quickSellEnabled = saleFinalizer != null,
      contentState = SalesContentState.Loading,
    ),
  )
  val uiState: StateFlow<SalesUiState> = _uiState.asStateFlow()

  private val _feedbackEvents = MutableSharedFlow<SalesFeedbackEvent>(extraBufferCapacity = 4)
  val feedbackEvents: SharedFlow<SalesFeedbackEvent> = _feedbackEvents.asSharedFlow()

  init {
    viewModelScope.launch {
      cartRepository.bindBusiness(activeBusinessId)
    }
    observeCartBadge()
    observeDailySummary()
    observeCatalogStreams()
    observeLiveSyncSignals()
  }

  private fun observeLiveSyncSignals() {
    liveConnectionStateFlow?.let { flow ->
      viewModelScope.launch {
        flow.collect { state ->
          _uiState.update { it.copy(liveConnectionState = state) }
        }
      }
    }
    pendingSyncCountFlow?.let { flow ->
      viewModelScope.launch {
        flow.catch { emit(0) }.collect { count ->
          _uiState.update { it.copy(pendingSyncCount = count.coerceAtLeast(0)) }
        }
      }
    }
  }

  private fun observeCartBadge() {
    viewModelScope.launch {
      cartRepository.totalItemCount.collect { count ->
        _uiState.update { it.copy(cartItemCount = count) }
      }
    }
  }

  private fun observeDailySummary() {
    viewModelScope.launch {
      if (activeBusinessId.isBlank()) {
        _uiState.update { it.copy(summary = SalesSummarySnapshot()) }
        return@launch
      }
      salesSummaryRepository.observeTodaySummary(activeBusinessId)
        .catch { emit(SalesSummarySnapshot()) }
        .collect { snapshot ->
          _uiState.update { it.copy(summary = snapshot) }
        }
    }
  }

  private fun observeCatalogStreams() {
    viewModelScope.launch {
      filterInputs
        .flatMapLatest { inputs ->
          if (activeBusinessId.isBlank()) {
            return@flatMapLatest flowOf(
              CatalogStreamBundle(
                categories = emptyList(),
                products = emptyList(),
                totalCount = 0,
                inputs = inputs,
                errorMessage = null,
              ),
            )
          }

          val categoriesFlow = catalogRepository.observeCategories(activeBusinessId)
          val productsFlow = catalogRepository.observeProducts(
            businessId = activeBusinessId,
            categoryId = inputs.selectedCategoryId,
            query = inputs.query,
            availableOnly = inputs.availableOnly,
          )
          val totalCountFlow = catalogRepository.observeTotalProductCount(activeBusinessId)

          combine(categoriesFlow, productsFlow, totalCountFlow) { categories, products, totalCount ->
            CatalogStreamBundle(
              categories = categories,
              products = products,
              totalCount = totalCount,
              inputs = inputs,
              errorMessage = null,
            )
          }.catch { throwable ->
            emit(
              CatalogStreamBundle(
                categories = emptyList(),
                products = emptyList(),
                totalCount = 0,
                inputs = inputs,
                errorMessage = throwable.message ?: "catalog_error",
              ),
            )
          }
        }
        .collect { bundle ->
          val selectedCategoryName = bundle.inputs.selectedCategoryId?.let { id ->
            bundle.categories.firstOrNull { it.id == id }?.name
          }
          val nextContentState = resolveContentState(bundle, selectedCategoryName)
          _uiState.update { current ->
            val refreshedPreview = current.previewProduct?.let { preview ->
              bundle.products.firstOrNull { it.id == preview.id } ?: preview
            }
            current.copy(
              categories = bundle.categories,
              totalCatalogCount = bundle.totalCount,
              selectedCategoryId = bundle.inputs.selectedCategoryId,
              selectedCategoryName = selectedCategoryName,
              searchQuery = bundle.inputs.query,
              availableOnly = bundle.inputs.availableOnly,
              previewProduct = refreshedPreview,
              contentState = nextContentState,
            )
          }
        }
    }
  }

  private fun resolveContentState(
    bundle: CatalogStreamBundle,
    selectedCategoryName: String?,
  ): SalesContentState {
    if (bundle.errorMessage != null) {
      return SalesContentState.Error(bundle.errorMessage)
    }
    if (bundle.totalCount == 0) {
      return SalesContentState.EmptyCatalog(isDebugPreview = isDebugPreviewSession)
    }
    if (bundle.products.isEmpty()) {
      val trimmedQuery = bundle.inputs.query.trim()
      return when {
        trimmedQuery.isNotEmpty() -> SalesContentState.EmptySearch(trimmedQuery)
        selectedCategoryName != null -> SalesContentState.EmptyCategory(selectedCategoryName)
        bundle.inputs.availableOnly -> SalesContentState.EmptyCategory("Available")
        else -> SalesContentState.EmptyCatalog(isDebugPreview = isDebugPreviewSession)
      }
    }
    return SalesContentState.Ready(bundle.products)
  }

  fun onSearchQueryChange(newQuery: String) {
    filterInputs.update { it.copy(query = newQuery) }
  }

  fun onClearSearch() {
    filterInputs.update { it.copy(query = "") }
  }

  fun onCategorySelected(categoryId: String?) {
    filterInputs.update { it.copy(selectedCategoryId = categoryId) }
  }

  fun onToggleFilterSheet(visible: Boolean) {
    _uiState.update { it.copy(isFilterSheetVisible = visible) }
  }

  fun onAvailableOnlyChange(enabled: Boolean) {
    filterInputs.update { it.copy(availableOnly = enabled) }
  }

  fun onRetry() {
    _uiState.update { it.copy(contentState = SalesContentState.Loading) }
    filterInputs.update { it.copy(retryNonce = it.retryNonce + 1) }
  }

  fun onProductClicked(product: CatalogProduct) {
    quickSellIdempotencyKey = UUID.randomUUID().toString()
    val finance = resolveQuickSellFinance()
    val evaluation = evaluateQuickSellState(
      product = product,
      quantity = 1,
      cashInput = "",
      finance = finance,
    )
    _uiState.update {
      it.copy(
        previewProduct = product,
        quickSellQuantity = 1,
        quickSellCashInput = "",
        quickSellCurrencyConfig = finance.currencyConfig,
        quickSellCurrencySymbol = finance.currencySymbol,
        quickSellBreakdown = evaluation.breakdown,
        quickSellIsConfigComplete = evaluation.isConfigComplete,
        quickSellChangeDueMinor = evaluation.changeDueMinor,
        isQuickSellSubmitting = false,
        quickSellError = evaluation.errorMessage,
      )
    }
  }

  fun onDismissProductPreview() {
    if (_uiState.value.isQuickSellSubmitting) return
    quickSellIdempotencyKey = ""
    _uiState.update {
      it.copy(
        previewProduct = null,
        quickSellQuantity = 1,
        quickSellCashInput = "",
        quickSellBreakdown = null,
        quickSellChangeDueMinor = 0L,
        quickSellError = null,
        isQuickSellSubmitting = false,
      )
    }
  }

  fun onQuickSellQuantityChange(quantity: Int) {
    val product = _uiState.value.previewProduct ?: return
    if (_uiState.value.isQuickSellSubmitting) return
    val finance = resolveQuickSellFinance()
    val clampedForDisplay = quantity.coerceIn(0, FinancialEngine.MAX_LINE_QUANTITY)
    val evaluation = evaluateQuickSellState(
      product = product,
      quantity = clampedForDisplay,
      cashInput = _uiState.value.quickSellCashInput,
      finance = finance,
    )
    _uiState.update {
      it.copy(
        quickSellQuantity = clampedForDisplay,
        quickSellCurrencyConfig = finance.currencyConfig,
        quickSellCurrencySymbol = finance.currencySymbol,
        quickSellBreakdown = evaluation.breakdown,
        quickSellIsConfigComplete = evaluation.isConfigComplete,
        quickSellChangeDueMinor = evaluation.changeDueMinor,
        quickSellError = evaluation.errorMessage,
      )
    }
  }

  fun onQuickSellCashInputChange(raw: String) {
    val product = _uiState.value.previewProduct ?: return
    if (_uiState.value.isQuickSellSubmitting) return
    val finance = resolveQuickSellFinance()
    val evaluation = evaluateQuickSellState(
      product = product,
      quantity = _uiState.value.quickSellQuantity,
      cashInput = raw,
      finance = finance,
    )
    _uiState.update {
      it.copy(
        quickSellCashInput = raw,
        quickSellCurrencyConfig = finance.currencyConfig,
        quickSellCurrencySymbol = finance.currencySymbol,
        quickSellBreakdown = evaluation.breakdown,
        quickSellIsConfigComplete = evaluation.isConfigComplete,
        quickSellChangeDueMinor = evaluation.changeDueMinor,
        quickSellError = evaluation.errorMessage,
      )
    }
  }

  /**
   * Executes the streamlined 3-click local cash sale (Product -> Quantity -> SELL).
   *
   * Guarantees:
   * - Offline-first: commits directly to Room and enqueues to `sync_outbox` without requiring Owner reachability.
   * - Exact arithmetic via [FinancialEngine].
   * - Strict double-tap guard + stable idempotency key per open Quick Sell dialog.
   * - Does NOT clear any separate in-progress multi-item cart (`clearCartOnSuccess = false`).
   * - Zero per-sale Owner approval request for already-authorized Cashiers.
   */
  fun onQuickSellSubmit() {
    val finalizer = saleFinalizer ?: return
    if (quickSellInFlight || _uiState.value.isQuickSellSubmitting) return
    val current = _uiState.value
    val product = current.previewProduct ?: return
    val finance = resolveQuickSellFinance()
    val evaluation = evaluateQuickSellState(
      product = product,
      quantity = current.quickSellQuantity,
      cashInput = current.quickSellCashInput,
      finance = finance,
    )

    if (evaluation.errorMessage != null || !evaluation.isConfigComplete || evaluation.breakdown == null) {
      _uiState.update {
        it.copy(
          quickSellBreakdown = evaluation.breakdown,
          quickSellIsConfigComplete = evaluation.isConfigComplete,
          quickSellChangeDueMinor = evaluation.changeDueMinor,
          quickSellError = evaluation.errorMessage
            ?: "Authoritative tax and rounding rules must be configured before completing sales.",
        )
      }
      return
    }

    val cashReceivedMinor = evaluation.cashReceivedMinor ?: evaluation.breakdown.grandTotalMinor
    val idempotencyKey = quickSellIdempotencyKey.ifBlank {
      UUID.randomUUID().toString().also { quickSellIdempotencyKey = it }
    }
    val lineItem = buildQuickSellLineItem(product = product, quantity = current.quickSellQuantity)

    quickSellInFlight = true
    _uiState.update { it.copy(isQuickSellSubmitting = true, quickSellError = null) }

    viewModelScope.launch {
      try {
        val result = finalizer.finalizeCashSale(
          SaleFinalizationRequest(
            idempotencyKey = idempotencyKey,
            activeSession = activeSession,
            activeBusinessId = activeBusinessId,
            cartItems = listOf(lineItem),
            currencyConfig = finance.currencyConfig,
            taxConfiguration = finance.taxConfiguration,
            paymentMethod = PaymentMethod.CASH,
            cashReceivedMinor = cashReceivedMinor,
            expectedBreakdown = evaluation.breakdown,
            roundingMode = finance.roundingMode,
            clearCartOnSuccess = false,
          ),
        )
        when (result) {
          is SaleFinalizationResult.Success -> {
            quickSellIdempotencyKey = ""
            _uiState.update {
              it.copy(
                previewProduct = null,
                quickSellQuantity = 1,
                quickSellCashInput = "",
                quickSellBreakdown = null,
                quickSellChangeDueMinor = 0L,
                isQuickSellSubmitting = false,
                quickSellError = null,
              )
            }
            if (!result.wasDuplicate && !isDebugPreviewSession) {
              onSaleCompleted?.invoke()
            }
            _feedbackEvents.emit(
              SalesFeedbackEvent.QuickSaleCompleted(
                sale = result.sale,
                receipt = result.receipt,
                productName = product.name,
                quantity = current.quickSellQuantity,
                wasDuplicate = result.wasDuplicate,
              ),
            )
          }

          is SaleFinalizationResult.Failure -> {
            // Keep dialog open and preserve idempotencyKey so cashier can review error or safely retry.
            _uiState.update {
              it.copy(
                isQuickSellSubmitting = false,
                quickSellError = result.message,
              )
            }
          }
        }
      } finally {
        quickSellInFlight = false
      }
    }
  }

  private fun resolveQuickSellFinance(): ResolvedQuickSellFinance {
    val persisted = if (activeBusinessId.isNotBlank()) {
      financialConfigStorage?.load(activeBusinessId)
    } else {
      null
    }
    if (persisted != null) {
      return ResolvedQuickSellFinance(
        currencyConfig = persisted.currencyConfig,
        taxConfiguration = persisted.toTaxConfiguration(),
        roundingMode = persisted.roundingMode,
        currencySymbol = persisted.currencySymbol.trim().ifBlank { persisted.currencyConfig.code },
      )
    }
    val cartSnap = cartRepository.snapshot.value
    return ResolvedQuickSellFinance(
      currencyConfig = cartSnap.currencyConfig,
      taxConfiguration = cartSnap.taxConfiguration,
      roundingMode = cartSnap.roundingMode,
      currencySymbol = cartSnap.currencySymbol.ifBlank { cartSnap.currencyConfig.code },
    )
  }

  private fun buildQuickSellLineItem(product: CatalogProduct, quantity: Int): CartLineItem {
    val now = System.currentTimeMillis()
    return CartLineItem(
      lineId = "quick_${product.id}",
      cartId = "quick_sell",
      businessId = activeBusinessId,
      productId = product.id,
      productName = product.name,
      categoryName = product.categoryName,
      currencyCode = product.currencyCode,
      imageResName = product.imageResName,
      selectedOptions = emptyList(),
      capturedBasePriceMinor = product.unitPriceMinor,
      capturedOptionsDeltaMinor = 0L,
      currentCatalogPriceMinor = product.unitPriceMinor,
      quantity = quantity,
      isAvailableInCatalog = product.isAvailable,
      trackStock = product.trackStock,
      stockQuantity = product.stockQuantity,
      isTaxable = product.isTaxable,
      createdAtEpochMs = now,
      updatedAtEpochMs = now,
    )
  }

  private data class QuickSellEvaluation(
    val breakdown: OrderFinancialBreakdown?,
    val isConfigComplete: Boolean,
    val cashReceivedMinor: Long?,
    val changeDueMinor: Long,
    val errorMessage: String?,
  )

  private fun evaluateQuickSellState(
    product: CatalogProduct,
    quantity: Int,
    cashInput: String,
    finance: ResolvedQuickSellFinance,
  ): QuickSellEvaluation {
    if (!product.canAddToCart) {
      return QuickSellEvaluation(
        breakdown = null,
        isConfigComplete = finance.taxConfiguration !is TaxConfiguration.Unconfigured,
        cashReceivedMinor = null,
        changeDueMinor = 0L,
        errorMessage = if (product.isOutOfStock) {
          "${product.name} is out of stock."
        } else {
          "${product.name} is currently unavailable."
        },
      )
    }
    if (quantity <= 0) {
      return QuickSellEvaluation(
        breakdown = null,
        isConfigComplete = finance.taxConfiguration !is TaxConfiguration.Unconfigured,
        cashReceivedMinor = null,
        changeDueMinor = 0L,
        errorMessage = "Enter a quantity of at least 1.",
      )
    }
    if (product.trackStock && product.stockQuantity != null && quantity > product.stockQuantity) {
      return QuickSellEvaluation(
        breakdown = null,
        isConfigComplete = finance.taxConfiguration !is TaxConfiguration.Unconfigured,
        cashReceivedMinor = null,
        changeDueMinor = 0L,
        errorMessage = "Only ${product.stockQuantity} left in stock.",
      )
    }

    val lineItem = buildQuickSellLineItem(product = product, quantity = quantity)
    val calc = FinancialEngine.calculateOrder(
      lines = listOf(lineItem.toFinancialLineInput()),
      currencyConfig = finance.currencyConfig,
      taxConfiguration = finance.taxConfiguration,
      defaultRoundingMode = finance.roundingMode,
    )
    val breakdown = when (calc) {
      is FinancialCalculationResult.Success -> calc.breakdown
      is FinancialCalculationResult.Failure -> return QuickSellEvaluation(
        breakdown = null,
        isConfigComplete = false,
        cashReceivedMinor = null,
        changeDueMinor = 0L,
        errorMessage = calc.message,
      )
    }

    if (!breakdown.isConfigurationComplete) {
      return QuickSellEvaluation(
        breakdown = breakdown,
        isConfigComplete = false,
        cashReceivedMinor = null,
        changeDueMinor = 0L,
        errorMessage = null,
      )
    }

    if (cashInput.isBlank()) {
      return QuickSellEvaluation(
        breakdown = breakdown,
        isConfigComplete = true,
        cashReceivedMinor = breakdown.grandTotalMinor,
        changeDueMinor = 0L,
        errorMessage = null,
      )
    }

    val parsed = CashTenderValidator.parseToMinorUnits(cashInput, finance.currencyConfig)
    val receivedMinor = parsed.getOrElse { ex ->
      return QuickSellEvaluation(
        breakdown = breakdown,
        isConfigComplete = true,
        cashReceivedMinor = null,
        changeDueMinor = 0L,
        errorMessage = ex.message ?: "Enter a valid cash amount.",
      )
    }
    return when (val check = CashTenderValidator.validateMinor(receivedMinor, breakdown.grandTotalMinor)) {
      is CashTenderValidationResult.Valid -> QuickSellEvaluation(
        breakdown = breakdown,
        isConfigComplete = true,
        cashReceivedMinor = check.amountReceivedMinor,
        changeDueMinor = check.changeDueMinor,
        errorMessage = null,
      )
      is CashTenderValidationResult.Invalid -> QuickSellEvaluation(
        breakdown = breakdown,
        isConfigComplete = true,
        cashReceivedMinor = null,
        changeDueMinor = 0L,
        errorMessage = check.message,
      )
    }
  }

  fun onAddToCart(product: CatalogProduct) {
    val result = cartRepository.addProduct(product = product, activeBusinessId = activeBusinessId)
    viewModelScope.launch {
      when (result) {
        is CartAddResult.Added -> _feedbackEvents.emit(
          SalesFeedbackEvent.ProductAdded(result.productName, result.newQuantity),
        )
        is CartAddResult.Unavailable -> _feedbackEvents.emit(
          SalesFeedbackEvent.ProductUnavailable(result.productName),
        )
        CartAddResult.BusinessMismatch -> _feedbackEvents.emit(
          SalesFeedbackEvent.BusinessMismatch,
        )
      }
    }
  }

  fun onAddConfiguredToCart(
    product: CatalogProduct,
    quantity: Int,
    selectedOptions: List<SelectedProductOption>,
  ) {
    viewModelScope.launch {
      when (
        val result = cartRepository.addConfiguredProduct(
          product = product,
          activeBusinessId = activeBusinessId,
          quantity = quantity,
          selectedOptions = selectedOptions,
        )
      ) {
        is CartMutationResult.Success -> _feedbackEvents.emit(
          SalesFeedbackEvent.ProductAdded(product.name, result.newQuantity),
        )
        is CartMutationResult.Unavailable -> _feedbackEvents.emit(
          SalesFeedbackEvent.ProductUnavailable(result.productName),
        )
        CartMutationResult.BusinessMismatch -> _feedbackEvents.emit(
          SalesFeedbackEvent.BusinessMismatch,
        )
        else -> _feedbackEvents.emit(
          SalesFeedbackEvent.ProductUnavailable(product.name),
        )
      }
    }
  }

  fun onLoadDebugSampleCatalog() {
    if (!isDebugPreviewSession) return
    viewModelScope.launch {
      CatalogSeedProvider.seedDebugCatalog(catalogRepository, activeBusinessId)
    }
  }

  fun onClearDebugSampleCatalog() {
    if (!isDebugPreviewSession) return
    viewModelScope.launch {
      filterInputs.update { it.copy(selectedCategoryId = null, query = "", availableOnly = false) }
      CatalogSeedProvider.clearDebugCatalog(catalogRepository, activeBusinessId)
      cartRepository.clear()
    }
  }

  private data class CatalogStreamBundle(
    val categories: List<CatalogCategory>,
    val products: List<CatalogProduct>,
    val totalCount: Int,
    val inputs: FilterInputs,
    val errorMessage: String?,
  )

  class Factory(
    private val catalogRepository: CatalogRepository,
    private val salesSummaryRepository: SalesSummaryRepository,
    private val cartRepository: CartRepository,
    private val activeSession: CashierSession?,
    private val ownerCatalogGateway: OwnerCatalogGateway = DisconnectedOwnerCatalogGateway,
    private val saleFinalizer: SaleFinalizerRepository? = null,
    private val financialConfigStorage: FinancialConfigStorage? = null,
    private val onSaleCompleted: (() -> Unit)? = null,
    private val liveConnectionStateFlow: StateFlow<OwnerLiveConnectionState>? = null,
    private val pendingSyncCountFlow: Flow<Int>? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SalesViewModel(
        catalogRepository = catalogRepository,
        salesSummaryRepository = salesSummaryRepository,
        cartRepository = cartRepository,
        activeSession = activeSession,
        ownerCatalogGateway = ownerCatalogGateway,
        saleFinalizer = saleFinalizer,
        financialConfigStorage = financialConfigStorage,
        onSaleCompleted = onSaleCompleted,
        liveConnectionStateFlow = liveConnectionStateFlow,
        pendingSyncCountFlow = pendingSyncCountFlow,
      ) as T
    }
  }
}
