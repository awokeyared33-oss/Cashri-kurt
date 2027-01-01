package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.local.AuditAndEventDao
import com.example.data.local.CatalogDao
import com.example.data.local.CustomerEntity
import com.example.data.local.CustomerRepository
import com.example.data.local.DailyRollupRebuilder
import com.example.data.local.DayKeyFormatter
import com.example.data.local.InventoryAdjustmentResult
import com.example.data.local.InventoryLedgerRepository
import com.example.data.local.InventoryMovementEntity
import com.example.data.local.InventoryMovementDao
import com.example.data.local.InventoryMovementType
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.RefundDao
import com.example.data.local.RefundEntity
import com.example.data.local.RefundLineRequest
import com.example.data.local.RefundOperationResult
import com.example.data.local.RefundRecordType
import com.example.data.local.RefundRepository
import com.example.data.local.SaleDao
import com.example.data.local.SecurityAuditLogEntity
import com.example.data.local.SecurityAuditLogger
import com.example.data.local.StockTransferDao
import com.example.data.local.StockTransferEntity
import com.example.data.local.StockTransferRepository
import com.example.data.local.StockTransferResult
import com.example.data.local.StockTransferStatus
import com.example.data.local.TransferLineRequest
import com.example.domain.auth.CashierSession
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJScreenHeader
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private enum class OperationsTab(val label: String) {
  CUSTOMERS("Customers"),
  INVENTORY("Inventory"),
  TRANSFERS("Transfers"),
  REFUNDS("Refunds"),
  AUDIT("Rollups & Audit"),
}

/**
 * Offline-first Operations Hub providing real production workflows for:
 * - Customers (search, find/create by normalized Ethiopian phone, spend & visit history)
 * - Inventory Ledger (tracked stock adjustments with idempotency & immutable ledger history)
 * - Stock Transfers (draft, authorize, dispatch, receive, reject, reverse)
 * - Refunds & Voids (full, partial, and weight-based gram refunds without mutating original sales)
 * - Daily Rollups (Africa/Addis_Ababa) & redacted Security Audit Logs
 */
@Composable
fun OperationsHubScreen(
  activeSession: CashierSession?,
  customerRepository: CustomerRepository?,
  inventoryLedgerRepository: InventoryLedgerRepository?,
  stockTransferRepository: StockTransferRepository?,
  refundRepository: RefundRepository?,
  dailyRollupRebuilder: DailyRollupRebuilder?,
  auditLogger: SecurityAuditLogger?,
  saleDao: SaleDao?,
  catalogDao: CatalogDao?,
  refundDao: RefundDao?,
  stockTransferDao: StockTransferDao?,
  inventoryMovementDao: InventoryMovementDao?,
  auditAndEventDao: AuditAndEventDao?,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)

  val businessId = activeSession?.businessId?.trim().orEmpty()
  val staffId = activeSession?.cashierId?.ifBlank { "CASHIER" } ?: "CASHIER"
  val staffName = activeSession?.displayName?.ifBlank { staffId } ?: staffId
  val staffRole = activeSession?.role?.ifBlank { "CASHIER" } ?: "CASHIER"
  val scope = rememberCoroutineScope()

  var activeTab by remember { mutableStateOf(OperationsTab.CUSTOMERS) }
  var bannerMessage by remember { mutableStateOf<String?>(null) }
  var bannerIsError by remember { mutableStateOf(false) }

  // Customers state
  var customerQuery by remember { mutableStateOf("") }
  var customerNameInput by remember { mutableStateOf("") }
  var customerPhoneInput by remember { mutableStateOf("") }
  var customers by remember { mutableStateOf<List<CustomerEntity>>(emptyList()) }

  // Inventory state
  var products by remember { mutableStateOf<List<LocalProductEntity>>(emptyList()) }
  var selectedProductId by remember { mutableStateOf("") }
  var adjustDeltaInput by remember { mutableStateOf("") }
  var adjustReasonInput by remember { mutableStateOf("") }
  var movements by remember { mutableStateOf<List<InventoryMovementEntity>>(emptyList()) }

  // Transfers state
  var transfers by remember { mutableStateOf<List<StockTransferEntity>>(emptyList()) }
  var transferFromInput by remember { mutableStateOf("MAIN_STORE") }
  var transferToInput by remember { mutableStateOf("KITCHEN") }
  var transferQtyInput by remember { mutableStateOf("1") }

  // Refunds state
  var recentSales by remember { mutableStateOf<List<LocalSaleEntity>>(emptyList()) }
  var recentRefunds by remember { mutableStateOf<List<RefundEntity>>(emptyList()) }
  var selectedSaleId by remember { mutableStateOf("") }
  var refundReasonInput by remember { mutableStateOf("") }
  var refundQtyInput by remember { mutableStateOf("1") }
  var refundWeightGramsInput by remember { mutableStateOf("") }

  // Audit & Rollup state
  var auditLogs by remember { mutableStateOf<List<SecurityAuditLogEntity>>(emptyList()) }
  var businessEventCount by remember { androidx.compose.runtime.mutableIntStateOf(0) }
  var lastRebuildBuckets by remember { mutableStateOf<Int?>(null) }

  fun setBanner(msg: String, isError: Boolean) {
    bannerMessage = msg
    bannerIsError = isError
  }

  suspend fun refreshTab(tab: OperationsTab) {
    if (businessId.isEmpty()) return
    when (tab) {
      OperationsTab.CUSTOMERS -> {
        customers = customerRepository?.searchActive(businessId, customerQuery, limit = 50).orEmpty()
      }
      OperationsTab.INVENTORY -> {
        products = catalogDao?.getAllActiveProducts(businessId, limit = 200).orEmpty()
        if (selectedProductId.isBlank() && products.isNotEmpty()) {
          selectedProductId = products.firstOrNull { it.trackStock }?.id ?: products.first().id
        }
        movements = if (selectedProductId.isNotBlank()) {
          inventoryMovementDao?.getRecentForProduct(businessId, selectedProductId, limit = 30).orEmpty()
        } else {
          emptyList()
        }
      }
      OperationsTab.TRANSFERS -> {
        products = catalogDao?.getAllActiveProducts(businessId, limit = 200).orEmpty()
        if (selectedProductId.isBlank() && products.isNotEmpty()) {
          selectedProductId = products.firstOrNull { it.trackStock }?.id ?: products.first().id
        }
        transfers = stockTransferDao?.getRecentTransfers(businessId, limit = 30).orEmpty()
      }
      OperationsTab.REFUNDS -> {
        recentSales = saleDao?.getRecentSales(businessId, limit = 30).orEmpty()
        if (selectedSaleId.isBlank() && recentSales.isNotEmpty()) {
          selectedSaleId = recentSales.first().saleId
        }
        recentRefunds = refundDao?.getRecentRefunds(businessId, limit = 30).orEmpty()
      }
      OperationsTab.AUDIT -> {
        auditLogs = auditAndEventDao?.getRecentAuditLogs(businessId, limit = 50).orEmpty()
        businessEventCount = auditAndEventDao?.countBusinessEvents(businessId) ?: 0
      }
    }
  }

  LaunchedEffect(activeTab, businessId) {
    refreshTab(activeTab)
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_operations_hub"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth)
        .verticalScroll(rememberScrollState())
        .padding(bottom = KJSpacing.Xl),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = KJSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.testTag("operations_hub_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = KJColors.DeepNavy,
          )
        }
        KJScreenHeader(
          title = "Operations Hub",
          subtitle = "Customers, stock ledger, transfers, refunds & audit",
          modifier = Modifier.weight(1f),
        )
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xs),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        OperationsTab.entries.forEach { tab ->
          FilterChip(
            selected = activeTab == tab,
            onClick = { activeTab = tab },
            label = { Text(tab.label) },
            modifier = Modifier.testTag("ops_tab_${tab.name.lowercase(Locale.US)}"),
          )
        }
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        if (businessId.isEmpty()) {
          KJInfoCard {
            Text(
              text = "Assign or pair a business before managing store operations.",
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
            )
          }
          return@Column
        }

        bannerMessage?.let { msg ->
          Surface(
            color = if (bannerIsError) KJColors.DangerContainer else KJColors.SuccessContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("ops_status_banner"),
          ) {
            Text(
              text = msg,
              style = MaterialTheme.typography.bodySmall.copy(
                color = if (bannerIsError) KJColors.Danger else KJColors.DeepNavy,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(12.dp),
            )
          }
        }

        when (activeTab) {
          OperationsTab.CUSTOMERS -> {
            KJInfoCard {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.People, contentDescription = null, tint = KJColors.PrimaryBlue)
                Spacer(modifier = Modifier.width(KJSpacing.Sm))
                Text("Add or Find Customer", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              }
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              OutlinedTextField(
                value = customerNameInput,
                onValueChange = { customerNameInput = it },
                label = { Text("Full Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("ops_customer_name_input"),
              )
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              OutlinedTextField(
                value = customerPhoneInput,
                onValueChange = { customerPhoneInput = it },
                label = { Text("Phone (e.g. 0911...)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("ops_customer_phone_input"),
              )
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              KJPrimaryButton(
                text = "Save / Find Customer",
                leadingIcon = Icons.Rounded.Add,
                enabled = customerRepository != null && customerPhoneInput.isNotBlank(),
                onClick = {
                  val repo = customerRepository ?: return@KJPrimaryButton
                  scope.launch {
                    val saved = repo.findOrCreateByPhone(businessId, customerNameInput, customerPhoneInput)
                    auditLogger?.record(
                      businessId, staffId, staffRole, staffName, "LOCAL",
                      "CUSTOMER_SAVE", "SUCCESS", "CUSTOMER", saved.customerId, "Saved customer record",
                    )
                    customerNameInput = ""
                    customerPhoneInput = ""
                    setBanner("Customer ready: ${saved.fullName} (${saved.phoneNormalized})", false)
                    refreshTab(OperationsTab.CUSTOMERS)
                  }
                },
                modifier = Modifier.testTag("ops_customer_save_button"),
              )
            }

            KJInfoCard {
              OutlinedTextField(
                value = customerQuery,
                onValueChange = {
                  customerQuery = it
                  scope.launch { refreshTab(OperationsTab.CUSTOMERS) }
                },
                label = { Text("Search customers by name or phone") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("ops_customer_search_input"),
              )
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              if (customers.isEmpty()) {
                Text("No active customers found.", style = KJTextStyles.Metadata)
              } else {
                customers.forEachIndexed { idx, c ->
                  if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 6.dp))
                  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                      Text(c.fullName, style = MaterialTheme.typography.bodyMedium.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
                      Text("${c.phoneNormalized} • ${c.visitCount} visit(s)", style = KJTextStyles.Metadata)
                    }
                    Text("${formatMinor(c.totalSpentMinor)} ETB", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.PrimaryBlue, fontWeight = FontWeight.SemiBold))
                  }
                }
              }
            }
          }

          OperationsTab.INVENTORY -> {
            KJInfoCard {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Inventory2, contentDescription = null, tint = KJColors.PrimaryBlue)
                Spacer(modifier = Modifier.width(KJSpacing.Sm))
                Text("Record Stock Adjustment", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              }
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              val activeProd = products.firstOrNull { it.id == selectedProductId }
              Text(
                text = activeProd?.let { "${it.name} • Stock: ${it.stockQuantity ?: "Untracked"}" } ?: "Select a product below",
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold),
              )
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                products.take(12).forEach { p ->
                  FilterChip(
                    selected = p.id == selectedProductId,
                    onClick = {
                      selectedProductId = p.id
                      scope.launch { refreshTab(OperationsTab.INVENTORY) }
                    },
                    label = { Text(p.name.take(16)) },
                  )
                }
              }
              OutlinedTextField(
                value = adjustDeltaInput,
                onValueChange = { adjustDeltaInput = it },
                label = { Text("Quantity Delta (e.g. 10 or -2)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("ops_inv_delta_input"),
              )
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              OutlinedTextField(
                value = adjustReasonInput,
                onValueChange = { adjustReasonInput = it },
                label = { Text("Reason") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("ops_inv_reason_input"),
              )
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              KJPrimaryButton(
                text = "Apply Ledger Adjustment",
                enabled = inventoryLedgerRepository != null && selectedProductId.isNotBlank(),
                onClick = {
                  val repo = inventoryLedgerRepository ?: return@KJPrimaryButton
                  val delta = adjustDeltaInput.trim().toIntOrNull()
                  if (delta == null || delta == 0 || adjustReasonInput.isBlank()) {
                    setBanner("Enter a non-zero integer delta and a reason.", true)
                    return@KJPrimaryButton
                  }
                  scope.launch {
                    val res = repo.recordStockAdjustment(
                      businessId = businessId,
                      productId = selectedProductId,
                      movementType = InventoryMovementType.ADJUSTMENT,
                      quantityDelta = delta,
                      sourceTransactionType = "MANUAL_ADJUSTMENT",
                      sourceTransactionId = "adj_${UUID.randomUUID()}",
                      staffId = staffId,
                      staffName = staffName,
                      reason = adjustReasonInput.trim(),
                      idempotencyKey = "ui-adj:${UUID.randomUUID()}",
                    )
                    when (res) {
                      is InventoryAdjustmentResult.Applied -> {
                        auditLogger?.record(businessId, staffId, staffRole, staffName, "LOCAL", "STOCK_ADJUSTMENT", "SUCCESS", "PRODUCT", selectedProductId, "delta=$delta")
                        adjustDeltaInput = ""
                        adjustReasonInput = ""
                        setBanner("Stock updated: ${res.movement.quantityBefore} -> ${res.movement.quantityAfter}", false)
                        refreshTab(OperationsTab.INVENTORY)
                      }
                      is InventoryAdjustmentResult.Rejected -> setBanner(res.reason, true)
                    }
                  }
                },
                modifier = Modifier.testTag("ops_inv_apply_button"),
              )
            }

            KJInfoCard {
              Text("Recent Ledger Movements", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              if (movements.isEmpty()) {
                Text("No inventory movements for this product yet.", style = KJTextStyles.Metadata)
              } else {
                movements.take(15).forEachIndexed { idx, m ->
                  if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 4.dp))
                  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                      Text(m.movementType, style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
                      Text("${m.reason} • ${formatOpsTime(m.createdAtEpochMs)}", style = KJTextStyles.Metadata)
                    }
                    Text(
                      "${if (m.quantityDelta > 0) "+" else ""}${m.quantityDelta} (${m.quantityAfter})",
                      style = MaterialTheme.typography.bodySmall.copy(
                        color = if (m.quantityDelta >= 0) KJColors.Success else KJColors.Danger,
                        fontWeight = FontWeight.SemiBold,
                      ),
                    )
                  }
                }
              }
            }
          }

          OperationsTab.TRANSFERS -> {
            KJInfoCard {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.SwapHoriz, contentDescription = null, tint = KJColors.PrimaryBlue)
                Spacer(modifier = Modifier.width(KJSpacing.Sm))
                Text("Create Stock Transfer", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              }
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
                OutlinedTextField(transferFromInput, { transferFromInput = it }, label = { Text("From") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(transferToInput, { transferToInput = it }, label = { Text("To") }, singleLine = true, modifier = Modifier.weight(1f))
              }
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              OutlinedTextField(
                value = transferQtyInput,
                onValueChange = { transferQtyInput = it },
                label = { Text("Quantity") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
              )
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              KJPrimaryButton(
                text = "Create Draft Transfer",
                enabled = stockTransferRepository != null && selectedProductId.isNotBlank(),
                onClick = {
                  val repo = stockTransferRepository ?: return@KJPrimaryButton
                  val prod = products.firstOrNull { it.id == selectedProductId } ?: return@KJPrimaryButton
                  val qty = transferQtyInput.toIntOrNull() ?: 0
                  scope.launch {
                    val res = repo.createTransfer(
                      businessId = businessId,
                      idempotencyKey = "ui-trf:${UUID.randomUUID()}",
                      sourceLocationId = transferFromInput.trim(),
                      destinationLocationId = transferToInput.trim(),
                      requestedByStaffId = staffId,
                      requestedByStaffName = staffName,
                      lines = listOf(TransferLineRequest(prod.id, prod.name, qty)),
                    )
                    when (res) {
                      is StockTransferResult.Success -> {
                        setBanner("Transfer ${res.transfer.transferId.take(10)} created (${res.transfer.status}).", false)
                        refreshTab(OperationsTab.TRANSFERS)
                      }
                      is StockTransferResult.Failure -> setBanner(res.reason, true)
                    }
                  }
                },
                modifier = Modifier.testTag("ops_transfer_create_button"),
              )
            }

            KJInfoCard {
              Text("Recent Transfers", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              if (transfers.isEmpty()) {
                Text("No stock transfers recorded yet.", style = KJTextStyles.Metadata)
              } else {
                transfers.forEachIndexed { idx, t ->
                  if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 6.dp))
                  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                      Text("${t.sourceLocationId} -> ${t.destinationLocationId}", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
                      KJStatusIndicator(
                        t.status,
                        when (t.status) {
                          StockTransferStatus.RECEIVED -> KJStatusTone.SUCCESS
                          StockTransferStatus.REJECTED, StockTransferStatus.REVERSED -> KJStatusTone.DANGER
                          else -> KJStatusTone.INFO
                        },
                      )
                    }
                    Text(formatOpsTime(t.createdAtEpochMs), style = KJTextStyles.Metadata)
                    when (t.status) {
                      StockTransferStatus.DRAFT -> Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
                        KJSecondaryButton(
                          text = "Authorize",
                          onClick = {
                            val repo = stockTransferRepository ?: return@KJSecondaryButton
                            scope.launch {
                              val res = repo.authorizeTransfer(businessId, t.transferId, staffId, staffRole, staffName, "LOCAL")
                              setBanner(if (res is StockTransferResult.Success) "Transfer authorized." else (res as StockTransferResult.Failure).reason, res is StockTransferResult.Failure)
                              refreshTab(OperationsTab.TRANSFERS)
                            }
                          },
                          modifier = Modifier.weight(1f).testTag("ops_transfer_authorize_${t.transferId}"),
                        )
                        KJSecondaryButton(
                          text = "Reject",
                          onClick = {
                            val repo = stockTransferRepository ?: return@KJSecondaryButton
                            scope.launch {
                              val res = repo.rejectTransfer(businessId, t.transferId, "Rejected from Operations Hub", staffId, staffRole, staffName, "LOCAL")
                              setBanner(if (res is StockTransferResult.Success) "Transfer rejected." else (res as StockTransferResult.Failure).reason, res is StockTransferResult.Failure)
                              refreshTab(OperationsTab.TRANSFERS)
                            }
                          },
                          modifier = Modifier.weight(1f).testTag("ops_transfer_reject_${t.transferId}"),
                        )
                      }
                      StockTransferStatus.AUTHORIZED -> Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
                        KJSecondaryButton(
                          text = "Dispatch",
                          onClick = {
                            val repo = stockTransferRepository ?: return@KJSecondaryButton
                            scope.launch {
                              val res = repo.dispatchTransfer(businessId, t.transferId, staffId, staffRole, staffName, "LOCAL")
                              setBanner(if (res is StockTransferResult.Success) "Transfer dispatched." else (res as StockTransferResult.Failure).reason, res is StockTransferResult.Failure)
                              refreshTab(OperationsTab.TRANSFERS)
                            }
                          },
                          modifier = Modifier.weight(1f).testTag("ops_transfer_dispatch_${t.transferId}"),
                        )
                        KJSecondaryButton(
                          text = "Reject",
                          onClick = {
                            val repo = stockTransferRepository ?: return@KJSecondaryButton
                            scope.launch {
                              val res = repo.rejectTransfer(businessId, t.transferId, "Rejected before dispatch", staffId, staffRole, staffName, "LOCAL")
                              setBanner(if (res is StockTransferResult.Success) "Transfer rejected." else (res as StockTransferResult.Failure).reason, res is StockTransferResult.Failure)
                              refreshTab(OperationsTab.TRANSFERS)
                            }
                          },
                          modifier = Modifier.weight(1f).testTag("ops_transfer_reject_${t.transferId}"),
                        )
                      }
                      StockTransferStatus.DISPATCHED -> Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
                        KJSecondaryButton(
                          text = "Receive Full",
                          onClick = {
                            val repo = stockTransferRepository ?: return@KJSecondaryButton
                            scope.launch {
                              val items = stockTransferDao?.getItems(businessId, t.transferId).orEmpty()
                              val received = items.associate { it.transferItemId to it.dispatchedQuantity }
                              val res = repo.receiveTransfer(businessId, t.transferId, received, staffId, staffRole, staffName, "LOCAL")
                              setBanner(if (res is StockTransferResult.Success) "Transfer received." else (res as StockTransferResult.Failure).reason, res is StockTransferResult.Failure)
                              refreshTab(OperationsTab.TRANSFERS)
                            }
                          },
                          modifier = Modifier.weight(1f).testTag("ops_transfer_receive_${t.transferId}"),
                        )
                        KJSecondaryButton(
                          text = "Reverse",
                          onClick = {
                            val repo = stockTransferRepository ?: return@KJSecondaryButton
                            scope.launch {
                              val res = repo.reverseDispatchedTransfer(businessId, t.transferId, "Reversed from Operations Hub", staffId, staffRole, staffName, "LOCAL")
                              setBanner(if (res is StockTransferResult.Success) "Transfer reversed." else (res as StockTransferResult.Failure).reason, res is StockTransferResult.Failure)
                              refreshTab(OperationsTab.TRANSFERS)
                            }
                          },
                          modifier = Modifier.weight(1f).testTag("ops_transfer_reverse_${t.transferId}"),
                        )
                      }
                    }
                  }
                }
              }
            }
          }

          OperationsTab.REFUNDS -> {
            KJInfoCard {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.ReceiptLong, contentDescription = null, tint = KJColors.PrimaryBlue)
                Spacer(modifier = Modifier.width(KJSpacing.Sm))
                Text("Issue Refund / Void", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              }
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                recentSales.take(10).forEach { s ->
                  FilterChip(
                    selected = s.saleId == selectedSaleId,
                    onClick = { selectedSaleId = s.saleId },
                    label = { Text("${s.localReference} (${formatMinor(s.grandTotalMinor)})") },
                  )
                }
              }
              OutlinedTextField(refundReasonInput, { refundReasonInput = it }, label = { Text("Refund reason") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("ops_refund_reason_input"))
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
                OutlinedTextField(refundQtyInput, { refundQtyInput = it }, label = { Text("Qty") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(refundWeightGramsInput, { refundWeightGramsInput = it }, label = { Text("Grams (optional)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
              }
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              KJPrimaryButton(
                text = "Record Partial Refund (First Line)",
                enabled = refundRepository != null && selectedSaleId.isNotBlank(),
                onClick = {
                  val repo = refundRepository ?: return@KJPrimaryButton
                  scope.launch {
                    val items = saleDao?.getSaleItems(businessId, selectedSaleId).orEmpty()
                    val first = items.firstOrNull()
                    if (first == null) {
                      setBanner("No line items found for selected sale.", true)
                      return@launch
                    }
                    val grams = refundWeightGramsInput.trim().toLongOrNull()
                    val qty = refundQtyInput.trim().toIntOrNull() ?: if (grams != null) 0 else 1
                    val res = repo.recordRefundOrVoid(
                      businessId = businessId,
                      idempotencyKey = "ui-ref:${UUID.randomUUID()}",
                      originalSaleId = selectedSaleId,
                      recordType = RefundRecordType.PARTIAL_REFUND,
                      lines = listOf(RefundLineRequest(first.saleItemId, qty, restoreStock = true, refundWeightGrams = grams)),
                      reason = refundReasonInput.trim(),
                      authorizedByStaffId = staffId,
                      authorizedByStaffName = staffName,
                      authorizedByRole = staffRole,
                      deviceId = "LOCAL",
                    )
                    when (res) {
                      is RefundOperationResult.Success -> {
                        refundReasonInput = ""
                        setBanner("Refund saved: ${formatMinor(res.refund.totalRefundMinor)} ${res.refund.currencyCode}", false)
                        refreshTab(OperationsTab.REFUNDS)
                      }
                      is RefundOperationResult.Failure -> setBanner(res.reason, true)
                    }
                  }
                },
                modifier = Modifier.testTag("ops_refund_submit_button"),
              )
            }

            KJInfoCard {
              Text("Recent Refunds (${recentRefunds.size})", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              if (recentRefunds.isEmpty()) {
                Text("No refunds recorded yet.", style = KJTextStyles.Metadata)
              } else {
                recentRefunds.take(15).forEachIndexed { idx, r ->
                  if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 4.dp))
                  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                      Text("${r.recordType} • ${r.reason}", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
                      Text(formatOpsTime(r.createdAtEpochMs), style = KJTextStyles.Metadata)
                    }
                    Text("-${formatMinor(r.totalRefundMinor)} ${r.currencyCode}", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Danger, fontWeight = FontWeight.SemiBold))
                  }
                }
              }
            }
          }

          OperationsTab.AUDIT -> {
            KJInfoCard {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Analytics, contentDescription = null, tint = KJColors.PrimaryBlue)
                Spacer(modifier = Modifier.width(KJSpacing.Sm))
                Text("Daily Rollups (Africa/Addis_Ababa)", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              }
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Text(
                "Business day today: ${DayKeyFormatter.formatBusinessDay(System.currentTimeMillis())} • Recorded business events: $businessEventCount",
                style = KJTextStyles.Metadata,
              )
              lastRebuildBuckets?.let { count ->
                Text("Last rebuild refreshed $count daily rollup bucket(s).", style = KJTextStyles.Metadata)
              }
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              KJPrimaryButton(
                text = "Rebuild Daily Rollups",
                enabled = dailyRollupRebuilder != null,
                onClick = {
                  val rebuilder = dailyRollupRebuilder ?: return@KJPrimaryButton
                  scope.launch {
                    val count = rebuilder.rebuildForBusiness(businessId)
                    lastRebuildBuckets = count
                    auditLogger?.record(businessId, staffId, staffRole, staffName, "LOCAL", "ROLLUP_REBUILD", "SUCCESS", "ROLLUP", businessId, "buckets=$count")
                    setBanner("Rebuilt $count Africa/Addis_Ababa daily rollup bucket(s).", false)
                    refreshTab(OperationsTab.AUDIT)
                  }
                },
                modifier = Modifier.testTag("ops_rebuild_rollups_button"),
              )
            }

            KJInfoCard {
              Text("Security Audit Log (Redacted)", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              if (auditLogs.isEmpty()) {
                Text("No audit entries recorded yet.", style = KJTextStyles.Metadata)
              } else {
                auditLogs.take(25).forEachIndexed { idx, log ->
                  if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 4.dp))
                  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                      Text("${log.actionType} • ${log.actorName}", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
                      Text("${log.redactedDetails} • ${formatOpsTime(log.createdAtEpochMs)}", style = KJTextStyles.Metadata)
                    }
                    KJStatusIndicator(
                      log.outcome,
                      when (log.outcome) {
                        "SUCCESS" -> KJStatusTone.SUCCESS
                        "DENIED" -> KJStatusTone.DANGER
                        else -> KJStatusTone.NEUTRAL
                      },
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

private fun formatMinor(minor: Long): String = BigDecimal.valueOf(minor, 2).toPlainString()

private fun formatOpsTime(epochMs: Long): String =
  SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
    timeZone = DayKeyFormatter.ETHIOPIA_TIME_ZONE
  }.format(Date(epochMs))
