package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestaurantMenu
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TableRestaurant
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.data.qr.QrBitmapGenerator
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.payment.CashTenderValidator
import com.example.domain.qr.CustomerOrder
import com.example.domain.qr.DiningTable
import com.example.domain.qr.LocalStaffAccount
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.QrPaymentStatus
import com.example.domain.qr.StaffRole
import com.example.domain.receipt.ReceiptShareHelper
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJDangerOutlineButton
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJReceiptPreviewDialog
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.qr.QrAdminTab
import com.example.ui.qr.QrOrderFilter
import com.example.ui.qr.QrOrderingUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun QrOrdersAndTablesScreen(
  uiState: QrOrderingUiState,
  onBack: () -> Unit,
  onSelectTab: (QrAdminTab) -> Unit,
  onSelectOrderFilter: (QrOrderFilter) -> Unit,
  onAdvanceOrderStatus: (CustomerOrder, QrOrderStatus, String) -> Unit,
  onOpenSettleDialog: (CustomerOrder) -> Unit,
  onDismissSettleDialog: () -> Unit,
  onSettleCashInputChange: (String) -> Unit,
  onConfirmSettleOrder: () -> Unit,
  onDismissSettleReceipt: () -> Unit,
  onCreateTable: (String, String, String?) -> Unit,
  onRotateTableQr: (DiningTable) -> Unit,
  onToggleTableActive: (DiningTable, Boolean) -> Unit,
  onAssignWaiterToTable: (DiningTable, String?) -> Unit,
  onOpenTableQrModal: (DiningTable) -> Unit,
  onCloseTableQrModal: () -> Unit,
  onSaveStaffAccount: (String, String, StaffRole, String) -> Unit,
  onDeactivateStaffAccount: (String) -> Unit,
  onStartServer: () -> Unit,
  onStopServer: () -> Unit,
  onRefreshNetwork: () -> Unit,
  onToggleStaffTokenVisibility: () -> Unit,
  onRotateStaffToken: () -> Unit,
  onClearFeedback: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)
  val context = LocalContext.current

  var showAddTableDialog by remember { mutableStateOf(false) }
  var showAddStaffDialog by remember { mutableStateOf(false) }
  var confirmRotateTable by remember { mutableStateOf<DiningTable?>(null) }
  var confirmCancelOrder by remember { mutableStateOf<CustomerOrder?>(null) }

  uiState.settleReceipt?.let { receipt ->
    KJReceiptPreviewDialog(
      receipt = receipt,
      onDismiss = onDismissSettleReceipt,
      onPrint = {},
      onShare = { ReceiptShareHelper.shareReceiptText(context, receipt) },
      isPrinting = false,
    )
  }

  uiState.settlingOrder?.let { order ->
    SettleQrOrderDialog(
      order = order,
      cashInput = uiState.settleCashInput,
      isBusy = uiState.isBusy,
      onCashInputChange = onSettleCashInputChange,
      onConfirm = onConfirmSettleOrder,
      onDismiss = onDismissSettleDialog,
    )
  }

  uiState.selectedQrTable?.let { table ->
    TableQrDisplayDialog(
      table = table,
      httpUrl = uiState.selectedQrHttpUrl,
      deepLink = uiState.selectedQrDeepLink,
      isServerRunning = uiState.hostStatus.isRunning,
      onCopyUrl = { copyText(context, "Table QR URL", it) },
      onShareUrl = { sharePlainText(context, "QR Menu - ${table.displayName}", it) },
      onRequestRotate = { confirmRotateTable = table },
      onDismiss = onCloseTableQrModal,
    )
  }

  confirmRotateTable?.let { table ->
    AlertDialog(
      onDismissRequest = { confirmRotateTable = null },
      title = { Text("Rotate QR for ${table.displayName}?") },
      text = {
        Text(
          "This generates a new HMAC secret and increments QR version to v${table.qrVersion + 1}. " +
            "Any previously printed stickers for this table will stop working immediately.",
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            onRotateTableQr(table)
            confirmRotateTable = null
          },
        ) {
          Text("Rotate QR", color = KJColors.Danger, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmRotateTable = null }) {
          Text(stringResource(R.string.action_cancel))
        }
      },
    )
  }

  confirmCancelOrder?.let { order ->
    AlertDialog(
      onDismissRequest = { confirmCancelOrder = null },
      title = { Text("Cancel Order?") },
      text = { Text("Cancel unpaid order for ${order.tableNameSnapshot}? This action cannot be undone.") },
      confirmButton = {
        TextButton(
          onClick = {
            onAdvanceOrderStatus(order, QrOrderStatus.CANCELLED, "Cancelled by Cashier")
            confirmCancelOrder = null
          },
        ) {
          Text("Cancel Order", color = KJColors.Danger, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmCancelOrder = null }) {
          Text("Keep Order")
        }
      },
    )
  }

  if (showAddTableDialog) {
    AddDiningTableDialog(
      waiters = uiState.staffAccounts.filter { it.role == StaffRole.WAITER && it.isActive },
      onCreate = { name, zone, waiterId ->
        onCreateTable(name, zone, waiterId)
        showAddTableDialog = false
      },
      onDismiss = { showAddTableDialog = false },
    )
  }

  if (showAddStaffDialog) {
    AddStaffAccountDialog(
      onSave = { id, name, role, pin ->
        onSaveStaffAccount(id, name, role, pin)
        showAddStaffDialog = false
      },
      onDismiss = { showAddStaffDialog = false },
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_qr_ordering"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      // Top Bar
      Surface(color = KJColors.White, shadowElevation = 1.dp) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Sm, vertical = KJSpacing.Xs),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onBack,
            modifier = Modifier.testTag("qr_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.cd_back),
              tint = KJColors.DeepNavy,
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.qr_screen_title),
              style = MaterialTheme.typography.titleMedium.copy(
                color = KJColors.DeepNavy,
                fontWeight = FontWeight.Bold,
              ),
              maxLines = 1,
            )
            Text(
              text = if (uiState.hostStatus.isRunning) {
                "Local Host Live • ${uiState.hostStatus.primaryIp}:${uiState.hostStatus.boundPort}"
              } else {
                "Local Host Stopped • Tap Server to start"
              },
              style = MaterialTheme.typography.labelSmall.copy(
                color = if (uiState.hostStatus.isRunning) KJColors.Success else KJColors.SecondaryText,
              ),
              maxLines = 1,
            )
          }
          KJStatusIndicator(
            label = if (uiState.hostStatus.isRunning) "LIVE" else "OFF",
            tone = if (uiState.hostStatus.isRunning) KJStatusTone.SUCCESS else KJStatusTone.NEUTRAL,
            showDot = true,
            modifier = Modifier.padding(end = KJSpacing.Sm),
          )
        }
      }

      // Tabs
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(KJColors.White)
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        QrAdminTab.entries.forEach { tab ->
          val label = when {
            tab == QrAdminTab.ORDERS && uiState.pendingCount > 0 -> "Orders (${uiState.pendingCount})"
            tab == QrAdminTab.TABLES -> "Tables (${uiState.tables.size})"
            else -> tab.label
          }
          KJCategoryChip(
            label = label,
            isSelected = uiState.activeTab == tab,
            onClick = { onSelectTab(tab) },
            modifier = Modifier.testTag("qr_tab_${tab.name.lowercase()}"),
          )
        }
      }
      HorizontalDivider(color = KJColors.Border)

      // Feedback Banner
      uiState.feedbackMessage?.let { msg ->
        Surface(
          color = if (uiState.isFeedbackError) KJColors.DangerContainer else KJColors.SuccessContainer,
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xs)
            .clip(RoundedCornerShape(KJCornerRadius.Small)),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = KJSpacing.Md, vertical = KJSpacing.Xs),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = msg,
              style = MaterialTheme.typography.bodySmall.copy(
                color = if (uiState.isFeedbackError) KJColors.Danger else KJColors.Success,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClearFeedback) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Dismiss message",
                tint = if (uiState.isFeedbackError) KJColors.Danger else KJColors.Success,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }

      when (uiState.activeTab) {
        QrAdminTab.ORDERS -> OrdersTabContent(
          uiState = uiState,
          onSelectOrderFilter = onSelectOrderFilter,
          onAdvanceOrderStatus = onAdvanceOrderStatus,
          onSettleOrder = onOpenSettleDialog,
          onRequestCancel = { confirmCancelOrder = it },
        )
        QrAdminTab.TABLES -> TablesTabContent(
          tables = uiState.tables,
          waiters = uiState.staffAccounts.filter { it.role == StaffRole.WAITER && it.isActive },
          onAddTable = { showAddTableDialog = true },
          onShowQr = onOpenTableQrModal,
          onRotateQr = { confirmRotateTable = it },
          onToggleActive = onToggleTableActive,
          onAssignWaiter = onAssignWaiterToTable,
        )
        QrAdminTab.STAFF -> StaffTabContent(
          staff = uiState.staffAccounts,
          onAddStaff = { showAddStaffDialog = true },
          onDeactivate = onDeactivateStaffAccount,
        )
        QrAdminTab.SERVER -> ServerTabContent(
          uiState = uiState,
          onStartServer = onStartServer,
          onStopServer = onStopServer,
          onRefreshNetwork = onRefreshNetwork,
          onToggleTokenVisibility = onToggleStaffTokenVisibility,
          onCopyToken = { copyText(context, "Staff Pairing Token", uiState.staffToken) },
          onRotateToken = onRotateStaffToken,
        )
      }
    }
  }
}

@Composable
private fun OrdersTabContent(
  uiState: QrOrderingUiState,
  onSelectOrderFilter: (QrOrderFilter) -> Unit,
  onAdvanceOrderStatus: (CustomerOrder, QrOrderStatus, String) -> Unit,
  onSettleOrder: (CustomerOrder) -> Unit,
  onRequestCancel: (CustomerOrder) -> Unit,
) {
  Column(modifier = Modifier.fillMaxSize()) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
      horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs),
    ) {
      QrOrderFilter.entries.forEach { filter ->
        KJCategoryChip(
          label = filter.label,
          isSelected = uiState.orderFilter == filter,
          onClick = { onSelectOrderFilter(filter) },
          modifier = Modifier.testTag("qr_order_filter_${filter.name.lowercase()}"),
        )
      }
    }

    val orders = uiState.filteredOrders
    if (orders.isEmpty()) {
      KJEmptyState(
        icon = Icons.Rounded.RestaurantMenu,
        title = "No QR Orders Here",
        message = "Customer orders scanned from table QR stickers will appear here immediately, even with zero internet.",
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f),
      )
    } else {
      LazyColumn(
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        items(orders, key = { it.orderId }) { order ->
          CashierQrOrderCard(
            order = order,
            isBusy = uiState.isBusy,
            onAdvance = { next -> onAdvanceOrderStatus(order, next, "Updated by Cashier") },
            onSettle = { onSettleOrder(order) },
            onCancel = { onRequestCancel(order) },
          )
        }
      }
    }
  }
}

@Composable
private fun CashierQrOrderCard(
  order: CustomerOrder,
  isBusy: Boolean,
  onAdvance: (QrOrderStatus) -> Unit,
  onSettle: () -> Unit,
  onCancel: () -> Unit,
) {
  val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
  val statusTone = when (order.status) {
    QrOrderStatus.PENDING -> KJStatusTone.WARNING
    QrOrderStatus.RECEIVED_BY_CASHIER, QrOrderStatus.PREPARING -> KJStatusTone.INFO
    QrOrderStatus.SERVED -> KJStatusTone.SUCCESS
    QrOrderStatus.COMPLETED -> KJStatusTone.SUCCESS
    QrOrderStatus.CANCELLED -> KJStatusTone.DANGER
  }
  KJInfoCard(modifier = Modifier.testTag("qr_order_card_${order.orderId}")) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = order.tableNameSnapshot,
          style = MaterialTheme.typography.titleMedium.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.Bold,
          ),
        )
        Text(
          text = buildString {
            append(timeFormat.format(Date(order.createdAtEpochMs)))
            if (order.customerName.isNotBlank()) append(" • ${order.customerName}")
            if (order.customerPhone.isNotBlank()) append(" (${order.customerPhone})")
          },
          style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
        )
      }
      KJStatusIndicator(label = order.status.displayLabel, tone = statusTone, showDot = true)
    }

    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    HorizontalDivider(color = KJColors.Border)
    Spacer(modifier = Modifier.height(KJSpacing.Sm))

    order.items.forEach { item ->
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "${item.quantity}x ${item.productNameSnapshot}",
            style = MaterialTheme.typography.bodyMedium.copy(
              color = KJColors.MainText,
              fontWeight = FontWeight.Medium,
            ),
          )
          val meta = listOfNotNull(
            item.cookingStyle.takeIf { it.isNotBlank() },
            item.specialNotes.takeIf { it.isNotBlank() },
          ).joinToString(" • ")
          if (meta.isNotBlank()) {
            Text(
              text = meta,
              style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
            )
          }
        }
        Text(
          text = "${MoneyFormatter.formatMinorUnits(item.lineTotalMinor)} ${order.currencyCode}",
          style = MaterialTheme.typography.bodySmall.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.SemiBold,
          ),
        )
      }
    }

    if (order.notes.isNotBlank()) {
      Spacer(modifier = Modifier.height(KJSpacing.Xs))
      Text(
        text = "Note: ${order.notes}",
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.PrimaryBlue),
      )
    }

    if (order.paymentReportedByWaiter && order.paymentStatus == QrPaymentStatus.UNPAID) {
      Spacer(modifier = Modifier.height(KJSpacing.Sm))
      Surface(
        color = KJColors.WarningContainer,
        shape = RoundedCornerShape(KJCornerRadius.Small),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = "Waiter ${order.reportedByStaffName.orEmpty()} reported ${order.reportedPaymentMethod ?: "CASH"} collected " +
            "(${MoneyFormatter.formatMinorUnits(order.reportedAmountMinor ?: order.totalMinor)} ${order.currencyCode}). " +
            "Verify before approving.",
          style = MaterialTheme.typography.labelSmall.copy(color = KJColors.Warning, fontWeight = FontWeight.SemiBold),
          modifier = Modifier.padding(KJSpacing.Sm),
        )
      }
    }

    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "Total: ${MoneyFormatter.formatMinorUnits(order.totalMinor)} ${order.currencyCode}",
        style = MaterialTheme.typography.titleSmall.copy(
          color = KJColors.PrimaryBlue,
          fontWeight = FontWeight.Bold,
        ),
      )
      KJStatusIndicator(
        label = if (order.paymentStatus == QrPaymentStatus.PAID) {
          "PAID • ${order.linkedLocalReference.orEmpty()}"
        } else {
          "UNPAID"
        },
        tone = if (order.paymentStatus == QrPaymentStatus.PAID) KJStatusTone.SUCCESS else KJStatusTone.WARNING,
      )
    }

    if (!order.status.isTerminal) {
      Spacer(modifier = Modifier.height(KJSpacing.Md))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        when (order.status) {
          QrOrderStatus.PENDING -> KJSecondaryButton(
            text = "Accept",
            onClick = { onAdvance(QrOrderStatus.RECEIVED_BY_CASHIER) },
            enabled = !isBusy,
            modifier = Modifier.weight(1f),
          )
          QrOrderStatus.RECEIVED_BY_CASHIER -> KJSecondaryButton(
            text = "Start Prep",
            onClick = { onAdvance(QrOrderStatus.PREPARING) },
            enabled = !isBusy,
            modifier = Modifier.weight(1f),
          )
          QrOrderStatus.PREPARING -> KJSecondaryButton(
            text = "Mark Served",
            onClick = { onAdvance(QrOrderStatus.SERVED) },
            enabled = !isBusy,
            modifier = Modifier.weight(1f),
          )
          QrOrderStatus.SERVED -> Unit
          else -> Unit
        }
        if (order.paymentStatus == QrPaymentStatus.UNPAID) {
          KJPrimaryButton(
            text = "Approve & Pay",
            leadingIcon = Icons.Rounded.Payments,
            onClick = onSettle,
            enabled = !isBusy,
            modifier = Modifier
              .weight(1f)
              .testTag("qr_settle_button_${order.orderId}"),
          )
        }
      }
      if (order.paymentStatus == QrPaymentStatus.UNPAID) {
        Spacer(modifier = Modifier.height(KJSpacing.Xs))
        TextButton(
          onClick = onCancel,
          enabled = !isBusy,
          modifier = Modifier.align(Alignment.End),
        ) {
          Text("Cancel Order", color = KJColors.Danger)
        }
      }
    }
  }
}

@Composable
private fun TablesTabContent(
  tables: List<DiningTable>,
  waiters: List<LocalStaffAccount>,
  onAddTable: () -> Unit,
  onShowQr: (DiningTable) -> Unit,
  onRotateQr: (DiningTable) -> Unit,
  onToggleActive: (DiningTable, Boolean) -> Unit,
  onAssignWaiter: (DiningTable, String?) -> Unit,
) {
  Column(modifier = Modifier.fillMaxSize()) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
    ) {
      KJPrimaryButton(
        text = "Add Dining Table & QR",
        leadingIcon = Icons.Rounded.Add,
        onClick = onAddTable,
        modifier = Modifier.testTag("qr_add_table_button"),
      )
    }
    if (tables.isEmpty()) {
      KJEmptyState(
        icon = Icons.Rounded.TableRestaurant,
        title = "No Dining Tables Yet",
        message = "Create tables to generate HMAC-signed QR stickers customers can scan with their normal phone camera.",
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f),
      )
    } else {
      LazyColumn(
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        items(tables, key = { it.tableId }) { table ->
          KJInfoCard(modifier = Modifier.testTag("qr_table_card_${table.tableId}")) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = table.displayName,
                  style = MaterialTheme.typography.titleMedium.copy(
                    color = KJColors.DeepNavy,
                    fontWeight = FontWeight.Bold,
                  ),
                )
                Text(
                  text = buildString {
                    if (table.zoneLabel.isNotBlank()) append("${table.zoneLabel} • ")
                    append("QR v${table.qrVersion}")
                    val assignedName = waiters.firstOrNull { it.staffId == table.assignedWaiterId }?.displayName
                    append(" • Waiter: ${assignedName ?: "Any"}")
                  },
                  style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
                )
              }
              Switch(
                checked = table.isActive,
                onCheckedChange = { onToggleActive(table, it) },
              )
            }
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
            ) {
              KJPrimaryButton(
                text = "View QR",
                leadingIcon = Icons.Rounded.QrCode2,
                onClick = { onShowQr(table) },
                modifier = Modifier.weight(1f),
              )
              KJSecondaryButton(
                text = "Rotate",
                leadingIcon = Icons.Rounded.Refresh,
                onClick = { onRotateQr(table) },
                modifier = Modifier.weight(1f),
              )
            }
            if (waiters.isNotEmpty()) {
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Assign:",
                  style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
                )
                KJCategoryChip(
                  label = "Any",
                  isSelected = table.assignedWaiterId == null,
                  onClick = { onAssignWaiter(table, null) },
                )
                waiters.forEach { waiter ->
                  KJCategoryChip(
                    label = waiter.displayName,
                    isSelected = table.assignedWaiterId == waiter.staffId,
                    onClick = { onAssignWaiter(table, waiter.staffId) },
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

@Composable
private fun StaffTabContent(
  staff: List<LocalStaffAccount>,
  onAddStaff: () -> Unit,
  onDeactivate: (String) -> Unit,
) {
  Column(modifier = Modifier.fillMaxSize()) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
    ) {
      KJPrimaryButton(
        text = "Add Waiter / Cashier Account",
        leadingIcon = Icons.Rounded.Add,
        onClick = onAddStaff,
        modifier = Modifier.testTag("qr_add_staff_button"),
      )
    }
    if (staff.isEmpty()) {
      KJEmptyState(
        icon = Icons.Rounded.Badge,
        title = "No Local Staff Accounts",
        message = "Create PIN-protected Waiter or Cashier accounts so staff can sign in offline even when the Owner phone is away.",
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f),
      )
    } else {
      LazyColumn(
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        items(staff, key = { it.staffId }) { account ->
          KJInfoCard {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = account.displayName,
                  style = MaterialTheme.typography.titleSmall.copy(
                    color = KJColors.DeepNavy,
                    fontWeight = FontWeight.Bold,
                  ),
                )
                Text(
                  text = "ID: ${account.staffId} • ${account.role.displayLabel}",
                  style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
                )
              }
              KJStatusIndicator(
                label = if (account.isActive) account.role.wireName else "DISABLED",
                tone = when {
                  !account.isActive -> KJStatusTone.DANGER
                  account.role == StaffRole.CASHIER -> KJStatusTone.INFO
                  else -> KJStatusTone.SUCCESS
                },
              )
            }
            if (account.isActive) {
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Text(
                text = if (account.role == StaffRole.WAITER) {
                  "Can view assigned tables, update prep status, mark served, and report payment. Cannot approve payments or modify ledgers."
                } else {
                  "Full Cashier authority: approve payments, finalize POS sales, issue receipts, and manage QR tables."
                },
                style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
              )
              TextButton(
                onClick = { onDeactivate(account.staffId) },
                modifier = Modifier.align(Alignment.End),
              ) {
                Text("Disable Account", color = KJColors.Danger)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ServerTabContent(
  uiState: QrOrderingUiState,
  onStartServer: () -> Unit,
  onStopServer: () -> Unit,
  onRefreshNetwork: () -> Unit,
  onToggleTokenVisibility: () -> Unit,
  onCopyToken: () -> Unit,
  onRotateToken: () -> Unit,
) {
  val status = uiState.hostStatus
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(KJSpacing.Lg),
    verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
  ) {
    item {
      KJInfoCard {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Wifi, contentDescription = null, tint = KJColors.PrimaryBlue)
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            Text(
              text = "Cashier Local QR Host",
              style = MaterialTheme.typography.titleMedium.copy(
                color = KJColors.DeepNavy,
                fontWeight = FontWeight.Bold,
              ),
            )
          }
          KJStatusIndicator(
            label = if (status.isRunning) "RUNNING" else "STOPPED",
            tone = if (status.isRunning) KJStatusTone.SUCCESS else KJStatusTone.NEUTRAL,
            showDot = true,
          )
        }
        Spacer(modifier = Modifier.height(KJSpacing.Sm))
        Text(
          text = status.statusMessage,
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Sm))
        MetaLine("Endpoint", "${status.baseUrl}")
        MetaLine("Port", "${status.boundPort} (Contract v${QrOrderingContract.QR_CONTRACT_VERSION})")
        MetaLine("NSD Discovery", if (status.nsdAdvertised) "${QrOrderingContract.NSD_SERVICE_TYPE} (Active)" else QrOrderingContract.NSD_SERVICE_TYPE)
        if (status.availableIps.size > 1) {
          MetaLine("All LAN IPs", status.availableIps.joinToString(", "))
        }
        Spacer(modifier = Modifier.height(KJSpacing.Md))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          if (status.isRunning) {
            KJDangerOutlineButton(
              text = "Stop Server",
              onClick = onStopServer,
              modifier = Modifier.weight(1f),
            )
          } else {
            KJPrimaryButton(
              text = "Start QR Host",
              onClick = onStartServer,
              modifier = Modifier.weight(1f),
            )
          }
          KJSecondaryButton(
            text = "Refresh IP",
            leadingIcon = Icons.Rounded.Refresh,
            onClick = onRefreshNetwork,
            modifier = Modifier.weight(1f),
          )
        }
      }
    }

    item {
      KJInfoCard {
        Text(
          text = "Waiter Pairing Token (X-KJ-Staff-Token)",
          style = MaterialTheme.typography.titleSmall.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.Bold,
          ),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Xs))
        Text(
          text = "Enter this token once on Waiter phones connecting over local Wi-Fi or Cashier hotspot.",
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Sm))
        Surface(
          color = KJColors.Background,
          shape = RoundedCornerShape(KJCornerRadius.Small),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Small)),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = KJSpacing.Sm, vertical = KJSpacing.Xs),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = if (uiState.staffTokenMasked) {
                if (uiState.staffToken.length > 8) "${uiState.staffToken.take(4)}••••••••••••${uiState.staffToken.takeLast(4)}" else "••••••••"
              } else {
                uiState.staffToken.ifBlank { "Not generated" }
              },
              style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                color = KJColors.DeepNavy,
              ),
              modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onToggleTokenVisibility) {
              Icon(
                imageVector = if (uiState.staffTokenMasked) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                contentDescription = if (uiState.staffTokenMasked) "Reveal token" else "Hide token",
                tint = KJColors.PrimaryBlue,
              )
            }
            IconButton(onClick = onCopyToken) {
              Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = "Copy token",
                tint = KJColors.PrimaryBlue,
              )
            }
          }
        }
        Spacer(modifier = Modifier.height(KJSpacing.Sm))
        KJSecondaryButton(
          text = "Rotate Staff Token",
          leadingIcon = Icons.Rounded.Refresh,
          onClick = onRotateToken,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }

    item {
      KJInfoCard {
        Text(
          text = "Offline Architecture Note",
          style = MaterialTheme.typography.titleSmall.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.Bold,
          ),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Xs))
        Text(
          text = "Because the Owner phone is not permanently on-site, this Cashier device hosts the " +
            "contract v1 QR ordering API on port 8091. Turn on your mobile hotspot or connect all phones " +
            "to the venue Wi-Fi router — no internet required. Finalized sales continue syncing to Owner " +
            "via LAN v2 (port 8089) whenever the Owner phone reconnects.",
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
      }
    }
  }
}

@Composable
private fun MetaLine(label: String, value: String) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 2.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.copy(
        color = KJColors.DeepNavy,
        fontWeight = FontWeight.Medium,
      ),
    )
  }
}

@Composable
private fun SettleQrOrderDialog(
  order: CustomerOrder,
  cashInput: String,
  isBusy: Boolean,
  onCashInputChange: (String) -> Unit,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  val receivedMinor = CashTenderValidator.parseToMinorUnits(cashInput).getOrNull() ?: 0L
  val changeMinor = (receivedMinor - order.totalMinor).coerceAtLeast(0L)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Approve & Settle Payment") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
        Text(
          text = "${order.tableNameSnapshot} • Total Due: ${MoneyFormatter.formatMinorUnits(order.totalMinor)} ${order.currencyCode}",
          style = MaterialTheme.typography.titleSmall.copy(color = KJColors.PrimaryBlue, fontWeight = FontWeight.Bold),
        )
        if (order.paymentReportedByWaiter) {
          Text(
            text = "Reported by Waiter (${order.reportedByStaffName.orEmpty()}): ${order.reportedPaymentMethod ?: "CASH"}. Verify cash in hand before approving.",
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Warning),
          )
        }
        OutlinedTextField(
          value = cashInput,
          onValueChange = onCashInputChange,
          label = { Text("Cash Received (${order.currencyCode})") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("qr_settle_cash_input"),
        )
        Text(
          text = if (receivedMinor >= order.totalMinor) {
            "Change Due: ${MoneyFormatter.formatMinorUnits(changeMinor)} ${order.currencyCode}"
          } else {
            "Insufficient cash tendered."
          },
          style = MaterialTheme.typography.bodySmall.copy(
            color = if (receivedMinor >= order.totalMinor) KJColors.Success else KJColors.Danger,
            fontWeight = FontWeight.SemiBold,
          ),
        )
      }
    },
    confirmButton = {
      TextButton(
        onClick = onConfirm,
        enabled = !isBusy && receivedMinor >= order.totalMinor,
        modifier = Modifier.testTag("qr_settle_confirm_button"),
      ) {
        Text("Complete Cash Sale", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
    },
  )
}

@Composable
private fun TableQrDisplayDialog(
  table: DiningTable,
  httpUrl: String,
  deepLink: String,
  isServerRunning: Boolean,
  onCopyUrl: (String) -> Unit,
  onShareUrl: (String) -> Unit,
  onRequestRotate: () -> Unit,
  onDismiss: () -> Unit,
) {
  val bitmap = remember(httpUrl) { QrBitmapGenerator.generateQrBitmap(httpUrl, 512) }
  Dialog(onDismissRequest = onDismiss) {
    Surface(
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(KJSpacing.Lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        Text(
          text = table.displayName,
          style = MaterialTheme.typography.titleLarge.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.Bold),
        )
        Text(
          text = "QR v${table.qrVersion} • Scan with any phone camera",
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
        if (!isServerRunning) {
          Text(
            text = "Warning: Local QR Server is currently stopped. Start it on the Server tab before customers scan.",
            style = MaterialTheme.typography.labelSmall.copy(color = KJColors.Warning),
          )
        }
        if (bitmap != null) {
          Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "QR code for ${table.displayName}",
            modifier = Modifier
              .size(220.dp)
              .clip(RoundedCornerShape(KJCornerRadius.Small))
              .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Small))
              .padding(8.dp),
          )
        }
        Text(
          text = httpUrl,
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
          color = KJColors.SecondaryText,
          maxLines = 2,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSecondaryButton(
            text = "Copy URL",
            leadingIcon = Icons.Rounded.ContentCopy,
            onClick = { onCopyUrl(httpUrl) },
            modifier = Modifier.weight(1f),
          )
          KJPrimaryButton(
            text = "Share",
            leadingIcon = Icons.Rounded.Share,
            onClick = { onShareUrl(httpUrl) },
            modifier = Modifier.weight(1f),
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          TextButton(onClick = { onCopyUrl(deepLink) }) {
            Text("Copy kjmenu:// Link", fontSize = 12.sp)
          }
          TextButton(onClick = onRequestRotate) {
            Text("Rotate QR", color = KJColors.Danger, fontSize = 12.sp)
          }
        }
        TextButton(onClick = onDismiss) {
          Text("Close")
        }
      }
    }
  }
}

@Composable
private fun AddDiningTableDialog(
  waiters: List<LocalStaffAccount>,
  onCreate: (String, String, String?) -> Unit,
  onDismiss: () -> Unit,
) {
  var name by remember { mutableStateOf("") }
  var zone by remember { mutableStateOf("") }
  var assignedWaiterId by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Add Dining Table") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text("Table Name (e.g. Table 1)") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("qr_table_name_input"),
        )
        OutlinedTextField(
          value = zone,
          onValueChange = { zone = it },
          label = { Text("Zone / Area (Optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        if (waiters.isNotEmpty()) {
          Text("Assign Waiter (Optional)", style = MaterialTheme.typography.labelSmall)
          Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs),
          ) {
            KJCategoryChip(
              label = "Any",
              isSelected = assignedWaiterId == null,
              onClick = { assignedWaiterId = null },
            )
            waiters.forEach { w ->
              KJCategoryChip(
                label = w.displayName,
                isSelected = assignedWaiterId == w.staffId,
                onClick = { assignedWaiterId = w.staffId },
              )
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = { onCreate(name.trim(), zone.trim(), assignedWaiterId) },
        enabled = name.trim().isNotEmpty(),
        modifier = Modifier.testTag("qr_table_save_button"),
      ) {
        Text("Create", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
    },
  )
}

@Composable
private fun AddStaffAccountDialog(
  onSave: (String, String, StaffRole, String) -> Unit,
  onDismiss: () -> Unit,
) {
  var staffId by remember { mutableStateOf("") }
  var displayName by remember { mutableStateOf("") }
  var role by remember { mutableStateOf(StaffRole.WAITER) }
  var pin by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Add Staff Account") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
        Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
          KJCategoryChip(
            label = "Waiter",
            isSelected = role == StaffRole.WAITER,
            onClick = { role = StaffRole.WAITER },
          )
          KJCategoryChip(
            label = "Cashier",
            isSelected = role == StaffRole.CASHIER,
            onClick = { role = StaffRole.CASHIER },
          )
        }
        OutlinedTextField(
          value = staffId,
          onValueChange = { staffId = it.trim() },
          label = { Text("Staff ID (e.g. wtr01)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = displayName,
          onValueChange = { displayName = it },
          label = { Text("Full Name") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = pin,
          onValueChange = { pin = it.filter { ch -> ch.isDigit() }.take(8) },
          label = { Text("PIN (4–8 digits)") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      TextButton(
        onClick = { onSave(staffId, displayName, role, pin) },
        enabled = staffId.length >= 2 && pin.length in 4..8,
      ) {
        Text("Save Account", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
    },
  )
}

private fun copyText(context: Context, label: String, value: String) {
  val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
  cm.setPrimaryClip(ClipData.newPlainText(label, value))
}

private fun sharePlainText(context: Context, subject: String, value: String) {
  val intent = Intent(Intent.ACTION_SEND).apply {
    type = "text/plain"
    putExtra(Intent.EXTRA_SUBJECT, subject)
    putExtra(Intent.EXTRA_TEXT, value)
  }
  runCatching { context.startActivity(Intent.createChooser(intent, subject)) }
}
