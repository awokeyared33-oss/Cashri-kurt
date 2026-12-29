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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AddShoppingCart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.SyncOutboxStatus
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJSecondaryButton
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.ManropeFontFamily

/**
 * Batch 5 completed local cash sale screen.
 * Clearly distinguishes local persistence & pending Owner sync from Owner acceptance.
 */
@Composable
fun SaleSuccessScreen(
  sale: FinalizedSale,
  wasDuplicate: Boolean,
  isPrinting: Boolean,
  feedbackMessage: String?,
  isFeedbackError: Boolean,
  onViewReceipt: () -> Unit,
  onPrintReceipt: () -> Unit,
  onShareReceipt: () -> Unit,
  onNewSale: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onNewSale)

  val currency = sale.currencyConfig.code
  val statusLabel = when (sale.syncStatus) {
    SyncOutboxStatus.SYNCED -> stringResource(R.string.sale_status_synced)
    SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW -> stringResource(R.string.sale_status_local_debug)
    SyncOutboxStatus.PENDING,
    SyncOutboxStatus.IN_PROGRESS,
    SyncOutboxStatus.FAILED,
    -> stringResource(R.string.sale_status_pending_sync)
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("sale_success_screen"),
  ) {
    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth(),
      contentAlignment = Alignment.TopCenter,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .widthIn(max = KJSpacing.ContentMaxWidth)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        Spacer(modifier = Modifier.height(KJSpacing.Sm))

        // Crisp green completion badge
        Box(
          modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(KJColors.SuccessContainer),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = stringResource(R.string.sale_success_icon_cd),
            tint = KJColors.Success,
            modifier = Modifier.size(44.dp),
          )
        }

        Text(
          text = if (wasDuplicate) {
            stringResource(R.string.sale_success_already_recorded)
          } else {
            stringResource(R.string.sale_success_title)
          },
          fontFamily = ManropeFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 22.sp,
          color = KJColors.DeepNavy,
          textAlign = TextAlign.Center,
        )

        Surface(
          shape = RoundedCornerShape(KJCornerRadius.Pill),
          color = if (sale.syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW) {
            KJColors.WarningContainer
          } else {
            KJColors.LightBlue
          },
          border = BorderStroke(
            width = 1.dp,
            color = if (sale.syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW) {
              KJColors.Warning.copy(alpha = 0.45f)
            } else {
              KJColors.PrimaryBlue.copy(alpha = 0.25f)
            },
          ),
          modifier = Modifier.testTag("sale_success_sync_badge"),
        ) {
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelMedium.copy(
              color = if (sale.syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW) {
                KJColors.MainText
              } else {
                KJColors.PrimaryBlue
              },
              fontWeight = FontWeight.SemiBold,
            ),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
          )
        }

        // Sale Summary Card
        KJInfoCard(modifier = Modifier.testTag("sale_success_summary_card")) {
          Text(
            text = stringResource(R.string.sale_success_reference_label),
            style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
          )
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = sale.localReference,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = KJColors.PrimaryBlue,
            textAlign = TextAlign.Center,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("sale_success_reference_value"),
          )

          HorizontalDivider(
            color = KJColors.SubtleDivider,
            modifier = Modifier.padding(vertical = KJSpacing.Md),
          )

          SaleDetailRow(
            label = stringResource(R.string.sale_success_total_paid),
            value = "${sale.formattedGrandTotal} $currency",
            emphasize = true,
          )
          Spacer(modifier = Modifier.height(6.dp))
          SaleDetailRow(
            label = stringResource(R.string.receipt_payment_method_label),
            value = sale.payment.method.displayLabel,
          )
          Spacer(modifier = Modifier.height(6.dp))
          SaleDetailRow(
            label = stringResource(R.string.receipt_amount_received_label),
            value = "${sale.formattedAmountReceived} $currency",
          )
          Spacer(modifier = Modifier.height(6.dp))
          SaleDetailRow(
            label = stringResource(R.string.receipt_change_due_label),
            value = "${sale.formattedChangeDue} $currency",
            valueColor = if (sale.payment.changeDueMinor > 0L) KJColors.Success else KJColors.MainText,
          )
          Spacer(modifier = Modifier.height(6.dp))
          SaleDetailRow(
            label = stringResource(R.string.receipt_items_count_label),
            value = sale.totalItemCount.toString(),
          )
        }

        if (!feedbackMessage.isNullOrBlank()) {
          Surface(
            color = if (isFeedbackError) KJColors.WarningContainer else KJColors.SuccessContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            border = BorderStroke(
              1.dp,
              if (isFeedbackError) KJColors.Warning.copy(alpha = 0.4f) else KJColors.Success.copy(alpha = 0.4f),
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("sale_success_feedback_banner"),
          ) {
            Text(
              text = feedbackMessage,
              style = MaterialTheme.typography.bodySmall.copy(
                color = if (isFeedbackError) KJColors.MainText else KJColors.Success,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
          }
        }

        // Receipt actions
        KJSecondaryButton(
          text = stringResource(R.string.sale_success_view_receipt),
          onClick = onViewReceipt,
          leadingIcon = Icons.AutoMirrored.Rounded.ReceiptLong,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("sale_success_view_receipt_button"),
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSecondaryButton(
            text = if (isPrinting) {
              stringResource(R.string.receipt_printing)
            } else {
              stringResource(R.string.receipt_print_action)
            },
            onClick = onPrintReceipt,
            enabled = !isPrinting,
            leadingIcon = Icons.Rounded.Print,
            modifier = Modifier
              .weight(1f)
              .testTag("sale_success_print_button"),
          )
          KJSecondaryButton(
            text = stringResource(R.string.receipt_share_action),
            onClick = onShareReceipt,
            leadingIcon = Icons.Rounded.Share,
            modifier = Modifier
              .weight(1f)
              .testTag("sale_success_share_button"),
          )
        }
      }
    }

    // Bottom primary New Sale CTA
    Surface(
      color = KJColors.White,
      shadowElevation = 8.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md),
        contentAlignment = Alignment.Center,
      ) {
        KJPrimaryButton(
          text = stringResource(R.string.sale_success_new_sale),
          onClick = onNewSale,
          leadingIcon = Icons.Rounded.AddShoppingCart,
          modifier = Modifier
            .widthIn(max = KJSpacing.ContentMaxWidth)
            .testTag("sale_success_new_sale_button"),
        )
      }
    }
  }
}

@Composable
private fun SaleDetailRow(
  label: String,
  value: String,
  emphasize: Boolean = false,
  valueColor: androidx.compose.ui.graphics.Color = KJColors.MainText,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium.copy(color = KJColors.SecondaryText),
    )
    Spacer(modifier = Modifier.width(8.dp))
    Text(
      text = value,
      fontFamily = if (emphasize) ManropeFontFamily else null,
      fontWeight = if (emphasize) FontWeight.Bold else FontWeight.SemiBold,
      fontSize = if (emphasize) 18.sp else 14.sp,
      color = if (emphasize) KJColors.PrimaryBlue else valueColor,
    )
  }
}
