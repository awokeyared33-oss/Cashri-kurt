package com.example.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.catalog.ProductImageStorage
import com.example.domain.catalog.CatalogProduct
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJElevation
import com.example.ui.theme.KJSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional CompositionLocal providing app-private [ProductImageStorage] to all product cards,
 * quick-sell preview dialogs, and product detail views without breaking existing call sites.
 */
val LocalProductImageStorage = compositionLocalOf<ProductImageStorage?> { null }

private val drawableIdCache = ConcurrentHashMap<String, Int>()

/**
 * Lightweight cached lookup for local compressed drawables (used so debug-only product photos
 * never create a hard compile dependency from `src/main` and gracefully fall back in release).
 */
@SuppressLint("DiscouragedApi")
@Composable
fun rememberProductDrawableResId(imageResName: String?): Int {
  val context = LocalContext.current
  val resources = LocalResources.current
  return remember(imageResName, context.packageName, resources) {
    if (imageResName.isNullOrBlank()) {
      0
    } else {
      val cacheKey = "${context.packageName}:$imageResName"
      drawableIdCache.getOrPut(cacheKey) {
        resources.getIdentifier(imageResName, "drawable", context.packageName)
      }
    }
  }
}

/**
 * Shared lightweight product photo / fallback renderer used by the grid card, quick-sell dialog,
 * and product details view.
 *
 * Render priority:
 * 1. Synced local app-private file (`product.imageLocalPath`), decoded off-main-thread via bounded LRU cache.
 * 2. Bundled local drawable resource (`product.imageResName`).
 * 3. Placeholder icon (`R.drawable.ic_product_placeholder`).
 */
@Composable
fun KJProductImage(
  product: CatalogProduct,
  modifier: Modifier = Modifier,
  productImageStorage: ProductImageStorage? = LocalProductImageStorage.current,
) {
  val localPath = product.imageLocalPath?.takeIf { it.isNotBlank() }
  val localBitmap by produceState<Bitmap?>(
    initialValue = null,
    key1 = localPath,
    key2 = productImageStorage,
  ) {
    value = if (localPath != null && productImageStorage != null) {
      withContext(Dispatchers.IO) {
        runCatching { productImageStorage.loadThumbnail(localPath) }.getOrNull()
      }
    } else {
      null
    }
  }
  val resId = rememberProductDrawableResId(product.imageResName)
  Box(
    modifier = modifier
      .background(KJColors.LightBlue),
    contentAlignment = Alignment.Center,
  ) {
    val bmp = localBitmap
    when {
      bmp != null && !bmp.isRecycled -> {
        Image(
          bitmap = bmp.asImageBitmap(),
          contentDescription = product.name,
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .fillMaxSize()
            .alpha(if (product.canAddToCart) 1f else 0.55f),
        )
      }
      resId != 0 -> {
        Image(
          painter = painterResource(id = resId),
          contentDescription = product.name,
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .fillMaxSize()
            .alpha(if (product.canAddToCart) 1f else 0.55f),
        )
      }
      else -> {
        Image(
          painter = painterResource(id = R.drawable.ic_product_placeholder),
          contentDescription = product.name,
          contentScale = ContentScale.Fit,
          modifier = Modifier
            .size(44.dp)
            .alpha(if (product.canAddToCart) 0.9f else 0.45f),
        )
      }
    }
  }
}

/**
 * Compact 2-column product card faithfully styled after the approved Kurt & Jambo Sales reference.
 * White 16dp rounded card, subtle border, compact 4:3 photo area, price, availability pill when
 * unavailable/low stock, and circular Primary Blue `+` quick-add button (>= 48dp touch target).
 */
@Composable
fun KJProductCard(
  product: CatalogProduct,
  onCardClick: (CatalogProduct) -> Unit,
  onQuickAddClick: (CatalogProduct) -> Unit,
  modifier: Modifier = Modifier,
) {
  val addCd = if (product.canAddToCart) {
    stringResource(R.string.product_add_button_cd, product.name)
  } else {
    stringResource(R.string.product_unavailable_button_cd, product.name)
  }

  Surface(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(KJCornerRadius.Card))
      .clickable(
        role = Role.Button,
        onClick = { onCardClick(product) },
      )
      .testTag("product_card_${product.id}"),
    shape = RoundedCornerShape(KJCornerRadius.Card),
    color = KJColors.White,
    border = BorderStroke(1.dp, KJColors.Border),
    shadowElevation = KJElevation.Subtle,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(4f / 3f)
          .padding(start = 6.dp, top = 6.dp, end = 6.dp)
          .clip(RoundedCornerShape(KJCornerRadius.Small)),
      ) {
        KJProductImage(
          product = product,
          modifier = Modifier.fillMaxSize(),
        )

        if (!product.canAddToCart) {
          Box(
            modifier = Modifier
              .align(Alignment.TopStart)
              .padding(6.dp),
          ) {
            KJStatusIndicator(
              label = if (product.isOutOfStock) {
                stringResource(R.string.product_out_of_stock_badge)
              } else {
                stringResource(R.string.product_unavailable_badge)
              },
              tone = KJStatusTone.DANGER,
            )
          }
        } else if (product.trackStock && product.stockQuantity != null && product.stockQuantity <= 5) {
          Box(
            modifier = Modifier
              .align(Alignment.TopStart)
              .padding(6.dp),
          ) {
            KJStatusIndicator(
              label = stringResource(R.string.product_low_stock_badge, product.stockQuantity),
              tone = KJStatusTone.WARNING,
            )
          }
        }
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = 10.dp, top = 8.dp, end = 4.dp, bottom = 6.dp),
      ) {
        Text(
          text = product.name,
          style = MaterialTheme.typography.titleSmall.copy(
            color = if (product.canAddToCart) KJColors.DeepNavy else KJColors.SecondaryText,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(end = 6.dp),
        )
        Text(
          text = product.categoryName,
          style = MaterialTheme.typography.labelSmall.copy(
            color = KJColors.SecondaryText,
            fontSize = 11.sp,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(end = 6.dp),
        )

        Spacer(modifier = Modifier.height(2.dp))

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          KJPriceText(
            formattedAmount = product.formattedPrice,
            currency = product.currencyCode,
            color = if (product.canAddToCart) KJColors.PrimaryBlue else KJColors.SecondaryText,
            large = false,
            modifier = Modifier.weight(1f),
          )

          // Reserve >= 48dp touch target around the compact 32dp visual circle
          Box(
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .size(KJSpacing.MinTouchTarget)
              .clip(CircleShape)
              .clickable(
                enabled = product.canAddToCart,
                role = Role.Button,
                onClick = { onQuickAddClick(product) },
              )
              .semantics { contentDescription = addCd }
              .testTag("product_add_${product.id}"),
            contentAlignment = Alignment.Center,
          ) {
            Box(
              modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(if (product.canAddToCart) KJColors.PrimaryBlue else KJColors.Border),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = if (product.canAddToCart) KJColors.White else KJColors.SecondaryText,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }
    }
  }
}
