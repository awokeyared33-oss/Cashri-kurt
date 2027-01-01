package com.example.ui.reporting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.reporting.ReportingRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.reporting.CashierPerformanceItem
import com.example.domain.reporting.ProductPerformanceItem
import com.example.domain.reporting.ProductPerformanceSort
import com.example.domain.reporting.ReportDateFilter
import com.example.domain.reporting.ReportDatePreset
import com.example.domain.reporting.ReportExportFormat
import com.example.domain.reporting.ReportExportFormatter
import com.example.domain.reporting.ReportExportHeader
import com.example.domain.reporting.ReportExportType
import com.example.domain.reporting.ReportSectionTab
import com.example.domain.reporting.SalesPeriodSummary
import com.example.domain.reporting.SalesTrendReport
import com.example.domain.reporting.ShiftPerformanceItem
import com.example.domain.reporting.TrendGranularity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TimeZone

data class PreparedExportPayload(
  val type: ReportExportType,
  val format: ReportExportFormat,
  val fileName: String,
  val mimeType: String,
  val content: String,
)

data class ReportsUiState(
  val businessId: String = "",
  val businessDisplayName: String = "Kurt & Jambo Restaurant",
  val isDebugPreviewSession: Boolean = false,
  val selectedTab: ReportSectionTab = ReportSectionTab.OVERVIEW,
  val dateFilter: ReportDateFilter = ReportDateFilter.Today,
  val activeDateLabel: String = ReportDatePreset.TODAY.label,
  val trendGranularity: TrendGranularity = TrendGranularity.DAY,
  val productSort: ProductPerformanceSort = ProductPerformanceSort.BEST_SELLING,
  val isCustomDateDialogVisible: Boolean = false,
  val customDateError: String? = null,
  val isExportDialogVisible: Boolean = false,
  val isExporting: Boolean = false,
  val exportFeedback: String? = null,
  val isExportError: Boolean = false,
  val pendingSavePayload: PreparedExportPayload? = null,
  val isLoading: Boolean = true,
  val isLoadingMore: Boolean = false,
  val errorMessage: String? = null,
  val todaySummary: SalesPeriodSummary = SalesPeriodSummary(),
  val periodSummary: SalesPeriodSummary = SalesPeriodSummary(),
  val trendReport: SalesTrendReport = SalesTrendReport(),
  val topProducts: List<ProductPerformanceItem> = emptyList(),
  val products: List<ProductPerformanceItem> = emptyList(),
  val productsHasMore: Boolean = false,
  val cashiers: List<CashierPerformanceItem> = emptyList(),
  val cashiersHasMore: Boolean = false,
  val shifts: List<ShiftPerformanceItem> = emptyList(),
  val shiftsHasMore: Boolean = false,
) {
  val isEmptyPeriod: Boolean
    get() = !isLoading && errorMessage == null && periodSummary.transactionCount == 0
}

class ReportsViewModel(
  private val repository: ReportingRepository,
  private val activeSession: CashierSession?,
  private val businessDisplayName: String = "Kurt & Jambo Restaurant",
  private val pageSize: Int = ReportingRepository.DEFAULT_PAGE_SIZE,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val timeZone: TimeZone = TimeZone.getDefault(),
) : ViewModel() {

  /**
   * Production reporting strictly excludes `DEBUG_PREVIEW` sessions and transactions.
   * When a debug preview session opens Reports, `businessId` is treated as isolated and 0
   * production records are queried or exported.
   */
  private val isDebugPreviewSession: Boolean =
    activeSession?.source == SessionSource.DEBUG_PREVIEW

  private val productionBusinessId: String =
    if (isDebugPreviewSession) "" else activeSession?.businessId?.trim().orEmpty()

  private var loadJob: Job? = null

  private val _uiState = MutableStateFlow(
    ReportsUiState(
      businessId = productionBusinessId,
      businessDisplayName = businessDisplayName,
      isDebugPreviewSession = isDebugPreviewSession,
      activeDateLabel = ReportDateFilter.Today.displayLabel(timeZone),
      isLoading = !isDebugPreviewSession && productionBusinessId.isNotBlank(),
    ),
  )
  val uiState: StateFlow<ReportsUiState> = _uiState.asStateFlow()

  init {
    refresh()
  }

  fun onSectionSelected(tab: ReportSectionTab) {
    _uiState.update { it.copy(selectedTab = tab) }
  }

  fun onDatePresetSelected(preset: ReportDatePreset) {
    if (preset == ReportDatePreset.CUSTOM) {
      _uiState.update {
        it.copy(
          isCustomDateDialogVisible = true,
          customDateError = null,
        )
      }
      return
    }
    val nextFilter = ReportDateFilter(preset = preset)
    val defaultGranularity = when (preset) {
      ReportDatePreset.ALL_HISTORY -> TrendGranularity.MONTH
      ReportDatePreset.LAST_30_DAYS,
      ReportDatePreset.THIS_MONTH,
      ReportDatePreset.LAST_MONTH,
      -> TrendGranularity.DAY
      else -> TrendGranularity.DAY
    }
    _uiState.update {
      it.copy(
        dateFilter = nextFilter,
        activeDateLabel = nextFilter.displayLabel(timeZone),
        trendGranularity = if (preset == ReportDatePreset.ALL_HISTORY) defaultGranularity else it.trendGranularity,
        customDateError = null,
      )
    }
    refresh()
  }

  fun onApplyCustomDateRange(startEpochMs: Long?, endEpochMs: Long?): Boolean {
    val error = ReportDateFilter.validateCustomDates(startEpochMs, endEpochMs, timeZone)
    if (error != null) {
      _uiState.update { it.copy(customDateError = error) }
      return false
    }
    val nextFilter = ReportDateFilter(
      preset = ReportDatePreset.CUSTOM,
      customStartEpochMs = startEpochMs,
      customEndEpochMs = endEpochMs,
    )
    _uiState.update {
      it.copy(
        dateFilter = nextFilter,
        activeDateLabel = nextFilter.displayLabel(timeZone),
        isCustomDateDialogVisible = false,
        customDateError = null,
      )
    }
    refresh()
    return true
  }

  fun onDismissCustomDateDialog() {
    _uiState.update {
      it.copy(
        isCustomDateDialogVisible = false,
        customDateError = null,
      )
    }
  }

  fun onGranularitySelected(granularity: TrendGranularity) {
    if (_uiState.value.trendGranularity == granularity) return
    _uiState.update { it.copy(trendGranularity = granularity) }
    refreshTrendOnly()
  }

  fun onProductSortSelected(sort: ProductPerformanceSort) {
    if (_uiState.value.productSort == sort) return
    _uiState.update { it.copy(productSort = sort) }
    refreshProductsOnly()
  }

  fun refresh() {
    if (isDebugPreviewSession || productionBusinessId.isBlank()) {
      _uiState.update {
        it.copy(
          isLoading = false,
          errorMessage = null,
          todaySummary = SalesPeriodSummary(),
          periodSummary = SalesPeriodSummary(),
          trendReport = SalesTrendReport(granularity = it.trendGranularity),
          topProducts = emptyList(),
          products = emptyList(),
          productsHasMore = false,
          cashiers = emptyList(),
          cashiersHasMore = false,
          shifts = emptyList(),
          shiftsHasMore = false,
        )
      }
      return
    }

    loadJob?.cancel()
    val stateSnapshot = _uiState.value
    loadJob = viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true, errorMessage = null) }
      try {
        val now = clockMs()
        val todayRange = ReportDateFilter.Today.resolve(now, timeZone)
        val periodRange = stateSnapshot.dateFilter.resolve(now, timeZone)

        val todaySummary = repository.getPeriodSummary(productionBusinessId, todayRange)
        val periodSummary = repository.getPeriodSummary(productionBusinessId, periodRange)
        val trend = repository.getSalesTrend(
          businessId = productionBusinessId,
          dateRange = periodRange,
          granularity = stateSnapshot.trendGranularity,
          timeZone = timeZone,
        )
        val topProductsPage = repository.getProductPerformance(
          businessId = productionBusinessId,
          dateRange = periodRange,
          sort = ProductPerformanceSort.BEST_SELLING,
          limit = 5,
          offset = 0,
        )
        val productsPage = if (stateSnapshot.productSort == ProductPerformanceSort.BEST_SELLING && pageSize <= 5) {
          topProductsPage
        } else {
          repository.getProductPerformance(
            businessId = productionBusinessId,
            dateRange = periodRange,
            sort = stateSnapshot.productSort,
            limit = pageSize,
            offset = 0,
          )
        }
        val cashiersPage = repository.getCashierPerformance(
          businessId = productionBusinessId,
          dateRange = periodRange,
          limit = pageSize,
          offset = 0,
        )
        val shiftsPage = repository.getShiftPerformance(
          businessId = productionBusinessId,
          dateRange = periodRange,
          limit = pageSize,
          offset = 0,
        )

        _uiState.update { current ->
          current.copy(
            isLoading = false,
            errorMessage = null,
            todaySummary = todaySummary,
            periodSummary = periodSummary,
            trendReport = trend,
            topProducts = topProductsPage.items,
            products = productsPage.items,
            productsHasMore = productsPage.hasMore,
            cashiers = cashiersPage.items,
            cashiersHasMore = cashiersPage.hasMore,
            shifts = shiftsPage.items,
            shiftsHasMore = shiftsPage.hasMore,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            isLoading = false,
            errorMessage = e.message ?: "Unable to load local sales reports.",
          )
        }
      }
    }
  }

  private fun refreshTrendOnly() {
    if (isDebugPreviewSession || productionBusinessId.isBlank()) return
    val stateSnapshot = _uiState.value
    viewModelScope.launch {
      try {
        val periodRange = stateSnapshot.dateFilter.resolve(clockMs(), timeZone)
        val trend = repository.getSalesTrend(
          businessId = productionBusinessId,
          dateRange = periodRange,
          granularity = stateSnapshot.trendGranularity,
          timeZone = timeZone,
        )
        _uiState.update { it.copy(trendReport = trend) }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        _uiState.update { it.copy(errorMessage = e.message ?: "Unable to update trend.") }
      }
    }
  }

  private fun refreshProductsOnly() {
    if (isDebugPreviewSession || productionBusinessId.isBlank()) return
    val stateSnapshot = _uiState.value
    viewModelScope.launch {
      try {
        val periodRange = stateSnapshot.dateFilter.resolve(clockMs(), timeZone)
        val page = repository.getProductPerformance(
          businessId = productionBusinessId,
          dateRange = periodRange,
          sort = stateSnapshot.productSort,
          limit = pageSize,
          offset = 0,
        )
        _uiState.update {
          it.copy(
            products = page.items,
            productsHasMore = page.hasMore,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        _uiState.update { it.copy(errorMessage = e.message ?: "Unable to reload product report.") }
      }
    }
  }

  fun onLoadMoreProducts() {
    val current = _uiState.value
    if (current.isLoadingMore || !current.productsHasMore || productionBusinessId.isBlank()) return
    viewModelScope.launch {
      _uiState.update { it.copy(isLoadingMore = true) }
      try {
        val range = current.dateFilter.resolve(clockMs(), timeZone)
        val next = repository.getProductPerformance(
          businessId = productionBusinessId,
          dateRange = range,
          sort = current.productSort,
          limit = pageSize,
          offset = current.products.size,
        )
        _uiState.update {
          it.copy(
            isLoadingMore = false,
            products = it.products + next.items,
            productsHasMore = next.hasMore,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        _uiState.update { it.copy(isLoadingMore = false, exportFeedback = e.message, isExportError = true) }
      }
    }
  }

  fun onLoadMoreCashiers() {
    val current = _uiState.value
    if (current.isLoadingMore || !current.cashiersHasMore || productionBusinessId.isBlank()) return
    viewModelScope.launch {
      _uiState.update { it.copy(isLoadingMore = true) }
      try {
        val range = current.dateFilter.resolve(clockMs(), timeZone)
        val next = repository.getCashierPerformance(
          businessId = productionBusinessId,
          dateRange = range,
          limit = pageSize,
          offset = current.cashiers.size,
        )
        _uiState.update {
          it.copy(
            isLoadingMore = false,
            cashiers = it.cashiers + next.items,
            cashiersHasMore = next.hasMore,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        _uiState.update { it.copy(isLoadingMore = false, exportFeedback = e.message, isExportError = true) }
      }
    }
  }

  fun onLoadMoreShifts() {
    val current = _uiState.value
    if (current.isLoadingMore || !current.shiftsHasMore || productionBusinessId.isBlank()) return
    viewModelScope.launch {
      _uiState.update { it.copy(isLoadingMore = true) }
      try {
        val range = current.dateFilter.resolve(clockMs(), timeZone)
        val next = repository.getShiftPerformance(
          businessId = productionBusinessId,
          dateRange = range,
          limit = pageSize,
          offset = current.shifts.size,
        )
        _uiState.update {
          it.copy(
            isLoadingMore = false,
            shifts = it.shifts + next.items,
            shiftsHasMore = next.hasMore,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        _uiState.update { it.copy(isLoadingMore = false, exportFeedback = e.message, isExportError = true) }
      }
    }
  }

  fun onOpenExportDialog() {
    _uiState.update {
      it.copy(
        isExportDialogVisible = true,
        exportFeedback = null,
        isExportError = false,
      )
    }
  }

  fun onDismissExportDialog() {
    _uiState.update { it.copy(isExportDialogVisible = false) }
  }

  fun onClearFeedback() {
    _uiState.update { it.copy(exportFeedback = null, isExportError = false) }
  }

  fun onSaveResult(success: Boolean, message: String) {
    _uiState.update {
      it.copy(
        pendingSavePayload = null,
        isExporting = false,
        exportFeedback = message,
        isExportError = !success,
      )
    }
  }

  fun clearPendingSavePayload() {
    _uiState.update { it.copy(pendingSavePayload = null) }
  }

  /**
   * Builds an authoritative export payload strictly from Room database queries (never screen text).
   * Blocks export if running inside a `DEBUG_PREVIEW` session or missing a valid `businessId`.
   */
  suspend fun buildExportPayload(
    type: ReportExportType,
    format: ReportExportFormat,
  ): PreparedExportPayload? {
    if (isDebugPreviewSession || productionBusinessId.isBlank()) {
      _uiState.update {
        it.copy(
          exportFeedback = "Production exports are unavailable in debug preview mode.",
          isExportError = true,
        )
      }
      return null
    }
    _uiState.update { it.copy(isExporting = true, exportFeedback = null, isExportError = false) }
    return try {
      val now = clockMs()
      val state = _uiState.value
      val range = state.dateFilter.resolve(now, timeZone)
      var isTruncated = false
      var hasMixed = false

      val baseHeader = ReportExportHeader(
        businessDisplayName = businessDisplayName,
        businessId = productionBusinessId,
        periodLabel = state.activeDateLabel,
        generatedAtEpochMs = now,
        timeZone = timeZone,
      )

      val content = when (type) {
        ReportExportType.SALES_SUMMARY -> {
          val summary = repository.getPeriodSummary(productionBusinessId, range)
          val trend = repository.getSalesTrend(
            businessId = productionBusinessId,
            dateRange = range,
            granularity = state.trendGranularity,
            timeZone = timeZone,
          )
          isTruncated = trend.isTruncated
          hasMixed = summary.hasMixedCurrencies
          val header = baseHeader.copy(isTruncated = isTruncated, hasMixedCurrencies = hasMixed)
          when (format) {
            ReportExportFormat.CSV -> ReportExportFormatter.formatSalesSummaryCsv(
              header,
              summary,
              trend.buckets,
              state.trendGranularity,
            )
            ReportExportFormat.PLAIN_TEXT -> ReportExportFormatter.formatSalesSummaryText(
              header,
              summary,
              trend.buckets,
              state.trendGranularity,
            )
          }
        }
        ReportExportType.TRANSACTION_HISTORY -> {
          val (rows, truncated) = repository.getTransactionsForExport(productionBusinessId, range)
          isTruncated = truncated
          hasMixed = rows.map { it.currencyConfig.code }.distinct().size > 1
          val header = baseHeader.copy(isTruncated = isTruncated, hasMixedCurrencies = hasMixed)
          when (format) {
            ReportExportFormat.CSV -> ReportExportFormatter.formatTransactionsCsv(header, rows)
            ReportExportFormat.PLAIN_TEXT -> ReportExportFormatter.formatTransactionsText(header, rows)
          }
        }
        ReportExportType.PRODUCT_PERFORMANCE -> {
          val page = repository.getProductPerformance(
            businessId = productionBusinessId,
            dateRange = range,
            sort = state.productSort,
            limit = ReportingRepository.MAX_PAGE_SIZE,
            offset = 0,
          )
          isTruncated = page.hasMore
          val header = baseHeader.copy(isTruncated = isTruncated)
          when (format) {
            ReportExportFormat.CSV -> ReportExportFormatter.formatProductsCsv(header, page.items)
            ReportExportFormat.PLAIN_TEXT -> ReportExportFormatter.formatProductsText(header, page.items)
          }
        }
        ReportExportType.CASHIER_PERFORMANCE -> {
          val page = repository.getCashierPerformance(
            businessId = productionBusinessId,
            dateRange = range,
            limit = ReportingRepository.MAX_PAGE_SIZE,
            offset = 0,
          )
          isTruncated = page.hasMore
          val header = baseHeader.copy(isTruncated = isTruncated)
          when (format) {
            ReportExportFormat.CSV -> ReportExportFormatter.formatCashiersCsv(header, page.items)
            ReportExportFormat.PLAIN_TEXT -> ReportExportFormatter.formatCashiersText(header, page.items)
          }
        }
        ReportExportType.SHIFT_SUMMARY -> {
          val page = repository.getShiftPerformance(
            businessId = productionBusinessId,
            dateRange = range,
            limit = ReportingRepository.MAX_PAGE_SIZE,
            offset = 0,
          )
          isTruncated = page.hasMore
          val header = baseHeader.copy(isTruncated = isTruncated)
          when (format) {
            ReportExportFormat.CSV -> ReportExportFormatter.formatShiftsCsv(header, page.items)
            ReportExportFormat.PLAIN_TEXT -> ReportExportFormatter.formatShiftsText(header, page.items)
          }
        }
      }

      val payload = PreparedExportPayload(
        type = type,
        format = format,
        fileName = baseHeader.suggestedFileName(type, format),
        mimeType = format.mimeType,
        content = content,
      )
      _uiState.update { it.copy(isExporting = false) }
      payload
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isExporting = false,
          exportFeedback = e.message ?: "Unable to prepare report export.",
          isExportError = true,
        )
      }
      null
    }
  }

  class Factory(
    private val repository: ReportingRepository,
    private val activeSession: CashierSession?,
    private val businessDisplayName: String = "Kurt & Jambo Restaurant",
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val timeZone: TimeZone = TimeZone.getDefault(),
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ReportsViewModel(
        repository = repository,
        activeSession = activeSession,
        businessDisplayName = businessDisplayName,
        clockMs = clockMs,
        timeZone = timeZone,
      ) as T
    }
  }
}
