package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FilterListOff
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.receipt.ReceiptDocument
import com.example.domain.sync.OwnerLiveConnectionState
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJCompactTopBar
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJErrorState
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJProductCard
import com.example.ui.components.KJProductPreviewDialog
import com.example.ui.components.KJReceiptPreviewDialog
import com.example.ui.components.KJSearchField
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.components.KJSummaryCard
import com.example.ui.sales.SalesContentState
import com.example.ui.sales.SalesFeedbackEvent
import com.example.ui.sales.SalesUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Approved Kurt & Jambo Cashier Sales / Home screen.
 * Mirrors the compact, bright, photo-led reference layout backed strictly by local Room data.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalesScreen(
  uiState: SalesUiState,
  onSearchQueryChange: (String) -> Unit,
  onClearSearch: () -> Unit,
  onCategorySelected: (String?) -> Unit,
  onToggleFilterSheet: (Boolean) -> Unit,
  onAvailableOnlyChange: (Boolean) -> Unit,
  onProductClick: (CatalogProduct) -> Unit,
  onDismissProductPreview: () -> Unit,
  onAddToCart: (CatalogProduct) -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
  feedbackEvents: Flow<SalesFeedbackEvent> = emptyFlow(),
  onOpenProfile: () -> Unit = {},
  onOpenSync: () -> Unit = {},
  onLoadDebugSamples: () -> Unit = {},
  onClearDebugSamples: () -> Unit = {},
  onOpenProductDetails: ((CatalogProduct) -> Unit)? = null,
  onQuickSellQuantityChange: ((Int) -> Unit)? = null,
  onQuickSellCashInputChange: ((String) -> Unit)? = null,
  onQuickSellSubmit: (() -> Unit)? = null,
  onShareReceipt: ((ReceiptDocument) -> Unit)? = null,
  onOpenQrOrdering: (() -> Unit)? = null,
  pendingQrOrdersCount: Int = 0,
) {
  val resources = LocalResources.current
  val snackbarHostState = remember { SnackbarHostState() }
  var lastCompletedReceipt by remember { mutableStateOf<ReceiptDocument?>(null) }
  val formattedDate = remember {
    SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date())
  }

  LaunchedEffect(feedbackEvents, resources) {
    feedbackEvents.collect { event ->
      when (event) {
        is SalesFeedbackEvent.ProductAdded -> {
          snackbarHostState.currentSnackbarData?.dismiss()
          snackbarHostState.showSnackbar(
            message = resources.getString(
              R.string.product_added_feedback,
              event.productName,
              event.newQuantity,
            ),
            duration = SnackbarDuration.Short,
          )
        }
        is SalesFeedbackEvent.ProductUnavailable -> {
          snackbarHostState.currentSnackbarData?.dismiss()
          snackbarHostState.showSnackbar(
            message = resources.getString(
              R.string.product_unavailable_feedback,
              event.productName,
            ),
            duration = SnackbarDuration.Short,
          )
        }
        is SalesFeedbackEvent.QuickSaleCompleted -> {
          val msg = if (event.wasDuplicate) {
            resources.getString(R.string.quick_sell_completed_duplicate, event.productName)
          } else {
            resources.getString(
              R.string.quick_sell_completed_feedback,
              event.quantity,
              event.productName,
              MoneyFormatter.formatMinorUnits(event.sale.grandTotalMinor),
              event.sale.currencyConfig.code,
            )
          }
          snackbarHostState.currentSnackbarData?.dismiss()
          val result = snackbarHostState.showSnackbar(
            message = msg,
            actionLabel = resources.getString(R.string.quick_sell_view_receipt_action),
            duration = SnackbarDuration.Short,
          )
          if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
            lastCompletedReceipt = event.receipt
          }
        }
        SalesFeedbackEvent.BusinessMismatch -> {
          snackbarHostState.currentSnackbarData?.dismiss()
          snackbarHostState.showSnackbar(
            message = resources.getString(R.string.sales_error_message),
            duration = SnackbarDuration.Short,
          )
        }
      }
    }
  }

  lastCompletedReceipt?.let { receipt ->
    KJReceiptPreviewDialog(
      receipt = receipt,
      onDismiss = { lastCompletedReceipt = null },
      onPrint = {},
      onShare = { onShareReceipt?.invoke(receipt) },
      isPrinting = false,
    )
  }

  uiState.previewProduct?.let { preview ->
    KJProductPreviewDialog(
      product = preview,
      onAddToCart = onAddToCart,
      onDismiss = onDismissProductPreview,
      onViewFullDetails = onOpenProductDetails,
      quickSellEnabled = uiState.quickSellEnabled,
      quickSellQuantity = uiState.quickSellQuantity,
      quickSellFormattedTotal = uiState.quickSellFormattedTotal,
      quickSellCurrencySymbol = uiState.quickSellCurrencySymbol,
      quickSellCashInput = uiState.quickSellCashInput,
      quickSellFormattedChange = uiState.quickSellFormattedChange,
      quickSellChangePositive = uiState.quickSellChangeDueMinor > 0L,
      quickSellIsConfigComplete = uiState.quickSellIsConfigComplete,
      isQuickSellSubmitting = uiState.isQuickSellSubmitting,
      quickSellError = uiState.quickSellError,
      canSubmitQuickSell = uiState.canSubmitQuickSell,
      onQuickSellQuantityChange = onQuickSellQuantityChange,
      onQuickSellCashInputChange = onQuickSellCashInputChange,
      onQuickSellSubmit = onQuickSellSubmit,
    )
  }

  if (uiState.isFilterSheetVisible) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { onToggleFilterSheet(false) },
      sheetState = sheetState,
      containerColor = KJColors.White,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md)
          .testTag("sales_filter_sheet"),
      ) {
        Text(
          text = stringResource(R.string.sales_filter_sheet_title),
          style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Md))
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(KJCornerRadius.Input))
            .background(KJColors.Background)
            .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Input))
            .clickable { onAvailableOnlyChange(!uiState.availableOnly) }
            .padding(horizontal = KJSpacing.Md, vertical = KJSpacing.Sm),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.sales_filter_available_only),
              style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
            )
            Text(
              text = stringResource(R.string.sales_filter_available_hint),
              style = MaterialTheme.typography.bodySmall,
            )
          }
          Spacer(modifier = Modifier.width(KJSpacing.Sm))
          Switch(
            checked = uiState.availableOnly,
            onCheckedChange = onAvailableOnlyChange,
            colors = SwitchDefaults.colors(
              checkedThumbColor = KJColors.White,
              checkedTrackColor = KJColors.PrimaryBlue,
            ),
            modifier = Modifier.testTag("sales_filter_available_switch"),
          )
        }
        Spacer(modifier = Modifier.height(KJSpacing.Lg))
        KJPrimaryButton(
          text = stringResource(R.string.sales_filter_done),
          onClick = { onToggleFilterSheet(false) },
          modifier = Modifier.testTag("sales_filter_done_button"),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Lg))
      }
    }
  }

  val isConnected = uiState.liveConnectionState == OwnerLiveConnectionState.CONNECTED
  val baseStatusLabel = when (uiState.liveConnectionState) {
    OwnerLiveConnectionState.CONNECTED -> stringResource(R.string.live_conn_connected)
    OwnerLiveConnectionState.CONNECTING -> stringResource(R.string.live_conn_connecting)
    OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED -> stringResource(R.string.live_conn_temp_disconnected)
    OwnerLiveConnectionState.RECONNECTING -> stringResource(R.string.live_conn_reconnecting)
    OwnerLiveConnectionState.PAIRING_REQUIRED -> stringResource(R.string.live_conn_pairing_required)
    OwnerLiveConnectionState.AUTHENTICATION_FAILED -> stringResource(R.string.live_conn_auth_failed)
    OwnerLiveConnectionState.NETWORK_UNAVAILABLE -> stringResource(R.string.live_conn_network_unavailable)
  }
  val statusLabel = if (uiState.pendingSyncCount > 0) {
    "$baseStatusLabel • ${stringResource(R.string.sync_pending_badge_compact, uiState.pendingSyncCount)}"
  } else {
    baseStatusLabel
  }

  val txCountText = when (uiState.summary.transactionCount) {
    0 -> stringResource(R.string.sales_summary_tx_count_zero)
    1 -> stringResource(R.string.sales_summary_tx_count_one)
    else -> stringResource(R.string.sales_summary_tx_count_many, uiState.summary.transactionCount)
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_sales"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      KJCompactTopBar(
        isConnected = isConnected,
        statusLabel = statusLabel,
        onMenuClick = onOpenSync,
        onAvatarClick = onOpenProfile,
      )

      LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier
          .fillMaxSize()
          .testTag("sales_product_grid"),
        contentPadding = PaddingValues(
          start = KJSpacing.Lg,
          end = KJSpacing.Lg,
          top = KJSpacing.Sm,
          bottom = KJSpacing.BottomNavClearance,
        ),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Md),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        // Greeting + Date Row
        item(span = { GridItemSpan(maxLineSpan) }, key = "header_greeting") {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = KJSpacing.Xs),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = if (!uiState.displayName.isNullOrBlank()) {
                  stringResource(R.string.sales_greeting, uiState.displayName)
                } else {
                  stringResource(R.string.sales_greeting_fallback)
                },
                style = MaterialTheme.typography.titleMedium.copy(
                  color = KJColors.DeepNavy,
                  fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
              )
              Text(
                text = stringResource(R.string.sales_greeting_subtitle),
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
                maxLines = 1,
              )
            }
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            if (onOpenQrOrdering != null) {
              KJCategoryChip(
                label = if (pendingQrOrdersCount > 0) {
                  stringResource(R.string.qr_sales_chip_pending, pendingQrOrdersCount)
                } else {
                  stringResource(R.string.qr_sales_chip_label)
                },
                isSelected = pendingQrOrdersCount > 0,
                onClick = onOpenQrOrdering,
                modifier = Modifier.testTag("sales_open_qr_button"),
              )
            } else {
              Text(
                text = formattedDate,
                style = MaterialTheme.typography.labelSmall.copy(
                  color = KJColors.SecondaryText,
                  fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
              )
            }
          }
        }

        // Compact Blue Sales Summary Card (real local totals only — 0 ETB when empty)
        item(span = { GridItemSpan(maxLineSpan) }, key = "header_summary") {
          KJSummaryCard(
            title = stringResource(R.string.sales_today_summary_title),
            value = "${uiState.summary.formattedTotal} ${uiState.summary.currencyCode}",
            subtitle = txCountText,
            icon = Icons.Rounded.ShoppingBag,
            trailingContent = {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.TrendingUp,
                contentDescription = null,
                tint = KJColors.LightBlue,
                modifier = Modifier.size(22.dp),
              )
            },
            modifier = Modifier.testTag("sales_summary_card"),
          )
        }

        // Search Field + Filter Button
        item(span = { GridItemSpan(maxLineSpan) }, key = "header_search") {
          KJSearchField(
            query = uiState.searchQuery,
            onQueryChange = onSearchQueryChange,
            placeholder = stringResource(R.string.action_search_hint),
            isFilterActive = uiState.hasActiveFilter,
            onFilterClick = { onToggleFilterSheet(true) },
          )
        }

        // Dynamic Category Chips Row (always includes All when categories exist)
        if (uiState.categories.isNotEmpty()) {
          item(span = { GridItemSpan(maxLineSpan) }, key = "header_categories") {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
            ) {
              KJCategoryChip(
                label = stringResource(R.string.sales_chip_all),
                isSelected = uiState.selectedCategoryId == null,
                onClick = { onCategorySelected(null) },
                modifier = Modifier.testTag("sales_chip_all"),
              )
              uiState.categories.forEach { category ->
                KJCategoryChip(
                  label = category.name,
                  isSelected = uiState.selectedCategoryId == category.id,
                  onClick = { onCategorySelected(category.id) },
                  modifier = Modifier.testTag("sales_chip_${category.id}"),
                )
              }
            }
          }
        }

        // Honest Debug-only sample data notice when debug catalog is populated
        if (uiState.isDebugPreviewSession && uiState.totalCatalogCount > 0) {
          item(span = { GridItemSpan(maxLineSpan) }, key = "debug_sample_banner") {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(KJCornerRadius.Small))
                .background(KJColors.WarningContainer)
                .padding(horizontal = KJSpacing.Md, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = stringResource(R.string.sales_debug_sample_banner),
                style = MaterialTheme.typography.labelSmall.copy(
                  color = KJColors.DeepNavy,
                  fontWeight = FontWeight.Medium,
                  fontSize = 11.sp,
                ),
                modifier = Modifier.weight(1f),
              )
              Row(
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(KJCornerRadius.Pill))
                  .clickable(onClick = onClearDebugSamples)
                  .padding(horizontal = 8.dp, vertical = 4.dp)
                  .testTag("sales_debug_clear_button"),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                  imageVector = Icons.Rounded.DeleteOutline,
                  contentDescription = null,
                  tint = KJColors.Danger,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text(
                  text = stringResource(R.string.sales_debug_clear_samples),
                  style = MaterialTheme.typography.labelSmall.copy(
                    color = KJColors.Danger,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                  ),
                )
              }
            }
          }
        }

        // Content States A–I
        when (val content = uiState.contentState) {
          SalesContentState.Loading -> {
            item(span = { GridItemSpan(maxLineSpan) }, key = "state_loading") {
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(vertical = KJSpacing.Xl)
                  .testTag("sales_loading_state"),
                contentAlignment = Alignment.Center,
              ) {
                KJLoadingIndicator()
              }
            }
          }

          is SalesContentState.Error -> {
            item(span = { GridItemSpan(maxLineSpan) }, key = "state_error") {
              KJErrorState(
                title = stringResource(R.string.sales_error_title),
                message = stringResource(R.string.sales_error_message),
                onRetry = onRetry,
                modifier = Modifier.testTag("sales_error_state"),
              )
            }
          }

          is SalesContentState.EmptyCatalog -> {
            item(span = { GridItemSpan(maxLineSpan) }, key = "state_empty_catalog") {
              KJEmptyState(
                icon = Icons.Rounded.Storefront,
                badgeLabel = stringResource(R.string.sales_offline_browsing_badge),
                title = stringResource(R.string.sales_empty_catalog_title),
                message = stringResource(R.string.sales_empty_catalog_message),
                actionLabel = if (content.isDebugPreview && uiState.isDebugSeedAvailable) {
                  stringResource(R.string.sales_debug_load_samples)
                } else {
                  null
                },
                onActionClick = if (content.isDebugPreview && uiState.isDebugSeedAvailable) {
                  onLoadDebugSamples
                } else {
                  null
                },
                modifier = Modifier.testTag("sales_empty_catalog_state"),
              )
            }
          }

          is SalesContentState.EmptySearch -> {
            item(span = { GridItemSpan(maxLineSpan) }, key = "state_empty_search") {
              KJEmptyState(
                icon = Icons.Rounded.SearchOff,
                badgeLabel = stringResource(R.string.sales_offline_browsing_badge),
                title = stringResource(R.string.sales_empty_search_title),
                message = stringResource(R.string.sales_empty_search_message, content.query),
                actionLabel = stringResource(R.string.sales_clear_search),
                onActionClick = onClearSearch,
                modifier = Modifier.testTag("sales_empty_search_state"),
              )
            }
          }

          is SalesContentState.EmptyCategory -> {
            item(span = { GridItemSpan(maxLineSpan) }, key = "state_empty_category") {
              KJEmptyState(
                icon = if (uiState.availableOnly) Icons.Rounded.FilterListOff else Icons.Rounded.Inventory2,
                badgeLabel = content.categoryName,
                title = stringResource(R.string.sales_empty_category_title, content.categoryName),
                message = stringResource(R.string.sales_empty_category_message),
                actionLabel = stringResource(R.string.sales_show_all_categories),
                onActionClick = {
                  onCategorySelected(null)
                  if (uiState.availableOnly) onAvailableOnlyChange(false)
                },
                modifier = Modifier.testTag("sales_empty_category_state"),
              )
            }
          }

          is SalesContentState.Ready -> {
            items(
              items = content.products,
              key = { product -> product.id },
            ) { product ->
              KJProductCard(
                product = product,
                onCardClick = onProductClick,
                onQuickAddClick = onAddToCart,
              )
            }
          }
        }
      }
    }

    // Restrained snackbar positioned cleanly above the floating raised bottom navigation bar
    SnackbarHost(
      hostState = snackbarHostState,
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(
          start = KJSpacing.Lg,
          end = KJSpacing.Lg,
          bottom = KJSpacing.BottomNavClearance + 4.dp,
        )
        .testTag("sales_feedback_snackbar"),
    ) { data ->
      Snackbar(
        snackbarData = data,
        containerColor = KJColors.DeepNavy,
        contentColor = KJColors.White,
        actionColor = KJColors.LightBlue,
        shape = RoundedCornerShape(KJCornerRadius.Input),
      )
    }
  }
}
