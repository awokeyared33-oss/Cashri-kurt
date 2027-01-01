package com.example.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.CatalogSeedProvider
import com.example.data.history.TransactionHistoryRepository
import com.example.domain.auth.CashierSession
import com.example.domain.history.TransactionDetailRecord
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.receipt.ReceiptPrintResult
import com.example.domain.receipt.ReceiptPrinter
import com.example.domain.receipt.UnconfiguredReceiptPrinter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TransactionDetailsUiState(
  val isLoading: Boolean = true,
  val detail: TransactionDetailRecord? = null,
  val receipt: ReceiptDocument? = null,
  val errorMessage: String? = null,
  val isReceiptDialogVisible: Boolean = false,
  val isPrinting: Boolean = false,
  val receiptFeedback: String? = null,
  val isFeedbackError: Boolean = false,
)

/**
 * Strictly read-only ViewModel for viewing a finalized transaction's immutable snapshots
 * and reopening/printing/sharing its original receipt.
 * Never edits, deletes, reverses, or re-submits a finalized sale.
 */
class TransactionDetailsViewModel(
  private val saleId: String,
  private val repository: TransactionHistoryRepository,
  private val activeSession: CashierSession?,
  private val receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
) : ViewModel() {

  private val activeBusinessId: String = when {
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported ->
      CatalogSeedProvider.DEBUG_PREVIEW_BUSINESS_ID
    else -> activeSession?.businessId.orEmpty()
  }

  private val includeDebugPreview: Boolean =
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported

  private val _uiState = MutableStateFlow(TransactionDetailsUiState(isLoading = true))
  val uiState: StateFlow<TransactionDetailsUiState> = _uiState.asStateFlow()

  init {
    loadDetail()
  }

  fun loadDetail() {
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    viewModelScope.launch {
      try {
        val loaded = repository.getTransactionDetail(
          businessId = activeBusinessId,
          saleId = saleId,
          includeDebugPreview = includeDebugPreview,
        )
        if (loaded == null) {
          _uiState.update {
            it.copy(
              isLoading = false,
              detail = null,
              receipt = null,
              errorMessage = "Transaction not found for this business.",
            )
          }
        } else {
          _uiState.update {
            it.copy(
              isLoading = false,
              detail = loaded,
              receipt = ReceiptDocument.fromFinalizedSale(loaded.sale),
              errorMessage = null,
            )
          }
        }
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            isLoading = false,
            errorMessage = e.message ?: "Unable to load transaction details.",
          )
        }
      }
    }
  }

  fun onOpenReceipt() {
    val currentReceipt = _uiState.value.receipt ?: return
    _uiState.update {
      it.copy(
        isReceiptDialogVisible = true,
        receiptFeedback = null,
        isFeedbackError = false,
        receipt = currentReceipt,
      )
    }
  }

  fun onDismissReceipt() {
    _uiState.update { it.copy(isReceiptDialogVisible = false) }
  }

  fun onPrintReceipt() {
    val receipt = _uiState.value.receipt ?: return
    if (_uiState.value.isPrinting) return
    _uiState.update { it.copy(isPrinting = true, receiptFeedback = null, isFeedbackError = false) }
    viewModelScope.launch {
      val result = try {
        receiptPrinter.printReceipt(receipt)
      } catch (e: Exception) {
        ReceiptPrintResult.Failed(e.message ?: "Unable to print receipt right now.")
      }
      when (result) {
        ReceiptPrintResult.Success -> _uiState.update {
          it.copy(
            isPrinting = false,
            receiptFeedback = "Receipt sent to printer.",
            isFeedbackError = false,
          )
        }
        is ReceiptPrintResult.Unavailable -> _uiState.update {
          it.copy(
            isPrinting = false,
            receiptFeedback = result.message,
            isFeedbackError = true,
          )
        }
        is ReceiptPrintResult.Failed -> _uiState.update {
          it.copy(
            isPrinting = false,
            receiptFeedback = result.message,
            isFeedbackError = true,
          )
        }
      }
    }
  }

  fun onShareFeedback(message: String, isError: Boolean) {
    _uiState.update {
      it.copy(
        receiptFeedback = message,
        isFeedbackError = isError,
      )
    }
  }

  fun clearFeedback() {
    _uiState.update {
      it.copy(
        receiptFeedback = null,
        isFeedbackError = false,
      )
    }
  }

  class Factory(
    private val saleId: String,
    private val repository: TransactionHistoryRepository,
    private val activeSession: CashierSession?,
    private val receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return TransactionDetailsViewModel(
        saleId = saleId,
        repository = repository,
        activeSession = activeSession,
        receiptPrinter = receiptPrinter,
      ) as T
    }
  }
}
