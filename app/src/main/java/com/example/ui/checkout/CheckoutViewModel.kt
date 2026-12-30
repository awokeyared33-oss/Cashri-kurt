package com.example.ui.checkout

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.CatalogSeedProvider
import com.example.data.payment.SaleFinalizerRepository
import com.example.domain.auth.CashierSession
import com.example.domain.cart.CartRepository
import com.example.domain.cart.CartSnapshot
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.OrderFinancialBreakdown
import com.example.domain.payment.CashTenderError
import com.example.domain.payment.CashTenderValidationResult
import com.example.domain.payment.CashTenderValidator
import com.example.domain.payment.FailClosedExternalPaymentGateway
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.LocalTransactionReference
import com.example.domain.payment.PaymentGatewayOutcome
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.PaymentMethodGateway
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.receipt.ReceiptPrintResult
import com.example.domain.receipt.ReceiptPrinter
import com.example.domain.receipt.UnconfiguredReceiptPrinter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CheckoutUiState(
  val idempotencyKey: String = LocalTransactionReference.newIdempotencyKey(),
  val cartSnapshot: CartSnapshot = CartSnapshot(),
  val activeSession: CashierSession? = null,
  val activeBusinessId: String = "",
  val selectedMethod: PaymentMethod = PaymentMethod.CASH,
  val cashInput: String = "",
  val tenderValidation: CashTenderValidationResult = CashTenderValidationResult.Invalid(
    error = CashTenderError.EMPTY,
    message = "Enter cash amount received.",
  ),
  val quickCashAmounts: List<Long> = emptyList(),
  val unavailableMethodNotice: String? = null,
  val isSubmitting: Boolean = false,
  val finalizationError: String? = null,
  val completedSale: FinalizedSale? = null,
  val receiptDocument: ReceiptDocument? = null,
  val wasDuplicateResult: Boolean = false,
  val isReceiptDialogVisible: Boolean = false,
  val isPrinting: Boolean = false,
  val receiptFeedback: String? = null,
  val isPrinterError: Boolean = false,
) {
  val breakdown: OrderFinancialBreakdown?
    get() = (cartSnapshot.financialResult as? FinancialCalculationResult.Success)?.breakdown

  val canCompleteCashSale: Boolean
    get() {
      val currentBreakdown = breakdown ?: return false
      return !isSubmitting &&
        completedSale == null &&
        selectedMethod == PaymentMethod.CASH &&
        cartSnapshot.items.isNotEmpty() &&
        cartSnapshot.persistenceError == null &&
        !cartSnapshot.hasUnavailableItems &&
        !cartSnapshot.hasStockIssues &&
        currentBreakdown.isConfigurationComplete &&
        tenderValidation is CashTenderValidationResult.Valid
    }

  val isDebugPreviewSale: Boolean
    get() = activeSession?.isDevelopmentSession == true
}

/**
 * Coordinates the Batch 5 checkout, integer cash tender validation, idempotent sale finalization,
 * printer-independent receipt preview/print state, and clean reset for the next transaction.
 */
class CheckoutViewModel(
  private val cartRepository: CartRepository,
  private val saleFinalizer: SaleFinalizerRepository?,
  private val activeSession: CashierSession?,
  private val receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
  private val paymentGateway: PaymentMethodGateway = FailClosedExternalPaymentGateway,
  private val onSaleCompleted: (() -> Unit)? = null,
) : ViewModel() {

  private val resolvedBusinessId: String = resolveBusinessId(activeSession)

  private val _uiState = MutableStateFlow(
    CheckoutUiState(
      activeSession = activeSession,
      activeBusinessId = resolvedBusinessId,
    ),
  )
  val uiState: StateFlow<CheckoutUiState> = _uiState.asStateFlow()

  @Volatile
  private var submissionInFlight: Boolean = false

  init {
    viewModelScope.launch {
      cartRepository.snapshot.collect { snapshot ->
        _uiState.update { state ->
          if (state.completedSale != null) {
            state.copy(cartSnapshot = snapshot)
          } else {
            val dueMinor = (snapshot.financialResult as? FinancialCalculationResult.Success)
              ?.breakdown?.grandTotalMinor ?: 0L
            val quick = if (snapshot.items.isNotEmpty()) {
              CashTenderValidator.quickCashAmounts(dueMinor, snapshot.currencyConfig)
            } else {
              emptyList()
            }
            val validation = CashTenderValidator.validate(
              rawInput = state.cashInput,
              amountDueMinor = dueMinor,
              currencyConfig = snapshot.currencyConfig,
            )
            state.copy(
              cartSnapshot = snapshot,
              quickCashAmounts = quick,
              tenderValidation = validation,
              activeBusinessId = resolvedBusinessId.ifBlank { snapshot.businessId },
            )
          }
        }
      }
    }
  }

  fun onPaymentMethodSelected(method: PaymentMethod) {
    if (method == PaymentMethod.CASH) {
      _uiState.update {
        it.copy(
          selectedMethod = PaymentMethod.CASH,
          unavailableMethodNotice = null,
          finalizationError = null,
        )
      }
      return
    }
    val outcome = paymentGateway.checkAvailability(method)
    val notice = when (outcome) {
      is PaymentGatewayOutcome.Unavailable -> outcome.reason
    }
    _uiState.update {
      it.copy(
        unavailableMethodNotice = "${method.displayLabel}: $notice",
      )
    }
  }

  fun onCashInputChanged(raw: String) {
    // Allow digits and at most one decimal point for smooth numeric typing; reject control chars.
    if (raw.length > 20) return
    val sanitized = raw.filter { it.isDigit() || it == '.' || it == '-' || it == ',' }
    _uiState.update { state ->
      val dueMinor = state.breakdown?.grandTotalMinor ?: 0L
      val validation = CashTenderValidator.validate(
        rawInput = sanitized,
        amountDueMinor = dueMinor,
        currencyConfig = state.cartSnapshot.currencyConfig,
      )
      state.copy(
        cashInput = sanitized,
        tenderValidation = validation,
        finalizationError = null,
      )
    }
  }

  fun onQuickCashSelected(amountMinor: Long) {
    val currency = _uiState.value.cartSnapshot.currencyConfig
    val formatted = CashTenderValidator.formatEditableMinor(amountMinor, currency)
    onCashInputChanged(formatted)
  }

  fun onClearCashInput() {
    onCashInputChanged("")
  }

  fun onCompleteCashSale() {
    if (submissionInFlight) return
    val snapshotState = _uiState.value
    if (snapshotState.completedSale != null) return

    val finalizer = saleFinalizer
    if (finalizer == null) {
      _uiState.update {
        it.copy(finalizationError = "Sale storage is not configured on this screen.")
      }
      return
    }

    val breakdown = snapshotState.breakdown
    if (breakdown == null) {
      _uiState.update {
        it.copy(finalizationError = "Order financial breakdown is unavailable.")
      }
      return
    }
    if (!breakdown.isConfigurationComplete) {
      _uiState.update {
        it.copy(
          finalizationError = "Authoritative tax and rounding rules must be configured before completing sales.",
        )
      }
      return
    }

    val validTender = snapshotState.tenderValidation as? CashTenderValidationResult.Valid
    if (validTender == null) {
      _uiState.update {
        it.copy(finalizationError = (snapshotState.tenderValidation as? CashTenderValidationResult.Invalid)?.message)
      }
      return
    }

    submissionInFlight = true
    _uiState.update { it.copy(isSubmitting = true, finalizationError = null) }

    val request = SaleFinalizationRequest(
      idempotencyKey = snapshotState.idempotencyKey,
      activeSession = snapshotState.activeSession,
      activeBusinessId = snapshotState.activeBusinessId.ifBlank { snapshotState.cartSnapshot.businessId },
      cartItems = snapshotState.cartSnapshot.items,
      currencyConfig = snapshotState.cartSnapshot.currencyConfig,
      taxConfiguration = snapshotState.cartSnapshot.taxConfiguration,
      discountSpec = snapshotState.cartSnapshot.activeDiscount,
      paymentMethod = PaymentMethod.CASH,
      cashReceivedMinor = validTender.amountReceivedMinor,
      expectedBreakdown = breakdown,
      roundingMode = snapshotState.cartSnapshot.roundingMode,
    )

    viewModelScope.launch {
      try {
        when (val result = finalizer.finalizeCashSale(request)) {
          is SaleFinalizationResult.Success -> {
            _uiState.update {
              it.copy(
                isSubmitting = false,
                finalizationError = null,
                completedSale = result.sale,
                receiptDocument = result.receipt,
                wasDuplicateResult = result.wasDuplicate,
              )
            }
            if (!result.wasDuplicate && !snapshotState.isDebugPreviewSale) {
              onSaleCompleted?.invoke()
            }
          }

          is SaleFinalizationResult.Failure -> {
            _uiState.update {
              it.copy(
                isSubmitting = false,
                finalizationError = result.message,
              )
            }
          }
        }
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            isSubmitting = false,
            finalizationError = e.message ?: "Unable to complete sale. Your cart was kept safely.",
          )
        }
      } finally {
        submissionInFlight = false
      }
    }
  }

  fun onShowReceiptPreview() {
    if (_uiState.value.receiptDocument == null) return
    _uiState.update { it.copy(isReceiptDialogVisible = true) }
  }

  fun onDismissReceiptPreview() {
    _uiState.update { it.copy(isReceiptDialogVisible = false) }
  }

  fun onPrintReceipt() {
    val receipt = _uiState.value.receiptDocument ?: return
    if (_uiState.value.isPrinting) return
    _uiState.update { it.copy(isPrinting = true, receiptFeedback = null, isPrinterError = false) }

    viewModelScope.launch {
      val result = try {
        receiptPrinter.printReceipt(receipt)
      } catch (e: Exception) {
        ReceiptPrintResult.Failed(e.message ?: "Printer error occurred. Your sale remains saved.")
      }
      _uiState.update {
        when (result) {
          ReceiptPrintResult.Success -> it.copy(
            isPrinting = false,
            receiptFeedback = "Receipt sent to printer.",
            isPrinterError = false,
          )
          is ReceiptPrintResult.Unavailable -> it.copy(
            isPrinting = false,
            receiptFeedback = result.message,
            isPrinterError = true,
          )
          is ReceiptPrintResult.Failed -> it.copy(
            isPrinting = false,
            receiptFeedback = result.message,
            isPrinterError = true,
          )
        }
      }
    }
  }

  fun onShareFeedback(message: String, isError: Boolean) {
    _uiState.update {
      it.copy(
        receiptFeedback = message,
        isPrinterError = isError,
      )
    }
  }

  fun clearReceiptFeedback() {
    _uiState.update { it.copy(receiptFeedback = null, isPrinterError = false) }
  }

  fun resetForNewCheckout() {
    submissionInFlight = false
    val currentCart = cartRepository.snapshot.value
    val dueMinor = (currentCart.financialResult as? FinancialCalculationResult.Success)
      ?.breakdown?.grandTotalMinor ?: 0L
    _uiState.value = CheckoutUiState(
      idempotencyKey = LocalTransactionReference.newIdempotencyKey(),
      cartSnapshot = currentCart,
      activeSession = activeSession,
      activeBusinessId = resolvedBusinessId.ifBlank { currentCart.businessId },
      quickCashAmounts = if (currentCart.items.isNotEmpty()) {
        CashTenderValidator.quickCashAmounts(dueMinor, currentCart.currencyConfig)
      } else {
        emptyList()
      },
      tenderValidation = CashTenderValidator.validate("", dueMinor, currentCart.currencyConfig),
    )
  }

  private fun resolveBusinessId(session: CashierSession?): String {
    if (session == null) return ""
    if (session.isDevelopmentSession && CatalogSeedProvider.isDebugSeedSupported) {
      return CatalogSeedProvider.DEBUG_PREVIEW_BUSINESS_ID
    }
    return session.businessId.orEmpty()
  }

  class Factory(
    private val cartRepository: CartRepository,
    private val saleFinalizer: SaleFinalizerRepository?,
    private val activeSession: CashierSession?,
    private val receiptPrinter: ReceiptPrinter = UnconfiguredReceiptPrinter,
    private val paymentGateway: PaymentMethodGateway = FailClosedExternalPaymentGateway,
    private val onSaleCompleted: (() -> Unit)? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return CheckoutViewModel(
        cartRepository = cartRepository,
        saleFinalizer = saleFinalizer,
        activeSession = activeSession,
        receiptPrinter = receiptPrinter,
        paymentGateway = paymentGateway,
        onSaleCompleted = onSaleCompleted,
      ) as T
    }
  }
}
