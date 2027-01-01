package com.example.ui.operations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.AuditAndEventDao
import com.example.data.local.CatalogDao
import com.example.data.local.CustomerEntity
import com.example.data.local.CustomerRepository
import com.example.data.local.DailyRollupRebuilder
import com.example.data.local.InventoryAdjustmentResult
import com.example.data.local.InventoryLedgerRepository
import com.example.data.local.InventoryMovementDao
import com.example.data.local.InventoryMovementEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.RefundDao
import com.example.data.local.RefundEntity
import com.example.data.local.RefundLineRequest
import com.example.data.local.RefundOperationResult
import com.example.data.local.RefundRepository
import com.example.data.local.SaleDao
import com.example.data.local.SecurityAuditLogEntity
import com.example.data.local.StockTransferDao
import com.example.data.local.StockTransferEntity
import com.example.data.local.StockTransferRepository
import com.example.data.local.StockTransferResult
import com.example.data.local.TransferLineRequest
import com.example.domain.auth.CashierSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class OperationsTab(val label: String) {
  REFUNDS("Refunds"),
  TRANSFERS("Transfers"),
  INVENTORY("Ledger"),
  CUSTOMERS("Customers"),
  AUDIT("Audit"),
}

data class OperationsUiState(
  val activeTab: OperationsTab = OperationsTab.REFUNDS,
  val isLoading: Boolean = false,
  val statusMessage: String? = null,
  val isError: Boolean = false,
  val recentSales: List<LocalSaleEntity> = emptyList(),
  val selectedSaleId: String? = null,
  val selectedSaleItems: List<LocalSaleItemEntity> = emptyList(),
  val recentRefunds: List<RefundEntity> = emptyList(),
  val products: List<LocalProductEntity> = emptyList(),
  val selectedProductId: String? = null,
  val recentMovements: List<InventoryMovementEntity> = emptyList(),
  val transfers: List<StockTransferEntity> = emptyList(),
  val customers: List<CustomerEntity> = emptyList(),
  val customerSearch: String = "",
  val auditLogs: List<SecurityAuditLogEntity> = emptyList(),
  val lastRebuiltDayCount: Int? = null,
)

/**
 * Coordinates real production workflows for all 7 Hardened V3 business repositories:
 * Refunds/Voids, Stock Transfers, Inventory Ledger, Customers, Security Audit Viewer,
 * Business Event recording (invoked atomically by repos), and Daily Rollup Rebuild.
 */
class OperationsViewModel(
  private val activeSession: CashierSession?,
  private val refundRepository: RefundRepository?,
  private val stockTransferRepository: StockTransferRepository?,
  private val inventoryLedgerRepository: InventoryLedgerRepository?,
  private val customerRepository: CustomerRepository?,
  private val dailyRollupRebuilder: DailyRollupRebuilder?,
  private val saleDao: SaleDao?,
  private val catalogDao: CatalogDao?,
  private val refundDao: RefundDao?,
  private val stockTransferDao: StockTransferDao?,
  private val inventoryMovementDao: InventoryMovementDao?,
  private val auditAndEventDao: AuditAndEventDao?,
  initialSaleId: String? = null,
  initialTab: OperationsTab = OperationsTab.REFUNDS,
) : ViewModel() {

  private val businessId: String = activeSession?.businessId?.trim().orEmpty()
  private val staffId: String = activeSession?.cashierId?.trim().orEmpty().ifBlank { "CASHIER" }
  private val staffName: String = activeSession?.displayName?.trim().orEmpty().ifBlank { "Cashier" }
  private val staffRole: String = activeSession?.role?.trim().orEmpty().ifBlank { "CASHIER" }
  private val deviceId: String = "CASHIER-POS"

  private val _uiState = MutableStateFlow(
    OperationsUiState(
      activeTab = initialTab,
      selectedSaleId = initialSaleId,
    ),
  )
  val uiState: StateFlow<OperationsUiState> = _uiState.asStateFlow()

  init {
    refreshAll()
  }

  fun selectTab(tab: OperationsTab) {
    _uiState.update { it.copy(activeTab = tab, statusMessage = null, isError = false) }
    refreshAll()
  }

  fun refreshAll() {
    if (businessId.isEmpty()) return
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true) }
      runCatching {
        val sales = saleDao?.getRecentSales(businessId, limit = 50).orEmpty()
        val refunds = refundDao?.getRecentRefunds(businessId, limit = 50).orEmpty()
        val products = catalogDao?.getAllActiveProducts(businessId, limit = 200).orEmpty()
        val transfers = stockTransferDao?.getRecentTransfers(businessId, limit = 50).orEmpty()
        val query = _uiState.value.customerSearch
        val customers = customerRepository?.searchActive(businessId, query, limit = 50).orEmpty()
        val audits = auditAndEventDao?.getRecentAuditLogs(businessId, limit = 100).orEmpty()

        val selectedSale = _uiState.value.selectedSaleId ?: sales.firstOrNull()?.saleId
        val saleItems = if (selectedSale != null) {
          saleDao?.getSaleItems(businessId, selectedSale).orEmpty()
        } else {
          emptyList()
        }

        val selectedProd = _uiState.value.selectedProductId ?: products.firstOrNull()?.id
        val movements = if (selectedProd != null) {
          inventoryMovementDao?.getRecentForProduct(businessId, selectedProd, limit = 50).orEmpty()
        } else {
          emptyList()
        }

        _uiState.update {
          it.copy(
            isLoading = false,
            recentSales = sales,
            selectedSaleId = selectedSale,
            selectedSaleItems = saleItems,
            recentRefunds = refunds,
            products = products,
            selectedProductId = selectedProd,
            recentMovements = movements,
            transfers = transfers,
            customers = customers,
            auditLogs = audits,
          )
        }
      }.onFailure { err ->
        _uiState.update {
          it.copy(isLoading = false, statusMessage = err.message ?: "Unable to load operations data.", isError = true)
        }
      }
    }
  }

  fun selectSale(saleId: String) {
    _uiState.update { it.copy(selectedSaleId = saleId, statusMessage = null, isError = false) }
    viewModelScope.launch {
      val items = runCatching { saleDao?.getSaleItems(businessId, saleId).orEmpty() }.getOrDefault(emptyList())
      _uiState.update { it.copy(selectedSaleItems = items) }
    }
  }

  fun selectProduct(productId: String) {
    _uiState.update { it.copy(selectedProductId = productId, statusMessage = null, isError = false) }
    viewModelScope.launch {
      val movs = runCatching {
        inventoryMovementDao?.getRecentForProduct(businessId, productId, limit = 50).orEmpty()
      }.getOrDefault(emptyList())
      _uiState.update { it.copy(recentMovements = movs) }
    }
  }

  fun submitRefundOrVoid(
    recordType: String,
    reason: String,
    lines: List<RefundLineRequest>,
  ) {
    val repo = refundRepository ?: return
    val saleId = _uiState.value.selectedSaleId ?: return
    if (reason.isBlank()) {
      setFeedback("Enter a reason before processing a refund or void.", isError = true)
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true) }
      val result = repo.recordRefundOrVoid(
        businessId = businessId,
        idempotencyKey = "ui-rfd-${UUID.randomUUID()}",
        originalSaleId = saleId,
        recordType = recordType,
        lines = lines,
        reason = reason.trim(),
        authorizedByStaffId = staffId,
        authorizedByStaffName = staffName,
        authorizedByRole = staffRole,
        deviceId = deviceId,
      )
      when (result) {
        is RefundOperationResult.Success -> {
          setFeedback("Recorded ${result.refund.recordType} (${result.refund.refundReference}).", isError = false)
          refreshAll()
        }
        is RefundOperationResult.Failure -> setFeedback(result.reason, isError = true)
      }
    }
  }

  fun createTransfer(sourceLocation: String, destinationLocation: String, productId: String, quantity: Int, notes: String) {
    val repo = stockTransferRepository ?: return
    val prod = _uiState.value.products.firstOrNull { it.id == productId }
    if (prod == null || quantity <= 0) {
      setFeedback("Select a product and enter a positive quantity.", isError = true)
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true) }
      val res = repo.createTransfer(
        businessId = businessId,
        idempotencyKey = "ui-trf-${UUID.randomUUID()}",
        sourceLocationId = sourceLocation.trim().ifBlank { "MAIN_STORE" },
        destinationLocationId = destinationLocation.trim().ifBlank { "KITCHEN" },
        requestedByStaffId = staffId,
        requestedByStaffName = staffName,
        lines = listOf(TransferLineRequest(productId = prod.id, productName = prod.name, requestedQuantity = quantity, notes = notes)),
        notes = notes.trim(),
      )
      handleTransferResult(res, "Transfer created.")
    }
  }

  fun authorizeTransfer(transferId: String) {
    val repo = stockTransferRepository ?: return
    viewModelScope.launch {
      val res = repo.authorizeTransfer(businessId, transferId, staffId, staffRole, staffName, deviceId)
      handleTransferResult(res, "Transfer authorized.")
    }
  }

  fun dispatchTransfer(transferId: String) {
    val repo = stockTransferRepository ?: return
    viewModelScope.launch {
      val res = repo.dispatchTransfer(businessId, transferId, staffId, staffRole, staffName, deviceId)
      handleTransferResult(res, "Transfer dispatched.")
    }
  }

  fun receiveTransfer(transferId: String, quantityOverride: Int? = null) {
    val repo = stockTransferRepository ?: return
    viewModelScope.launch {
      val items = stockTransferDao?.getItems(businessId, transferId).orEmpty()
      val receivedMap = items.associate { item ->
        val maxRecv = (item.dispatchedQuantity - item.receivedQuantity).coerceAtLeast(0)
        val recv = if (quantityOverride != null) quantityOverride.coerceIn(0, maxRecv) else maxRecv
        item.transferItemId to recv
      }
      val res = repo.receiveTransfer(businessId, transferId, receivedMap, staffId, staffRole, staffName, deviceId)
      handleTransferResult(res, "Transfer received.")
    }
  }

  fun rejectTransfer(transferId: String, reason: String) {
    val repo = stockTransferRepository ?: return
    viewModelScope.launch {
      val res = repo.rejectTransfer(businessId, transferId, reason.ifBlank { "Rejected by Cashier" }, staffId, staffRole, staffName, deviceId)
      handleTransferResult(res, "Transfer rejected.")
    }
  }

  fun reverseTransfer(transferId: String, reason: String) {
    val repo = stockTransferRepository ?: return
    viewModelScope.launch {
      val res = repo.reverseDispatchedTransfer(businessId, transferId, reason.ifBlank { "Reversed by Cashier" }, staffId, staffRole, staffName, deviceId)
      handleTransferResult(res, "Transfer reversed.")
    }
  }

  private fun handleTransferResult(res: StockTransferResult, successMsg: String) {
    when (res) {
      is StockTransferResult.Success -> {
        setFeedback("$successMsg (${res.transfer.transferReference})", isError = false)
        refreshAll()
      }
      is StockTransferResult.Failure -> setFeedback(res.reason, isError = true)
    }
  }

  fun recordInventoryAdjustment(productId: String, movementType: String, quantityDelta: Int, reason: String) {
    val repo = inventoryLedgerRepository ?: return
    if (quantityDelta == 0 || reason.isBlank()) {
      setFeedback("Enter a non-zero quantity delta and reason.", isError = true)
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true) }
      val txId = "adj_${UUID.randomUUID().toString().take(8)}"
      val res = repo.recordStockAdjustment(
        businessId = businessId,
        productId = productId,
        movementType = movementType,
        quantityDelta = quantityDelta,
        sourceTransactionType = "MANUAL_LEDGER",
        sourceTransactionId = txId,
        staffId = staffId,
        staffName = staffName,
        reason = reason.trim(),
        idempotencyKey = "ui-adj-${UUID.randomUUID()}",
      )
      when (res) {
        is InventoryAdjustmentResult.Applied -> {
          setFeedback("Ledger updated: ${res.movement.quantityBefore} -> ${res.movement.quantityAfter}.", isError = false)
          refreshAll()
        }
        is InventoryAdjustmentResult.Rejected -> setFeedback(res.reason, isError = true)
      }
    }
  }

  fun updateCustomerSearch(query: String) {
    _uiState.update { it.copy(customerSearch = query) }
    viewModelScope.launch {
      val results = customerRepository?.searchActive(businessId, query, limit = 50).orEmpty()
      _uiState.update { it.copy(customers = results) }
    }
  }

  fun createCustomer(fullName: String, phoneRaw: String, notes: String) {
    val repo = customerRepository ?: return
    if (fullName.isBlank() && phoneRaw.isBlank()) {
      setFeedback("Enter a customer name or phone number.", isError = true)
      return
    }
    viewModelScope.launch {
      val created = repo.findOrCreateByPhone(
        businessId = businessId,
        fullName = fullName,
        phoneRaw = phoneRaw,
        notes = notes.takeIf { it.isNotBlank() },
      )
      setFeedback("Saved customer: ${created.fullName} (${created.phoneNormalized.ifBlank { "no phone" }}).", isError = false)
      refreshAll()
    }
  }

  fun mergeCustomers(sourceCustomerId: String, targetCustomerId: String) {
    val repo = customerRepository ?: return
    if (sourceCustomerId == targetCustomerId) {
      setFeedback("Select two different customers to merge.", isError = true)
      return
    }
    viewModelScope.launch {
      val ok = repo.mergeDuplicates(businessId, sourceCustomerId, targetCustomerId, staffId, staffRole, staffName, deviceId)
      if (ok) {
        setFeedback("Merged duplicate customer records.", isError = false)
        refreshAll()
      } else {
        setFeedback("Unable to merge selected customers.", isError = true)
      }
    }
  }

  fun rebuildDailyRollups() {
    val rebuilder = dailyRollupRebuilder ?: return
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true) }
      runCatching { rebuilder.rebuildForBusiness(businessId) }
        .onSuccess { count ->
          _uiState.update { it.copy(lastRebuiltDayCount = count) }
          setFeedback("Rebuilt $count Ethiopia business-day rollup buckets.", isError = false)
          refreshAll()
        }
        .onFailure { err ->
          setFeedback(err.message ?: "Rollup rebuild failed.", isError = true)
        }
    }
  }

  private fun setFeedback(message: String, isError: Boolean) {
    _uiState.update { it.copy(isLoading = false, statusMessage = message, isError = isError) }
  }

  class Factory(
    private val activeSession: CashierSession?,
    private val refundRepository: RefundRepository?,
    private val stockTransferRepository: StockTransferRepository?,
    private val inventoryLedgerRepository: InventoryLedgerRepository?,
    private val customerRepository: CustomerRepository?,
    private val dailyRollupRebuilder: DailyRollupRebuilder?,
    private val saleDao: SaleDao?,
    private val catalogDao: CatalogDao?,
    private val refundDao: RefundDao?,
    private val stockTransferDao: StockTransferDao?,
    private val inventoryMovementDao: InventoryMovementDao?,
    private val auditAndEventDao: AuditAndEventDao?,
    private val initialSaleId: String? = null,
    private val initialTab: OperationsTab = OperationsTab.REFUNDS,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = OperationsViewModel(
      activeSession = activeSession,
      refundRepository = refundRepository,
      stockTransferRepository = stockTransferRepository,
      inventoryLedgerRepository = inventoryLedgerRepository,
      customerRepository = customerRepository,
      dailyRollupRebuilder = dailyRollupRebuilder,
      saleDao = saleDao,
      catalogDao = catalogDao,
      refundDao = refundDao,
      stockTransferDao = stockTransferDao,
      inventoryMovementDao = inventoryMovementDao,
      auditAndEventDao = auditAndEventDao,
      initialSaleId = initialSaleId,
      initialTab = initialTab,
    ) as T
  }
}
