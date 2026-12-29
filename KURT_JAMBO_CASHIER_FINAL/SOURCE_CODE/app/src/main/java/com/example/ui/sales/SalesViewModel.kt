package com.example.ui.sales

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.CatalogSeedProvider
import com.example.data.local.CatalogRepository
import com.example.data.local.DisconnectedOwnerCatalogGateway
import com.example.data.local.OwnerCatalogGateway
import com.example.data.local.SalesSummaryRepository
import com.example.domain.auth.CashierSession
import com.example.domain.cart.CartAddResult
import com.example.domain.cart.CartMutationResult
import com.example.domain.cart.CartRepository
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.CatalogSyncStatus
import com.example.domain.catalog.SalesSummarySnapshot
import com.example.domain.catalog.SelectedProductOption
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
  val contentState: SalesContentState = SalesContentState.Loading,
) {
  val hasActiveFilter: Boolean
    get() = availableOnly
}

sealed class SalesFeedbackEvent {
  data class ProductAdded(val productName: String, val newQuantity: Int) : SalesFeedbackEvent()
  data class ProductUnavailable(val productName: String) : SalesFeedbackEvent()
  data object BusinessMismatch : SalesFeedbackEvent()
}

@OptIn(ExperimentalCoroutinesApi::class)
class SalesViewModel(
  private val catalogRepository: CatalogRepository,
  private val salesSummaryRepository: SalesSummaryRepository,
  private val cartRepository: CartRepository,
  private val activeSession: CashierSession?,
  private val ownerCatalogGateway: OwnerCatalogGateway = DisconnectedOwnerCatalogGateway,
) : ViewModel() {

  private val activeBusinessId: String = when {
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported ->
      CatalogSeedProvider.DEBUG_PREVIEW_BUSINESS_ID
    else -> activeSession?.businessId.orEmpty()
  }

  private val isDebugPreviewSession: Boolean =
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported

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
      cartItemCount = cartRepository.totalItemCount.value,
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
            current.copy(
              categories = bundle.categories,
              totalCatalogCount = bundle.totalCount,
              selectedCategoryId = bundle.inputs.selectedCategoryId,
              selectedCategoryName = selectedCategoryName,
              searchQuery = bundle.inputs.query,
              availableOnly = bundle.inputs.availableOnly,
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
    _uiState.update { it.copy(previewProduct = product) }
  }

  fun onDismissProductPreview() {
    _uiState.update { it.copy(previewProduct = null) }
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
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SalesViewModel(
        catalogRepository = catalogRepository,
        salesSummaryRepository = salesSummaryRepository,
        cartRepository = cartRepository,
        activeSession = activeSession,
        ownerCatalogGateway = ownerCatalogGateway,
      ) as T
    }
  }
}
