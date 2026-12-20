package com.example.domain.reporting

import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.history.ResolvedDateRange
import com.example.domain.history.TransactionDateBoundary
import com.example.domain.history.TransactionDateFormatter
import com.example.domain.staff.ShiftStatus
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Date presets required for Batch 9 Advanced Reporting.
 * Keeps Batch 6's `DateRangePreset` untouched while reusing `TransactionDateBoundary`
 * for API 24+ DST-safe local calendar calculations.
 */
enum class ReportDatePreset(val label: String) {
  TODAY("Today"),
  YESTERDAY("Yesterday"),
  LAST_7_DAYS("Last 7 days"),
  LAST_30_DAYS("Last 30 days"),
  THIS_MONTH("This month"),
  LAST_MONTH("Last month"),
  ALL_HISTORY("All history"),
  CUSTOM("Custom"),
}

/**
 * Active report date filter state.
 */
data class ReportDateFilter(
  val preset: ReportDatePreset = ReportDatePreset.TODAY,
  val customStartEpochMs: Long? = null,
  val customEndEpochMs: Long? = null,
) {
  fun resolve(
    nowEpochMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
  ): ResolvedDateRange = ReportDateBoundary.resolve(this, nowEpochMs, timeZone)

  fun displayLabel(timeZone: TimeZone = TimeZone.getDefault()): String = when (preset) {
    ReportDatePreset.CUSTOM -> {
      val s = customStartEpochMs
      val e = customEndEpochMs
      if (s != null && e != null) {
        "${TransactionDateFormatter.formatShortDate(s, timeZone)} – ${TransactionDateFormatter.formatShortDate(e, timeZone)}"
      } else {
        preset.label
      }
    }
    else -> preset.label
  }

  companion object {
    val Today = ReportDateFilter(preset = ReportDatePreset.TODAY)
    val Yesterday = ReportDateFilter(preset = ReportDatePreset.YESTERDAY)
    val Last7Days = ReportDateFilter(preset = ReportDatePreset.LAST_7_DAYS)
    val Last30Days = ReportDateFilter(preset = ReportDatePreset.LAST_30_DAYS)
    val ThisMonth = ReportDateFilter(preset = ReportDatePreset.THIS_MONTH)
    val LastMonth = ReportDateFilter(preset = ReportDatePreset.LAST_MONTH)
    val AllHistory = ReportDateFilter(preset = ReportDatePreset.ALL_HISTORY)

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
 * DST-safe local calendar boundary resolver extending Batch 6's `TransactionDateBoundary`
 * with `THIS_MONTH` and `LAST_MONTH`, plus period bucketing keys for Day/Week/Month trends.
 * Never assumes a day is exactly 86,400,000 ms.
 */
object ReportDateBoundary {

  fun startOfCurrentMonth(
    epochMs: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = epochMs
    set(Calendar.DAY_OF_MONTH, 1)
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  fun startOfPreviousMonth(
    epochMs: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = startOfCurrentMonth(epochMs, timeZone)
    add(Calendar.MONTH, -1)
  }.timeInMillis

  fun startOfNextMonth(
    epochMs: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long = Calendar.getInstance(timeZone).apply {
    timeInMillis = startOfCurrentMonth(epochMs, timeZone)
    add(Calendar.MONTH, 1)
  }.timeInMillis

  fun startOfLocalWeekMonday(
    epochMs: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Long {
    val cal = Calendar.getInstance(timeZone).apply {
      firstDayOfWeek = Calendar.MONDAY
      timeInMillis = TransactionDateBoundary.startOfLocalDay(epochMs, timeZone)
    }
    val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
    val daysSinceMonday = when (dayOfWeek) {
      Calendar.MONDAY -> 0
      Calendar.TUESDAY -> 1
      Calendar.WEDNESDAY -> 2
      Calendar.THURSDAY -> 3
      Calendar.FRIDAY -> 4
      Calendar.SATURDAY -> 5
      Calendar.SUNDAY -> 6
      else -> 0
    }
    if (daysSinceMonday > 0) {
      cal.add(Calendar.DAY_OF_MONTH, -daysSinceMonday)
    }
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
  }

  fun resolve(
    filter: ReportDateFilter,
    nowEpochMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
  ): ResolvedDateRange {
    val startOfToday = TransactionDateBoundary.startOfLocalDay(nowEpochMs, timeZone)
    val startOfTomorrow = TransactionDateBoundary.startOfNextLocalDay(nowEpochMs, timeZone)

    return when (filter.preset) {
      ReportDatePreset.TODAY -> ResolvedDateRange(
        startEpochMsInclusive = startOfToday,
        endEpochMsExclusive = startOfTomorrow,
      )
      ReportDatePreset.YESTERDAY -> ResolvedDateRange(
        startEpochMsInclusive = TransactionDateBoundary.addDaysStartOfLocalDay(startOfToday, -1, timeZone),
        endEpochMsExclusive = startOfToday,
      )
      ReportDatePreset.LAST_7_DAYS -> ResolvedDateRange(
        startEpochMsInclusive = TransactionDateBoundary.addDaysStartOfLocalDay(startOfToday, -6, timeZone),
        endEpochMsExclusive = startOfTomorrow,
      )
      ReportDatePreset.LAST_30_DAYS -> ResolvedDateRange(
        startEpochMsInclusive = TransactionDateBoundary.addDaysStartOfLocalDay(startOfToday, -29, timeZone),
        endEpochMsExclusive = startOfTomorrow,
      )
      ReportDatePreset.THIS_MONTH -> ResolvedDateRange(
        startEpochMsInclusive = startOfCurrentMonth(nowEpochMs, timeZone),
        endEpochMsExclusive = startOfTomorrow,
      )
      ReportDatePreset.LAST_MONTH -> ResolvedDateRange(
        startEpochMsInclusive = startOfPreviousMonth(nowEpochMs, timeZone),
        endEpochMsExclusive = startOfCurrentMonth(nowEpochMs, timeZone),
      )
      ReportDatePreset.ALL_HISTORY -> ResolvedDateRange(
        startEpochMsInclusive = null,
        endEpochMsExclusive = null,
      )
      ReportDatePreset.CUSTOM -> {
        val start = filter.customStartEpochMs
        val end = filter.customEndEpochMs
        require(start != null && end != null) { "Custom date range requires both start and end dates." }
        val startDay = TransactionDateBoundary.startOfLocalDay(start, timeZone)
        val endDay = TransactionDateBoundary.startOfLocalDay(end, timeZone)
        require(startDay <= endDay) { "Start date cannot be after end date." }
        ResolvedDateRange(
          startEpochMsInclusive = startDay,
          endEpochMsExclusive = TransactionDateBoundary.startOfNextLocalDay(endDay, timeZone),
        )
      }
    }
  }

  /**
   * Produces a sortable period bucket key and human-readable label for a given timestamp.
   */
  fun bucketKeyAndLabel(
    epochMs: Long,
    granularity: TrendGranularity,
    timeZone: TimeZone = TimeZone.getDefault(),
  ): Pair<String, String> = when (granularity) {
    TrendGranularity.DAY -> {
      val dayStart = TransactionDateBoundary.startOfLocalDay(epochMs, timeZone)
      val key = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }.format(Date(dayStart))
      val label = SimpleDateFormat("MMM d", Locale.US).apply { this.timeZone = timeZone }.format(Date(dayStart))
      key to label
    }
    TrendGranularity.WEEK -> {
      val weekStart = startOfLocalWeekMonday(epochMs, timeZone)
      val key = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }.format(Date(weekStart))
      val label = "Wk " + SimpleDateFormat("MMM d", Locale.US).apply { this.timeZone = timeZone }.format(Date(weekStart))
      key to label
    }
    TrendGranularity.MONTH -> {
      val monthStart = startOfCurrentMonth(epochMs, timeZone)
      val key = SimpleDateFormat("yyyy-MM", Locale.US).apply { this.timeZone = timeZone }.format(Date(monthStart))
      val label = SimpleDateFormat("MMM yyyy", Locale.US).apply { this.timeZone = timeZone }.format(Date(monthStart))
      key to label
    }
  }
}

enum class TrendGranularity(val label: String) {
  DAY("Day"),
  WEEK("Week"),
  MONTH("Month"),
}

enum class ReportSectionTab(val label: String) {
  OVERVIEW("Overview"),
  PRODUCTS("Products"),
  STAFF("Cashiers & Shifts"),
}

enum class ProductPerformanceSort(val label: String) {
  BEST_SELLING("Best Selling"),
  LOWEST_SELLING("Lowest Selling"),
}

/**
 * Computes integer minor-unit average transaction value using [FinancialEngine.multiplyDivideRounded].
 * Returns `0L` when `transactionCount <= 0`. Strictly avoids `Float` / `Double`.
 */
object ReportingMath {
  fun averageTransactionValueMinor(
    totalGrossSalesMinor: Long,
    transactionCount: Int,
    roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
  ): Long {
    if (transactionCount <= 0 || totalGrossSalesMinor == 0L) return 0L
    return try {
      FinancialEngine.multiplyDivideRounded(
        value = totalGrossSalesMinor,
        multiplier = 1L,
        divisor = transactionCount.toLong(),
        roundingMode = roundingMode,
      )
    } catch (_: ArithmeticException) {
      0L
    }
  }

  /**
   * Formats a shift duration safely on API 24+.
   * Returns `null` when timestamps are missing or inverted (`end < start`, clock drift).
   */
  fun formatShiftDuration(
    startedAtEpochMs: Long,
    endedAtEpochMs: Long?,
  ): String? {
    val end = endedAtEpochMs ?: return null
    if (end < startedAtEpochMs) return null
    val totalMinutes = (end - startedAtEpochMs) / 60_000L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
      hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
      hours > 0L -> "${hours}h"
      totalMinutes > 0L -> "${totalMinutes}m"
      else -> "< 1m"
    }
  }

  /**
   * Integer basis-point share (0..10000) used strictly for proportional bar sizing in UI charts.
   * Never modifies reported financial totals.
   */
  fun ratioBasisPoints(value: Long, maxValue: Long): Int {
    if (value <= 0L || maxValue <= 0L) return 0
    return try {
      FinancialEngine.multiplyDivideRounded(
        value = value,
        multiplier = 10_000L,
        divisor = maxValue,
        roundingMode = FinancialRoundingMode.HALF_UP,
      ).coerceIn(0L, 10_000L).toInt()
    } catch (_: ArithmeticException) {
      0
    }
  }
}

/**
 * Authoritative KPI summary for the selected reporting period (and for "Today" snapshot).
 * Strictly derived from finalized `OWNER_AUTHENTICATED` sales excluding drafts, failed writes,
 * and `DEBUG_PREVIEW` / `BLOCKED_DEBUG_PREVIEW` transactions.
 */
data class SalesPeriodSummary(
  val grossSalesMinor: Long = 0L,
  val transactionCount: Int = 0,
  val averageTransactionValueMinor: Long = 0L,
  val cashSalesMinor: Long = 0L,
  val pendingSyncCount: Int = 0,
  val syncedCount: Int = 0,
  val rejectedSyncCount: Int = 0,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  val hasMixedCurrencies: Boolean = false,
  val excludedOtherCurrencyCount: Int = 0,
) {
  val formattedGrossSales: String
    get() = MoneyFormatter.formatMinorUnits(grossSalesMinor, currencyConfig = currencyConfig)

  val formattedAverageTransactionValue: String
    get() = MoneyFormatter.formatMinorUnits(averageTransactionValueMinor, currencyConfig = currencyConfig)

  val formattedCashSales: String
    get() = MoneyFormatter.formatMinorUnits(cashSalesMinor, currencyConfig = currencyConfig)
}

/**
 * Single period bucket for Sales by Day / Week / Month reporting and lightweight bar charts.
 */
data class ReportPeriodBucket(
  val bucketKey: String,
  val label: String,
  val grossSalesMinor: Long,
  val cashSalesMinor: Long,
  val transactionCount: Int,
  val averageTransactionValueMinor: Long,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
) {
  val formattedGrossSales: String
    get() = MoneyFormatter.formatMinorUnits(grossSalesMinor, currencyConfig = currencyConfig)

  val formattedCashSales: String
    get() = MoneyFormatter.formatMinorUnits(cashSalesMinor, currencyConfig = currencyConfig)

  val formattedAverageValue: String
    get() = MoneyFormatter.formatMinorUnits(averageTransactionValueMinor, currencyConfig = currencyConfig)
}

data class SalesTrendReport(
  val granularity: TrendGranularity = TrendGranularity.DAY,
  val buckets: List<ReportPeriodBucket> = emptyList(),
  val isTruncated: Boolean = false,
  val scannedRowsLimit: Int = 0,
  val hasMixedCurrencies: Boolean = false,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
)

/**
 * Product performance entry aggregated strictly from immutable `sale_items` snapshots.
 * Zero dependency on the live `products` catalog table (deleted/renamed products stay accurate).
 */
data class ProductPerformanceItem(
  val productId: String,
  val productNameSnapshot: String,
  val productCodeSnapshot: String?,
  val categoryNameSnapshot: String,
  val quantitySold: Int,
  val grossSalesMinor: Long,
  val transactionCount: Int,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
) {
  val formattedGrossSales: String
    get() = MoneyFormatter.formatMinorUnits(grossSalesMinor, currencyConfig = currencyConfig)
}

data class ProductPerformancePage(
  val items: List<ProductPerformanceItem> = emptyList(),
  val hasMore: Boolean = false,
  val nextOffset: Int = 0,
)

/**
 * Cashier performance entry aggregated strictly from distinct finalized `sales` headers.
 */
data class CashierPerformanceItem(
  val cashierId: String,
  val cashierDisplayNameSnapshot: String,
  val transactionCount: Int,
  val grossSalesMinor: Long,
  val cashSalesMinor: Long,
  val averageTransactionValueMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
) {
  val formattedGrossSales: String
    get() = MoneyFormatter.formatMinorUnits(grossSalesMinor, currencyConfig = currencyConfig)

  val formattedCashSales: String
    get() = MoneyFormatter.formatMinorUnits(cashSalesMinor, currencyConfig = currencyConfig)

  val formattedAverageValue: String
    get() = MoneyFormatter.formatMinorUnits(averageTransactionValueMinor, currencyConfig = currencyConfig)
}

data class CashierPerformancePage(
  val items: List<CashierPerformanceItem> = emptyList(),
  val hasMore: Boolean = false,
  val nextOffset: Int = 0,
)

/**
 * Shift performance entry derived from `cashier_shifts` + scoped finalized `sales` window.
 * Preserves immutable `cashierDisplayNameSnapshot`; never invents opening floats or drawer variance.
 */
data class ShiftPerformanceItem(
  val shiftId: String,
  val localReference: String,
  val cashierId: String,
  val cashierDisplayNameSnapshot: String,
  val status: ShiftStatus,
  val startedAtEpochMs: Long,
  val endedAtEpochMs: Long?,
  val durationFormatted: String?,
  val transactionCount: Int,
  val grossSalesMinor: Long,
  val cashSalesMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
) {
  val formattedGrossSales: String
    get() = MoneyFormatter.formatMinorUnits(grossSalesMinor, currencyConfig = currencyConfig)

  val formattedCashSales: String
    get() = MoneyFormatter.formatMinorUnits(cashSalesMinor, currencyConfig = currencyConfig)
}

data class ShiftPerformancePage(
  val items: List<ShiftPerformanceItem> = emptyList(),
  val hasMore: Boolean = false,
  val nextOffset: Int = 0,
)

/**
 * Transaction row projected specifically for authoritative CSV/text export.
 * Contains zero credentials, PINs, tokens, or payment secrets.
 */
data class ReportExportTransactionRow(
  val localReference: String,
  val paymentReference: String?,
  val createdAtEpochMs: Long,
  val cashierId: String,
  val cashierDisplayName: String,
  val paymentMethodLabel: String,
  val itemCount: Int,
  val subtotalMinor: Long,
  val discountAmountMinor: Long,
  val grandTotalMinor: Long,
  val currencyConfig: CurrencyConfig,
  val saleStatus: String,
  val syncStatus: String,
)
