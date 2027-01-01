package com.example.ui.screens

import android.app.DatePickerDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.domain.history.DateRangePreset
import com.example.domain.history.PaymentMethodFilter
import com.example.domain.history.TransactionDateBoundary
import com.example.domain.history.TransactionDateFormatter
import com.example.domain.history.TransactionDisplayStatus
import com.example.domain.history.TransactionHistoryItem
import com.example.domain.payment.PaymentMethod
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJErrorState
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJScreenHeader
import com.example.ui.components.KJSearchField
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.components.KJSummaryCard
import com.example.ui.history.HistoryContentState
import com.example.ui.history.TransactionHistoryUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJElevation
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import com.example.ui.theme.ManropeFontFamily
import java.util.Calendar

/**
 * Batch 6 offline-first Transaction History screen (`Orders` bottom-nav tab).
 * Reads exclusively from finalized Room records scoped to the active business.
 */
@Composable
fun TransactionHistoryScreen(
  uiState: TransactionHistoryUiState,
  onSearchQueryChange: (String) -> Unit,
  onClearSearch: () -> Unit,
  onDatePresetSelected: (DateRangePreset) -> Unit,
  onApplyCustomDateRange: (Long?, Long?) -> Boolean,
  onDismissCustomDateDialog: () -> Unit,
  onPaymentMethodSelected: (PaymentMethodFilter) -> Unit,
  onToggleFilterSheet: (Boolean) -> Unit,
  onClearAllFilters: () -> Unit,
  onTransactionClick: (String) -> Unit,
  onLoadMore: () -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
  onOpenReports: (() -> Unit)? = null,
) {
  val currency = uiState.summary.currencyConfig.code

  if (uiState.isFilterSheetVisible) {
    HistoryFilterDialog(
      uiState = uiState,
      onDatePresetSelected = onDatePresetSelected,
      onPaymentMethodSelected = onPaymentMethodSelected,
      onClearAllFilters = {
        onClearAllFilters()
        onToggleFilterSheet(false)
      },
      onDismiss = { onToggleFilterSheet(false) },
    )
  }

  if (uiState.isCustomDateDialogVisible) {
    CustomDateRangeDialog(
      initialStartEpochMs = uiState.dateRangeFilter.customStartEpochMs ?: System.currentTimeMillis(),
      initialEndEpochMs = uiState.dateRangeFilter.customEndEpochMs ?: System.currentTimeMillis(),
      validationError = uiState.customDateError,
      onApply = onApplyCustomDateRange,
      onDismiss = onDismissCustomDateDialog,
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_orders"),
    contentAlignment = Alignment.TopCenter,
  ) {
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth)
        .testTag("history_list"),
      contentPadding = PaddingValues(bottom = KJSpacing.BottomNavClearance + KJSpacing.Md),
      verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
    ) {
      item(key = "history_header") {
        KJScreenHeader(
          title = stringResource(R.string.history_title),
          subtitle = stringResource(R.string.history_subtitle_local),
          trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
              if (onOpenReports != null) {
                IconButton(
                  onClick = onOpenReports,
                  modifier = Modifier.testTag("history_open_reports_button"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.BarChart,
                    contentDescription = stringResource(R.string.reports_open_cd),
                    tint = KJColors.PrimaryBlue,
                  )
                }
              }
              KJStatusIndicator(
                label = uiState.activeDateLabel,
                tone = KJStatusTone.INFO,
              )
            }
          },
        )
      }

      if (uiState.isDebugPreviewSession) {
        item(key = "history_debug_banner") {
          Surface(
            color = KJColors.WarningContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            border = BorderStroke(1.dp, KJColors.Warning.copy(alpha = 0.45f)),
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = KJSpacing.Lg)
              .testTag("history_debug_banner"),
          ) {
            Text(
              text = stringResource(R.string.history_debug_banner),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.MainText,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }
        }
      }

      item(key = "history_summary") {
        val baseCountSubtitle = when (uiState.summary.transactionCount) {
          0 -> stringResource(R.string.history_summary_count_zero)
          1 -> stringResource(R.string.history_summary_count_one)
          else -> stringResource(R.string.history_summary_count_many, uiState.summary.transactionCount)
        }
        val countSubtitle = if (uiState.summary.hasMixedCurrencies) {
          val codes = uiState.summary.currencyBuckets.joinToString(", ") { it.currencyConfig.code }
          "$baseCountSubtitle • Mixed currencies ($codes) — showing $currency only"
        } else {
          baseCountSubtitle
        }
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Lg),
          verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSummaryCard(
            title = stringResource(R.string.history_summary_title),
            value = "${uiState.summary.formattedTotalSales} $currency",
            subtitle = countSubtitle,
            icon = Icons.AutoMirrored.Rounded.ReceiptLong,
            modifier = Modifier.testTag("history_summary_card"),
            trailingContent = {
              Column(horizontalAlignment = Alignment.End) {
                if (uiState.summary.pendingSyncCount > 0) {
                  Surface(
                    shape = RoundedCornerShape(KJCornerRadius.Pill),
                    color = KJColors.White.copy(alpha = 0.18f),
                  ) {
                    Text(
                      text = stringResource(
                        R.string.history_summary_pending_label,
                        uiState.summary.pendingSyncCount,
                      ),
                      style = MaterialTheme.typography.labelSmall.copy(
                        color = KJColors.White,
                        fontWeight = FontWeight.SemiBold,
                      ),
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                  }
                } else if (uiState.summary.syncedCount > 0) {
                  Surface(
                    shape = RoundedCornerShape(KJCornerRadius.Pill),
                    color = KJColors.Success.copy(alpha = 0.28f),
                  ) {
                    Text(
                      text = stringResource(
                        R.string.history_summary_synced_label,
                        uiState.summary.syncedCount,
                      ),
                      style = MaterialTheme.typography.labelSmall.copy(
                        color = KJColors.White,
                        fontWeight = FontWeight.SemiBold,
                      ),
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                  }
                }
                if (uiState.summary.transactionCount > 0) {
                  Spacer(modifier = Modifier.height(4.dp))
                  Text(
                    text = stringResource(
                      R.string.history_summary_cash_label,
                      uiState.summary.formattedCashSales,
                      currency,
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(
                      color = KJColors.LightBlue,
                    ),
                    maxLines = 1,
                  )
                }
              }
            },
          )
        }
      }

      item(key = "history_search_and_filters") {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = KJSpacing.Xs),
          verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
            KJSearchField(
              query = uiState.searchQuery,
              onQueryChange = { query ->
                if (query.isEmpty()) onClearSearch() else onSearchQueryChange(query)
              },
              placeholder = stringResource(R.string.history_search_hint),
              isFilterActive = uiState.hasActiveFilter,
              onFilterClick = { onToggleFilterSheet(true) },
              modifier = Modifier.testTag("history_search_field"),
            )
          }

          // Date preset chips
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = KJSpacing.Lg),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            DateRangePreset.entries.forEach { preset ->
              val label = if (preset == DateRangePreset.CUSTOM &&
                uiState.dateRangeFilter.preset == DateRangePreset.CUSTOM
              ) {
                uiState.activeDateLabel
              } else {
                preset.label
              }
              KJCategoryChip(
                label = label,
                isSelected = uiState.dateRangeFilter.preset == preset,
                onClick = { onDatePresetSelected(preset) },
                modifier = Modifier.testTag("history_date_chip_${preset.name.lowercase()}"),
              )
            }
          }

          // Operational payment method chips (All, Cash)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = KJSpacing.Lg),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            uiState.operationalPaymentFilters.forEach { filter ->
              val tagSuffix = filter.code?.lowercase() ?: "all"
              KJCategoryChip(
                label = filter.label,
                isSelected = uiState.paymentMethodFilter == filter,
                onClick = { onPaymentMethodSelected(filter) },
                modifier = Modifier.testTag("history_payment_chip_$tagSuffix"),
              )
            }
          }
        }
      }

      when (val state = uiState.contentState) {
        HistoryContentState.Loading -> {
          item(key = "history_loading") {
            KJLoadingIndicator(modifier = Modifier.testTag("history_loading"))
          }
        }

        is HistoryContentState.Error -> {
          item(key = "history_error") {
            Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm)) {
              KJErrorState(
                title = stringResource(R.string.history_error_title),
                message = state.message ?: stringResource(R.string.history_error_message),
                onRetry = onRetry,
                modifier = Modifier.testTag("history_error_state"),
              )
            }
          }
        }

        is HistoryContentState.EmptyHistory -> {
          item(key = "history_empty") {
            Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm)) {
              KJEmptyState(
                icon = Icons.AutoMirrored.Rounded.ReceiptLong,
                title = stringResource(R.string.history_empty_title),
                message = stringResource(R.string.history_empty_message),
                modifier = Modifier.testTag("history_empty_state"),
              )
            }
          }
        }

        is HistoryContentState.EmptyFiltered -> {
          item(key = "history_empty_filtered") {
            Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm)) {
              KJEmptyState(
                icon = Icons.Rounded.SearchOff,
                title = stringResource(R.string.history_empty_filtered_title),
                message = if (state.query.isNotBlank()) {
                  stringResource(
                    R.string.history_empty_filtered_search_message,
                    state.query,
                    state.filterLabel,
                  )
                } else {
                  stringResource(R.string.history_empty_filtered_message, state.filterLabel)
                },
                actionLabel = stringResource(R.string.history_clear_filters),
                onActionClick = onClearAllFilters,
                modifier = Modifier.testTag("history_empty_filtered_state"),
              )
            }
          }
        }

        is HistoryContentState.Ready -> {
          items(
            items = state.items,
            key = { it.saleId },
          ) { item ->
            TransactionHistoryCard(
              item = item,
              onClick = { onTransactionClick(item.saleId) },
              modifier = Modifier.padding(horizontal = KJSpacing.Lg),
            )
          }

          if (state.hasMore) {
            item(key = "history_load_more") {
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm),
              ) {
                KJSecondaryButton(
                  text = stringResource(R.string.history_load_more),
                  onClick = onLoadMore,
                  modifier = Modifier.testTag("history_load_more_button"),
                )
              }
            }
          } else if (state.isDisplayCapped) {
            item(key = "history_display_capped") {
              Surface(
                color = KJColors.WarningContainer,
                shape = RoundedCornerShape(KJCornerRadius.Small),
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm)
                  .testTag("history_display_capped_banner"),
              ) {
                Text(
                  text = stringResource(R.string.history_display_capped_notice),
                  style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy),
                  modifier = Modifier.padding(KJSpacing.Md),
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun TransactionHistoryCard(
  item: TransactionHistoryItem,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val currency = item.currencyConfig.code
  val openCd = stringResource(R.string.tx_detail_open_cd, item.localReference)
  val itemCountLabel = if (item.itemCount == 1) {
    stringResource(R.string.history_item_count_one)
  } else {
    stringResource(R.string.history_item_count_many, item.itemCount)
  }
  val paymentLabel = item.paymentMethod?.displayLabel ?: stringResource(R.string.history_payment_unknown)
  val (statusLabel, statusTone) = resolveStatusBadge(item.displayStatus)

  Surface(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(KJCornerRadius.Card))
      .clickable(onClick = onClick)
      .semantics { contentDescription = openCd }
      .testTag("history_item_${item.localReference}"),
    shape = RoundedCornerShape(KJCornerRadius.Card),
    color = KJColors.White,
    border = BorderStroke(1.dp, KJColors.Border),
    shadowElevation = KJElevation.Subtle,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Md, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.weight(1f),
        ) {
          Box(
            modifier = Modifier
              .size(36.dp)
              .clip(CircleShape)
              .background(KJColors.LightBlue),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.Payments,
              contentDescription = null,
              tint = KJColors.PrimaryBlue,
              modifier = Modifier.size(18.dp),
            )
          }
          Spacer(modifier = Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = item.localReference,
              fontFamily = FontFamily.Monospace,
              fontWeight = FontWeight.SemiBold,
              fontSize = 13.sp,
              color = KJColors.DeepNavy,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = null,
                tint = KJColors.SecondaryText,
                modifier = Modifier.size(12.dp),
              )
              Text(
                text = "${item.formattedDate} • ${item.formattedTime}",
                style = KJTextStyles.Metadata,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }

        Spacer(modifier = Modifier.width(KJSpacing.Sm))

        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            text = "${item.formattedGrandTotal} $currency",
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = KJColors.PrimaryBlue,
            maxLines = 1,
          )
          Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = KJColors.SecondaryText,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      HorizontalDivider(color = KJColors.SubtleDivider)

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = "$paymentLabel • $itemCountLabel",
          style = MaterialTheme.typography.labelSmall.copy(
            color = KJColors.SecondaryText,
            fontWeight = FontWeight.Medium,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(KJSpacing.Sm))
        KJStatusIndicator(
          label = statusLabel,
          tone = statusTone,
          showDot = true,
        )
      }
    }
  }
}

@Composable
internal fun resolveStatusBadge(status: TransactionDisplayStatus): Pair<String, KJStatusTone> = when (status) {
  TransactionDisplayStatus.SYNCED ->
    stringResource(R.string.history_status_synced) to KJStatusTone.SUCCESS
  TransactionDisplayStatus.PENDING_SYNC ->
    stringResource(R.string.history_status_pending_sync) to KJStatusTone.WARNING
  TransactionDisplayStatus.SYNC_FAILED ->
    stringResource(R.string.history_status_sync_failed) to KJStatusTone.DANGER
  TransactionDisplayStatus.SYNC_REJECTED ->
    stringResource(R.string.history_status_sync_rejected) to KJStatusTone.DANGER
  TransactionDisplayStatus.DEBUG_PREVIEW ->
    stringResource(R.string.history_status_debug_preview) to KJStatusTone.WARNING
  TransactionDisplayStatus.COMPLETED_LOCAL ->
    stringResource(R.string.history_status_completed_local) to KJStatusTone.INFO
}

@Composable
private fun HistoryFilterDialog(
  uiState: TransactionHistoryUiState,
  onDatePresetSelected: (DateRangePreset) -> Unit,
  onPaymentMethodSelected: (PaymentMethodFilter) -> Unit,
  onClearAllFilters: () -> Unit,
  onDismiss: () -> Unit,
) {
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg)
        .testTag("history_filter_dialog"),
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      border = BorderStroke(1.dp, KJColors.Border),
      shadowElevation = 8.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.history_filter_title),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = KJColors.DeepNavy,
          )
          IconButton(onClick = onDismiss) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.action_cancel),
              tint = KJColors.SecondaryText,
            )
          }
        }

        Text(
          text = stringResource(R.string.history_filter_date_label),
          style = MaterialTheme.typography.titleSmall.copy(color = KJColors.MainText),
        )
        Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
          DateRangePreset.entries.chunked(2).forEach { rowPresets ->
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
            ) {
              rowPresets.forEach { preset ->
                KJCategoryChip(
                  label = preset.label,
                  isSelected = uiState.dateRangeFilter.preset == preset,
                  onClick = {
                    onDatePresetSelected(preset)
                    if (preset == DateRangePreset.CUSTOM) onDismiss()
                  },
                  modifier = Modifier.weight(1f),
                )
              }
              if (rowPresets.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
          }
        }

        HorizontalDivider(color = KJColors.SubtleDivider)

        Text(
          text = stringResource(R.string.history_filter_payment_label),
          style = MaterialTheme.typography.titleSmall.copy(color = KJColors.MainText),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          uiState.operationalPaymentFilters.forEach { filter ->
            KJCategoryChip(
              label = filter.label,
              isSelected = uiState.paymentMethodFilter == filter,
              onClick = { onPaymentMethodSelected(filter) },
              modifier = Modifier.weight(1f),
            )
          }
        }

        if (uiState.unavailablePaymentMethods.isNotEmpty()) {
          Surface(
            color = KJColors.Background,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            border = BorderStroke(1.dp, KJColors.Border),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(KJSpacing.Md),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Row(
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
                  text = stringResource(R.string.history_filter_unavailable_label),
                  style = MaterialTheme.typography.labelSmall.copy(
                    color = KJColors.SecondaryText,
                    fontWeight = FontWeight.SemiBold,
                  ),
                )
              }
              uiState.unavailablePaymentMethods.forEach { method ->
                UnavailableMethodRow(method)
              }
            }
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSecondaryButton(
            text = stringResource(R.string.history_clear_filters),
            onClick = onClearAllFilters,
            modifier = Modifier.weight(1f),
          )
          KJPrimaryButton(
            text = stringResource(R.string.history_filter_done),
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
          )
        }
      }
    }
  }
}

@Composable
private fun UnavailableMethodRow(method: PaymentMethod) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = method.displayLabel,
      style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
    )
    Text(
      text = stringResource(R.string.checkout_method_unavailable_badge),
      style = MaterialTheme.typography.labelSmall.copy(color = KJColors.SecondaryText),
    )
  }
}

@Composable
private fun CustomDateRangeDialog(
  initialStartEpochMs: Long,
  initialEndEpochMs: Long,
  validationError: String?,
  onApply: (Long?, Long?) -> Boolean,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  var startEpochMs by remember(initialStartEpochMs) {
    mutableLongStateOf(TransactionDateBoundary.startOfLocalDay(initialStartEpochMs))
  }
  var endEpochMs by remember(initialEndEpochMs) {
    mutableLongStateOf(TransactionDateBoundary.startOfLocalDay(initialEndEpochMs))
  }

  val openPicker: (Long, (Long) -> Unit) -> Unit = { currentEpoch, onPicked ->
    val cal = Calendar.getInstance().apply { timeInMillis = currentEpoch }
    DatePickerDialog(
      context,
      { _, year, month, dayOfMonth ->
        onPicked(TransactionDateBoundary.localDayEpochMs(year, month, dayOfMonth))
      },
      cal.get(Calendar.YEAR),
      cal.get(Calendar.MONTH),
      cal.get(Calendar.DAY_OF_MONTH),
    ).show()
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg)
        .testTag("history_custom_date_dialog"),
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      border = BorderStroke(1.dp, KJColors.Border),
      shadowElevation = 8.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        Text(
          text = stringResource(R.string.history_custom_date_title),
          fontFamily = ManropeFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 18.sp,
          color = KJColors.DeepNavy,
        )

        DatePickerRow(
          label = stringResource(R.string.history_custom_date_start),
          value = TransactionDateFormatter.formatShortDate(startEpochMs),
          onClick = { openPicker(startEpochMs) { startEpochMs = it } },
          modifier = Modifier.testTag("custom_date_start_button"),
        )

        DatePickerRow(
          label = stringResource(R.string.history_custom_date_end),
          value = TransactionDateFormatter.formatShortDate(endEpochMs),
          onClick = { openPicker(endEpochMs) { endEpochMs = it } },
          modifier = Modifier.testTag("custom_date_end_button"),
        )

        Text(
          text = stringResource(R.string.history_custom_date_inclusive_note),
          style = KJTextStyles.Metadata,
        )

        if (!validationError.isNullOrBlank()) {
          Surface(
            color = KJColors.DangerContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("custom_date_error_banner"),
          ) {
            Text(
              text = validationError,
              style = MaterialTheme.typography.bodySmall.copy(
                color = KJColors.Danger,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSecondaryButton(
            text = stringResource(R.string.action_cancel),
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
          )
          KJPrimaryButton(
            text = stringResource(R.string.history_custom_date_apply),
            onClick = { onApply(startEpochMs, endEpochMs) },
            modifier = Modifier
              .weight(1f)
              .testTag("custom_date_apply_button"),
          )
        }
      }
    }
  }
}

@Composable
private fun DatePickerRow(
  label: String,
  value: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(KJCornerRadius.Input))
      .clickable(onClick = onClick),
    shape = RoundedCornerShape(KJCornerRadius.Input),
    color = KJColors.Background,
    border = BorderStroke(1.dp, KJColors.Border),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Md, vertical = 14.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column {
        Text(
          text = label,
          style = KJTextStyles.Metadata,
        )
        Text(
          text = value,
          style = MaterialTheme.typography.bodyMedium.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.SemiBold,
          ),
        )
      }
      Icon(
        imageVector = Icons.Rounded.CalendarToday,
        contentDescription = stringResource(R.string.history_custom_date_pick),
        tint = KJColors.PrimaryBlue,
        modifier = Modifier.size(18.dp),
      )
    }
  }
}
