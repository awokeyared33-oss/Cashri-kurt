package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.RefundLineRequest
import com.example.data.local.RefundRecordType
import com.example.data.local.StockTransferStatus
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.ui.components.KJDangerOutlineButton
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJScreenHeader
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.operations.OperationsTab
import com.example.ui.operations.OperationsUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OperationsHubScreen(
  uiState: OperationsUiState,
  onBack: () -> Unit,
  onSelectTab: (OperationsTab) -> Unit,
  onRefresh: () -> Unit,
  onSelectSale: (String) -> Unit,
  onSubmitRefund: (recordType: String, reason: String, lines: List<RefundLineRequest>) -> Unit,
  onCreateTransfer: (src: String, dst: String, productId: String, qty: Int, notes: String) -> Unit,
  onAuthorizeTransfer: (String) -> Unit,
  onDispatchTransfer: (String) -> Unit,
  onReceiveTransfer: (String, Int?) -> Unit,
  onRejectTransfer: (String, String) -> Unit,
  onReverseTransfer: (String, String) -> Unit,
  onSelectProduct: (String) -> Unit,
  onRecordAdjustment: (productId: String, type: String, delta: Int, reason: String) -> Unit,
  onCustomerSearchChange: (String) -> Unit,
  onCreateCustomer: (name: String, phone: String, notes: String) -> Unit,
  onMergeCustomers: (sourceId: String, targetId: String) -> Unit,
  onRebuildRollups: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)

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
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.testTag("ops_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = KJColors.DeepNavy,
          )
        }
        KJScreenHeader(
          title = "Business Operations",
          subtitle = "Refunds, stock transfers, ledger, customers & audit",
          modifier = Modifier.weight(1f),
        )
        IconButton(
          onClick = onRefresh,
          modifier = Modifier.testTag("ops_refresh_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "Refresh operations",
            tint = KJColors.PrimaryBlue,
          )
        }
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = KJSpacing.Lg),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        OperationsTab.entries.forEach { tab ->
          FilterChip(
            selected = uiState.activeTab == tab,
            onClick = { onSelectTab(tab) },
            label = { Text(tab.label) },
            modifier = Modifier.testTag("ops_tab_${tab.name.lowercase(Locale.US)}"),
          )
        }
      }

      if (uiState.isLoading) {
        LinearProgressIndicator(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xs),
          color = KJColors.PrimaryBlue,
        )
      }

      uiState.statusMessage?.let { msg ->
        Surface(
          color = if (uiState.isError) KJColors.DangerContainer else KJColors.SuccessContainer,
          shape = RoundedCornerShape(KJCornerRadius.Small),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xs)
            .testTag("ops_status_banner"),
        ) {
          Text(
            text = msg,
            style = MaterialTheme.typography.bodySmall.copy(
              color = if (uiState.isError) KJColors.Danger else KJColors.DeepNavy,
              fontWeight = FontWeight.Medium,
            ),
            modifier = Modifier.padding(12.dp),
          )
        }
      }

      Column(
        modifier = Modifier
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        when (uiState.activeTab) {
          OperationsTab.REFUNDS -> RefundsTabContent(uiState, onSelectSale, onSubmitRefund)
          OperationsTab.TRANSFERS -> TransfersTabContent(
            uiState = uiState,
            onCreateTransfer = onCreateTransfer,
            onAuthorizeTransfer = onAuthorizeTransfer,
            onDispatchTransfer = onDispatchTransfer,
            onReceiveTransfer = onReceiveTransfer,
            onRejectTransfer = onRejectTransfer,
            onReverseTransfer = onReverseTransfer,
          )
          OperationsTab.INVENTORY -> InventoryLedgerTabContent(uiState, onSelectProduct, onRecordAdjustment)
          OperationsTab.CUSTOMERS -> CustomersTabContent(uiState, onCustomerSearchChange, onCreateCustomer, onMergeCustomers)
          OperationsTab.AUDIT -> AuditAndRollupsTabContent(uiState, onRebuildRollups)
        }
        Spacer(modifier = Modifier.height(KJSpacing.Xl))
      }
    }
  }
}

@Composable
private fun RefundsTabContent(
  uiState: OperationsUiState,
  onSelectSale: (String) -> Unit,
  onSubmitRefund: (String, String, List<RefundLineRequest>) -> Unit,
) {
  var reason by remember { mutableStateOf("") }
  var recordType by remember { mutableStateOf(RefundRecordType.PARTIAL_REFUND) }
  var restoreStock by remember { mutableStateOf(true) }
  var selectedItemId by remember(uiState.selectedSaleId) { mutableStateOf<String?>(null) }
  var qtyText by remember(uiState.selectedSaleId) { mutableStateOf("1") }
  var gramsText by remember(uiState.selectedSaleId) { mutableStateOf("") }

  KJInfoCard(modifier = Modifier.testTag("ops_refunds_card")) {
    Text("Select Completed Sale", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    if (uiState.recentSales.isEmpty()) {
      Text("No completed sales yet.", style = KJTextStyles.Metadata)
    } else {
      Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs),
      ) {
        uiState.recentSales.take(15).forEach { sale ->
          FilterChip(
            selected = uiState.selectedSaleId == sale.saleId,
            onClick = { onSelectSale(sale.saleId) },
            label = {
              Text("${sale.localReference} (${MoneyFormatter.formatMinorUnits(sale.grandTotalMinor, currencyConfig = CurrencyConfig.ETB)})")
            },
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
      listOf(RefundRecordType.PARTIAL_REFUND, RefundRecordType.FULL_REFUND, RefundRecordType.VOID).forEach { type ->
        FilterChip(
          selected = recordType == type,
          onClick = { recordType = type },
          label = { Text(type.replace('_', ' ')) },
        )
      }
    }

    if (recordType == RefundRecordType.PARTIAL_REFUND && uiState.selectedSaleItems.isNotEmpty()) {
      Spacer(modifier = Modifier.height(KJSpacing.Sm))
      Text("Line Items", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold, color = KJColors.DeepNavy))
      uiState.selectedSaleItems.forEach { item ->
        val selected = (selectedItemId ?: uiState.selectedSaleItems.first().saleItemId) == item.saleItemId
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { selectedItemId = item.saleItemId }
            .padding(vertical = 8.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "${item.productNameSnapshot} × ${item.quantity}",
              style = MaterialTheme.typography.bodySmall.copy(
                color = if (selected) KJColors.PrimaryBlue else KJColors.DeepNavy,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
              ),
            )
            val wt = if (item.isWeightBased && item.weightGrams != null) " • ${item.weightGrams}g" else ""
            Text(
              text = "${MoneyFormatter.formatMinorUnits(item.finalLineTotalMinor, currencyConfig = CurrencyConfig.ETB)}$wt",
              style = KJTextStyles.Metadata,
            )
          }
          if (selected) {
            KJStatusIndicator("Selected", KJStatusTone.INFO)
          }
        }
      }
      val activeItem = uiState.selectedSaleItems.firstOrNull { it.saleItemId == (selectedItemId ?: uiState.selectedSaleItems.first().saleItemId) }
      if (activeItem?.isWeightBased == true) {
        OutlinedTextField(
          value = gramsText,
          onValueChange = { gramsText = it.filter(Char::isDigit) },
          label = { Text("Refund weight (grams, max ${activeItem.weightGrams ?: 0})") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("ops_refund_grams_input"),
        )
      } else {
        OutlinedTextField(
          value = qtyText,
          onValueChange = { qtyText = it.filter(Char::isDigit) },
          label = { Text("Refund quantity") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("ops_refund_qty_input"),
        )
      }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
      Checkbox(checked = restoreStock, onCheckedChange = { restoreStock = it })
      Text("Restore tracked stock on refund", style = MaterialTheme.typography.bodySmall)
    }
    OutlinedTextField(
      value = reason,
      onValueChange = { reason = it },
      label = { Text("Reason (required)") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth().testTag("ops_refund_reason_input"),
    )
    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    KJPrimaryButton(
      text = "Record ${recordType.replace('_', ' ')}",
      onClick = {
        val lines = if (recordType == RefundRecordType.PARTIAL_REFUND) {
          val target = uiState.selectedSaleItems.firstOrNull {
            it.saleItemId == (selectedItemId ?: uiState.selectedSaleItems.firstOrNull()?.saleItemId)
          }
          if (target != null) {
            listOf(
              RefundLineRequest(
                originalSaleItemId = target.saleItemId,
                refundQuantity = qtyText.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                restoreStock = restoreStock,
                refundWeightGrams = gramsText.toLongOrNull()?.takeIf { target.isWeightBased && it > 0L },
              ),
            )
          } else emptyList()
        } else {
          emptyList()
        }
        onSubmitRefund(recordType, reason, lines)
      },
      enabled = uiState.selectedSaleId != null && !uiState.isLoading,
      modifier = Modifier.testTag("ops_submit_refund_button"),
    )
  }

  KJInfoCard {
    Text("Recent Refunds & Voids", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    if (uiState.recentRefunds.isEmpty()) {
      Text("No refunds or voids recorded yet.", style = KJTextStyles.Metadata)
    } else {
      uiState.recentRefunds.take(20).forEachIndexed { idx, r ->
        if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Column(modifier = Modifier.weight(1f)) {
            Text("${r.refundReference} • ${r.recordType}", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
            Text("${r.reason} • ${formatOpsTime(r.createdAtEpochMs)}", style = KJTextStyles.Metadata)
          }
          Text(
            text = MoneyFormatter.formatMinorUnits(r.totalRefundMinor, currencyConfig = CurrencyConfig.ETB),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Danger, fontWeight = FontWeight.Bold),
          )
        }
      }
    }
  }
}

@Composable
private fun TransfersTabContent(
  uiState: OperationsUiState,
  onCreateTransfer: (String, String, String, Int, String) -> Unit,
  onAuthorizeTransfer: (String) -> Unit,
  onDispatchTransfer: (String) -> Unit,
  onReceiveTransfer: (String, Int?) -> Unit,
  onRejectTransfer: (String, String) -> Unit,
  onReverseTransfer: (String, String) -> Unit,
) {
  var sourceLoc by remember { mutableStateOf("MAIN_STORE") }
  var destLoc by remember { mutableStateOf("KITCHEN") }
  var qtyText by remember { mutableStateOf("1") }
  var notes by remember { mutableStateOf("") }
  var selectedProdId by remember(uiState.products) { mutableStateOf(uiState.products.firstOrNull()?.id) }

  KJInfoCard(modifier = Modifier.testTag("ops_transfers_card")) {
    Text("New Stock Transfer", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
      OutlinedTextField(value = sourceLoc, onValueChange = { sourceLoc = it }, label = { Text("From") }, singleLine = true, modifier = Modifier.weight(1f))
      OutlinedTextField(value = destLoc, onValueChange = { destLoc = it }, label = { Text("To") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
      uiState.products.take(20).forEach { prod ->
        FilterChip(
          selected = selectedProdId == prod.id,
          onClick = { selectedProdId = prod.id },
          label = { Text("${prod.name} (${prod.stockQuantity ?: "—"})") },
        )
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
      OutlinedTextField(value = qtyText, onValueChange = { qtyText = it.filter(Char::isDigit) }, label = { Text("Qty") }, singleLine = true, modifier = Modifier.width(96.dp))
      OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    KJPrimaryButton(
      text = "Create Transfer",
      onClick = {
        val pid = selectedProdId ?: return@KJPrimaryButton
        onCreateTransfer(sourceLoc, destLoc, pid, qtyText.toIntOrNull() ?: 0, notes)
      },
      enabled = selectedProdId != null && !uiState.isLoading,
      modifier = Modifier.testTag("ops_create_transfer_button"),
    )
  }

  KJInfoCard {
    Text("Transfers History", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    if (uiState.transfers.isEmpty()) {
      Text("No stock transfers yet.", style = KJTextStyles.Metadata)
    } else {
      uiState.transfers.take(20).forEachIndexed { idx, t ->
        if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 8.dp))
        Column(modifier = Modifier.fillMaxWidth()) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${t.transferReference} (${t.sourceLocationId} → ${t.destinationLocationId})", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
            KJStatusIndicator(t.status, if (t.status == StockTransferStatus.RECEIVED) KJStatusTone.SUCCESS else KJStatusTone.INFO)
          }
          Text(formatOpsTime(t.createdAtEpochMs), style = KJTextStyles.Metadata)
          Spacer(modifier = Modifier.height(4.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
            when (t.status) {
              StockTransferStatus.DRAFT -> {
                KJSecondaryButton("Authorize", { onAuthorizeTransfer(t.transferId) }, modifier = Modifier.weight(1f))
                KJDangerOutlineButton("Reject", { onRejectTransfer(t.transferId, "Rejected in hub") }, modifier = Modifier.weight(1f))
              }
              StockTransferStatus.AUTHORIZED -> {
                KJPrimaryButton("Dispatch", { onDispatchTransfer(t.transferId) }, modifier = Modifier.weight(1f))
              }
              StockTransferStatus.DISPATCHED, StockTransferStatus.PARTIALLY_RECEIVED -> {
                KJPrimaryButton("Receive All", { onReceiveTransfer(t.transferId, null) }, modifier = Modifier.weight(1f))
                KJDangerOutlineButton("Reverse", { onReverseTransfer(t.transferId, "Reversed in hub") }, modifier = Modifier.weight(1f))
              }
            }
          }
        }
      }
    }
  }
}

internal fun formatOpsTime(epochMs: Long): String =
  SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
