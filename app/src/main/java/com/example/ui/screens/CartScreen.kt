package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.cart.CartLineItem
import com.example.domain.cart.PriceChangeStatus
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.OrderFinancialBreakdown
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.ui.cart.CartFeedbackEvent
import com.example.ui.cart.CartUiState
import com.example.ui.components.KJConfirmationDialog
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJErrorState
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.components.KJPriceText
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJQuantityStepper
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.components.rememberProductDrawableResId
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJElevation
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.ManropeFontFamily
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Approved Kurt & Jambo Cashier Cart screen.
 * Compact white item cards, small thumbnails, integer minor-unit financial summary, honest tax /
 * discount configuration boundaries, confirmation dialogs for remove/clear, and bottom nav clearance.
 */
@Composable
fun CartScreen(
  uiState: CartUiState,
  onBackToSales: () -> Unit,
  onIncreaseQuantity: (CartLineItem) -> Unit,
  onDecreaseQuantity: (CartLineItem) -> Unit,
  onRequestRemove: (CartLineItem) -> Unit,
  onConfirmRemove: () -> Unit,
  onDismissRemoveDialog: () -> Unit,
  onRequestClearCart: () -> Unit,
  onConfirmClearCart: () -> Unit,
  onDismissClearDialog: () -> Unit,
  onAcceptPriceUpdate: (CartLineItem) -> Unit,
  onRetryPersistence: () -> Unit,
  onCheckoutClick: () -> Unit,
  modifier: Modifier = Modifier,
  feedbackEvents: Flow<CartFeedbackEvent> = emptyFlow(),
) {
  val resources = LocalResources.current
  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(feedbackEvents, resources) {
    feedbackEvents.collect { event ->
      val msg = when (event) {
        is CartFeedbackEvent.ItemRemoved -> resources.getString(R.string.cart_feedback_removed, event.productName)
        CartFeedbackEvent.CartCleared -> resources.getString(R.string.cart_feedback_cleared)
        is CartFeedbackEvent.PriceUpdated -> resources.getString(R.string.cart_feedback_price_updated, event.productName)
        is CartFeedbackEvent.StockLimitReached -> resources.getString(R.string.cart_feedback_stock_limit, event.available)
        is CartFeedbackEvent.ErrorMessage -> event.message
      }
      snackbarHostState.currentSnackbarData?.dismiss()
      snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Short)
    }
  }

  uiState.pendingRemoveLine?.let { line ->
    KJConfirmationDialog(
      title = stringResource(R.string.cart_remove_dialog_title),
      message = stringResource(R.string.cart_remove_dialog_message, line.productName),
      confirmLabel = stringResource(R.string.cart_remove_confirm),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = true,
      onConfirm = onConfirmRemove,
      onDismiss = onDismissRemoveDialog,
    )
  }

  if (uiState.isClearDialogVisible) {
    KJConfirmationDialog(
      title = stringResource(R.string.cart_clear_dialog_title),
      message = stringResource(R.string.cart_clear_dialog_message),
      confirmLabel = stringResource(R.string.cart_clear_confirm),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = true,
      onConfirm = onConfirmClearCart,
      onDismiss = onDismissClearDialog,
    )
  }

  val itemCountLabel = when (uiState.totalItemCount) {
    0 -> stringResource(R.string.cart_header_item_zero)
    1 -> stringResource(R.string.cart_header_item_one)
    else -> stringResource(R.string.cart_header_item_many, uiState.totalItemCount)
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_cart"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      // Compact Cart Header
      Surface(
        color = KJColors.White,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Sm, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onBackToSales,
            modifier = Modifier.testTag("cart_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.cd_back),
              tint = KJColors.DeepNavy,
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.cart_title),
              style = MaterialTheme.typography.titleLarge.copy(
                color = KJColors.DeepNavy,
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp,
              ),
              maxLines = 1,
            )
            Text(
              text = itemCountLabel,
              style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
              maxLines = 1,
              modifier = Modifier.testTag("cart_item_count_label"),
            )
          }
          if (uiState.items.isNotEmpty()) {
            TextButton(
              onClick = onRequestClearCart,
              modifier = Modifier.testTag("cart_clear_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = KJColors.Danger,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = stringResource(R.string.cart_clear_action),
                style = MaterialTheme.typography.labelLarge.copy(color = KJColors.Danger),
              )
            }
          }
        }
      }

      val snapshot = uiState.snapshot

      when {
        snapshot.isRestoring -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .padding(KJSpacing.Xl)
              .testTag("cart_restoring_state"),
            contentAlignment = Alignment.Center,
          ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
              KJLoadingIndicator()
              Spacer(modifier = Modifier.height(KJSpacing.Md))
              Text(
                text = stringResource(R.string.cart_restoring_label),
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
              )
            }
          }
        }

        snapshot.persistenceError != null && uiState.items.isEmpty() -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xl),
          ) {
            KJErrorState(
              title = stringResource(R.string.cart_persistence_error_title),
              message = snapshot.persistenceError,
              onRetry = onRetryPersistence,
              modifier = Modifier.testTag("cart_persistence_error_state"),
            )
          }
        }

        uiState.items.isEmpty() -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .padding(
                start = KJSpacing.Lg,
                end = KJSpacing.Lg,
                top = KJSpacing.Xl,
                bottom = KJSpacing.BottomNavClearance,
              ),
          ) {
            KJEmptyState(
              icon = Icons.Rounded.ShoppingCart,
              title = stringResource(R.string.cart_empty_v4_title),
              message = stringResource(R.string.cart_empty_v4_message),
              actionLabel = stringResource(R.string.cart_button_browse),
              onActionClick = onBackToSales,
              modifier = Modifier.testTag("cart_empty_state"),
            )
          }
        }

        else -> {
          LazyColumn(
            modifier = Modifier
              .fillMaxSize()
              .testTag("cart_items_list"),
            contentPadding = PaddingValues(
              start = KJSpacing.Lg,
              end = KJSpacing.Lg,
              top = KJSpacing.Md,
              bottom = KJSpacing.BottomNavClearance,
            ),
            verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            if (snapshot.persistenceError != null) {
              item(key = "banner_persistence_error") {
                KJCartNoticeBanner(
                  icon = Icons.Rounded.ErrorOutline,
                  title = stringResource(R.string.cart_persistence_error_title),
                  message = snapshot.persistenceError,
                  tone = KJStatusTone.DANGER,
                  actionLabel = stringResource(R.string.action_retry),
                  onActionClick = onRetryPersistence,
                  modifier = Modifier.testTag("cart_persistence_error_banner"),
                )
              }
            }

            if (!snapshot.isFinancialConfigComplete) {
              item(key = "banner_tax_unconfigured") {
                KJCartNoticeBanner(
                  icon = Icons.Rounded.Info,
                  title = stringResource(R.string.cart_config_incomplete_title),
                  message = stringResource(R.string.cart_config_incomplete_message),
                  tone = KJStatusTone.WARNING,
                  modifier = Modifier.testTag("cart_config_incomplete_banner"),
                )
              }
            }

            items(
              items = uiState.items,
              key = { item -> item.lineId },
            ) { item ->
              KJCartItemCard(
                item = item,
                currencyConfig = snapshot.currencyConfig,
                onIncrease = { onIncreaseQuantity(item) },
                onDecrease = { onDecreaseQuantity(item) },
                onRemove = { onRequestRemove(item) },
                onAcceptPriceUpdate = { onAcceptPriceUpdate(item) },
              )
            }

            item(key = "cart_order_summary") {
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              when (val fin = uiState.financialResult) {
                is FinancialCalculationResult.Success -> {
                  KJOrderSummaryCard(breakdown = fin.breakdown)
                }
                is FinancialCalculationResult.Failure -> {
                  KJCartNoticeBanner(
                    icon = Icons.Rounded.ErrorOutline,
                    title = stringResource(R.string.cart_financial_error_title),
                    message = fin.message,
                    tone = KJStatusTone.DANGER,
                    modifier = Modifier.testTag("cart_financial_error_banner"),
                  )
                }
              }
            }

            item(key = "cart_bottom_actions") {
              val blockedReason = when {
                snapshot.hasUnavailableItems -> stringResource(R.string.cart_checkout_blocked_unavailable)
                snapshot.hasStockIssues -> stringResource(R.string.cart_checkout_blocked_stock)
                !snapshot.isFinancialConfigComplete -> stringResource(R.string.cart_checkout_blocked_config)
                else -> null
              }

              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(top = KJSpacing.Xs),
                verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
              ) {
                if (blockedReason != null) {
                  Text(
                    text = blockedReason,
                    style = MaterialTheme.typography.labelSmall.copy(
                      color = KJColors.Warning,
                      fontWeight = FontWeight.Medium,
                    ),
                    modifier = Modifier
                      .padding(horizontal = 4.dp)
                      .testTag("cart_checkout_blocked_reason"),
                  )
                }

                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(KJSpacing.Md),
                ) {
                  KJSecondaryButton(
                    text = stringResource(R.string.cart_continue_shopping),
                    onClick = onBackToSales,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("cart_continue_button"),
                  )
                  KJPrimaryButton(
                    text = stringResource(R.string.cart_checkout_action),
                    enabled = uiState.canProceedToCheckout,
                    onClick = onCheckoutClick,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("cart_checkout_button"),
                  )
                }
              }
            }
          }
        }
      }
    }

    SnackbarHost(
      hostState = snackbarHostState,
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(
          start = KJSpacing.Lg,
          end = KJSpacing.Lg,
          bottom = KJSpacing.BottomNavClearance + 4.dp,
        )
        .testTag("cart_feedback_snackbar"),
    ) { data ->
      Snackbar(
        containerColor = KJColors.DeepNavy,
        contentColor = KJColors.White,
        shape = RoundedCornerShape(KJCornerRadius.Input),
      ) {
        Text(
          text = data.visuals.message,
          style = MaterialTheme.typography.labelLarge.copy(color = KJColors.White),
        )
      }
    }
  }
}

@Composable
private fun KJCartItemCard(
  item: CartLineItem,
  currencyConfig: com.example.domain.finance.CurrencyConfig,
  onIncrease: () -> Unit,
  onDecrease: () -> Unit,
  onRemove: () -> Unit,
  onAcceptPriceUpdate: () -> Unit,
) {
  val thumbnailResId = rememberProductDrawableResId(item.imageResName)
  val isAvailable = item.isAvailableInCatalog && !item.isOutOfStock
  val cardTag = if (item.selectedOptions.isEmpty()) {
    "cart_draft_item_${item.productId}"
  } else {
    "cart_line_${item.lineId}"
  }

  Surface(
    shape = RoundedCornerShape(KJCornerRadius.Card),
    color = KJColors.White,
    border = BorderStroke(
      width = 1.dp,
      color = when {
        !isAvailable || item.isStockExceeded -> KJColors.Danger.copy(alpha = 0.45f)
        item.hasPriceChange -> KJColors.Warning.copy(alpha = 0.5f)
        else -> KJColors.Border
      },
    ),
    shadowElevation = KJElevation.Subtle,
    modifier = Modifier
      .fillMaxWidth()
      .testTag(cardTag),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Md, vertical = 10.dp)
        .testTag("cart_line_body_${item.lineId}"),
      verticalArrangement = Arrangement.spacedBy(KJSpacing.Xs),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // Small compact product thumbnail (60dp) — avoids full-size image decode cost in Cart
        Box(
          modifier = Modifier
            .size(58.dp)
            .clip(RoundedCornerShape(KJCornerRadius.Small))
            .background(KJColors.LightBlue),
          contentAlignment = Alignment.Center,
        ) {
          if (thumbnailResId != 0) {
            Image(
              painter = painterResource(id = thumbnailResId),
              contentDescription = item.productName,
              contentScale = ContentScale.Crop,
              modifier = Modifier
                .fillMaxSize()
                .alpha(if (isAvailable) 1f else 0.5f),
            )
          } else {
            Image(
              painter = painterResource(id = R.drawable.ic_product_placeholder),
              contentDescription = item.productName,
              contentScale = ContentScale.Fit,
              modifier = Modifier
                .size(28.dp)
                .alpha(if (isAvailable) 0.9f else 0.45f),
            )
          }
        }

        Spacer(modifier = Modifier.width(KJSpacing.Md))

        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = item.productName,
            style = MaterialTheme.typography.titleSmall.copy(
              color = if (isAvailable) KJColors.DeepNavy else KJColors.SecondaryText,
              fontWeight = FontWeight.SemiBold,
              fontSize = 14.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (item.configurationSummary.isNotBlank()) {
            Text(
              text = item.configurationSummary,
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.SecondaryBlue,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
              ),
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
          Text(
            text = stringResource(
              R.string.cart_item_price_each,
              MoneyFormatter.formatMinorUnits(item.capturedUnitPriceMinor, currencyConfig = currencyConfig),
              item.currencyCode,
            ),
            style = MaterialTheme.typography.labelSmall.copy(
              color = KJColors.SecondaryText,
              fontSize = 11.sp,
            ),
            maxLines = 1,
          )
        }

        IconButton(
          onClick = onRemove,
          modifier = Modifier.testTag("cart_remove_${item.lineId}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = stringResource(R.string.cd_remove_item, item.productName),
            tint = KJColors.SecondaryText,
            modifier = Modifier.size(20.dp),
          )
        }
      }

      // Bottom row: Quantity stepper + Line Total
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        KJQuantityStepper(
          quantity = item.quantity,
          onDecrease = onDecrease,
          onIncrease = onIncrease,
          compact = true,
          increaseEnabled = isAvailable && (!item.trackStock || item.stockQuantity == null || item.quantity < item.stockQuantity),
          decreaseTestTag = "cart_qty_dec_${item.lineId}",
          increaseTestTag = "cart_qty_inc_${item.lineId}",
          valueTestTag = "cart_qty_val_${item.lineId}",
        )
        KJPriceText(
          formattedAmount = MoneyFormatter.formatMinorUnits(item.lineTotalMinor, currencyConfig = currencyConfig),
          currency = item.currencyCode,
          color = if (isAvailable) KJColors.PrimaryBlue else KJColors.SecondaryText,
          large = false,
          modifier = Modifier.testTag("cart_line_total_${item.lineId}"),
        )
      }

      // Inline warnings for unavailable / stock exceeded / price change
      if (!isAvailable) {
        KJStatusIndicator(
          label = stringResource(R.string.cart_item_unavailable_warning),
          tone = KJStatusTone.DANGER,
          showDot = true,
          modifier = Modifier.testTag("cart_item_unavailable_${item.lineId}"),
        )
      } else if (item.isStockExceeded && item.stockQuantity != null) {
        KJStatusIndicator(
          label = stringResource(R.string.cart_item_stock_exceeded, item.stockQuantity),
          tone = KJStatusTone.WARNING,
          showDot = true,
          modifier = Modifier.testTag("cart_item_stock_warning_${item.lineId}"),
        )
      }

      val catalogPriceText = item.currentCatalogPriceMinor?.let {
        MoneyFormatter.formatMinorUnits(it, currencyConfig = currencyConfig)
      }
      if (item.hasPriceChange && catalogPriceText != null) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(KJCornerRadius.XSmall))
            .background(KJColors.WarningContainer)
            .padding(horizontal = KJSpacing.Sm, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(
                if (item.priceChangeStatus == PriceChangeStatus.INCREASED) {
                  R.string.cart_item_price_changed_up
                } else {
                  R.string.cart_item_price_changed_down
                },
                catalogPriceText,
                item.currencyCode,
              ),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.DeepNavy,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
              ),
            )
            Text(
              text = stringResource(
                R.string.cart_item_captured_price_note,
                MoneyFormatter.formatMinorUnits(item.capturedBasePriceMinor, currencyConfig = currencyConfig),
                item.currencyCode,
              ),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.SecondaryText,
                fontSize = 10.sp,
              ),
            )
          }
          TextButton(
            onClick = onAcceptPriceUpdate,
            modifier = Modifier.testTag("cart_accept_price_${item.lineId}"),
          ) {
            Text(
              text = stringResource(R.string.cart_item_update_price_action),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.PrimaryBlue,
                fontWeight = FontWeight.Bold,
              ),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun KJOrderSummaryCard(
  breakdown: OrderFinancialBreakdown,
) {
  val currency = breakdown.currencyConfig
  val code = currency.code

  KJInfoCard(modifier = Modifier.testTag("cart_order_summary_card")) {
    Text(
      text = stringResource(R.string.cart_summary_title),
      style = MaterialTheme.typography.titleSmall.copy(
        color = KJColors.DeepNavy,
        fontWeight = FontWeight.Bold,
      ),
    )
    Spacer(modifier = Modifier.height(KJSpacing.Md))

    KJSummaryRow(
      label = stringResource(R.string.cart_summary_subtotal),
      value = "${MoneyFormatter.formatMinorUnits(breakdown.subtotalMinor, currencyConfig = currency)} $code",
      valueTestTag = "cart_summary_subtotal_value",
    )

    if (breakdown.discountAmountMinor > 0L) {
      Spacer(modifier = Modifier.height(KJSpacing.Xs))
      KJSummaryRow(
        label = stringResource(R.string.cart_summary_discount),
        value = "-${MoneyFormatter.formatMinorUnits(breakdown.discountAmountMinor, currencyConfig = currency)} $code",
        valueColor = KJColors.Success,
        valueTestTag = "cart_summary_discount_value",
      )
    }

    Spacer(modifier = Modifier.height(KJSpacing.Xs))
    val taxLabel: String
    val taxValue: String
    val taxColor = when (val tax = breakdown.taxConfiguration) {
      TaxConfiguration.Unconfigured -> {
        taxLabel = stringResource(R.string.cart_summary_tax)
        taxValue = stringResource(R.string.cart_summary_tax_unconfigured)
        KJColors.Warning
      }
      TaxConfiguration.ZeroTax -> {
        taxLabel = stringResource(R.string.cart_summary_tax)
        taxValue = stringResource(R.string.cart_summary_tax_zero, code)
        KJColors.SecondaryText
      }
      is TaxConfiguration.Configured -> {
        taxLabel = "${tax.label} (${tax.formattedRatePercent})"
        val formattedTax = "${MoneyFormatter.formatMinorUnits(breakdown.taxAmountMinor ?: 0L, currencyConfig = currency)} $code"
        taxValue = if (tax.mode == TaxMode.INCLUSIVE) {
          stringResource(R.string.cart_summary_tax_inclusive, formattedTax)
        } else {
          formattedTax
        }
        KJColors.MainText
      }
    }
    KJSummaryRow(
      label = taxLabel,
      value = taxValue,
      valueColor = taxColor,
      valueTestTag = "cart_summary_tax_value",
    )

    Spacer(modifier = Modifier.height(KJSpacing.Md))
    HorizontalDivider(color = KJColors.SubtleDivider)
    Spacer(modifier = Modifier.height(KJSpacing.Md))

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = if (breakdown.isTaxConfigured) {
          stringResource(R.string.cart_summary_grand_total)
        } else {
          stringResource(R.string.cart_summary_estimated_total)
        },
        style = MaterialTheme.typography.titleMedium.copy(
          color = KJColors.DeepNavy,
          fontWeight = FontWeight.Bold,
        ),
      )
      Text(
        text = "${MoneyFormatter.formatMinorUnits(breakdown.grandTotalMinor, currencyConfig = currency)} $code",
        fontFamily = ManropeFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        color = KJColors.PrimaryBlue,
        modifier = Modifier.testTag("cart_summary_grand_total_value"),
      )
    }

    Spacer(modifier = Modifier.height(KJSpacing.Sm))
    Text(
      text = stringResource(R.string.cart_discount_policy_note),
      style = MaterialTheme.typography.labelSmall.copy(
        color = KJColors.SecondaryText,
        fontSize = 11.sp,
      ),
    )
  }
}

@Composable
private fun KJSummaryRow(
  label: String,
  value: String,
  valueColor: androidx.compose.ui.graphics.Color = KJColors.MainText,
  valueTestTag: String? = null,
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
    Text(
      text = value,
      style = MaterialTheme.typography.bodyMedium.copy(
        color = valueColor,
        fontWeight = FontWeight.SemiBold,
      ),
      modifier = if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier,
    )
  }
}

@Composable
private fun KJCartNoticeBanner(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  title: String,
  message: String,
  tone: KJStatusTone,
  modifier: Modifier = Modifier,
  actionLabel: String? = null,
  onActionClick: (() -> Unit)? = null,
) {
  val (bg, fg) = when (tone) {
    KJStatusTone.DANGER -> KJColors.DangerContainer to KJColors.Danger
    KJStatusTone.WARNING -> KJColors.WarningContainer to KJColors.Warning
    else -> KJColors.LightBlue to KJColors.PrimaryBlue
  }
  Row(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(KJCornerRadius.Input))
      .background(bg)
      .border(1.dp, fg.copy(alpha = 0.25f), RoundedCornerShape(KJCornerRadius.Input))
      .padding(KJSpacing.Md),
    verticalAlignment = Alignment.Top,
  ) {
    Icon(
      imageVector = if (tone == KJStatusTone.WARNING) Icons.Rounded.WarningAmber else icon,
      contentDescription = null,
      tint = fg,
      modifier = Modifier
        .padding(top = 2.dp)
        .size(18.dp),
    )
    Spacer(modifier = Modifier.width(KJSpacing.Sm))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.labelLarge.copy(
          color = KJColors.DeepNavy,
          fontWeight = FontWeight.SemiBold,
        ),
      )
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
      )
      if (actionLabel != null && onActionClick != null) {
        TextButton(onClick = onActionClick) {
          Text(
            text = actionLabel,
            style = MaterialTheme.typography.labelLarge.copy(color = KJColors.PrimaryBlue),
          )
        }
      }
    }
  }
}
