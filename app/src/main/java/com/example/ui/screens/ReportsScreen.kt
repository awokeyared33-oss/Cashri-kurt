package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.reporting.CashierPerformanceItem
import com.example.domain.reporting.ProductPerformanceItem
import com.example.domain.reporting.ProductPerformanceSort
import com.example.domain.reporting.ReportDatePreset
import com.example.domain.reporting.ReportExportFormat
import com.example.domain.reporting.ReportExportFormatter
import com.example.domain.reporting.ReportExportHelper
import com.example.domain.reporting.ReportExportType
import com.example.domain.reporting.ReportSectionTab
import com.example.domain.reporting.ReportShareResult
import com.example.domain.reporting.ShiftPerformanceItem
import com.example.domain.reporting.TrendGranularity
import com.example.domain.staff.ShiftStatus
import com.example.domain.staff.ShiftTimeFormatter
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJErrorState
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJLightweightBarChart
import com.example.ui.components.KJLoadingIndicator
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.components.KJSummaryCard
import com.example.ui.reporting.PreparedExportPayload
import com.example.ui.reporting.ReportsUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import com.example.ui.theme.ManropeFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Batch 9 offline-first Sales Reporting, Analytics, Product Performance & Export screen.
 * Preserves locked Kurt & Jambo visual identity and avoids heavy chart libraries or animations.
 */
@Composable
fun ReportsScreen(
  uiState: ReportsUiState,
  onBack: () -> Unit,
  onSectionSelected: (ReportSectionTab) -> Unit,
  onDatePresetSelected: (ReportDatePreset) -> Unit,
  onApplyCustomDateRange: (Long?, Long?) -> Boolean,
  onDismissCustomDateDialog: () -> Unit,
  onGranularitySelected: (TrendGranularity) -> Unit,
  onProductSortSelected: (ProductPerformanceSort) -> Unit,
  onLoadMoreProducts: () -> Unit,
  onLoadMoreCashiers: () -> Unit,
  onLoadMoreShifts: () -> Unit,
  onRefresh: () -> Unit,
  onOpenExportDialog: () -> Unit,
  onDismissExportDialog: () -> Unit,
  onBuildExportPayload: suspend (ReportExportType, ReportExportFormat) -> PreparedExportPayload?,
  onExportSaveResult: (Boolean, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBack)

  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var pendingSafPayload by remember { mutableStateOf<PreparedExportPayload?>(null) }

  val writeSafDocument: (Uri?) -> Unit = { uri ->
    val payload = pendingSafPayload
    pendingSafPayload = null
    if (uri != null && payload != null) {
      scope.launch {
        val result = withContext(Dispatchers.IO) {
          runCatching {
            val stream = context.contentResolver.openOutputStream(uri)
              ?: error("Unable to open destination file.")
            val bytes = ReportExportFormatter.toUtf8Bytes(
              content = payload.content,
              includeBomForSpreadsheet = payload.format == ReportExportFormat.CSV,
            )
            stream.use { out ->
              out.write(bytes)
              out.flush()
            }
          }
        }
        if (result.isSuccess) {
          onExportSaveResult(true, "Saved ${payload.fileName}")
        } else {
          onExportSaveResult(
            false,
            result.exceptionOrNull()?.message ?: "Failed to save report file.",
          )
        }
      }
    }
  }

  val createCsvLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("text/csv"),
    onResult = writeSafDocument,
  )
  val createTxtLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("text/plain"),
    onResult = writeSafDocument,
  )

  if (uiState.isCustomDateDialogVisible) {
    ReportsCustomDateDialog(
      initialStartEpochMs = uiState.dateFilter.customStartEpochMs ?: System.currentTimeMillis(),
      initialEndEpochMs = uiState.dateFilter.customEndEpochMs ?: System.currentTimeMillis(),
      validationError = uiState.customDateError,
      onApply = onApplyCustomDateRange,
      onDismiss = onDismissCustomDateDialog,
    )
  }

  if (uiState.isExportDialogVisible) {
    ReportExportDialog(
      periodLabel = uiState.activeDateLabel,
      isExporting = uiState.isExporting,
      onSaveToDevice = { type, format ->
        scope.launch {
          val payload = onBuildExportPayload(type, format) ?: return@launch
          onDismissExportDialog()
          pendingSafPayload = payload
          try {
            if (format == ReportExportFormat.CSV) {
              createCsvLauncher.launch(payload.fileName)
            } else {
              createTxtLauncher.launch(payload.fileName)
            }
          } catch (e: Exception) {
            pendingSafPayload = null
            onExportSaveResult(false, e.message ?: "No file picker available on this device.")
          }
        }
      },
      onShare = { type, format ->
        scope.launch {
          val payload = onBuildExportPayload(type, format) ?: return@launch
          onDismissExportDialog()
          val shareResult = ReportExportHelper.shareReportText(
            context = context,
            subject = "${uiState.businessDisplayName} — ${type.displayLabel} (${uiState.activeDateLabel})",
            content = payload.content,
            mimeType = "text/plain",
          )
          when (shareResult) {
            ReportShareResult.Launched -> onExportSaveResult(true, "Share sheet opened for ${type.displayLabel}.")
            is ReportShareResult.Unavailable -> onExportSaveResult(false, shareResult.message)
          }
        }
      },
      onDismiss = onDismissExportDialog,
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_reports"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      // Compact top bar with back, title, refresh & export actions (48dp touch targets)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(KJColors.White)
          .padding(horizontal = KJSpacing.Sm, vertical = KJSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.testTag("reports_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
            tint = KJColors.DeepNavy,
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.reports_title),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = KJColors.DeepNavy,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = stringResource(R.string.reports_subtitle),
            style = KJTextStyles.Metadata,
            maxLines = 1,
          )
        }
        IconButton(
          onClick = onRefresh,
          modifier = Modifier.testTag("reports_refresh_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = stringResource(R.string.action_retry),
            tint = KJColors.PrimaryBlue,
          )
        }
        IconButton(
          onClick = onOpenExportDialog,
          enabled = !uiState.isDebugPreviewSession,
          modifier = Modifier.testTag("reports_export_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Download,
            contentDescription = stringResource(R.string.reports_export_title),
            tint = if (uiState.isDebugPreviewSession) KJColors.SecondaryText else KJColors.PrimaryBlue,
          )
        }
      }
      HorizontalDivider(color = KJColors.Border)

      LazyColumn(
        modifier = Modifier
          .fillMaxSize()
          .testTag("reports_list"),
        contentPadding = PaddingValues(vertical = KJSpacing.Md),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        if (uiState.isDebugPreviewSession) {
          item(key = "debug_banner") {
            NoticeBanner(
              text = stringResource(R.string.reports_debug_excluded_banner),
              tone = KJStatusTone.WARNING,
              modifier = Modifier
                .padding(horizontal = KJSpacing.Lg)
                .testTag("reports_debug_banner"),
            )
          }
        }

        if (!uiState.exportFeedback.isNullOrBlank()) {
          item(key = "export_feedback") {
            NoticeBanner(
              text = uiState.exportFeedback,
              tone = if (uiState.isExportError) KJStatusTone.DANGER else KJStatusTone.SUCCESS,
              modifier = Modifier
                .padding(horizontal = KJSpacing.Lg)
                .testTag("reports_export_feedback"),
            )
          }
        }

        // Date presets (all 8 presets)
        item(key = "date_presets") {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = KJSpacing.Lg),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            ReportDatePreset.entries.forEach { preset ->
              val label = if (preset == ReportDatePreset.CUSTOM && uiState.dateFilter.preset == ReportDatePreset.CUSTOM) {
                uiState.activeDateLabel
              } else {
                preset.label
              }
              KJCategoryChip(
                label = label,
                isSelected = uiState.dateFilter.preset == preset,
                onClick = { onDatePresetSelected(preset) },
                modifier = Modifier.testTag("reports_date_chip_${preset.name.lowercase()}"),
              )
            }
          }
        }

        // Section tabs (Overview, Products, Cashiers & Shifts)
        item(key = "section_tabs") {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = KJSpacing.Lg),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            ReportSectionTab.entries.forEach { tab ->
              KJCategoryChip(
                label = tab.label,
                isSelected = uiState.selectedTab == tab,
                onClick = { onSectionSelected(tab) },
                modifier = Modifier
                  .weight(1f)
                  .testTag("reports_tab_${tab.name.lowercase()}"),
              )
            }
          }
        }

        if (uiState.periodSummary.hasMixedCurrencies) {
          item(key = "mixed_currency_warning") {
            NoticeBanner(
              text = stringResource(
                R.string.reports_mixed_currency_note,
                uiState.periodSummary.currencyConfig.code,
                uiState.periodSummary.excludedOtherCurrencyCount,
              ),
              tone = KJStatusTone.WARNING,
              modifier = Modifier.padding(horizontal = KJSpacing.Lg),
            )
          }
        }

        when {
          uiState.isLoading -> {
            item(key = "loading") {
              KJLoadingIndicator(modifier = Modifier.testTag("reports_loading"))
            }
          }
          uiState.errorMessage != null -> {
            item(key = "error") {
              Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                KJErrorState(
                  title = stringResource(R.string.reports_error_title),
                  message = uiState.errorMessage,
                  onRetry = onRefresh,
                  modifier = Modifier.testTag("reports_error_state"),
                )
              }
            }
          }
          else -> when (uiState.selectedTab) {
            ReportSectionTab.OVERVIEW -> {
              val summary = uiState.periodSummary
              val currency = summary.currencyConfig.code
              item(key = "hero_summary") {
                Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                  KJSummaryCard(
                    title = stringResource(R.string.reports_period_gross_title, uiState.activeDateLabel),
                    value = "${summary.formattedGrossSales} $currency",
                    subtitle = stringResource(R.string.reports_tx_count_subtitle, summary.transactionCount),
                    icon = Icons.Rounded.Assessment,
                    modifier = Modifier.testTag("reports_summary_card"),
                  )
                }
              }

              item(key = "kpi_grid") {
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = KJSpacing.Lg),
                  verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
                  ) {
                    ReportKpiTile(
                      label = stringResource(R.string.reports_kpi_avg_ticket),
                      value = "${summary.formattedAverageTransactionValue} $currency",
                      modifier = Modifier.weight(1f),
                    )
                    ReportKpiTile(
                      label = stringResource(R.string.reports_kpi_cash_sales),
                      value = "${summary.formattedCashSales} $currency",
                      modifier = Modifier.weight(1f),
                    )
                  }
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
                  ) {
                    ReportKpiTile(
                      label = stringResource(R.string.reports_kpi_pending_sync),
                      value = summary.pendingSyncCount.toString(),
                      accentWarning = summary.pendingSyncCount > 0,
                      modifier = Modifier.weight(1f),
                    )
                    ReportKpiTile(
                      label = stringResource(R.string.reports_kpi_synced),
                      value = summary.syncedCount.toString(),
                      accentSuccess = summary.syncedCount > 0,
                      modifier = Modifier.weight(1f),
                    )
                  }
                }
              }

              if (uiState.isEmptyPeriod) {
                item(key = "empty_overview") {
                  Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                    KJEmptyState(
                      icon = Icons.Rounded.Assessment,
                      title = stringResource(R.string.reports_empty_title),
                      message = stringResource(R.string.reports_empty_message),
                      modifier = Modifier.testTag("reports_empty_state"),
                    )
                  }
                }
              } else {
                item(key = "trend_card") {
                  KJInfoCard(
                    modifier = Modifier
                      .padding(horizontal = KJSpacing.Lg)
                      .testTag("reports_trend_card"),
                  ) {
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Text(
                        text = stringResource(R.string.reports_trend_title),
                        style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                      )
                      KJStatusIndicator(
                        label = uiState.trendReport.granularity.label,
                        tone = KJStatusTone.INFO,
                      )
                    }
                    Spacer(modifier = Modifier.height(KJSpacing.Sm))
                    Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
                      TrendGranularity.entries.forEach { g ->
                        KJCategoryChip(
                          label = g.label,
                          isSelected = uiState.trendGranularity == g,
                          onClick = { onGranularitySelected(g) },
                          modifier = Modifier.testTag("reports_granularity_${g.name.lowercase()}"),
                        )
                      }
                    }
                    Spacer(modifier = Modifier.height(KJSpacing.Md))
                    KJLightweightBarChart(buckets = uiState.trendReport.buckets)
                    if (uiState.trendReport.isTruncated) {
                      Spacer(modifier = Modifier.height(KJSpacing.Xs))
                      Text(
                        text = stringResource(
                          R.string.reports_trend_truncated_note,
                          uiState.trendReport.scannedRowsLimit,
                        ),
                        style = KJTextStyles.Metadata.copy(color = KJColors.Warning),
                      )
                    }
                  }
                }

                if (uiState.topProducts.isNotEmpty()) {
                  item(key = "top_products_card") {
                    KJInfoCard(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                      Text(
                        text = stringResource(R.string.reports_top_products_title),
                        style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                      )
                      Spacer(modifier = Modifier.height(KJSpacing.Sm))
                      uiState.topProducts.forEachIndexed { idx, item ->
                        if (idx > 0) {
                          HorizontalDivider(
                            color = KJColors.SubtleDivider,
                            modifier = Modifier.padding(vertical = KJSpacing.Sm),
                          )
                        }
                        ProductPerformanceRow(item = item)
                      }
                    }
                  }
                }
              }

              item(key = "omitted_metrics_note") {
                KJInfoCard(
                  backgroundColor = KJColors.LightBlue,
                  borderColor = KJColors.Border,
                  modifier = Modifier.padding(horizontal = KJSpacing.Lg),
                ) {
                  Row(verticalAlignment = Alignment.Top) {
                    Icon(
                      imageVector = Icons.Rounded.Info,
                      contentDescription = null,
                      tint = KJColors.PrimaryBlue,
                      modifier = Modifier
                        .padding(top = 2.dp)
                        .size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(KJSpacing.Sm))
                    Text(
                      text = stringResource(R.string.reports_omitted_metrics_note),
                      style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
                    )
                  }
                }
              }
            }

            ReportSectionTab.PRODUCTS -> {
              item(key = "product_sort_chips") {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = KJSpacing.Lg),
                  horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
                ) {
                  ProductPerformanceSort.entries.forEach { sort ->
                    KJCategoryChip(
                      label = sort.label,
                      isSelected = uiState.productSort == sort,
                      onClick = { onProductSortSelected(sort) },
                      modifier = Modifier
                        .weight(1f)
                        .testTag("reports_product_sort_${sort.name.lowercase()}"),
                    )
                  }
                }
              }
              if (uiState.products.isEmpty()) {
                item(key = "empty_products") {
                  Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                    KJEmptyState(
                      icon = Icons.Rounded.Inventory2,
                      title = stringResource(R.string.reports_empty_products_title),
                      message = stringResource(R.string.reports_empty_products_message),
                    )
                  }
                }
              } else {
                items(items = uiState.products, key = { "prod_${it.productId}" }) { product ->
                  KJInfoCard(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                    ProductPerformanceRow(item = product)
                  }
                }
                if (uiState.productsHasMore) {
                  item(key = "load_more_products") {
                    Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                      KJSecondaryButton(
                        text = stringResource(R.string.reports_load_more),
                        onClick = onLoadMoreProducts,
                        modifier = Modifier.fillMaxWidth(),
                      )
                    }
                  }
                }
              }
            }

            ReportSectionTab.STAFF -> {
              item(key = "cashiers_section_header") {
                Text(
                  text = stringResource(R.string.reports_cashiers_title),
                  style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                  modifier = Modifier.padding(horizontal = KJSpacing.Lg, vertical = 2.dp),
                )
              }
              if (uiState.cashiers.isEmpty()) {
                item(key = "empty_cashiers") {
                  Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                    KJEmptyState(
                      icon = Icons.Rounded.Person,
                      title = stringResource(R.string.reports_empty_cashiers_title),
                      message = stringResource(R.string.reports_empty_cashiers_message),
                    )
                  }
                }
              } else {
                items(items = uiState.cashiers, key = { "csh_${it.cashierId}" }) { cashier ->
                  KJInfoCard(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                    CashierPerformanceRow(item = cashier)
                  }
                }
                if (uiState.cashiersHasMore) {
                  item(key = "load_more_cashiers") {
                    Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                      KJSecondaryButton(
                        text = stringResource(R.string.reports_load_more),
                        onClick = onLoadMoreCashiers,
                        modifier = Modifier.fillMaxWidth(),
                      )
                    }
                  }
                }
              }

              item(key = "shifts_section_header") {
                Spacer(modifier = Modifier.height(KJSpacing.Xs))
                Text(
                  text = stringResource(R.string.reports_shifts_title),
                  style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                  modifier = Modifier.padding(horizontal = KJSpacing.Lg, vertical = 2.dp),
                )
              }
              if (uiState.shifts.isEmpty()) {
                item(key = "empty_shifts") {
                  Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                    KJEmptyState(
                      icon = Icons.Rounded.Schedule,
                      title = stringResource(R.string.reports_empty_shifts_title),
                      message = stringResource(R.string.reports_empty_shifts_message),
                    )
                  }
                }
              } else {
                items(items = uiState.shifts, key = { "shf_${it.shiftId}" }) { shift ->
                  KJInfoCard(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                    ShiftPerformanceRow(item = shift)
                  }
                }
                if (uiState.shiftsHasMore) {
                  item(key = "load_more_shifts") {
                    Box(modifier = Modifier.padding(horizontal = KJSpacing.Lg)) {
                      KJSecondaryButton(
                        text = stringResource(R.string.reports_load_more),
                        onClick = onLoadMoreShifts,
                        modifier = Modifier.fillMaxWidth(),
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ReportKpiTile(
  label: String,
  value: String,
  modifier: Modifier = Modifier,
  accentSuccess: Boolean = false,
  accentWarning: Boolean = false,
) {
  val valueColor = when {
    accentSuccess -> KJColors.Success
    accentWarning -> KJColors.Warning
    else -> KJColors.DeepNavy
  }
  Column(
    modifier = modifier
      .clip(RoundedCornerShape(KJCornerRadius.Card))
      .background(KJColors.White)
      .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Card))
      .padding(horizontal = KJSpacing.Md, vertical = 12.dp),
  ) {
    Text(
      text = label,
      style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
      text = value,
      fontFamily = ManropeFontFamily,
      fontWeight = FontWeight.Bold,
      fontSize = 15.sp,
      color = valueColor,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun ProductPerformanceRow(item: ProductPerformanceItem) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = item.productNameSnapshot,
        style = MaterialTheme.typography.bodyMedium.copy(
          color = KJColors.DeepNavy,
          fontWeight = FontWeight.SemiBold,
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = "${item.categoryNameSnapshot} • ${item.quantitySold} sold • ${item.transactionCount} sale(s)",
        style = KJTextStyles.Metadata,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Spacer(modifier = Modifier.width(KJSpacing.Sm))
    Text(
      text = "${item.formattedGrossSales} ${item.currencyConfig.code}",
      fontFamily = ManropeFontFamily,
      fontWeight = FontWeight.Bold,
      fontSize = 14.sp,
      color = KJColors.PrimaryBlue,
      maxLines = 1,
    )
  }
}

@Composable
private fun CashierPerformanceRow(item: CashierPerformanceItem) {
  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = item.cashierDisplayNameSnapshot,
          style = MaterialTheme.typography.bodyMedium.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.SemiBold,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "ID: ${item.cashierId} • ${item.transactionCount} sale(s) • Avg ${item.formattedAverageValue} ${item.currencyConfig.code}",
          style = KJTextStyles.Metadata,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
      Text(
        text = "${item.formattedGrossSales} ${item.currencyConfig.code}",
        fontFamily = ManropeFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        color = KJColors.PrimaryBlue,
        maxLines = 1,
      )
    }
    Text(
      text = "Cash: ${item.formattedCashSales} ${item.currencyConfig.code} • Pending sync: ${item.pendingSyncCount} • Synced: ${item.syncedCount}",
      style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
    )
  }
}

@Composable
private fun ShiftPerformanceRow(item: ShiftPerformanceItem) {
  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "${item.cashierDisplayNameSnapshot} • ${item.localReference}",
          style = MaterialTheme.typography.bodySmall.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.SemiBold,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        val durationPart = item.durationFormatted?.let { " • $it" } ?: ""
        Text(
          text = "${ShiftTimeFormatter.formatLocalDateTime(item.startedAtEpochMs)}$durationPart",
          style = KJTextStyles.Metadata,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
      KJStatusIndicator(
        label = if (item.status == ShiftStatus.OPEN) {
          stringResource(R.string.shift_badge_open)
        } else {
          stringResource(R.string.shift_badge_closed)
        },
        tone = if (item.status == ShiftStatus.OPEN) KJStatusTone.SUCCESS else KJStatusTone.NEUTRAL,
      )
    }
    Text(
      text = "${item.transactionCount} sale(s) • ${item.formattedGrossSales} ${item.currencyConfig.code} gross • ${item.formattedCashSales} ${item.currencyConfig.code} cash • Pending: ${item.pendingSyncCount}",
      style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
    )
  }
}

@Composable
private fun NoticeBanner(
  text: String,
  tone: KJStatusTone,
  modifier: Modifier = Modifier,
) {
  val (bg, borderColor, textColor) = when (tone) {
    KJStatusTone.SUCCESS -> Triple(KJColors.SuccessContainer, KJColors.Success.copy(alpha = 0.45f), KJColors.MainText)
    KJStatusTone.DANGER -> Triple(KJColors.DangerContainer, KJColors.Danger.copy(alpha = 0.45f), KJColors.Danger)
    KJStatusTone.WARNING -> Triple(KJColors.WarningContainer, KJColors.Warning.copy(alpha = 0.45f), KJColors.MainText)
    else -> Triple(KJColors.LightBlue, KJColors.Border, KJColors.MainText)
  }
  Surface(
    color = bg,
    shape = RoundedCornerShape(KJCornerRadius.Small),
    border = BorderStroke(1.dp, borderColor),
    modifier = modifier.fillMaxWidth(),
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.bodySmall.copy(
        color = textColor,
        fontWeight = FontWeight.Medium,
      ),
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    )
  }
}
