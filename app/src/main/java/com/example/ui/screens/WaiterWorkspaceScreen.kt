package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestaurantMenu
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.auth.CashierSession
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.qr.CustomerOrder
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrPaymentStatus
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJProductImage
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.qr.QrOrderFilter
import com.example.ui.qr.QrOrderingUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Restricted Waiter workspace rendered inside the same Cashier APK when signed in as WAITER.
 *
 * Strict RBAC enforcement:
 * - Shows ONLY assigned/open customer table orders.
 * - Allows Accept -> Preparing -> Served and "Report Payment to Cashier".
 * - Intentionally omits ALL payment approval, checkout, POS, receipt issuance, reports,
 *   inventory editing, Owner sync, and server admin controls.
 */
@Composable
fun WaiterWorkspaceScreen(
  session: CashierSession,
  uiState: QrOrderingUiState,
  onSelectOrderFilter: (QrOrderFilter) -> Unit,
  onAdvanceOrderStatus: (CustomerOrder, QrOrderStatus, String) -> Unit,
  onOpenReportPaymentDialog: (CustomerOrder) -> Unit,
  onDismissReportPaymentDialog: () -> Unit,
  onSubmitPaymentReport: (CustomerOrder, String, String) -> Unit,
  onRefreshRemote: () -> Unit,
  onRediscoverHost: () -> Unit,
  onClearFeedback: () -> Unit,
  onSignOut: () -> Unit,
  modifier: Modifier = Modifier,
  productImagePaths: Map<String, String> = emptyMap(),
) {
  var confirmSignOut by remember { mutableStateOf(false) }

  if (confirmSignOut) {
    AlertDialog(
      onDismissRequest = { confirmSignOut = false },
      title = { Text("Sign Out Waiter?") },
      text = { Text("Sign out ${session.displayName} from this device?") },
      confirmButton = {
        TextButton(
          onClick = {
            confirmSignOut = false
            onSignOut()
          },
          modifier = Modifier.testTag("waiter_confirm_signout"),
        ) {
          Text("Sign Out", color = KJColors.Danger, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") }
      },
    )
  }

  uiState.reportingPaymentOrder?.let { order ->
    ReportPaymentDialog(
      order = order,
      isBusy = uiState.isBusy,
      onSubmit = { method, note -> onSubmitPaymentReport(order, method, note) },
      onDismiss = onDismissReportPaymentDialog,
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_waiter_workspace"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      Surface(color = KJColors.White, shadowElevation = 1.dp) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(
                text = "Waiter Service",
                style = MaterialTheme.typography.titleMedium.copy(
                  color = KJColors.DeepNavy,
                  fontWeight = FontWeight.Bold,
                ),
              )
              Spacer(modifier = Modifier.width(KJSpacing.Sm))
              KJStatusIndicator(label = "WAITER", tone = KJStatusTone.INFO)
            }
            Text(
              text = "${session.displayName} • ${
                if (uiState.isRemoteWaiterMode) uiState.remoteConnectionLabel.ifBlank { "Remote Host" }
                else "Local Device"
              }",
              style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
              maxLines = 1,
            )
          }
          if (uiState.isRemoteWaiterMode) {
            IconButton(
              onClick = onRefreshRemote,
              modifier = Modifier.testTag("waiter_refresh_button"),
            ) {
              Icon(Icons.Rounded.Refresh, contentDescription = "Refresh orders", tint = KJColors.PrimaryBlue)
            }
            IconButton(
              onClick = onRediscoverHost,
              modifier = Modifier.testTag("waiter_rediscover_button"),
            ) {
              Icon(Icons.Rounded.WifiFind, contentDescription = "Reconnect Cashier host", tint = KJColors.PrimaryBlue)
            }
          }
          IconButton(
            onClick = { confirmSignOut = true },
            modifier = Modifier.testTag("waiter_signout_button"),
          ) {
            Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "Sign out", tint = KJColors.Danger)
          }
        }
      }

      // Honest Role Notice
      Surface(
        color = KJColors.LightBlue,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = "Waiter mode: accept tables, update prep status, mark served, and report payments. Final payment approval is Cashier-only.",
          style = MaterialTheme.typography.labelSmall.copy(color = KJColors.PrimaryBlue),
          modifier = Modifier.padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xs),
        )
      }

      // Filters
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
          )
        }
      }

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
                contentDescription = "Dismiss",
                tint = if (uiState.isFeedbackError) KJColors.Danger else KJColors.Success,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }

      val orders = uiState.filteredOrders
      if (orders.isEmpty()) {
        KJEmptyState(
          icon = Icons.Rounded.RestaurantMenu,
          title = "No Assigned Table Orders",
          message = "Orders placed via customer table QR codes will appear here automatically on your local network.",
          modifier = Modifier
            .fillMaxWidth()
            .weight(1f),
        )
      } else {
        LazyColumn(
          modifier = Modifier.weight(1f),
          contentPadding = PaddingValues(KJSpacing.Lg),
          verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
        ) {
          items(orders, key = { it.orderId }) { order ->
            WaiterOrderCard(
              order = order,
              productImagePaths = productImagePaths,
              isBusy = uiState.isBusy,
              onAdvance = { next -> onAdvanceOrderStatus(order, next, "Updated by Waiter") },
              onReportPayment = { onOpenReportPaymentDialog(order) },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun WaiterOrderCard(
  order: CustomerOrder,
  productImagePaths: Map<String, String>,
  isBusy: Boolean,
  onAdvance: (QrOrderStatus) -> Unit,
  onReportPayment: () -> Unit,
) {
  val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
  val statusTone = when (order.status) {
    QrOrderStatus.PENDING -> KJStatusTone.WARNING
    QrOrderStatus.RECEIVED_BY_CASHIER, QrOrderStatus.PREPARING -> KJStatusTone.INFO
    QrOrderStatus.SERVED, QrOrderStatus.COMPLETED -> KJStatusTone.SUCCESS
    QrOrderStatus.CANCELLED -> KJStatusTone.DANGER
  }
  KJInfoCard(modifier = Modifier.testTag("waiter_order_card_${order.orderId}")) {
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
          text = "${timeFormat.format(Date(order.createdAtEpochMs))}${if (order.customerName.isNotBlank()) " • ${order.customerName}" else ""}",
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
          .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        KJProductImage(
          product = CatalogProduct(
            id = item.productId,
            businessId = order.businessId,
            categoryId = item.categoryIdSnapshot,
            categoryName = "",
            name = item.productNameSnapshot,
            unitPriceMinor = item.unitPriceSnapshotMinor,
            currencyCode = order.currencyCode,
            imageLocalPath = productImagePaths[item.productId],
          ),
          modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(KJCornerRadius.Small)),
        )
        Spacer(modifier = Modifier.width(KJSpacing.Sm))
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
            Text(text = meta, style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText))
          }
        }
      }
    }

    if (order.notes.isNotBlank()) {
      Spacer(modifier = Modifier.height(KJSpacing.Xs))
      Text(
        text = "Note: ${order.notes}",
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.PrimaryBlue),
      )
    }

    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "${MoneyFormatter.formatMinorUnits(order.totalMinor)} ${order.currencyCode}",
        style = MaterialTheme.typography.titleSmall.copy(
          color = KJColors.PrimaryBlue,
          fontWeight = FontWeight.Bold,
        ),
      )
      KJStatusIndicator(
        label = when {
          order.paymentStatus == QrPaymentStatus.PAID -> "PAID"
          order.paymentReportedByWaiter -> "REPORTED TO CASHIER"
          else -> "UNPAID"
        },
        tone = when {
          order.paymentStatus == QrPaymentStatus.PAID -> KJStatusTone.SUCCESS
          order.paymentReportedByWaiter -> KJStatusTone.INFO
          else -> KJStatusTone.WARNING
        },
      )
    }

    if (!order.status.isTerminal) {
      Spacer(modifier = Modifier.height(KJSpacing.Md))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        when (order.status) {
          QrOrderStatus.PENDING -> KJPrimaryButton(
            text = "Accept",
            onClick = { onAdvance(QrOrderStatus.RECEIVED_BY_CASHIER) },
            enabled = !isBusy,
            modifier = Modifier.weight(1f),
          )
          QrOrderStatus.RECEIVED_BY_CASHIER -> KJPrimaryButton(
            text = "Start Prep",
            onClick = { onAdvance(QrOrderStatus.PREPARING) },
            enabled = !isBusy,
            modifier = Modifier.weight(1f),
          )
          QrOrderStatus.PREPARING -> KJPrimaryButton(
            text = "Mark Served",
            onClick = { onAdvance(QrOrderStatus.SERVED) },
            enabled = !isBusy,
            modifier = Modifier.weight(1f),
          )
          else -> Unit
        }
        if (order.paymentStatus == QrPaymentStatus.UNPAID && !order.paymentReportedByWaiter) {
          KJSecondaryButton(
            text = "Report Paid",
            leadingIcon = Icons.Rounded.Payments,
            onClick = onReportPayment,
            enabled = !isBusy,
            modifier = Modifier
              .weight(1f)
              .testTag("waiter_report_payment_button_${order.orderId}"),
          )
        }
      }
    }
  }
}

@Composable
private fun ReportPaymentDialog(
  order: CustomerOrder,
  isBusy: Boolean,
  onSubmit: (String, String) -> Unit,
  onDismiss: () -> Unit,
) {
  var method by remember { mutableStateOf("CASH") }
  var note by remember { mutableStateOf("") }
  val methods = listOf("CASH", "TELEBIRR", "CBE BIRR", "TRANSFER")

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Report Payment Collected") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
        Text(
          text = "${order.tableNameSnapshot} • ${MoneyFormatter.formatMinorUnits(order.totalMinor)} ${order.currencyCode}",
          style = MaterialTheme.typography.titleSmall.copy(color = KJColors.PrimaryBlue, fontWeight = FontWeight.Bold),
        )
        Text(
          text = "This notifies the Cashier to verify and approve the transaction. The order stays UNPAID until Cashier confirms.",
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
        Row(
          modifier = Modifier.horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs),
        ) {
          methods.forEach { m ->
            KJCategoryChip(label = m, isSelected = method == m, onClick = { method = m })
          }
        }
        OutlinedTextField(
          value = note,
          onValueChange = { note = it },
          label = { Text("Reference / Note (Optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      TextButton(
        onClick = { onSubmit(method, note.trim()) },
        enabled = !isBusy,
        modifier = Modifier.testTag("waiter_report_payment_confirm"),
      ) {
        Text("Notify Cashier", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}
