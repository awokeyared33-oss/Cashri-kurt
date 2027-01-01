package com.example.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.CatalogSeedProvider
import com.example.data.history.TransactionHistoryRepository
import com.example.domain.auth.CashierSession
import com.example.domain.history.DateRangeFilter
import com.example.domain.history.DateRangePreset
import com.example.domain.history.PaymentMethodFilter
import com.example.domain.history.TransactionDateFormatter
import com.example.domain.history.TransactionHistoryCursor
import com.example.domain.history.TransactionHistoryItem
import com.example.domain.history.TransactionHistorySummary
import com.example.domain.payment.PaymentMethod
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TimeZone

/**
 * Explicit UI state for the Kurt & Jambo Cashier Transaction History screen.
 */
sealed class HistoryContentState {
  data object Loading : HistoryContentState()
  data class Error(val message: String?) : HistoryContentState()
  data class EmptyHistory(val isDebugPreview: Boolean) : HistoryContentState()
  data class EmptyFiltered(val query: String, val filterLabel: String) : HistoryContentState()
  data class Ready(
    val items: List<TransactionHistoryItem>,
    val hasMore: Boolean,
    val isDisplayCapped: Boolean = false,
  ) : HistoryContentState()
}

data class TransactionHistoryUiState(
  val businessId: String = "",
  val isDebugPreviewSession: Boolean = false,
  val searchQuery: String = "",
  val dateRangeFilter: DateRangeFilter = DateRangeFilter.Today,
  val paymentMethodFilter: PaymentMethodFilter = PaymentMethodFilter.All,
  val operationalPaymentFilters: List<PaymentMethodFilter> = PaymentMethodFilter.OperationalFilters,
  val unavailablePaymentMethods: List<PaymentMethod> =
    PaymentMethod.entries.filter { !it.isAvailableInBatch5 },
  val isFilterSheetVisible: Boolean = false,
  val isCustomDateDialogVisible: Boolean = false,
  val customDateError: String? = null,
  val summary: TransactionHistorySummary = TransactionHistorySummary(),
  val contentState: HistoryContentState = HistoryContentState.Loading,
) {
  val hasActiveFilter: Boolean
    get() = searchQuery.isNotBlank() ||
      dateRangeFilter.preset != DateRangePreset.TODAY ||
      paymentMethodFilter.method != null

  val activeDateLabel: String
    get() = when (dateRangeFilter.preset) {
      DateRangePreset.CUSTOM -> {
        val start = dateRangeFilter.customStartEpochMs
        val end = dateRangeFilter.customEndEpochMs
        if (start != null && end != null) {
          "${TransactionDateFormatter.formatShortDate(start)} – ${TransactionDateFormatter.formatShortDate(end)}"
        } else {
          dateRangeFilter.preset.label
        }
      }
      else -> dateRangeFilter.preset.label
    }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class TransactionHistoryViewModel(
  private val repository: TransactionHistoryRepository,
  private val activeSession: CashierSession?,
  private val pageSize: Int = TransactionHistoryRepository.DEFAULT_PAGE_SIZE,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val timeZone: TimeZone = TimeZone.getDefault(),
  private val searchDebounceMs: Long = 200L,
) : ViewModel() {

  private val activeBusinessId: String = when {
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported ->
      CatalogSeedProvider.DEBUG_PREVIEW_BUSINESS_ID
    else -> activeSession?.businessId.orEmpty()
  }

  /**
   * Debug preview sessions may inspect their own isolated preview transactions.
   * Owner-authenticated sessions strictly exclude `BLOCKED_DEBUG_PREVIEW` records.
   */
  private val includeDebugPreview: Boolean =
    activeSession?.isDevelopmentSession == true && CatalogSeedProvider.isDebugSeedSupported

  private data class QueryParams(
    val query: String = "",
    val dateRangeFilter: DateRangeFilter = DateRangeFilter.Today,
    val paymentMethodFilter: PaymentMethodFilter = PaymentMethodFilter.All,
    val retryNonce: Int = 0,
  )

  private data class ExtraPagedState(
    val items: List<TransactionHistoryItem> = emptyList(),
    val nextCursor: TransactionHistoryCursor? = null,
    val hasMore: Boolean = false,
    val isDisplayCapped: Boolean = false,
    val isLoadingMore: Boolean = false,
  )

  private val rawSearchQuery = MutableStateFlow("")
  private val queryParams = MutableStateFlow(QueryParams())
  private val extraPages = MutableStateFlow(ExtraPagedState())
  private var latestFirstPageCursor: TransactionHistoryCursor? = null

  private val _uiState = MutableStateFlow(
    TransactionHistoryUiState(
      businessId = activeBusinessId,
      isDebugPreviewSession = includeDebugPreview,
      contentState = HistoryContentState.Loading,
    ),
  )
  val uiState: StateFlow<TransactionHistoryUiState> = _uiState.asStateFlow()

  init {
    observeDebouncedSearch()
    observeHistoryStreams()
  }

  private fun observeDebouncedSearch() {
    viewModelScope.launch {
      rawSearchQuery
        .debounce { query -> if (query.isBlank() || searchDebounceMs <= 0L) 0L else searchDebounceMs }
        .distinctUntilChanged()
        .collect { debouncedQuery ->
          extraPages.value = ExtraPagedState()
          queryParams.update {
            it.copy(query = debouncedQuery)
          }
        }
    }
  }

  private fun observeHistoryStreams() {
    viewModelScope.launch {
      queryParams
        .flatMapLatest { params ->
          if (activeBusinessId.isBlank()) {
            return@flatMapLatest flowOf(
              HistoryBundle(
                items = emptyList(),
                hasMore = false,
                summary = TransactionHistorySummary(),
                params = params,
                errorMessage = null,
              ),
            )
          }

          val resolvedRange = try {
            params.dateRangeFilter.resolve(
              nowEpochMs = clockMs(),
              timeZone = timeZone,
            )
          } catch (e: IllegalArgumentException) {
            return@flatMapLatest flowOf(
              HistoryBundle(
                items = emptyList(),
                hasMore = false,
                summary = TransactionHistorySummary(),
                params = params,
                errorMessage = e.message ?: "Invalid date range.",
              ),
            )
          }

          val pageFlow = repository.observeHistory(
            businessId = activeBusinessId,
            query = params.query,
            dateRange = resolvedRange,
            paymentMethod = params.paymentMethodFilter.method,
            includeDebugPreview = includeDebugPreview,
            limit = pageSize,
          )
          val summaryFlow = repository.observeSummary(
            businessId = activeBusinessId,
            query = params.query,
            dateRange = resolvedRange,
            paymentMethod = params.paymentMethodFilter.method,
            includeDebugPreview = includeDebugPreview,
          )

          combine(pageFlow, summaryFlow, extraPages) { page, summary, extra ->
            latestFirstPageCursor = page.nextCursor
            val combinedItems = if (extra.items.isEmpty()) {
              page.items
            } else {
              val seen = HashSet<String>(page.items.size + extra.items.size)
              val merged = ArrayList<TransactionHistoryItem>(page.items.size + extra.items.size)
              for (item in page.items) {
                if (seen.add(item.saleId)) merged.add(item)
              }
              for (item in extra.items) {
                if (seen.add(item.saleId)) merged.add(item)
              }
              merged
            }
            val effectiveHasMore = if (extra.items.isEmpty()) page.hasMore else extra.hasMore
            val isDisplayCapped = extra.isDisplayCapped
            HistoryBundle(
              items = combinedItems,
              hasMore = effectiveHasMore,
              isDisplayCapped = isDisplayCapped,
              summary = summary,
              params = params,
              errorMessage = null,
            )
          }.catch { throwable ->
            emit(
              HistoryBundle(
                items = emptyList(),
                hasMore = false,
                summary = TransactionHistorySummary(),
                params = params,
                errorMessage = throwable.message ?: "Unable to read local transaction history.",
              ),
            )
          }
        }
        .collect { bundle ->
          val contentState = when {
            bundle.errorMessage != null -> HistoryContentState.Error(bundle.errorMessage)
            bundle.items.isNotEmpty() -> HistoryContentState.Ready(
              items = bundle.items,
              hasMore = bundle.hasMore,
              isDisplayCapped = bundle.isDisplayCapped,
            )
            bundle.params.query.isNotBlank() ||
              bundle.params.paymentMethodFilter.method != null ||
              bundle.params.dateRangeFilter.preset != DateRangePreset.ALL_HISTORY ->
              HistoryContentState.EmptyFiltered(
                query = bundle.params.query.trim(),
                filterLabel = buildFilterDescription(bundle.params),
              )
            else -> HistoryContentState.EmptyHistory(isDebugPreview = includeDebugPreview)
          }
          _uiState.update { current ->
            current.copy(
              summary = bundle.summary,
              dateRangeFilter = bundle.params.dateRangeFilter,
              paymentMethodFilter = bundle.params.paymentMethodFilter,
              contentState = contentState,
            )
          }
        }
    }
  }

  private fun buildFilterDescription(params: QueryParams): String {
    val parts = mutableListOf<String>()
    if (params.dateRangeFilter.preset != DateRangePreset.ALL_HISTORY) {
      parts.add(params.dateRangeFilter.preset.label)
    }
    params.paymentMethodFilter.method?.let { parts.add(it.displayLabel) }
    return parts.joinToString(" • ").ifEmpty { "current filters" }
  }

  fun onSearchQueryChange(newQuery: String) {
    _uiState.update { it.copy(searchQuery = newQuery) }
    rawSearchQuery.value = newQuery
  }

  fun onClearSearch() {
    _uiState.update { it.copy(searchQuery = "") }
    rawSearchQuery.value = ""
  }

  fun onDatePresetSelected(preset: DateRangePreset) {
    if (preset == DateRangePreset.CUSTOM) {
      _uiState.update {
        it.copy(
          isCustomDateDialogVisible = true,
          customDateError = null,
        )
      }
      return
    }
    _uiState.update {
      it.copy(
        dateRangeFilter = DateRangeFilter(preset = preset),
        customDateError = null,
      )
    }
    extraPages.value = ExtraPagedState()
    queryParams.update {
      it.copy(dateRangeFilter = DateRangeFilter(preset = preset))
    }
  }

  fun onApplyCustomDateRange(startEpochMs: Long?, endEpochMs: Long?): Boolean {
    val error = DateRangeFilter.validateCustomDates(
      startDateEpochMs = startEpochMs,
      endDateEpochMs = endEpochMs,
      timeZone = timeZone,
    )
    if (error != null) {
      _uiState.update { it.copy(customDateError = error) }
      return false
    }
    val customFilter = DateRangeFilter(
      preset = DateRangePreset.CUSTOM,
      customStartEpochMs = startEpochMs,
      customEndEpochMs = endEpochMs,
    )
    _uiState.update {
      it.copy(
        dateRangeFilter = customFilter,
        isCustomDateDialogVisible = false,
        customDateError = null,
      )
    }
    extraPages.value = ExtraPagedState()
    queryParams.update {
      it.copy(dateRangeFilter = customFilter)
    }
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

  fun onPaymentMethodFilterSelected(filter: PaymentMethodFilter) {
    // Refuse unavailable payment methods even if called programmatically.
    if (filter.method != null && !filter.method.isAvailableInBatch5) return
    _uiState.update { it.copy(paymentMethodFilter = filter) }
    extraPages.value = ExtraPagedState()
    queryParams.update {
      it.copy(paymentMethodFilter = filter)
    }
  }

  fun onToggleFilterSheet(visible: Boolean) {
    _uiState.update { it.copy(isFilterSheetVisible = visible) }
  }

  fun onClearAllFilters() {
    _uiState.update {
      it.copy(
        searchQuery = "",
        dateRangeFilter = DateRangeFilter.AllHistory,
        paymentMethodFilter = PaymentMethodFilter.All,
        customDateError = null,
      )
    }
    rawSearchQuery.value = ""
    extraPages.value = ExtraPagedState()
    queryParams.update {
      it.copy(
        query = "",
        dateRangeFilter = DateRangeFilter.AllHistory,
        paymentMethodFilter = PaymentMethodFilter.All,
      )
    }
  }

  fun onLoadMore() {
    val currentState = _uiState.value.contentState
    if (currentState !is HistoryContentState.Ready || !currentState.hasMore) return
    val currentExtra = extraPages.value
    if (currentExtra.isLoadingMore) return
    val cursor = if (currentExtra.items.isEmpty()) {
      latestFirstPageCursor
    } else {
      currentExtra.nextCursor
    } ?: return
    val snapshotParams = queryParams.value
    val resolvedRange = runCatching {
      snapshotParams.dateRangeFilter.resolve(nowEpochMs = clockMs(), timeZone = timeZone)
    }.getOrNull() ?: return

    extraPages.update { it.copy(isLoadingMore = true) }
    viewModelScope.launch {
      try {
        val nextPage = repository.getHistoryKeysetPage(
          businessId = activeBusinessId,
          query = snapshotParams.query,
          dateRange = resolvedRange,
          paymentMethod = snapshotParams.paymentMethodFilter.method,
          includeDebugPreview = includeDebugPreview,
          cursor = cursor,
          limit = pageSize,
        )
        // Guard against stale response if filters changed mid-flight.
        if (queryParams.value != snapshotParams) return@launch
        extraPages.update { prev ->
          val merged = (prev.items + nextPage.items).distinctBy { it.saleId }
          val capped = nextPage.hasMore && merged.size >= TransactionHistoryRepository.MAX_PAGE_LIMIT
          ExtraPagedState(
            items = merged,
            nextCursor = nextPage.nextCursor,
            hasMore = nextPage.hasMore && !capped,
            isDisplayCapped = capped,
            isLoadingMore = false,
          )
        }
      } catch (_: Throwable) {
        extraPages.update { it.copy(isLoadingMore = false) }
      }
    }
  }

  fun onRetry() {
    extraPages.value = ExtraPagedState()
    _uiState.update { it.copy(contentState = HistoryContentState.Loading) }
    queryParams.update { it.copy(retryNonce = it.retryNonce + 1) }
  }

  private data class HistoryBundle(
    val items: List<TransactionHistoryItem>,
    val hasMore: Boolean,
    val isDisplayCapped: Boolean = false,
    val summary: TransactionHistorySummary,
    val params: QueryParams,
    val errorMessage: String?,
  )

  class Factory(
    private val repository: TransactionHistoryRepository,
    private val activeSession: CashierSession?,
    private val pageSize: Int = TransactionHistoryRepository.DEFAULT_PAGE_SIZE,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val timeZone: TimeZone = TimeZone.getDefault(),
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return TransactionHistoryViewModel(
        repository = repository,
        activeSession = activeSession,
        pageSize = pageSize,
        clockMs = clockMs,
        timeZone = timeZone,
      ) as T
    }
  }
}
