package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ShoppingCart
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.domain.catalog.CatalogProduct
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJElevation
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles

/**
 * Streamlined Three-Click Quick Sell & Product Preview Dialog:
 *  - Click 1: Tap product card on Sales screen
 *  - Click 2: Adjust quantity (`-` / `+`)
 *  - Click 3: Tap `SELL` to commit offline sale immediately
 *
 * Keeps `product_preview_dialog` and `product_preview_add_button` (secondary Add to Cart)
 * so multi-item cart flows and existing Batch 3 tests remain intact.
 */
@Composable
fun KJProductPreviewDialog(
  product: CatalogProduct,
  onAddToCart: (CatalogProduct) -> Unit,
  onDismiss: () -> Unit,
  onViewFullDetails: ((CatalogProduct) -> Unit)? = null,
  quickSellEnabled: Boolean = false,
  quickSellQuantity: Int = 1,
  quickSellFormattedTotal: String = product.formattedPrice,
  quickSellCurrencySymbol: String = product.currencyCode,
  quickSellCashInput: String = "",
  quickSellFormattedChange: String = "0.00",
  quickSellChangePositive: Boolean = false,
  quickSellIsConfigComplete: Boolean = true,
  isQuickSellSubmitting: Boolean = false,
  quickSellError: String? = null,
  canSubmitQuickSell: Boolean = false,
  onQuickSellQuantityChange: ((Int) -> Unit)? = null,
  onQuickSellCashInputChange: ((String) -> Unit)? = null,
  onQuickSellSubmit: (() -> Unit)? = null,
) {
  val showQuickSell = quickSellEnabled && onQuickSellSubmit != null && onQuickSellQuantityChange != null
  val maxStock = if (product.trackStock) product.stockQuantity else null
  val canIncrement = product.canAddToCart && !isQuickSellSubmitting && (maxStock == null || quickSellQuantity < maxStock)
  val canDecrement = product.canAddToCart && !isQuickSellSubmitting && quickSellQuantity > 1

  Dialog(
    onDismissRequest = { if (!isQuickSellSubmitting) onDismiss() },
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Xl)
        .testTag("product_preview_dialog"),
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      shadowElevation = KJElevation.NavTray,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(if (showQuickSell) 16f / 7.5f else 16f / 10f),
        ) {
          KJProductImage(
            product = product,
            modifier = Modifier.fillMaxSize(),
          )

          IconButton(
            onClick = { if (!isQuickSellSubmitting) onDismiss() },
            enabled = !isQuickSellSubmitting,
            modifier = Modifier
              .align(Alignment.TopEnd)
              .padding(KJSpacing.Sm)
              .clip(CircleShape)
              .background(KJColors.White.copy(alpha = 0.92f))
              .testTag("product_preview_close_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.product_preview_close_cd),
              tint = KJColors.DeepNavy,
              modifier = Modifier.size(20.dp),
            )
          }
        }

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
              text = product.categoryName,
              style = MaterialTheme.typography.labelMedium.copy(
                color = KJColors.SecondaryBlue,
                fontWeight = FontWeight.SemiBold,
              ),
            )
            KJStatusIndicator(
              label = when {
                product.isOutOfStock -> stringResource(R.string.product_out_of_stock_badge)
                !product.isAvailable -> stringResource(R.string.product_unavailable_badge)
                maxStock != null -> stringResource(R.string.quick_sell_stock_left, maxStock)
                else -> stringResource(R.string.product_in_stock_badge)
              },
              tone = if (product.canAddToCart) KJStatusTone.SUCCESS else KJStatusTone.DANGER,
              showDot = true,
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Xs))
          Text(
            text = product.name,
            style = MaterialTheme.typography.headlineSmall.copy(color = KJColors.DeepNavy),
          )

          if (!product.code.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = stringResource(R.string.product_code_label, product.code),
              style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            KJPriceText(
              formattedAmount = product.formattedPrice,
              currency = product.currencyCode,
              large = false,
              color = KJColors.SecondaryBlue,
            )
            if (showQuickSell) {
              KJStatusIndicator(
                label = stringResource(R.string.quick_sell_payment_cash),
                tone = KJStatusTone.INFO,
              )
            }
          }

          if (showQuickSell) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))

            // Quantity stepper (Click 2)
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(KJCornerRadius.Input))
                .background(KJColors.Background)
                .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Input))
                .padding(horizontal = KJSpacing.Sm, vertical = KJSpacing.Xs),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = stringResource(R.string.quick_sell_quantity_label),
                style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                modifier = Modifier.padding(start = KJSpacing.Xs),
              )
              Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                  onClick = { onQuickSellQuantityChange(quickSellQuantity - 1) },
                  enabled = canDecrement,
                  modifier = Modifier.testTag("quick_sell_qty_dec"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = stringResource(R.string.cd_decrease_quantity),
                    tint = if (canDecrement) KJColors.DeepNavy else KJColors.SecondaryText,
                  )
                }
                Text(
                  text = quickSellQuantity.toString(),
                  style = KJTextStyles.PriceLarge.copy(color = KJColors.DeepNavy),
                  textAlign = TextAlign.Center,
                  modifier = Modifier
                    .width(44.dp)
                    .testTag("quick_sell_qty_value"),
                )
                IconButton(
                  onClick = { onQuickSellQuantityChange(quickSellQuantity + 1) },
                  enabled = canIncrement,
                  modifier = Modifier.testTag("quick_sell_qty_inc"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.cd_increase_quantity),
                    tint = if (canIncrement) KJColors.PrimaryBlue else KJColors.SecondaryText,
                  )
                }
              }
            }

            Spacer(modifier = Modifier.height(KJSpacing.Sm))

            // Exact FinancialEngine Total summary
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(KJCornerRadius.Input))
                .background(KJColors.LightBlue)
                .padding(horizontal = KJSpacing.Md, vertical = KJSpacing.Sm),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = stringResource(R.string.quick_sell_total_label),
                style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
              )
              KJPriceText(
                formattedAmount = quickSellFormattedTotal,
                currency = quickSellCurrencySymbol,
                large = true,
                color = KJColors.PrimaryBlue,
                modifier = Modifier.testTag("quick_sell_total_text"),
              )
            }

            // Optional cash tender field (blank defaults to exact amount so no typing needed!)
            if (onQuickSellCashInputChange != null && quickSellIsConfigComplete) {
              Spacer(modifier = Modifier.height(KJSpacing.Sm))
              OutlinedTextField(
                value = quickSellCashInput,
                onValueChange = onQuickSellCashInputChange,
                enabled = !isQuickSellSubmitting && product.canAddToCart,
                singleLine = true,
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Rounded.Payments,
                    contentDescription = null,
                    tint = KJColors.SecondaryBlue,
                    modifier = Modifier.size(18.dp),
                  )
                },
                label = {
                  Text(
                    text = stringResource(R.string.quick_sell_cash_optional_label),
                    style = MaterialTheme.typography.labelSmall,
                  )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = KJColors.PrimaryBlue,
                  unfocusedBorderColor = KJColors.Border,
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("quick_sell_cash_input"),
              )
              if (quickSellChangePositive && quickSellError == null) {
                Spacer(modifier = Modifier.height(KJSpacing.Xs))
                Text(
                  text = stringResource(
                    R.string.quick_sell_change_label,
                    quickSellFormattedChange,
                    quickSellCurrencySymbol,
                  ),
                  style = MaterialTheme.typography.labelMedium.copy(
                    color = KJColors.Success,
                    fontWeight = FontWeight.SemiBold,
                  ),
                  modifier = Modifier.testTag("quick_sell_change_text"),
                )
              }
            }

            if (!quickSellIsConfigComplete && quickSellError == null) {
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Text(
                text = stringResource(R.string.quick_sell_tax_pending_note),
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Warning),
                modifier = Modifier.testTag("quick_sell_tax_pending_note"),
              )
            }

            if (!quickSellError.isNullOrBlank()) {
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              Text(
                text = quickSellError,
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.Danger,
                  fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.testTag("quick_sell_error_text"),
              )
            }

            Spacer(modifier = Modifier.height(KJSpacing.Md))

            // Primary Click 3: SELL button
            KJPrimaryButton(
              text = if (isQuickSellSubmitting) {
                stringResource(R.string.quick_sell_submitting)
              } else {
                stringResource(R.string.quick_sell_button)
              },
              leadingIcon = Icons.Rounded.CheckCircle,
              enabled = canSubmitQuickSell,
              onClick = onQuickSellSubmit,
              modifier = Modifier.testTag("quick_sell_submit_button"),
            )

            Spacer(modifier = Modifier.height(KJSpacing.Sm))

            // Secondary Add to Cart (multi-item order flow + keeps existing Batch 3 testTag!)
            KJSecondaryButton(
              text = if (product.canAddToCart) {
                stringResource(R.string.quick_sell_add_to_cart_secondary)
              } else {
                stringResource(R.string.product_unavailable_badge)
              },
              leadingIcon = Icons.Rounded.ShoppingCart,
              enabled = product.canAddToCart && !isQuickSellSubmitting,
              onClick = {
                onAddToCart(product)
                onDismiss()
              },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("product_preview_add_button"),
            )
          } else {
            if (!product.description.isNullOrBlank()) {
              Spacer(modifier = Modifier.height(KJSpacing.Md))
              Text(
                text = product.description,
                style = MaterialTheme.typography.bodyMedium.copy(color = KJColors.SecondaryText),
              )
            }

            Spacer(modifier = Modifier.height(KJSpacing.Lg))
            KJPrimaryButton(
              text = if (product.canAddToCart) {
                stringResource(R.string.product_add_to_cart)
              } else {
                stringResource(R.string.product_unavailable_badge)
              },
              leadingIcon = Icons.Rounded.ShoppingCart,
              enabled = product.canAddToCart,
              onClick = {
                onAddToCart(product)
                onDismiss()
              },
              modifier = Modifier.testTag("product_preview_add_button"),
            )
          }

          if (onViewFullDetails != null) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            KJSecondaryButton(
              text = stringResource(R.string.product_details_full_action),
              enabled = !isQuickSellSubmitting,
              onClick = {
                onDismiss()
                onViewFullDetails(product)
              },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("product_preview_full_details_button"),
            )
          }
        }
      }
    }
  }
}
