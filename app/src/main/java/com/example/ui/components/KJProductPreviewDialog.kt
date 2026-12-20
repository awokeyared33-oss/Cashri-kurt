package com.example.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.domain.catalog.CatalogProduct
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJElevation
import com.example.ui.theme.KJSpacing

/**
 * Lightweight Product Details preview dialog matching the approved Kurt & Jambo visual identity.
 * Modifiers, customization, and quantity steppers belong to Batch 4 Cart.
 */
@Composable
fun KJProductPreviewDialog(
  product: CatalogProduct,
  onAddToCart: (CatalogProduct) -> Unit,
  onDismiss: () -> Unit,
  onViewFullDetails: ((CatalogProduct) -> Unit)? = null,
) {
  Dialog(
    onDismissRequest = onDismiss,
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
      Column(modifier = Modifier.fillMaxWidth()) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 10f),
        ) {
          KJProductImage(
            product = product,
            modifier = Modifier.fillMaxSize(),
          )

          IconButton(
            onClick = onDismiss,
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
          KJPriceText(
            formattedAmount = product.formattedPrice,
            currency = product.currencyCode,
            large = true,
            color = KJColors.PrimaryBlue,
          )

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

          if (onViewFullDetails != null) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            KJSecondaryButton(
              text = stringResource(R.string.product_details_full_action),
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
