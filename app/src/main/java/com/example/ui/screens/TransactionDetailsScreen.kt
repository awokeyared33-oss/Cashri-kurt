package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.TaxMode
import com.example.domain.history.TransactionDetailRecord
import com.example.domain.history.TransactionDisplayStatus
import com.example.domain.payment.FinalizedSaleItem
import com.example.ui.components.KJErrorState
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.history.TransactionDetailsUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import com.example.ui.theme.ManropeFontFamily

/**
 * Strictly read-only Transaction Details screen displaying immutable Batch 5 sale snapshots.
 * Never edits, deletes, reverses, or recalculates totals from live catalog state.
 */
@Composable
fun TransactionDetailsScreen(
  uiState: TransactionDetailsUiState,
  onBack: () -> Unit,
  onRetry: () -> Unit,
  onViewReceipt: () -> Unit,
  onPrintReceipt: () -> Unit,
  onShareReceipt: () -> Unit,
  modifier: Modifier = Modifier,
  onRefundSale: ((String) -> Unit)? = null,
) {
  BackHandler(onBack = onBack)

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_transaction_details"),
  ) {
    // Top bar
    Surface(
      color = KJColors.White,
      shadowElevation = 2.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Sm, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.testTag("tx_detail_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
            tint = KJColors.DeepNavy,
          )
        }
        Text(
          text = stringResource(R.string.tx_detail_title),
          fontFamily = ManropeFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 18.sp,
          color = KJColors.DeepNavy,
          modifier = Modifier.weight(1f),
        )
        uiState.detail?.let { detail ->
          val (label, tone) = resolveStatusBadge(detail.displayStatus)
          Box(modifier = Modifier.padding(end = KJSpacing.Sm)) {
            KJStatusIndicator(label = label, tone = tone, showDot = true)
          }
        }
      }
    }

    when {
      uiState.isLoading -> {
        Box(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
          contentAlignment = Alignment.Center,
        ) {
          KJLoadingIndicator(modifier = Modifier.testTag("tx_detail_loading"))
        }
      }

      uiState.detail == null -> {
        Box(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(KJSpacing.Lg),
          contentAlignment = Alignment.TopCenter,
        ) {
          KJErrorState(
            title = stringResource(R.string.tx_detail_error_title),
            message = uiState.errorMessage ?: stringResource(R.string.history_error_message),
            onRetry = onRetry,
            modifier = Modifier
              .widthIn(max = KJSpacing.ContentMaxWidth)
              .testTag("tx_detail_error"),
          )
        }
      }

      else -> {
        val detail = uiState.detail
        val sale = detail.sale
        val currency = sale.currencyConfig.code

        Box(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
          contentAlignment = Alignment.TopCenter,
        ) {
          Column(
            modifier = Modifier
              .fillMaxSize()
              .widthIn(max = KJSpacing.ContentMaxWidth)
              .verticalScroll(rememberScrollState())
              .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md),
            verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
          ) {
            if (detail.isDebugPreviewSale) {
              Surface(
                color = KJColors.WarningContainer,
                shape = RoundedCornerShape(KJCornerRadius.Small),
                border = BorderStroke(1.dp, KJColors.Warning.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = stringResource(R.string.tx_detail_sync_debug_note),
                  style = MaterialTheme.typography.bodySmall.copy(
                    color = KJColors.MainText,
                    fontWeight = FontWeight.Medium,
                  ),
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
              }
            }

            // Transaction header card
            TransactionHeaderCard(detail = detail)

            // Purchased items snapshot card
            KJInfoCard(modifier = Modifier.testTag("tx_detail_items_card")) {
              Text(
                text = stringResource(R.string.tx_detail_items_title),
                fontFamily = ManropeFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = KJColors.DeepNavy,
              )
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              sale.items.forEachIndexed { index, item ->
                if (index > 0) {
                  HorizontalDivider(
                    color = KJColors.SubtleDivider,
                    modifier = Modifier.padding(vertical = KJSpacing.Sm),
                  )
                }
                DetailLineItemRow(
                  item = item,
                  currencyCode = currency,
                  fractionDigits = sale.currencyConfig.fractionDigits,
                )
              }
            }

            // Financial summary card (strictly stored snapshots)
            KJInfoCard(modifier = Modifier.testTag("tx_detail_financial_card")) {
              Text(
                text = stringResource(R.string.tx_detail_financial_title),
                fontFamily = ManropeFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = KJColors.DeepNavy,
              )
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              DetailRow(
                label = stringResource(R.string.cart_summary_subtotal),
                value = "${sale.formattedSubtotal} $currency",
              )
              if (sale.discountAmountMinor > 0L) {
                Spacer(modifier = Modifier.height(6.dp))
                DetailRow(
                  label = sale.discountLabel ?: stringResource(R.string.cart_summary_discount),
                  value = "-${sale.formattedDiscount} $currency",
                )
              }
              Spacer(modifier = Modifier.height(6.dp))
              val taxLabel = buildTaxDisplayLabel(
                label = sale.taxLabel,
                rateBasisPoints = sale.taxRateBasisPoints,
                taxMode = sale.taxMode,
              )
              val taxValue = if (sale.taxRateBasisPoints == null) {
                stringResource(R.string.tx_detail_tax_not_configured)
              } else {
                "${sale.formattedTax} $currency"
              }
              DetailRow(label = taxLabel, value = taxValue)

              HorizontalDivider(
                color = KJColors.PrimaryBlue.copy(alpha = 0.2f),
                modifier = Modifier.padding(vertical = KJSpacing.Sm),
              )

              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = stringResource(R.string.cart_summary_grand_total),
                  fontFamily = ManropeFontFamily,
                  fontWeight = FontWeight.Bold,
                  fontSize = 16.sp,
                  color = KJColors.DeepNavy,
                )
                Text(
                  text = "${sale.formattedGrandTotal} $currency",
                  fontFamily = ManropeFontFamily,
                  fontWeight = FontWeight.Bold,
                  fontSize = 19.sp,
                  color = KJColors.PrimaryBlue,
                  modifier = Modifier.testTag("tx_detail_grand_total"),
                )
              }
            }

            // Payment snapshot card
            KJInfoCard(modifier = Modifier.testTag("tx_detail_payment_card")) {
              Text(
                text = stringResource(R.string.tx_detail_payment_title),
                fontFamily = ManropeFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = KJColors.DeepNavy,
              )
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              DetailRow(
                label = stringResource(R.string.receipt_payment_method_label),
                value = sale.payment.method.displayLabel,
              )
              Spacer(modifier = Modifier.height(6.dp))
              DetailRow(
                label = stringResource(R.string.tx_detail_payment_ref_label),
                value = sale.payment.localPaymentReference,
                monospace = true,
              )
              Spacer(modifier = Modifier.height(6.dp))
              DetailRow(
                label = stringResource(R.string.receipt_amount_received_label),
                value = "${sale.formattedAmountReceived} $currency",
              )
              Spacer(modifier = Modifier.height(6.dp))
              DetailRow(
                label = stringResource(R.string.receipt_change_due_label),
                value = "${sale.formattedChangeDue} $currency",
                highlight = sale.payment.changeDueMinor > 0L,
              )
            }

            if (!uiState.receiptFeedback.isNullOrBlank()) {
              Surface(
                color = if (uiState.isFeedbackError) KJColors.WarningContainer else KJColors.SuccessContainer,
                shape = RoundedCornerShape(KJCornerRadius.Small),
                border = BorderStroke(
                  1.dp,
                  if (uiState.isFeedbackError) {
                    KJColors.Warning.copy(alpha = 0.4f)
                  } else {
                    KJColors.Success.copy(alpha = 0.4f)
                  },
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("tx_detail_feedback_banner"),
              ) {
                Text(
                  text = uiState.receiptFeedback,
                  style = MaterialTheme.typography.bodySmall.copy(
                    color = if (uiState.isFeedbackError) KJColors.MainText else KJColors.Success,
                    fontWeight = FontWeight.Medium,
                  ),
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
              }
            }

            // Immutability note
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = KJSpacing.Xs),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = KJColors.SecondaryText,
                modifier = Modifier.size(14.dp),
              )
              Text(
                text = stringResource(R.string.tx_detail_immutable_note),
                style = KJTextStyles.Metadata,
              )
            }

            Spacer(modifier = Modifier.height(KJSpacing.Xs))
          }
        }

        // Bottom Receipt Actions Bar
        Surface(
          color = KJColors.White,
          shadowElevation = 8.dp,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            KJPrimaryButton(
              text = stringResource(R.string.tx_detail_view_receipt),
              onClick = onViewReceipt,
              leadingIcon = Icons.AutoMirrored.Rounded.ReceiptLong,
              modifier = Modifier
                .widthIn(max = KJSpacing.ContentMaxWidth)
                .testTag("tx_detail_view_receipt_button"),
            )
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = KJSpacing.ContentMaxWidth),
              horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
            ) {
              KJSecondaryButton(
                text = if (uiState.isPrinting) {
                  stringResource(R.string.receipt_printing)
                } else {
                  stringResource(R.string.receipt_print_action)
                },
                onClick = onPrintReceipt,
                enabled = !uiState.isPrinting,
                leadingIcon = Icons.Rounded.Print,
                modifier = Modifier
                  .weight(1f)
                  .testTag("tx_detail_print_button"),
              )
              KJSecondaryButton(
                text = stringResource(R.string.receipt_share_action),
                onClick = onShareReceipt,
                leadingIcon = Icons.Rounded.Share,
                modifier = Modifier
                  .weight(1f)
                  .testTag("tx_detail_share_button"),
              )
            }
            val currentDetail = uiState.detail
            if (onRefundSale != null && currentDetail != null) {
              com.example.ui.components.KJDangerOutlineButton(
                text = "Refund / Void Sale",
                onClick = { onRefundSale(currentDetail.sale.saleId) },
                modifier = Modifier
                  .widthIn(max = KJSpacing.ContentMaxWidth)
                  .testTag("tx_detail_refund_button"),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun TransactionHeaderCard(detail: TransactionDetailRecord) {
  val sale = detail.sale
  val (statusLabel, _) = resolveStatusBadge(detail.displayStatus)
  val syncNote = when (detail.displayStatus) {
    TransactionDisplayStatus.SYNCED -> stringResource(R.string.tx_detail_sync_accepted_note)
    TransactionDisplayStatus.SYNC_REJECTED -> stringResource(R.string.tx_detail_sync_rejected_note)
    TransactionDisplayStatus.DEBUG_PREVIEW -> stringResource(R.string.tx_detail_sync_debug_note)
    TransactionDisplayStatus.PENDING_SYNC,
    TransactionDisplayStatus.SYNC_FAILED,
    TransactionDisplayStatus.COMPLETED_LOCAL,
    -> stringResource(R.string.tx_detail_sync_pending_note)
  }

  KJInfoCard(modifier = Modifier.testTag("tx_detail_header_card")) {
    DetailRow(
      label = if (sale.isProvisionalReference) {
        stringResource(R.string.receipt_local_ref_label)
      } else {
        stringResource(R.string.receipt_ref_label)
      },
      value = sale.localReference,
      monospace = true,
    )
    Spacer(modifier = Modifier.height(6.dp))
    DetailRow(
      label = stringResource(R.string.receipt_date_label),
      value = detail.formattedDateTime,
    )
    Spacer(modifier = Modifier.height(6.dp))
    DetailRow(
      label = stringResource(R.string.receipt_cashier_label),
      value = "${sale.cashierDisplayName} (${sale.cashierId})",
    )
    Spacer(modifier = Modifier.height(6.dp))
    DetailRow(
      label = stringResource(R.string.tx_detail_local_status_label),
      value = stringResource(R.string.tx_detail_local_finalized),
    )
    Spacer(modifier = Modifier.height(6.dp))
    DetailRow(
      label = stringResource(R.string.tx_detail_sync_status_label),
      value = statusLabel,
    )
    detail.outboxInfo?.let { outbox ->
      Spacer(modifier = Modifier.height(6.dp))
      DetailRow(
        label = stringResource(R.string.nav_sync),
        value = stringResource(R.string.tx_detail_outbox_attempts, outbox.attemptCount),
      )
    }

    HorizontalDivider(
      color = KJColors.SubtleDivider,
      modifier = Modifier.padding(vertical = KJSpacing.Sm),
    )

    Text(
      text = syncNote,
      style = KJTextStyles.Metadata,
    )
  }
}

@Composable
private fun DetailLineItemRow(
  item: FinalizedSaleItem,
  currencyCode: String,
  fractionDigits: Int,
) {
  val config = com.example.domain.finance.CurrencyConfig(currencyCode, fractionDigits)
  val unitFormatted = MoneyFormatter.formatMinorUnits(item.unitPriceSnapshotMinor, currencyConfig = config)
  val lineTotalFormatted = MoneyFormatter.formatMinorUnits(item.finalLineTotalMinor, currencyConfig = config)

  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.Top,
    ) {
      Text(
        text = "${item.quantity}× ${item.productNameSnapshot}",
        style = MaterialTheme.typography.bodyMedium.copy(
          color = KJColors.MainText,
          fontWeight = FontWeight.SemiBold,
        ),
        modifier = Modifier.weight(1f),
      )
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = "$lineTotalFormatted $currencyCode",
        style = MaterialTheme.typography.bodyMedium.copy(
          color = KJColors.MainText,
          fontWeight = FontWeight.SemiBold,
        ),
      )
    }
    if (item.configurationSummary.isNotBlank()) {
      Text(
        text = item.configurationSummary,
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        modifier = Modifier.padding(start = 18.dp),
      )
    }
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 18.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = stringResource(R.string.cart_item_price_each, unitFormatted, currencyCode),
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
      )
      Text(
        text = if (item.isTaxable) {
          stringResource(R.string.tx_detail_item_taxable)
        } else {
          stringResource(R.string.tx_detail_item_nontaxable)
        },
        style = KJTextStyles.Metadata,
      )
    }
    if (item.discountAllocationMinor > 0L) {
      val discFormatted = MoneyFormatter.formatMinorUnits(item.discountAllocationMinor, currencyConfig = config)
      Text(
        text = stringResource(R.string.tx_detail_item_discount, discFormatted, currencyCode),
        style = KJTextStyles.Metadata.copy(color = KJColors.Success),
        modifier = Modifier.padding(start = 18.dp),
      )
    }
    if (item.taxAllocationMinor > 0L) {
      val taxFormatted = MoneyFormatter.formatMinorUnits(item.taxAllocationMinor, currencyConfig = config)
      Text(
        text = stringResource(R.string.tx_detail_item_tax, taxFormatted, currencyCode),
        style = KJTextStyles.Metadata,
        modifier = Modifier.padding(start = 18.dp),
      )
    }
  }
}

@Composable
private fun DetailRow(
  label: String,
  value: String,
  monospace: Boolean = false,
  highlight: Boolean = false,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.Top,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
    )
    Spacer(modifier = Modifier.width(12.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.copy(
        color = if (highlight) KJColors.Success else KJColors.MainText,
        fontWeight = FontWeight.SemiBold,
        fontFamily = if (monospace) FontFamily.Monospace else null,
      ),
      textAlign = TextAlign.End,
    )
  }
}

private fun buildTaxDisplayLabel(
  label: String?,
  rateBasisPoints: Int?,
  taxMode: TaxMode?,
): String {
  val base = label ?: "Tax"
  val bps = rateBasisPoints ?: return base
  val whole = bps / 100
  val frac = bps % 100
  val pct = if (frac == 0) "$whole%" else "$whole.${frac.toString().padStart(2, '0').trimEnd('0')}%"
  return when (taxMode) {
    TaxMode.INCLUSIVE -> "$base ($pct incl.)"
    TaxMode.EXCLUSIVE, null -> "$base ($pct)"
  }
}
