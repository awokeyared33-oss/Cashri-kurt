package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.receipt.ReceiptDocument
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.ManropeFontFamily

/**
 * Clean, scrollable POS receipt preview rendered strictly from an immutable [ReceiptDocument].
 * Never queries live catalog data and never invents unconfigured address/contact fields.
 */
@Composable
fun KJReceiptPreviewDialog(
  receipt: ReceiptDocument,
  onDismiss: () -> Unit,
  onPrint: () -> Unit,
  onShare: () -> Unit,
  isPrinting: Boolean = false,
  feedbackMessage: String? = null,
  isFeedbackError: Boolean = false,
) {
  val currency = receipt.currencyConfig.code

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xl)
        .testTag("receipt_preview_dialog"),
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      border = BorderStroke(1.dp, KJColors.Border),
      shadowElevation = 8.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(KJSpacing.Lg),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.receipt_preview_title),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = KJColors.MainText,
          )
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("receipt_preview_close"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.receipt_close_cd),
              tint = KJColors.SecondaryText,
            )
          }
        }

        Column(
          modifier = Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .background(KJColors.Background, RoundedCornerShape(KJCornerRadius.Card))
            .padding(KJSpacing.Md),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = receipt.businessDisplayName,
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            color = KJColors.DeepNavy,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
          )
          receipt.businessAddress?.let {
            Text(
              text = it,
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
              textAlign = TextAlign.Center,
              modifier = Modifier.fillMaxWidth(),
            )
          }
          receipt.businessContact?.let {
            Text(
              text = it,
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
              textAlign = TextAlign.Center,
              modifier = Modifier.fillMaxWidth(),
            )
          }
          if (receipt.isDebugPreviewSale) {
            Surface(
              color = KJColors.WarningContainer,
              shape = RoundedCornerShape(KJCornerRadius.Small),
              modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
              Text(
                text = stringResource(R.string.receipt_debug_preview_badge),
                style = MaterialTheme.typography.labelSmall.copy(
                  color = KJColors.Warning,
                  fontWeight = FontWeight.SemiBold,
                ),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              )
            }
          }

          Spacer(modifier = Modifier.height(4.dp))
          HorizontalDivider(color = KJColors.Border)

          ReceiptMetaRow(
            label = if (receipt.isProvisionalReference) {
              stringResource(R.string.receipt_local_ref_label)
            } else {
              stringResource(R.string.receipt_ref_label)
            },
            value = receipt.localReference,
            monospace = true,
          )
          ReceiptMetaRow(
            label = stringResource(R.string.receipt_date_label),
            value = receipt.formattedTimestamp,
          )
          ReceiptMetaRow(
            label = stringResource(R.string.receipt_cashier_label),
            value = "${receipt.cashierDisplayName} (${receipt.cashierId})",
          )

          HorizontalDivider(color = KJColors.Border)

          receipt.items.forEach { item ->
            Column(modifier = Modifier.fillMaxWidth()) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = "${item.quantity}× ${item.productName}",
                  style = MaterialTheme.typography.bodyMedium.copy(
                    color = KJColors.MainText,
                    fontWeight = FontWeight.Medium,
                  ),
                  modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = "${item.lineTotalFormatted} $currency",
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
              Text(
                text = stringResource(
                  R.string.cart_item_price_each,
                  item.unitPriceFormatted,
                  currency,
                ),
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
                modifier = Modifier.padding(start = 18.dp),
              )
            }
          }

          HorizontalDivider(color = KJColors.Border)

          ReceiptMetaRow(
            label = stringResource(R.string.receipt_items_count_label),
            value = receipt.totalQuantity.toString(),
          )
          ReceiptMetaRow(
            label = stringResource(R.string.cart_summary_subtotal),
            value = "${receipt.formattedSubtotal} $currency",
          )
          if (receipt.discountAmountMinor > 0L) {
            ReceiptMetaRow(
              label = receipt.discountLabel ?: stringResource(R.string.cart_summary_discount),
              value = "-${receipt.formattedDiscount} $currency",
            )
          }
          ReceiptMetaRow(
            label = receipt.formattedTaxLabel,
            value = "${receipt.formattedTax} $currency",
          )

          HorizontalDivider(color = KJColors.PrimaryBlue.copy(alpha = 0.25f))

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = stringResource(R.string.cart_summary_grand_total),
              fontFamily = ManropeFontFamily,
              fontWeight = FontWeight.Bold,
              fontSize = 15.sp,
              color = KJColors.DeepNavy,
            )
            Text(
              text = "${receipt.formattedGrandTotal} $currency",
              fontFamily = ManropeFontFamily,
              fontWeight = FontWeight.Bold,
              fontSize = 17.sp,
              color = KJColors.PrimaryBlue,
              modifier = Modifier.testTag("receipt_grand_total"),
            )
          }

          HorizontalDivider(color = KJColors.Border)

          ReceiptMetaRow(
            label = stringResource(R.string.receipt_payment_method_label),
            value = receipt.paymentMethod.displayLabel,
          )
          ReceiptMetaRow(
            label = stringResource(R.string.receipt_amount_received_label),
            value = "${receipt.formattedAmountReceived} $currency",
          )
          ReceiptMetaRow(
            label = stringResource(R.string.receipt_change_due_label),
            value = "${receipt.formattedChangeDue} $currency",
            highlight = receipt.changeDueMinor > 0L,
          )

          Spacer(modifier = Modifier.height(4.dp))

          val statusText = when (receipt.syncStatus) {
            SyncOutboxStatus.SYNCED -> stringResource(R.string.sale_status_synced)
            SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW -> stringResource(R.string.sale_status_local_debug)
            SyncOutboxStatus.PENDING,
            SyncOutboxStatus.IN_PROGRESS,
            SyncOutboxStatus.FAILED,
            -> stringResource(R.string.sale_status_pending_sync)
          }
          Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall.copy(
              color = KJColors.SecondaryText,
              fontWeight = FontWeight.Medium,
            ),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
          )
          Text(
            text = stringResource(R.string.receipt_thank_you),
            style = MaterialTheme.typography.bodySmall.copy(
              color = KJColors.PrimaryBlue,
              fontWeight = FontWeight.Medium,
            ),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
          )
        }

        if (!feedbackMessage.isNullOrBlank()) {
          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          Surface(
            color = if (isFeedbackError) KJColors.WarningContainer else KJColors.SuccessContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("receipt_feedback_banner"),
          ) {
            Text(
              text = feedbackMessage,
              style = MaterialTheme.typography.bodySmall.copy(
                color = if (isFeedbackError) KJColors.MainText else KJColors.Success,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }
        }

        Spacer(modifier = Modifier.height(KJSpacing.Md))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSecondaryButton(
            text = if (isPrinting) stringResource(R.string.receipt_printing) else stringResource(R.string.receipt_print_action),
            onClick = onPrint,
            enabled = !isPrinting,
            leadingIcon = Icons.Rounded.Print,
            modifier = Modifier
              .weight(1f)
              .testTag("receipt_print_button"),
          )
          KJPrimaryButton(
            text = stringResource(R.string.receipt_share_action),
            onClick = onShare,
            leadingIcon = Icons.Rounded.Share,
            modifier = Modifier
              .weight(1f)
              .testTag("receipt_share_button"),
          )
        }
      }
    }
  }
}

@Composable
private fun ReceiptMetaRow(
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
    Spacer(modifier = Modifier.width(8.dp))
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
