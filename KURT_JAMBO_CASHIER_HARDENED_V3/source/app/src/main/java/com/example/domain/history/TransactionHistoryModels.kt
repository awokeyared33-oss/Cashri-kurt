package com.example.domain.history

import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Supported date range presets for Transaction History filtering.
 * Uses [Calendar] in the specified local [TimeZone] for API 24+ compatibility without `java.time`.
 */
enum class DateRangePreset(val label: String) {
  TODAY("Today"),
  YESTERDAY("Yesterday"),
  LAST_7_DAYS("Last 7 days"),
  LAST_30_DAYS("Last 30 days"),
  ALL_HISTORY("All history"),
  CUSTOM("Custom"),
}

/**
 * Resolved half-open epoch-millisecond interval `[startEpochMsInclusive, endEpochMsExclusive)`.
 * `null` bounds represent an unbounded edge (used only for [DateRangePreset.ALL_HISTORY]).
 */
data class ResolvedDateRange(
  val startEpochMsInclusive: Long?,
  val endEpochMsExclusive: Long?,
) {
  val isBounded: Boolean
    get() = startEpochMsInclusive != null && endEpochMsExclusive != null
}

/**
 * Active date filter state. For [DateRangePreset.CUSTOM], [customStartEpochMs] and
 * [customEndEpochMs] store any epoch timestamp within the selected local start/end calendar dates.
 */
data class DateRangeFilter(
  val preset: DateRangePreset = DateRangePreset.TODAY,
  val customStartEpochMs: Long? = null,
  val customEndEpochMs: Long? = null,
) {
  fun resolve(
    nowEpochMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
  ): ResolvedDateRange = TransactionDateBoundary.resolve(
    filter = this,
    nowEpochMs = nowEpochMs,
    timeZone = timeZone,
  )

  companion object {
    val Today = DateRangeFilter(preset = DateRangePreset.TODAY)
    val Yesterday = DateRangeFilter(preset = DateRangePreset.YESTERDAY)
    val Last7Days = DateRangeFilter(preset = DateRangePreset.LAST_7_DAYS)
    val Last30Days = DateRangeFilter(preset = DateRangePreset.LAST_30_DAYS)
    val AllHistory = DateRangeFilter(preset = DateRangePreset.ALL_HISTORY)

    /**
     * Validates a custom date pair so start date is never after end date (compared by local day).
     */
    fun validateCustomDates(
      startDateEpochMs: Long?,
      endDateEpochMs: Long?,
      timeZone: TimeZone = TimeZone.getDefault(),
    ): String? {
      if (startDateEpochMs == null || endDateEpochMs == null) {
        return "Select both a start date and an end date."
      }
      val startDay = TransactionDateBoundary.startOfLocalDay(startDateEpochMs, timeZone)
      val endDay = TransactionDateBoundary.startOfLocalDay(endDateEpochMs, timeZone)
      if (startDay > endDay) {
        return "Start date cannot be after end date."
      }
      return null
    }
  }
}

/**
 * DST-safe and midnight-boundary-safe local calendar day resolver.
 * Never assumes a day is exactly 86,400,000 ms.
 */
object TransactionDateBoundary {

  fun startOfLocalDay(
    epochMs: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = epochMs
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  fun startOfNextLocalDay(
    epochMs: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = startOfLocalDay(epochMs, timeZone)
    add(Calendar.DAY_OF_MONTH, 1)
  }.timeInMillis

  fun addDaysStartOfLocalDay(
    epochMs: Long,
    daysDelta: Int,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = startOfLocalDay(epochMs, timeZone)
    add(Calendar.DAY_OF_MONTH, daysDelta)
  }.timeInMillis

  fun localDayEpochMs(
    year: Int,
    monthZeroBased: Int,
    dayOfMonth: Int,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long = Calendar.getInstance(timeZone).apply {
    clear()
    set(Calendar.YEAR, year)
    set(Calendar.MONTH, monthZeroBased)
    set(Calendar.DAY_OF_MONTH, dayOfMonth)
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  fun resolve(
    filter: DateRangeFilter,
    nowEpochMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
  ): ResolvedDateRange {
    val startOfToday = startOfLocalDay(nowEpochMs, timeZone)
    val startOfTomorrow = startOfNextLocalDay(nowEpochMs, timeZone)

    return when (filter.preset) {
      DateRangePreset.TODAY -> ResolvedDateRange(
        startEpochMsInclusive = startOfToday,
        endEpochMsExclusive = startOfTomorrow,
      )
      DateRangePreset.YESTERDAY -> ResolvedDateRange(
        startEpochMsInclusive = addDaysStartOfLocalDay(startOfToday, -1, timeZone),
        endEpochMsExclusive = startOfToday,
      )
      DateRangePreset.LAST_7_DAYS -> ResolvedDateRange(
        startEpochMsInclusive = addDaysStartOfLocalDay(startOfToday, -6, timeZone),
        endEpochMsExclusive = startOfTomorrow,
      )
      DateRangePreset.LAST_30_DAYS -> ResolvedDateRange(
        startEpochMsInclusive = addDaysStartOfLocalDay(startOfToday, -29, timeZone),
        endEpochMsExclusive = startOfTomorrow,
      )
      DateRangePreset.ALL_HISTORY -> ResolvedDateRange(
        startEpochMsInclusive = null,
        endEpochMsExclusive = null,
      )
      DateRangePreset.CUSTOM -> {
        val start = filter.customStartEpochMs
        val end = filter.customEndEpochMs
        require(start != null && end != null) { "Custom date range requires both start and end dates." }
        val startDay = startOfLocalDay(start, timeZone)
        val endDay = startOfLocalDay(end, timeZone)
        require(startDay <= endDay) { "Start date cannot be after end date." }
        ResolvedDateRange(
          startEpochMsInclusive = startDay,
          endEpochMsExclusive = startOfNextLocalDay(endDay, timeZone),
        )
      }
    }
  }
}

/**
 * Payment-method filter exposing strictly operational payment methods.
 * Unavailable methods (CARD, BANK_TRANSFER, MOBILE_MONEY, CREDIT) remain honestly excluded
 * from selectable operational filters until real integrations exist.
 */
data class PaymentMethodFilter(
  val method: PaymentMethod? = null,
) {
  val code: String? get() = method?.code
  val label: String get() = method?.displayLabel ?: "All methods"

  companion object {
    val All = PaymentMethodFilter(null)
    val OperationalFilters: List<PaymentMethodFilter> =
      listOf(All) + PaymentMethod.entries
        .filter { it.isAvailableInBatch5 }
        .map { PaymentMethodFilter(it) }
  }
}

/**
 * Honest cashier-facing status combining local sale lifecycle and outbox state.
 * Never reports a transaction as Owner-synced unless authoritative acceptance state is stored.
 */
enum class TransactionDisplayStatus(val label: String) {
  COMPLETED_LOCAL("Completed locally"),
  PENDING_SYNC("Pending sync"),
  SYNCED("Synced"),
  SYNC_REJECTED("Sync rejected"),
  SYNC_FAILED("Sync failed"),
  DEBUG_PREVIEW("Debug preview"),
}

object TransactionStatusMapper {
  fun resolve(
    saleStatus: SaleStatus,
    syncStatus: SyncOutboxStatus,
  ): TransactionDisplayStatus = when {
    saleStatus == SaleStatus.REJECTED_BY_OWNER -> TransactionDisplayStatus.SYNC_REJECTED
    saleStatus == SaleStatus.ACCEPTED_BY_OWNER && syncStatus == SyncOutboxStatus.SYNCED ->
      TransactionDisplayStatus.SYNCED
    syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW ->
      TransactionDisplayStatus.DEBUG_PREVIEW
    syncStatus == SyncOutboxStatus.FAILED ->
      TransactionDisplayStatus.SYNC_FAILED
    saleStatus == SaleStatus.PENDING_OWNER_SYNC ||
      syncStatus == SyncOutboxStatus.PENDING ||
      syncStatus == SyncOutboxStatus.IN_PROGRESS ->
      TransactionDisplayStatus.PENDING_SYNC
    else -> TransactionDisplayStatus.COMPLETED_LOCAL
  }
}

/**
 * Lightweight list projection for Transaction History rows.
 * Avoids hydrating option blobs or full line-item arrays while scrolling.
 */
data class TransactionHistoryItem(
  val saleId: String,
  val localReference: String,
  val paymentReference: String?,
  val businessId: String,
  val cashierId: String,
  val cashierDisplayName: String,
  val createdAtEpochMs: Long,
  val currencyConfig: CurrencyConfig,
  val grandTotalMinor: Long,
  val paymentMethod: PaymentMethod?,
  val itemCount: Int,
  val saleStatus: SaleStatus,
  val syncStatus: SyncOutboxStatus,
  val isProvisionalReference: Boolean,
) {
  val displayStatus: TransactionDisplayStatus
    get() = TransactionStatusMapper.resolve(saleStatus, syncStatus)

  val isDebugPreviewSale: Boolean
    get() = syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW

  val formattedGrandTotal: String
    get() = MoneyFormatter.formatMinorUnits(grandTotalMinor, currencyConfig = currencyConfig)

  val formattedDate: String
    get() = TransactionDateFormatter.formatDate(createdAtEpochMs)

  val formattedTime: String
    get() = TransactionDateFormatter.formatTime(createdAtEpochMs)
}

/**
 * Single-currency summary bucket so mixed currencies are never silently combined.
 */
data class CurrencySummaryBucket(
  val currencyConfig: CurrencyConfig,
  val transactionCount: Int,
  val totalSalesMinor: Long,
  val cashSalesMinor: Long,
) {
  val formattedTotalSales: String
    get() = MoneyFormatter.formatMinorUnits(totalSalesMinor, currencyConfig = currencyConfig)
}

/**
 * Stable keyset pagination cursor for finalized transaction history (`createdAtEpochMs DESC, saleId DESC`).
 */
data class TransactionHistoryCursor(
  val createdAtEpochMs: Long,
  val saleId: String,
)

/**
 * Efficient aggregate summary for the currently filtered finalized sales period.
 * Computed directly in SQLite over distinct finalized sale headers with zero double-counting.
 */
data class TransactionHistorySummary(
  val transactionCount: Int = 0,
  val totalSalesMinor: Long = 0L,
  val cashSalesMinor: Long = 0L,
  val pendingSyncCount: Int = 0,
  val syncedCount: Int = 0,
  val debugPreviewCount: Int = 0,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  val hasMixedCurrencies: Boolean = false,
  val currencyBuckets: List<CurrencySummaryBucket> = emptyList(),
) {
  val formattedTotalSales: String
    get() = MoneyFormatter.formatMinorUnits(totalSalesMinor, currencyConfig = currencyConfig)

  val formattedCashSales: String
    get() = MoneyFormatter.formatMinorUnits(cashSalesMinor, currencyConfig = currencyConfig)
}

/**
 * Paginated query result for bounded memory rendering.
 */
data class TransactionHistoryPage(
  val items: List<TransactionHistoryItem>,
  val hasMore: Boolean,
  val nextOffset: Int,
  val nextCursor: TransactionHistoryCursor? = null,
)

/**
 * Honest read-only metadata describing the existing local outbox record (no invented timestamps).
 */
data class OutboxRecordInfo(
  val status: SyncOutboxStatus,
  val attemptCount: Int,
  val updatedAtEpochMs: Long,
)

/**
 * Complete read-only Transaction Details payload loaded from immutable sale snapshots.
 */
data class TransactionDetailRecord(
  val sale: com.example.domain.payment.FinalizedSale,
  val outboxInfo: OutboxRecordInfo?,
) {
  val displayStatus: TransactionDisplayStatus
    get() = TransactionStatusMapper.resolve(sale.saleStatus, sale.syncStatus)

  val isDebugPreviewSale: Boolean
    get() = sale.syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW

  val formattedDateTime: String
    get() = TransactionDateFormatter.formatDateTime(sale.createdAtEpochMs)
}

/**
 * Escapes SQLite LIKE wildcards so special characters (`%`, `_`, `\`) match literally
 * and never crash or broaden search results unexpectedly.
 */
object SqlSearchEscaper {
  fun sanitizeAndEscapeLike(rawQuery: String): String {
    val trimmed = rawQuery.trim()
    if (trimmed.isEmpty()) return ""
    return buildString(trimmed.length + 4) {
      for (ch in trimmed) {
        when (ch) {
          '\\' -> append("\\\\")
          '%' -> append("\\%")
          '_' -> append("\\_")
          else -> append(ch)
        }
      }
    }
  }
}

/**
 * Consistent local-timezone date/time formatter for API 24+.
 */
object TransactionDateFormatter {
  fun formatDate(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat("MMM d, yyyy", Locale.US).apply { this.timeZone = timeZone }.format(Date(epochMs))

  fun formatShortDate(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }.format(Date(epochMs))

  fun formatTime(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat("HH:mm", Locale.US).apply { this.timeZone = timeZone }.format(Date(epochMs))

  fun formatDateTime(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { this.timeZone = timeZone }.format(Date(epochMs))
}
