package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.CashTenderError
import com.example.domain.payment.CashTenderValidationResult
import com.example.domain.payment.PaymentMethod
import com.example.ui.checkout.CheckoutUiState
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJSummaryCard
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.ManropeFontFamily

/**
 * Batch 5 commercial cash checkout screen.
 * Preserves Kurt & Jambo visual identity, strictly validates integer minor-unit cash tenders,
 * keeps unsupported external methods honestly blocked, and prevents unsafe finalization
 * whenever Owner tax configuration is incomplete.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckoutScreen(
  uiState: CheckoutUiState,
  onBack: () -> Unit,
  onSelectMethod: (PaymentMethod) -> Unit,
  onCashInputChanged: (String) -> Unit,
  onQuickCashSelected: (Long) -> Unit,
  onClearCashInput: () -> Unit,
  onCompleteCashSale: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(enabled = !uiState.isSubmitting, onBack = onBack)

  val currency = uiState.cartSnapshot.currencyConfig
  val breakdown = uiState.breakdown
  val amountDueMinor = breakdown?.grandTotalMinor ?: 0L
  val formattedDue = "${MoneyFormatter.formatMinorUnits(amountDueMinor, currencyConfig = currency)} ${currency.code}"

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("checkout_screen"),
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
          .padding(horizontal = KJSpacing.Sm, vertical = KJSpacing.Xs),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          enabled = !uiState.isSubmitting,
          modifier = Modifier.testTag("checkout_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
            tint = KJColors.MainText,
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.checkout_title),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = KJColors.MainText,
          )
          val cashierLabel = uiState.activeSession?.let {
            "${it.displayName} • ${it.cashierId}"
          } ?: stringResource(R.string.checkout_offline_mode_label)
          Text(
            text = cashierLabel,
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
            maxLines = 1,
          )
        }
        Surface(
          color = KJColors.LightBlue,
          shape = RoundedCornerShape(KJCornerRadius.Pill),
          modifier = Modifier.padding(end = KJSpacing.Sm),
        ) {
          Text(
            text = stringResource(R.string.checkout_local_badge),
            style = MaterialTheme.typography.labelSmall.copy(
              color = KJColors.PrimaryBlue,
              fontWeight = FontWeight.SemiBold,
            ),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }
    }

    // Scrollable content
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
          .padding(KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        // Hero amount due card
        KJSummaryCard(
          title = if (breakdown?.isConfigurationComplete == true) {
            stringResource(R.string.checkout_amount_due_label)
          } else {
            stringResource(R.string.cart_summary_estimated_total)
          },
          value = formattedDue,
          subtitle = stringResource(
            R.string.checkout_items_summary,
            uiState.cartSnapshot.totalItemCount,
          ),
          icon = Icons.AutoMirrored.Rounded.ReceiptLong,
          modifier = Modifier.testTag("checkout_amount_due_card"),
        )

        if (uiState.isDebugPreviewSale) {
          Surface(
            color = KJColors.WarningContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            border = BorderStroke(1.dp, KJColors.Warning.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = KJColors.Warning,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = stringResource(R.string.checkout_debug_preview_note),
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.MainText,
                  fontWeight = FontWeight.Medium,
                ),
              )
            }
          }
        }

        // Fail-closed financial config warning
        if (breakdown != null && !breakdown.isConfigurationComplete) {
          KJInfoCard(
            backgroundColor = KJColors.WarningContainer,
            borderColor = KJColors.Warning.copy(alpha = 0.5f),
            modifier = Modifier.testTag("checkout_config_incomplete_banner"),
          ) {
            Row(verticalAlignment = Alignment.Top) {
              Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = KJColors.Warning,
                modifier = Modifier.size(20.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Column {
                Text(
                  text = stringResource(R.string.cart_config_incomplete_title),
                  style = MaterialTheme.typography.labelLarge.copy(
                    color = KJColors.MainText,
                    fontWeight = FontWeight.Bold,
                  ),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                  text = stringResource(R.string.checkout_config_blocked_note),
                  style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
                )
              }
            }
          }
        }

        // Compact Order Summary
        KJInfoCard(modifier = Modifier.testTag("checkout_order_summary_card")) {
          Text(
            text = stringResource(R.string.cart_summary_title),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = KJColors.MainText,
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          uiState.cartSnapshot.items.forEach { item ->
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "${item.quantity}× ${item.productName}",
                  style = MaterialTheme.typography.bodySmall.copy(
                    color = KJColors.MainText,
                    fontWeight = FontWeight.Medium,
                  ),
                )
                if (item.configurationSummary.isNotBlank()) {
                  Text(
                    text = item.configurationSummary,
                    style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
                  )
                }
              }
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = "${MoneyFormatter.formatMinorUnits(item.lineTotalMinor, currencyConfig = currency)} ${currency.code}",
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.MainText,
                  fontWeight = FontWeight.SemiBold,
                ),
              )
            }
          }

          if (breakdown != null) {
            HorizontalDivider(
              color = KJColors.SubtleDivider,
              modifier = Modifier.padding(vertical = KJSpacing.Sm),
            )
            CheckoutSummaryRow(
              label = stringResource(R.string.cart_summary_subtotal),
              value = "${MoneyFormatter.formatMinorUnits(breakdown.subtotalMinor, currencyConfig = currency)} ${currency.code}",
            )
            if (breakdown.discountAmountMinor > 0L) {
              CheckoutSummaryRow(
                label = stringResource(R.string.cart_summary_discount),
                value = "-${MoneyFormatter.formatMinorUnits(breakdown.discountAmountMinor, currencyConfig = currency)} ${currency.code}",
              )
            }
            val taxValue = when (val tax = breakdown.taxConfiguration) {
              TaxConfiguration.Unconfigured -> stringResource(R.string.cart_summary_tax_unconfigured)
              TaxConfiguration.ZeroTax -> stringResource(R.string.cart_summary_tax_zero, currency.code)
              is TaxConfiguration.Configured -> {
                val taxAmt = "${MoneyFormatter.formatMinorUnits(breakdown.taxAmountMinor ?: 0L, currencyConfig = currency)} ${currency.code}"
                if (tax.mode == com.example.domain.finance.TaxMode.INCLUSIVE) {
                  stringResource(R.string.cart_summary_tax_inclusive, taxAmt)
                } else {
                  taxAmt
                }
              }
            }
            CheckoutSummaryRow(
              label = stringResource(R.string.cart_summary_tax),
              value = taxValue,
            )
          }
        }

        // Payment Method Selector
        KJInfoCard(modifier = Modifier.testTag("checkout_payment_methods_card")) {
          Text(
            text = stringResource(R.string.checkout_payment_method_title),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = KJColors.MainText,
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          PaymentMethod.entries.forEach { method ->
            PaymentMethodRow(
              method = method,
              isSelected = uiState.selectedMethod == method && method.isAvailableInBatch5,
              onClick = { onSelectMethod(method) },
            )
            Spacer(modifier = Modifier.height(6.dp))
          }

          if (!uiState.unavailableMethodNotice.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Surface(
              color = KJColors.LightBlue,
              shape = RoundedCornerShape(KJCornerRadius.Small),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("checkout_method_unavailable_notice"),
            ) {
              Text(
                text = uiState.unavailableMethodNotice,
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.PrimaryBlue,
                  fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              )
            }
          }
        }

        // Cash Tender Entry & Change Calculation
        KJInfoCard(modifier = Modifier.testTag("checkout_cash_tender_card")) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = stringResource(R.string.checkout_cash_received_title),
              fontFamily = ManropeFontFamily,
              fontWeight = FontWeight.Bold,
              fontSize = 15.sp,
              color = KJColors.MainText,
            )
            Text(
              text = currency.code,
              style = MaterialTheme.typography.labelMedium.copy(
                color = KJColors.SecondaryText,
                fontWeight = FontWeight.SemiBold,
              ),
            )
          }
          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          OutlinedTextField(
            value = uiState.cashInput,
            onValueChange = onCashInputChanged,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("checkout_cash_input"),
            label = { Text(stringResource(R.string.checkout_cash_input_label)) },
            placeholder = { Text(stringResource(R.string.checkout_cash_input_hint)) },
            singleLine = true,
            enabled = !uiState.isSubmitting,
            keyboardOptions = KeyboardOptions(
              keyboardType = if (currency.fractionDigits == 0) {
                KeyboardType.Number
              } else {
                KeyboardType.Decimal
              },
            ),
            trailingIcon = {
              if (uiState.cashInput.isNotEmpty()) {
                IconButton(
                  onClick = onClearCashInput,
                  enabled = !uiState.isSubmitting,
                  modifier = Modifier.testTag("checkout_cash_clear_button"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Clear,
                    contentDescription = stringResource(R.string.checkout_cash_clear_cd),
                    tint = KJColors.SecondaryText,
                  )
                }
              }
            },
            shape = RoundedCornerShape(KJCornerRadius.Input),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = KJColors.PrimaryBlue,
              unfocusedBorderColor = KJColors.Border,
              focusedContainerColor = KJColors.White,
              unfocusedContainerColor = KJColors.Background,
            ),
          )

          if (uiState.quickCashAmounts.isNotEmpty()) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              uiState.quickCashAmounts.forEachIndexed { index, amountMinor ->
                val isExact = index == 0 && amountMinor == amountDueMinor
                val formattedAmount = MoneyFormatter.formatMinorUnits(
                  amountMinor,
                  currencyConfig = currency,
                )
                val chipLabel = if (isExact) {
                  stringResource(R.string.checkout_quick_exact, formattedAmount)
                } else {
                  "$formattedAmount ${currency.code}"
                }
                Surface(
                  onClick = { onQuickCashSelected(amountMinor) },
                  enabled = !uiState.isSubmitting,
                  shape = RoundedCornerShape(KJCornerRadius.Pill),
                  color = KJColors.LightBlue,
                  border = BorderStroke(1.dp, KJColors.PrimaryBlue.copy(alpha = 0.25f)),
                  modifier = Modifier
                    .heightIn(min = KJSpacing.MinTouchTarget)
                    .testTag(if (isExact) "checkout_quick_exact" else "checkout_quick_amount_$index"),
                ) {
                  Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                  ) {
                    Text(
                      text = chipLabel,
                      style = MaterialTheme.typography.labelMedium.copy(
                        color = KJColors.PrimaryBlue,
                        fontWeight = FontWeight.SemiBold,
                      ),
                    )
                  }
                }
              }
            }
          }

          Spacer(modifier = Modifier.height(KJSpacing.Md))

          // Live Change Due / Validation Box
          when (val validation = uiState.tenderValidation) {
            is CashTenderValidationResult.Valid -> {
              Surface(
                color = KJColors.SuccessContainer,
                shape = RoundedCornerShape(KJCornerRadius.Small),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("checkout_change_due_box"),
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                      imageVector = Icons.Rounded.CheckCircle,
                      contentDescription = null,
                      tint = KJColors.Success,
                      modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                      text = if (validation.isExact) {
                        stringResource(R.string.checkout_exact_cash_label)
                      } else {
                        stringResource(R.string.checkout_change_due_label)
                      },
                      style = MaterialTheme.typography.labelLarge.copy(
                        color = KJColors.MainText,
                        fontWeight = FontWeight.SemiBold,
                      ),
                    )
                  }
                  Text(
                    text = "${MoneyFormatter.formatMinorUnits(validation.changeDueMinor, currencyConfig = currency)} ${currency.code}",
                    fontFamily = ManropeFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = KJColors.Success,
                    modifier = Modifier.testTag("checkout_change_due_value"),
                  )
                }
              }
            }

            is CashTenderValidationResult.Invalid -> {
              if (validation.error != CashTenderError.EMPTY) {
                Surface(
                  color = KJColors.DangerContainer,
                  shape = RoundedCornerShape(KJCornerRadius.Small),
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("checkout_tender_error_box"),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.ErrorOutline,
                      contentDescription = null,
                      tint = KJColors.Danger,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    val detailText = if (validation.error == CashTenderError.INSUFFICIENT &&
                      validation.shortfallMinor != null
                    ) {
                      stringResource(
                        R.string.checkout_shortfall_error,
                        MoneyFormatter.formatMinorUnits(validation.shortfallMinor, currencyConfig = currency),
                        currency.code,
                      )
                    } else {
                      validation.message
                    }
                    Text(
                      text = detailText,
                      style = MaterialTheme.typography.bodySmall.copy(
                        color = KJColors.Danger,
                        fontWeight = FontWeight.Medium,
                      ),
                    )
                  }
                }
              }
            }
          }
        }

        if (!uiState.finalizationError.isNullOrBlank()) {
          Surface(
            color = KJColors.DangerContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            border = BorderStroke(1.dp, KJColors.Danger.copy(alpha = 0.4f)),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("checkout_finalization_error"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = KJColors.Danger,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = uiState.finalizationError,
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.Danger,
                  fontWeight = FontWeight.Medium,
                ),
              )
            }
          }
        }
      }
    }

    // Bottom action bar
    Surface(
      color = KJColors.White,
      shadowElevation = 8.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .widthIn(max = KJSpacing.ContentMaxWidth)
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md),
      ) {
        if (uiState.isSubmitting) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = KJSpacing.MinTouchTarget),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(20.dp),
              color = KJColors.PrimaryBlue,
              strokeWidth = 2.dp,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
              text = stringResource(R.string.checkout_finalizing),
              style = MaterialTheme.typography.labelLarge.copy(color = KJColors.PrimaryBlue),
            )
          }
        } else {
          KJPrimaryButton(
            text = stringResource(R.string.checkout_complete_cash_sale),
            onClick = onCompleteCashSale,
            enabled = uiState.canCompleteCashSale,
            leadingIcon = Icons.Rounded.Payments,
            modifier = Modifier.testTag("checkout_complete_button"),
          )
        }
      }
    }
  }
}

@Composable
private fun CheckoutSummaryRow(
  label: String,
  value: String,
) {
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
        color = KJColors.MainText,
        fontWeight = FontWeight.SemiBold,
      ),
    )
  }
}

@Composable
private fun PaymentMethodRow(
  method: PaymentMethod,
  isSelected: Boolean,
  onClick: () -> Unit,
) {
  val icon: ImageVector = when (method) {
    PaymentMethod.CASH -> Icons.Rounded.Payments
    PaymentMethod.CARD -> Icons.Rounded.CreditCard
    PaymentMethod.BANK_TRANSFER -> Icons.Rounded.AccountBalance
    PaymentMethod.MOBILE_MONEY -> Icons.Rounded.PhoneAndroid
    PaymentMethod.CREDIT -> Icons.AutoMirrored.Rounded.ReceiptLong
  }

  Surface(
    shape = RoundedCornerShape(KJCornerRadius.Button),
    color = when {
      isSelected -> KJColors.LightBlue
      method.isAvailableInBatch5 -> KJColors.White
      else -> KJColors.Background
    },
    border = BorderStroke(
      width = if (isSelected) 1.5.dp else 1.dp,
      color = if (isSelected) KJColors.PrimaryBlue else KJColors.Border,
    ),
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = KJSpacing.MinTouchTarget)
      .clickable(onClick = onClick)
      .testTag("payment_method_${method.code.lowercase()}"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (method.isAvailableInBatch5) KJColors.PrimaryBlue else KJColors.SecondaryText,
        modifier = Modifier.size(22.dp),
      )
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = method.displayLabel,
          style = MaterialTheme.typography.bodyMedium.copy(
            color = if (method.isAvailableInBatch5) KJColors.MainText else KJColors.SecondaryText,
            fontWeight = FontWeight.SemiBold,
          ),
        )
        if (!method.isAvailableInBatch5 && method.unavailableReason != null) {
          Text(
            text = method.unavailableReason,
            style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
            maxLines = 2,
          )
        }
      }
      Spacer(modifier = Modifier.width(8.dp))
      Surface(
        shape = RoundedCornerShape(KJCornerRadius.Pill),
        color = if (method.isAvailableInBatch5) KJColors.SuccessContainer else KJColors.SubtleDivider,
      ) {
        Text(
          text = if (method.isAvailableInBatch5) {
            stringResource(R.string.checkout_method_ready_badge)
          } else {
            stringResource(R.string.checkout_method_unavailable_badge)
          },
          style = MaterialTheme.typography.labelSmall.copy(
            color = if (method.isAvailableInBatch5) KJColors.Success else KJColors.SecondaryText,
            fontWeight = FontWeight.SemiBold,
          ),
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
      }
    }
  }
}
