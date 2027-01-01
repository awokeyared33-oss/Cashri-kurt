package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.catalog.ProductModifierGroup
import com.example.domain.catalog.ProductModifierOption
import com.example.domain.catalog.ProductStockState
import com.example.domain.catalog.SelectedProductOption
import com.example.domain.finance.FinancialEngine
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPriceText
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJProductImage
import com.example.ui.components.KJQuantityStepper
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJElevation
import com.example.ui.theme.KJSpacing

/**
 * Full Kurt & Jambo Cashier Product Details screen.
 * Displays proportionate photography, availability/stock honesty, supported variations/modifiers
 * (only when defined by actual catalog data), overflow-safe quantity selection, and deterministic
 * minor-unit line total calculation.
 */
@Composable
fun ProductDetailsScreen(
  product: CatalogProduct,
  onBack: () -> Unit,
  onAddToCart: (quantity: Int, selectedOptions: List<SelectedProductOption>) -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)

  var quantity by remember(product.id) { mutableIntStateOf(1) }
  var selectedMap by remember(product.id) {
    mutableStateOf<Map<String, List<ProductModifierOption>>>(emptyMap())
  }

  val maxAllowedQty = remember(product.stockState) {
    when (val state = product.stockState) {
      is ProductStockState.Available -> state.quantity.coerceAtMost(FinancialEngine.MAX_LINE_QUANTITY)
      ProductStockState.OutOfStock -> 0
      ProductStockState.Unknown -> FinancialEngine.MAX_LINE_QUANTITY
    }
  }

  val selectedOptions = remember(product.modifierGroups, selectedMap) {
    product.modifierGroups.flatMap { group ->
      selectedMap[group.id].orEmpty().map { option ->
        SelectedProductOption(
          groupId = group.id,
          groupName = group.name,
          optionId = option.id,
          optionName = option.name,
          priceDeltaMinor = option.priceDeltaMinor,
        )
      }
    }
  }

  val missingRequiredGroup = remember(product.modifierGroups, selectedMap) {
    product.modifierGroups.any { group ->
      group.isRequired && selectedMap[group.id].isNullOrEmpty()
    }
  }

  val optionsDeltaMinor = remember(selectedOptions) {
    runCatching {
      selectedOptions.fold(0L) { acc, opt -> FinancialEngine.safeAdd(acc, opt.priceDeltaMinor) }
    }.getOrNull()
  }

  val effectiveUnitPriceMinor = remember(product.unitPriceMinor, optionsDeltaMinor) {
    optionsDeltaMinor?.let { delta ->
      runCatching { FinancialEngine.safeAdd(product.unitPriceMinor, delta) }.getOrNull()
    }
  }

  val lineTotalMinor = remember(effectiveUnitPriceMinor, quantity) {
    effectiveUnitPriceMinor?.let { unit ->
      FinancialEngine.calculateLineSubtotal(unit, quantity).getOrNull()
    }
  }

  val canSubmit = product.canAddToCart &&
    !missingRequiredGroup &&
    quantity in 1..maxAllowedQty &&
    lineTotalMinor != null &&
    effectiveUnitPriceMinor != null &&
    effectiveUnitPriceMinor >= 0L

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_product_details"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      // Compact top bar with back navigation
      Surface(
        color = KJColors.White,
        shadowElevation = 1.dp,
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
            modifier = Modifier.testTag("product_details_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.cd_back),
              tint = KJColors.DeepNavy,
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.product_details_title),
              style = MaterialTheme.typography.titleMedium.copy(
                color = KJColors.DeepNavy,
                fontWeight = FontWeight.Bold,
              ),
              maxLines = 1,
            )
            Text(
              text = product.categoryName,
              style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
              maxLines = 1,
            )
          }
        }
      }

      // Scrollable body
      Column(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        // Proportionate photo card
        Surface(
          shape = RoundedCornerShape(KJCornerRadius.CardLarge),
          color = KJColors.White,
          border = BorderStroke(1.dp, KJColors.Border),
          shadowElevation = KJElevation.Subtle,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .aspectRatio(16f / 10f),
          ) {
            KJProductImage(
              product = product,
              modifier = Modifier.fillMaxSize(),
            )
          }
        }

        // Core info card
        KJInfoCard {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            KJStatusIndicator(
              label = product.categoryName,
              tone = KJStatusTone.INFO,
            )
            KJStatusIndicator(
              label = when {
                product.isOutOfStock -> stringResource(R.string.product_out_of_stock_badge)
                !product.isAvailable -> stringResource(R.string.product_unavailable_badge)
                else -> stringResource(R.string.product_in_stock_badge)
              },
              tone = if (product.canAddToCart) KJStatusTone.SUCCESS else KJStatusTone.DANGER,
              showDot = true,
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          Text(
            text = product.name,
            style = MaterialTheme.typography.headlineSmall.copy(
              color = KJColors.DeepNavy,
              fontWeight = FontWeight.Bold,
            ),
          )

          Spacer(modifier = Modifier.height(KJSpacing.Xs))

          KJPriceText(
            formattedAmount = MoneyFormatter.formatMinorUnits(
              effectiveUnitPriceMinor ?: product.unitPriceMinor,
            ),
            currency = product.currencyCode,
            large = true,
            color = KJColors.PrimaryBlue,
          )

          if (!product.code.isNullOrBlank() || !product.barcode.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Md)) {
              if (!product.code.isNullOrBlank()) {
                Text(
                  text = stringResource(R.string.product_code_label, product.code),
                  style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
                )
              }
              if (!product.barcode.isNullOrBlank()) {
                Text(
                  text = stringResource(R.string.product_details_barcode_label, product.barcode),
                  style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          val stockLabel = when (val state = product.stockState) {
            is ProductStockState.Available -> stringResource(
              R.string.product_details_stock_available,
              state.quantity,
            )
            ProductStockState.OutOfStock -> stringResource(R.string.product_out_of_stock_badge)
            ProductStockState.Unknown -> stringResource(R.string.product_details_stock_unknown)
          }
          Text(
            text = stockLabel,
            style = MaterialTheme.typography.labelSmall.copy(
              color = when (product.stockState) {
                is ProductStockState.Available -> KJColors.Success
                ProductStockState.OutOfStock -> KJColors.Danger
                ProductStockState.Unknown -> KJColors.SecondaryText
              },
              fontWeight = FontWeight.Medium,
            ),
          )

          if (!product.description.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            HorizontalDivider(color = KJColors.SubtleDivider)
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            Text(
              text = product.description,
              style = MaterialTheme.typography.bodyMedium.copy(color = KJColors.MainText),
            )
          }
        }

        // Variations & Modifiers section (rendered strictly from real catalog data)
        KJInfoCard {
          Text(
            text = stringResource(R.string.product_details_options_title),
            style = MaterialTheme.typography.titleSmall.copy(
              color = KJColors.DeepNavy,
              fontWeight = FontWeight.Bold,
            ),
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          if (product.modifierGroups.isEmpty()) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(KJCornerRadius.Small))
                .background(KJColors.Background)
                .padding(KJSpacing.Md),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = KJColors.SecondaryText,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(KJSpacing.Sm))
              Text(
                text = stringResource(R.string.product_details_no_options),
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
              )
            }
          } else {
            Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Md)) {
              product.modifierGroups.forEach { group ->
                KJModifierGroupSelector(
                  group = group,
                  currencyCode = product.currencyCode,
                  selected = selectedMap[group.id].orEmpty(),
                  onToggleOption = { option ->
                    val current = selectedMap[group.id].orEmpty()
                    val next = if (group.allowMultiple) {
                      if (current.any { it.id == option.id }) {
                        current.filterNot { it.id == option.id }
                      } else {
                        current + option
                      }
                    } else {
                      if (current.any { it.id == option.id } && !group.isRequired) {
                        emptyList()
                      } else {
                        listOf(option)
                      }
                    }
                    selectedMap = selectedMap + (group.id to next)
                  },
                )
              }
            }
          }
        }

        // Quantity selector card
        KJInfoCard {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.product_details_quantity_label),
                style = MaterialTheme.typography.titleSmall.copy(
                  color = KJColors.DeepNavy,
                  fontWeight = FontWeight.Bold,
                ),
              )
              if (product.stockState is ProductStockState.Available) {
                Text(
                  text = stringResource(
                    R.string.product_details_max_qty_note,
                    maxAllowedQty,
                  ),
                  style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
                )
              }
            }
            KJQuantityStepper(
              quantity = quantity,
              onDecrease = { if (quantity > 1) quantity -= 1 },
              onIncrease = { if (quantity < maxAllowedQty) quantity += 1 },
              decreaseEnabled = quantity > 1 && product.canAddToCart,
              increaseEnabled = quantity < maxAllowedQty && product.canAddToCart,
              decreaseTestTag = "product_details_qty_decrease",
              increaseTestTag = "product_details_qty_increase",
              valueTestTag = "product_details_qty_value",
            )
          }
        }

        Spacer(modifier = Modifier.height(KJSpacing.Sm))
      }

      // Sticky bottom bar showing line total + Add to Cart CTA
      Surface(
        color = KJColors.White,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, KJColors.Border),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md),
          verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = stringResource(R.string.product_details_line_total_label),
              style = MaterialTheme.typography.titleSmall.copy(color = KJColors.SecondaryText),
            )
            KJPriceText(
              formattedAmount = MoneyFormatter.formatMinorUnits(lineTotalMinor ?: 0L),
              currency = product.currencyCode,
              large = true,
              color = KJColors.PrimaryBlue,
              modifier = Modifier.testTag("product_details_line_total"),
            )
          }
          if (missingRequiredGroup) {
            Text(
              text = stringResource(R.string.product_details_missing_required),
              style = MaterialTheme.typography.labelSmall.copy(color = KJColors.Warning),
            )
          }
          KJPrimaryButton(
            text = if (product.canAddToCart) {
              stringResource(R.string.product_details_add_with_qty, quantity)
            } else {
              stringResource(R.string.product_unavailable_badge)
            },
            leadingIcon = Icons.Rounded.ShoppingCart,
            enabled = canSubmit,
            onClick = { onAddToCart(quantity, selectedOptions) },
            modifier = Modifier.testTag("product_details_add_button"),
          )
        }
      }
    }
  }
}

@Composable
private fun KJModifierGroupSelector(
  group: ProductModifierGroup,
  currencyCode: String,
  selected: List<ProductModifierOption>,
  onToggleOption: (ProductModifierOption) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = group.name,
        style = MaterialTheme.typography.labelLarge.copy(
          color = KJColors.DeepNavy,
          fontWeight = FontWeight.SemiBold,
        ),
      )
      KJStatusIndicator(
        label = stringResource(
          if (group.isRequired) R.string.product_details_required_badge
          else R.string.product_details_optional_badge,
        ),
        tone = if (group.isRequired) KJStatusTone.WARNING else KJStatusTone.NEUTRAL,
      )
    }

    group.options.forEach { option ->
      val isSelected = selected.any { it.id == option.id }
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(KJCornerRadius.Input))
          .background(if (isSelected) KJColors.LightBlue else KJColors.Background)
          .border(
            width = 1.dp,
            color = if (isSelected) KJColors.PrimaryBlue else KJColors.Border,
            shape = RoundedCornerShape(KJCornerRadius.Input),
          )
          .clickable(
            enabled = option.isAvailable,
            role = Role.Checkbox,
            onClick = { onToggleOption(option) },
          )
          .padding(horizontal = KJSpacing.Md, vertical = 12.dp)
          .testTag("modifier_option_${group.id}_${option.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = when {
              !option.isAvailable -> KJColors.SecondaryText.copy(alpha = 0.4f)
              isSelected -> KJColors.PrimaryBlue
              else -> KJColors.SecondaryText
            },
            modifier = Modifier.size(20.dp),
          )
          Spacer(modifier = Modifier.width(KJSpacing.Sm))
          Text(
            text = option.name,
            style = MaterialTheme.typography.bodyMedium.copy(
              color = if (option.isAvailable) KJColors.DeepNavy else KJColors.SecondaryText,
              fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            ),
          )
        }
        if (option.priceDeltaMinor > 0L) {
          Text(
            text = stringResource(
              R.string.product_details_option_delta_plus,
              MoneyFormatter.formatMinorUnits(option.priceDeltaMinor),
              currencyCode,
            ),
            style = MaterialTheme.typography.labelMedium.copy(
              color = KJColors.PrimaryBlue,
              fontWeight = FontWeight.SemiBold,
              fontSize = 12.sp,
            ),
          )
        } else if (!option.isAvailable) {
          KJStatusIndicator(
            label = stringResource(R.string.product_unavailable_badge),
            tone = KJStatusTone.DANGER,
          )
        }
      }
    }
  }
}
