package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.example.data.local.InventoryMovementType
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.operations.OperationsUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles

@Composable
internal fun InventoryLedgerTabContent(
  uiState: OperationsUiState,
  onSelectProduct: (String) -> Unit,
  onRecordAdjustment: (productId: String, type: String, delta: Int, reason: String) -> Unit,
) {
  var movementType by remember { mutableStateOf(InventoryMovementType.PURCHASE_RECEIVED) }
  var qtyText by remember { mutableStateOf("") }
  var reason by remember { mutableStateOf("") }

  KJInfoCard(modifier = Modifier.testTag("ops_ledger_card")) {
    Text("Record Stock Movement", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
      uiState.products.take(25).forEach { prod ->
        FilterChip(
          selected = uiState.selectedProductId == prod.id,
          onClick = { onSelectProduct(prod.id) },
          label = { Text("${prod.name} (${prod.stockQuantity ?: "—"})") },
        )
      }
    }
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
      listOf(
        InventoryMovementType.PURCHASE_RECEIVED to "Purchase +",
        InventoryMovementType.ADJUSTMENT to "Adjust +/-",
        InventoryMovementType.WASTE_DAMAGED to "Waste -",
      ).forEach { (type, label) ->
        FilterChip(selected = movementType == type, onClick = { movementType = type }, label = { Text(label) })
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
      OutlinedTextField(
        value = qtyText,
        onValueChange = { qtyText = it.filter { ch -> ch.isDigit() || ch == '-' } },
        label = { Text("Qty delta") },
        singleLine = true,
        modifier = Modifier.width(110.dp).testTag("ops_ledger_qty_input"),
      )
      OutlinedTextField(
        value = reason,
        onValueChange = { reason = it },
        label = { Text("Reason (required)") },
        singleLine = true,
        modifier = Modifier.weight(1f).testTag("ops_ledger_reason_input"),
      )
    }
    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    KJPrimaryButton(
      text = "Apply Ledger Entry",
      onClick = {
        val pid = uiState.selectedProductId ?: return@KJPrimaryButton
        val raw = qtyText.toIntOrNull() ?: 0
        val delta = when (movementType) {
          InventoryMovementType.WASTE_DAMAGED -> -kotlin.math.abs(raw)
          InventoryMovementType.PURCHASE_RECEIVED -> kotlin.math.abs(raw)
          else -> raw
        }
        onRecordAdjustment(pid, movementType, delta, reason)
      },
      enabled = uiState.selectedProductId != null && !uiState.isLoading,
      modifier = Modifier.testTag("ops_apply_ledger_button"),
    )
  }

  KJInfoCard {
    Text("Recent Movements", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    if (uiState.recentMovements.isEmpty()) {
      Text("No inventory movements recorded for this product.", style = KJTextStyles.Metadata)
    } else {
      uiState.recentMovements.take(30).forEachIndexed { idx, m ->
        if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "${m.movementType} (${m.quantityBefore} → ${m.quantityAfter})",
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold),
            )
            Text("${m.reason} • ${formatOpsTime(m.createdAtEpochMs)}", style = KJTextStyles.Metadata)
          }
          Text(
            text = if (m.quantityDelta >= 0) "+${m.quantityDelta}" else "${m.quantityDelta}",
            style = MaterialTheme.typography.bodySmall.copy(
              color = if (m.quantityDelta >= 0) KJColors.Success else KJColors.Danger,
              fontWeight = FontWeight.Bold,
            ),
          )
        }
      }
    }
  }
}

@Composable
internal fun CustomersTabContent(
  uiState: OperationsUiState,
  onSearchChange: (String) -> Unit,
  onCreateCustomer: (String, String, String) -> Unit,
  onMergeCustomers: (String, String) -> Unit,
) {
  var fullName by remember { mutableStateOf("") }
  var phone by remember { mutableStateOf("") }
  var notes by remember { mutableStateOf("") }
  var mergeSourceId by remember { mutableStateOf<String?>(null) }
  var mergeTargetId by remember { mutableStateOf<String?>(null) }

  KJInfoCard(modifier = Modifier.testTag("ops_customers_card")) {
    Text("Add / Lookup Customer", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    OutlinedTextField(value = fullName, onValueChange = { fullName = it }, label = { Text("Full name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("Phone (e.g. 0911... or +251...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    KJPrimaryButton(
      text = "Save Customer",
      onClick = {
        onCreateCustomer(fullName, phone, notes)
        fullName = ""
        phone = ""
        notes = ""
      },
      enabled = !uiState.isLoading,
      modifier = Modifier.testTag("ops_save_customer_button"),
    )
  }

  KJInfoCard {
    Text("Active Customers", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    OutlinedTextField(
      value = uiState.customerSearch,
      onValueChange = onSearchChange,
      label = { Text("Search name or phone") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth().testTag("ops_customer_search_input"),
    )
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    if (uiState.customers.isEmpty()) {
      Text("No matching customers.", style = KJTextStyles.Metadata)
    } else {
      uiState.customers.forEachIndexed { idx, c ->
        if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 6.dp))
        Column(modifier = Modifier.fillMaxWidth()) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(modifier = Modifier.weight(1f)) {
              Text(c.fullName, style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
              Text("${c.phoneNormalized.ifBlank { c.phoneRaw }} • ${c.visitCount} visits", style = KJTextStyles.Metadata)
            }
            Text(
              text = MoneyFormatter.formatMinorUnits(c.totalSpentMinor, currencyConfig = CurrencyConfig.ETB),
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.PrimaryBlue, fontWeight = FontWeight.Bold),
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
            FilterChip(
              selected = mergeSourceId == c.customerId,
              onClick = { mergeSourceId = if (mergeSourceId == c.customerId) null else c.customerId },
              label = { Text("Merge From") },
            )
            FilterChip(
              selected = mergeTargetId == c.customerId,
              onClick = { mergeTargetId = if (mergeTargetId == c.customerId) null else c.customerId },
              label = { Text("Merge Into") },
            )
          }
        }
      }
      if (mergeSourceId != null && mergeTargetId != null && mergeSourceId != mergeTargetId) {
        Spacer(modifier = Modifier.height(KJSpacing.Sm))
        KJSecondaryButton(
          text = "Merge Duplicate Customers",
          onClick = {
            onMergeCustomers(mergeSourceId!!, mergeTargetId!!)
            mergeSourceId = null
            mergeTargetId = null
          },
          modifier = Modifier.testTag("ops_merge_customers_button"),
        )
      }
    }
  }
}

@Composable
internal fun AuditAndRollupsTabContent(
  uiState: OperationsUiState,
  onRebuildRollups: () -> Unit,
) {
  KJInfoCard(modifier = Modifier.testTag("ops_rollups_card")) {
    Text("Ethiopia Business-Day Rollups", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    Text(
      text = "Recalculates daily gross sales, discounts, taxes, refunds, and net revenue using Africa/Addis_Ababa (UTC+3) business days.",
      style = KJTextStyles.Metadata,
    )
    uiState.lastRebuiltDayCount?.let { cnt ->
      Spacer(modifier = Modifier.height(KJSpacing.Xs))
      KJStatusIndicator("Last rebuild: $cnt day buckets", KJStatusTone.SUCCESS)
    }
    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    KJPrimaryButton(
      text = "Rebuild Daily Sales Rollups",
      onClick = onRebuildRollups,
      enabled = !uiState.isLoading,
      modifier = Modifier.testTag("ops_rebuild_rollups_button"),
    )
  }

  KJInfoCard(modifier = Modifier.testTag("ops_audit_logs_card")) {
    Text("Security Audit Log (Redacted)", style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy))
    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    if (uiState.auditLogs.isEmpty()) {
      Text("No audit entries recorded yet.", style = KJTextStyles.Metadata)
    } else {
      uiState.auditLogs.take(50).forEachIndexed { idx, log ->
        if (idx > 0) HorizontalDivider(color = KJColors.Border, modifier = Modifier.padding(vertical = 6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
          Column(modifier = Modifier.weight(1f)) {
            Text("${log.actionType} • ${log.actorName}", style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold))
            Text("${log.redactedDetails.ifBlank { log.sourceEntityType }} • ${formatOpsTime(log.createdAtEpochMs)}", style = KJTextStyles.Metadata)
          }
          KJStatusIndicator(
            label = log.outcome,
            tone = when (log.outcome) {
              "DENIED", "FAILED" -> KJStatusTone.DANGER
              else -> KJStatusTone.SUCCESS
            },
          )
        }
      }
    }
  }
}
