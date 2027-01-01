package com.example.ui.qr

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.qr.DiscoveredQrHost
import com.example.data.qr.QrHostController
import com.example.data.qr.QrHostStatus
import com.example.data.qr.QrLocalNetworkHelper
import com.example.data.qr.QrNsdManagerHelper
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrRepoResult
import com.example.data.qr.QrTokenStorage
import com.example.data.qr.WaiterHostConnectionConfig
import com.example.data.qr.WaiterRemoteClient
import com.example.data.qr.WaiterRemoteResult
import com.example.domain.auth.CashierSession
import com.example.domain.payment.CashTenderValidator
import com.example.domain.qr.CustomerOrder
import com.example.domain.qr.DiningTable
import com.example.domain.qr.LocalStaffAccount
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.QrRoleAccessPolicy
import com.example.domain.qr.StaffRole
import com.example.domain.receipt.ReceiptDocument
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class QrAdminTab(val label: String) {
  ORDERS("Orders"),
  TABLES("Tables & QR"),
  STAFF("Staff"),
  SERVER("Server"),
}

enum class QrOrderFilter(val label: String) {
  ACTIVE("Active"),
  PENDING("Pending"),
  ALL("All"),
  COMPLETED("Completed"),
}

data class QrOrderingUiState(
  val activeTab: QrAdminTab = QrAdminTab.ORDERS,
  val orderFilter: QrOrderFilter = QrOrderFilter.ACTIVE,
  val businessId: String = "",
  val orders: List<CustomerOrder> = emptyList(),
  val tables: List<DiningTable> = emptyList(),
  val staffAccounts: List<LocalStaffAccount> = emptyList(),
  val hostStatus: QrHostStatus = QrHostStatus(),
  val staffTokenMasked: Boolean = true,
  val staffToken: String = "",
  val isBusy: Boolean = false,
  val isRemoteWaiterMode: Boolean = false,
  val remoteHostConfig: WaiterHostConnectionConfig = WaiterHostConnectionConfig(),
  val remoteConnectionLabel: String = "",
  val isDiscoveringHosts: Boolean = false,
  val discoveredHosts: List<DiscoveredQrHost> = emptyList(),
  val feedbackMessage: String? = null,
  val isFeedbackError: Boolean = false,
  val settlingOrder: CustomerOrder? = null,
  val settleCashInput: String = "",
  val settleReceipt: ReceiptDocument? = null,
  val reportingPaymentOrder: CustomerOrder? = null,
  val selectedQrTable: DiningTable? = null,
) {
  val filteredOrders: List<CustomerOrder>
    get() = when (orderFilter) {
      QrOrderFilter.ACTIVE -> orders.filter { !it.status.isTerminal }
      QrOrderFilter.PENDING -> orders.filter { it.status == QrOrderStatus.PENDING }
      QrOrderFilter.COMPLETED -> orders.filter { it.status == QrOrderStatus.COMPLETED }
      QrOrderFilter.ALL -> orders
    }

  val pendingCount: Int
    get() = orders.count { it.status == QrOrderStatus.PENDING }

  val reportedUnpaidCount: Int
    get() = orders.count { it.paymentReportedByWaiter && it.paymentStatus.name == "UNPAID" && !it.status.isTerminal }

  val selectedQrHttpUrl: String
    get() {
      val table = selectedQrTable ?: return ""
      val ip = hostStatus.primaryIp.ifBlank { QrLocalNetworkHelper.primaryLocalIpv4() }
      return QrCryptoHelper.buildTableHttpUrl(ip, hostStatus.boundPort, table)
    }

  val selectedQrDeepLink: String
    get() = selectedQrTable?.let { QrCryptoHelper.buildTableDeepLink(it) }.orEmpty()
}

class QrOrderingViewModel(
  private val activeSession: CashierSession?,
  private val repository: QrOrderingRepository?,
  private val hostController: QrHostController?,
  private val waiterRemoteClient: WaiterRemoteClient?,
  private val tokenStorage: QrTokenStorage?,
  private val nsdHelper: QrNsdManagerHelper? = null,
) : ViewModel() {

  private val resolvedBusinessId: String =
    activeSession?.businessId?.trim()?.takeIf { it.isNotEmpty() }
      ?: tokenStorage?.loadWaiterHostConfig()?.businessId?.trim().orEmpty()

  private val isWaiter = QrRoleAccessPolicy.isWaiterSession(activeSession)
  private val initialRemoteConfig = tokenStorage?.loadWaiterHostConfig() ?: WaiterHostConnectionConfig()
  private val initialRemoteMode = isWaiter &&
    initialRemoteConfig.host.isNotBlank() &&
    initialRemoteConfig.staffSessionToken.isNotBlank()

  private val _uiState = MutableStateFlow(
    QrOrderingUiState(
      businessId = resolvedBusinessId,
      isRemoteWaiterMode = initialRemoteMode,
      remoteHostConfig = initialRemoteConfig,
      remoteConnectionLabel = if (initialRemoteMode) {
        "Connected to ${initialRemoteConfig.host}:${initialRemoteConfig.port}"
      } else {
        ""
      },
      staffToken = if (!isWaiter && resolvedBusinessId.isNotBlank() && tokenStorage != null) {
        tokenStorage.getOrCreateStaffToken(resolvedBusinessId)
      } else {
        ""
      },
    ),
  )
  val uiState: StateFlow<QrOrderingUiState> = _uiState.asStateFlow()

  private var pollingJob: Job? = null

  init {
    hostController?.let { ctrl ->
      viewModelScope.launch {
        ctrl.status.collect { status ->
          _uiState.update { it.copy(hostStatus = status) }
        }
      }
    }

    if (initialRemoteMode) {
      startRemoteOrderPolling()
    } else if (repository != null && resolvedBusinessId.isNotBlank()) {
      observeLocalStreams(resolvedBusinessId)
    }
  }

  private fun observeLocalStreams(biz: String) {
    val repo = repository ?: return
    viewModelScope.launch {
      repo.observeOrders(biz).collect { allOrders ->
        val visible = if (isWaiter && activeSession != null) {
          allOrders.filter { it.assignedWaiterId == null || it.assignedWaiterId == activeSession.cashierId }
        } else {
          allOrders
        }
        _uiState.update { it.copy(orders = visible) }
      }
    }
    if (!isWaiter) {
      viewModelScope.launch {
        runCatching { repo.reconcilePendingSettlements(biz) }
      }
      viewModelScope.launch {
        repo.observeTables(biz).collect { tables ->
          _uiState.update { it.copy(tables = tables) }
        }
      }
      viewModelScope.launch {
        repo.observeStaffAccounts(biz).collect { staff ->
          _uiState.update { it.copy(staffAccounts = staff) }
        }
      }
    }
  }

  // --- Navigation & UI Toggles ---

  fun selectTab(tab: QrAdminTab) {
    _uiState.update { it.copy(activeTab = tab) }
  }

  fun selectOrderFilter(filter: QrOrderFilter) {
    _uiState.update { it.copy(orderFilter = filter) }
  }

  fun clearFeedback() {
    _uiState.update { it.copy(feedbackMessage = null, isFeedbackError = false) }
  }

  fun toggleStaffTokenVisibility() {
    _uiState.update { it.copy(staffTokenMasked = !it.staffTokenMasked) }
  }

  fun openTableQrModal(table: DiningTable) {
    _uiState.update { it.copy(selectedQrTable = table) }
  }

  fun closeTableQrModal() {
    _uiState.update { it.copy(selectedQrTable = null) }
  }

  fun openSettleDialog(order: CustomerOrder) {
    if (isWaiter) {
      postError("Waiter accounts cannot approve or process payments.")
      return
    }
    val initialMajor = String.format(java.util.Locale.US, "%.2f", order.totalMinor.toDouble() / 100.0)
    _uiState.update { it.copy(settlingOrder = order, settleCashInput = initialMajor) }
  }

  fun dismissSettleDialog() {
    _uiState.update { it.copy(settlingOrder = null, settleCashInput = "") }
  }

  fun onSettleCashInputChange(raw: String) {
    _uiState.update { it.copy(settleCashInput = raw.filter { ch -> ch.isDigit() || ch == '.' }.take(12)) }
  }

  fun dismissSettleReceipt() {
    _uiState.update { it.copy(settleReceipt = null) }
  }

  fun openReportPaymentDialog(order: CustomerOrder) {
    _uiState.update { it.copy(reportingPaymentOrder = order) }
  }

  fun dismissReportPaymentDialog() {
    _uiState.update { it.copy(reportingPaymentOrder = null) }
  }

  // --- Server Lifecycle & Staff Token (Cashier Only) ---

  fun startQrServer() {
    if (isWaiter) return
    val biz = _uiState.value.businessId
    if (biz.isBlank()) {
      postError("A verified business ID is required to host QR ordering.")
      return
    }
    hostController?.startHosting(businessId = biz)
    _uiState.update {
      it.copy(staffToken = tokenStorage?.getOrCreateStaffToken(biz).orEmpty())
    }
    postSuccess("QR ordering server started on port ${QrOrderingContract.QR_ORDERING_DEFAULT_PORT}.")
  }

  fun stopQrServer() {
    if (isWaiter) return
    hostController?.stopHosting(persistDisabled = true)
    postSuccess("QR ordering server stopped.")
  }

  fun refreshNetworkAddress() {
    hostController?.onNetworkChanged()
    val ip = QrLocalNetworkHelper.primaryLocalIpv4()
    postSuccess("Network refreshed • Local IP: $ip")
  }

  fun rotateStaffToken() {
    if (isWaiter) return
    val biz = _uiState.value.businessId
    val repo = repository ?: return
    if (biz.isBlank()) return
    val next = repo.rotateStaffToken(biz)
    _uiState.update { it.copy(staffToken = next, staffTokenMasked = false) }
    postSuccess("Staff pairing token rotated. Re-pair remote Waiter phones.")
  }

  // --- Dining Tables & QR Rotation (Cashier Only) ---

  fun createTable(displayName: String, zoneLabel: String, assignedWaiterId: String?) {
    val repo = repository ?: return
    val biz = _uiState.value.businessId
    viewModelScope.launch {
      setBusy(true)
      when (val res = repo.createDiningTable(activeSession, biz, displayName, zoneLabel, assignedWaiterId)) {
        is QrRepoResult.Success -> postSuccess("Added ${res.value.displayName}.")
        is QrRepoResult.Error -> postError(res.message)
      }
      setBusy(false)
    }
  }

  fun rotateTableQr(table: DiningTable) {
    val repo = repository ?: return
    viewModelScope.launch {
      setBusy(true)
      when (val res = repo.rotateTableQrSecret(activeSession, table.businessId, table.tableId)) {
        is QrRepoResult.Success -> {
          _uiState.update {
            if (it.selectedQrTable?.tableId == table.tableId) {
              it.copy(selectedQrTable = res.value)
            } else {
              it
            }
          }
          postSuccess("Rotated QR for ${res.value.displayName} (v${res.value.qrVersion}). Old stickers are revoked.")
        }
        is QrRepoResult.Error -> postError(res.message)
      }
      setBusy(false)
    }
  }

  fun toggleTableActive(table: DiningTable, active: Boolean) {
    val repo = repository ?: return
    viewModelScope.launch {
      when (val res = repo.setTableActive(activeSession, table.businessId, table.tableId, active)) {
        is QrRepoResult.Success -> postSuccess("${table.displayName} ${if (active) "activated" else "paused"}.")
        is QrRepoResult.Error -> postError(res.message)
      }
    }
  }

  fun assignWaiterToTable(table: DiningTable, waiterId: String?) {
    val repo = repository ?: return
    viewModelScope.launch {
      when (val res = repo.assignWaiterToTable(activeSession, table.businessId, table.tableId, waiterId)) {
        is QrRepoResult.Success -> postSuccess("Waiter assignment updated for ${table.displayName}.")
        is QrRepoResult.Error -> postError(res.message)
      }
    }
  }

  // --- Staff Accounts (Cashier Only) ---

  fun saveStaffAccount(
    staffId: String,
    displayName: String,
    role: StaffRole,
    pinText: String,
  ) {
    val repo = repository ?: return
    val biz = _uiState.value.businessId
    viewModelScope.launch {
      setBusy(true)
      val pinChars = pinText.toCharArray()
      when (val res = repo.createOrUpdateStaffAccount(activeSession, biz, staffId, displayName, role, pinChars)) {
        is QrRepoResult.Success -> postSuccess("Saved ${res.value.role.displayLabel} account: ${res.value.displayName}.")
        is QrRepoResult.Error -> postError(res.message)
      }
      setBusy(false)
    }
  }

  fun deactivateStaffAccount(staffId: String) {
    val repo = repository ?: return
    val biz = _uiState.value.businessId
    viewModelScope.launch {
      when (val res = repo.deactivateStaffAccount(activeSession, biz, staffId)) {
        is QrRepoResult.Success -> postSuccess("Staff account deactivated and active sessions revoked.")
        is QrRepoResult.Error -> postError(res.message)
      }
    }
  }

  // --- Order Status Transitions (Both Roles, Strictly Enforced) ---

  fun advanceOrderStatus(order: CustomerOrder, nextStatus: QrOrderStatus, note: String = "") {
    val session = activeSession ?: return
    val actorRole = StaffRole.fromRoleLabel(session.role)
    if (_uiState.value.isRemoteWaiterMode) {
      val client = waiterRemoteClient ?: return
      val cfg = _uiState.value.remoteHostConfig
      viewModelScope.launch {
        setBusy(true)
        when (val res = client.advanceOrderStatus(cfg, order.orderId, nextStatus, session.displayName, note = note)) {
          is WaiterRemoteResult.Success -> {
            replaceOrderInState(res.value)
            postSuccess("${order.tableNameSnapshot}: ${nextStatus.displayLabel}")
          }
          is WaiterRemoteResult.Failure -> postError(res.message)
        }
        setBusy(false)
      }
      return
    }
    val repo = repository ?: return
    viewModelScope.launch {
      setBusy(true)
      val res = repo.advanceOrderStatus(
        businessId = order.businessId,
        orderId = order.orderId,
        newStatus = nextStatus,
        actorRole = actorRole,
        actorStaffId = session.cashierId,
        actorName = session.displayName,
        deviceId = if (isWaiter) "WAITER-LOCAL" else "CASHIER-POS",
        note = note,
      )
      when (res) {
        is QrRepoResult.Success -> postSuccess("${order.tableNameSnapshot}: ${nextStatus.displayLabel}")
        is QrRepoResult.Error -> postError(res.message)
      }
      setBusy(false)
    }
  }

  // --- Waiter Payment Report (NEVER Marks PAID or Settles POS) ---

  fun submitPaymentReport(order: CustomerOrder, methodLabel: String, note: String) {
    val session = activeSession ?: return
    if (_uiState.value.isRemoteWaiterMode) {
      val client = waiterRemoteClient ?: return
      val cfg = _uiState.value.remoteHostConfig
      viewModelScope.launch {
        setBusy(true)
        when (val res = client.reportPaymentCollected(cfg, order.orderId, methodLabel, order.totalMinor, note)) {
          is WaiterRemoteResult.Success -> {
            replaceOrderInState(res.value)
            _uiState.update { it.copy(reportingPaymentOrder = null) }
            postSuccess("Payment reported to Cashier. Awaiting Cashier verification.")
          }
          is WaiterRemoteResult.Failure -> postError(res.message)
        }
        setBusy(false)
      }
      return
    }
    val repo = repository ?: return
    viewModelScope.launch {
      setBusy(true)
      val res = repo.reportCollectedPayment(
        businessId = order.businessId,
        orderId = order.orderId,
        methodLabel = methodLabel,
        amountMinor = order.totalMinor,
        note = note,
        staffId = session.cashierId,
        staffName = session.displayName,
        actorRole = StaffRole.fromRoleLabel(session.role),
      )
      when (res) {
        is QrRepoResult.Success -> {
          _uiState.update { it.copy(reportingPaymentOrder = null) }
          postSuccess("Payment reported to Cashier. Awaiting Cashier verification.")
        }
        is QrRepoResult.Error -> postError(res.message)
      }
      setBusy(false)
    }
  }

  // --- Cashier-Only Payment Settlement ---

  fun confirmSettleOrderAsCash() {
    if (isWaiter) {
      postError("Waiter accounts cannot approve or process payments.")
      return
    }
    val order = _uiState.value.settlingOrder ?: return
    val repo = repository ?: return
    val parsedMinor = CashTenderValidator.parseToMinorUnits(_uiState.value.settleCashInput).getOrNull()
    if (parsedMinor == null || parsedMinor <= 0L) {
      postError("Enter a valid cash amount received.")
      return
    }
    viewModelScope.launch {
      setBusy(true)
      val res = repo.settleOrderAsCashSale(
        session = activeSession,
        businessId = order.businessId,
        orderId = order.orderId,
        cashReceivedMinor = parsedMinor,
      )
      when (res) {
        is QrRepoResult.Success -> {
          _uiState.update {
            it.copy(
              settlingOrder = null,
              settleCashInput = "",
              settleReceipt = res.value.saleResult.receipt,
            )
          }
          val msg = if (res.value.wasAlreadySettled) {
            "Order already settled (${res.value.saleResult.sale.localReference}). No duplicate charge."
          } else {
            "Sale finalized (${res.value.saleResult.sale.localReference}). Inventory updated."
          }
          postSuccess(msg)
        }
        is QrRepoResult.Error -> postError(res.message)
      }
      setBusy(false)
    }
  }

  // --- Remote Waiter Polling & Reconnection ---

  fun refreshRemoteOrders() {
    if (!_uiState.value.isRemoteWaiterMode) return
    val client = waiterRemoteClient ?: return
    val cfg = _uiState.value.remoteHostConfig
    viewModelScope.launch {
      when (val res = client.listOrders(cfg)) {
        is WaiterRemoteResult.Success -> {
          _uiState.update {
            it.copy(
              orders = res.value,
              remoteConnectionLabel = "Connected to ${cfg.host}:${cfg.port}",
            )
          }
          val tablesRes = client.listTables(cfg)
          if (tablesRes is WaiterRemoteResult.Success) {
            _uiState.update { it.copy(tables = tablesRes.value) }
          }
        }
        is WaiterRemoteResult.Failure -> {
          _uiState.update {
            it.copy(remoteConnectionLabel = "Disconnected • ${res.message}")
          }
        }
      }
    }
  }

  fun rediscoverCashierHost() {
    val helper = nsdHelper ?: run {
      postError("Network discovery unavailable on this device.")
      return
    }
    val client = waiterRemoteClient ?: return
    val expectedBiz = _uiState.value.remoteHostConfig.businessId
    _uiState.update { it.copy(isDiscoveringHosts = true, discoveredHosts = emptyList()) }
    helper.discoverHosts(
      onHostResolved = { found ->
        viewModelScope.launch {
          val beacon = client.fetchBeacon(found.host, found.port)
          if (beacon is WaiterRemoteResult.Success &&
            (expectedBiz.isBlank() || beacon.value.businessId == expectedBiz)
          ) {
            val updated = _uiState.value.remoteHostConfig.copy(host = found.host, port = found.port)
            tokenStorage?.saveWaiterHostConfig(updated)
            _uiState.update {
              it.copy(
                remoteHostConfig = updated,
                isDiscoveringHosts = false,
                remoteConnectionLabel = "Reconnected to ${found.host}:${found.port}",
              )
            }
            helper.stopDiscovery()
            refreshRemoteOrders()
            postSuccess("Reconnected to Cashier host at ${found.host}:${found.port}.")
          }
        }
      },
      onError = { err ->
        _uiState.update { it.copy(isDiscoveringHosts = false) }
        postError(err)
      },
    )
    viewModelScope.launch {
      delay(8_000)
      if (_uiState.value.isDiscoveringHosts) {
        helper.stopDiscovery()
        _uiState.update { it.copy(isDiscoveringHosts = false) }
      }
    }
  }

  private fun startRemoteOrderPolling() {
    pollingJob?.cancel()
    pollingJob = viewModelScope.launch {
      while (isActive) {
        refreshRemoteOrders()
        delay(5_000)
      }
    }
  }

  private fun replaceOrderInState(updated: CustomerOrder) {
    _uiState.update { state ->
      state.copy(orders = state.orders.map { if (it.orderId == updated.orderId) updated else it })
    }
  }

  private fun setBusy(busy: Boolean) {
    _uiState.update { it.copy(isBusy = busy) }
  }

  private fun postSuccess(message: String) {
    _uiState.update { it.copy(feedbackMessage = message, isFeedbackError = false) }
  }

  private fun postError(message: String) {
    _uiState.update { it.copy(feedbackMessage = message, isFeedbackError = true) }
  }

  override fun onCleared() {
    pollingJob?.cancel()
    nsdHelper?.stopDiscovery()
    super.onCleared()
  }

  class Factory(
    private val activeSession: CashierSession?,
    private val repository: QrOrderingRepository?,
    private val hostController: QrHostController?,
    private val waiterRemoteClient: WaiterRemoteClient?,
    private val tokenStorage: QrTokenStorage?,
    private val nsdHelper: QrNsdManagerHelper? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = QrOrderingViewModel(
      activeSession = activeSession,
      repository = repository,
      hostController = hostController,
      waiterRemoteClient = waiterRemoteClient,
      tokenStorage = tokenStorage,
      nsdHelper = nsdHelper,
    ) as T
  }
}
