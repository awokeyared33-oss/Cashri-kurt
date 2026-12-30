package com.example.ui.cart

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.CatalogSeedProvider
import com.example.data.local.CatalogRepository
import com.example.domain.auth.CashierSession
import com.example.domain.cart.CartLineItem
import com.example.domain.cart.CartMutationResult
import com.example.domain.cart.CartRepository
import com.example.domain.cart.CartSnapshot
import com.example.domain.finance.FinancialCalculationResult
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed class CartFeedbackEvent {
  data class ItemRemoved(val productName: String) : CartFeedbackEvent()
  data object CartCleared : CartFeedbackEvent()
  data class PriceUpdated(val productName: String) : CartFeedbackEvent()
  data class StockLimitReached(val available: Int) : CartFeedbackEvent()
  data class ErrorMessage(val message: String) : CartFeedbackEvent()
}

data class CartUiState(
  val snapshot: CartSnapshot = CartSnapshot(),
  val pendingRemoveLine: CartLineItem? = null,
  val isClearDialogVisible: Boolean = false,
  val isMutating: Boolean = false,
) {
  val items: List<CartLineItem> get() = snapshot.items
  val totalItemCount: Int get() = snapshot.totalItemCount
  val financialResult: FinancialCalculationResult get() = snapshot.financialResult
  val canProceedToCheckout: Boolean get() = snapshot.canProceedToCheckout
  val isFinancialConfigComplete: Boolean get() = snapshot.isFinancialConfigComplete
}

class CartViewModel(
  private val cartRepository: CartRepository,
  private val catalogRepository: CatalogRepository,
  private val activeSession: CashierSession?,
) : ViewModel() {

  private val activeBusinessId: String = when {
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported ->
      CatalogSeedProvider.DEBUG_PREVIEW_BUSINESS_ID
    else -> activeSession?.businessId.orEmpty()
  }

  private val _uiState = MutableStateFlow(CartUiState(snapshot = cartRepository.snapshot.value))
  val uiState: StateFlow<CartUiState> = _uiState.asStateFlow()

  private val _feedbackEvents = MutableSharedFlow<CartFeedbackEvent>(extraBufferCapacity = 4)
  val feedbackEvents: SharedFlow<CartFeedbackEvent> = _feedbackEvents.asSharedFlow()

  init {
    viewModelScope.launch {
      cartRepository.bindBusiness(activeBusinessId)
    }
    viewModelScope.launch {
      cartRepository.snapshot.collect { snap ->
        _uiState.update { it.copy(snapshot = snap) }
      }
    }
    if (activeBusinessId.isNotBlank()) {
      viewModelScope.launch {
        catalogRepository.observeProducts(businessId = activeBusinessId)
          .catch { /* keep existing cart snapshot intact if catalog read temporarily fails */ }
          .collect { products ->
            cartRepository.reconcileWithCatalog(activeBusinessId, products)
          }
      }
    }
  }

  fun onIncreaseQuantity(line: CartLineItem) {
    viewModelScope.launch {
      _uiState.update { it.copy(isMutating = true) }
      val result = cartRepository.increaseLineQuantity(line.lineId)
      handleMutationResult(result)
      _uiState.update { it.copy(isMutating = false) }
    }
  }

  fun onDecreaseQuantity(line: CartLineItem) {
    if (line.quantity <= 1) {
      // Never silently turn an active line quantity into 0 — ask confirmation to remove
      _uiState.update { it.copy(pendingRemoveLine = line) }
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isMutating = true) }
      val result = cartRepository.decreaseLineQuantity(line.lineId)
      handleMutationResult(result)
      _uiState.update { it.copy(isMutating = false) }
    }
  }

  fun onRequestRemove(line: CartLineItem) {
    _uiState.update { it.copy(pendingRemoveLine = line) }
  }

  fun onDismissRemoveDialog() {
    _uiState.update { it.copy(pendingRemoveLine = null) }
  }

  fun onConfirmRemove() {
    val line = _uiState.value.pendingRemoveLine ?: return
    _uiState.update { it.copy(pendingRemoveLine = null, isMutating = true) }
    viewModelScope.launch {
      val result = cartRepository.removeLine(line.lineId)
      if (result is CartMutationResult.Success) {
        _feedbackEvents.emit(CartFeedbackEvent.ItemRemoved(line.productName))
      } else {
        handleMutationResult(result)
      }
      _uiState.update { it.copy(isMutating = false) }
    }
  }

  fun onRequestClearCart() {
    _uiState.update { it.copy(isClearDialogVisible = true) }
  }

  fun onDismissClearDialog() {
    _uiState.update { it.copy(isClearDialogVisible = false) }
  }

  fun onConfirmClearCart() {
    _uiState.update { it.copy(isClearDialogVisible = false, isMutating = true) }
    viewModelScope.launch {
      val result = cartRepository.clearCartForBusiness(activeBusinessId)
      if (result is CartMutationResult.Success) {
        _feedbackEvents.emit(CartFeedbackEvent.CartCleared)
      } else {
        handleMutationResult(result)
      }
      _uiState.update { it.copy(isMutating = false) }
    }
  }

  fun onAcceptPriceUpdate(line: CartLineItem) {
    viewModelScope.launch {
      _uiState.update { it.copy(isMutating = true) }
      val result = cartRepository.acceptCatalogPriceUpdate(line.lineId)
      if (result is CartMutationResult.Success) {
        _feedbackEvents.emit(CartFeedbackEvent.PriceUpdated(line.productName))
      } else {
        handleMutationResult(result)
      }
      _uiState.update { it.copy(isMutating = false) }
    }
  }

  fun onRetryPersistence() {
    viewModelScope.launch {
      cartRepository.retryRestore()
    }
  }

  private suspend fun handleMutationResult(result: CartMutationResult) {
    when (result) {
      is CartMutationResult.Success -> Unit
      is CartMutationResult.InsufficientStock -> _feedbackEvents.emit(
        CartFeedbackEvent.StockLimitReached(result.available),
      )
      is CartMutationResult.Unavailable -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage("${result.productName} is currently unavailable."),
      )
      is CartMutationResult.InvalidQuantity -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage(result.message),
      )
      is CartMutationResult.NegativePrice -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage(result.message),
      )
      is CartMutationResult.InvalidConfiguration -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage(result.message),
      )
      CartMutationResult.Overflow -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage("Order total exceeds supported safe numeric limit."),
      )
      is CartMutationResult.CartFull -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage("Cart limit reached (${result.maxLines} distinct lines). Complete or remove items first."),
      )
      CartMutationResult.BusinessMismatch -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage("Business context mismatch prevented this change."),
      )
      CartMutationResult.LineNotFound -> Unit
      is CartMutationResult.PersistenceError -> _feedbackEvents.emit(
        CartFeedbackEvent.ErrorMessage(result.message),
      )
    }
  }

  class Factory(
    private val cartRepository: CartRepository,
    private val catalogRepository: CatalogRepository,
    private val activeSession: CashierSession?,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return CartViewModel(
        cartRepository = cartRepository,
        catalogRepository = catalogRepository,
        activeSession = activeSession,
      ) as T
    }
  }
}
