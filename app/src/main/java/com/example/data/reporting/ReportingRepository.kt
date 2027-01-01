package com.example.data.reporting

import com.example.data.local.ReportingDao
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialEngine
import com.example.domain.history.ResolvedDateRange
import com.example.domain.payment.PaymentMethod
import com.example.domain.reporting.CashierPerformanceItem
import com.example.domain.reporting.CashierPerformancePage
import com.example.domain.reporting.ProductPerformanceItem
import com.example.domain.reporting.ProductPerformancePage
import com.example.domain.reporting.ProductPerformanceSort
import com.example.domain.reporting.ReportDateBoundary
import com.example.domain.reporting.ReportExportTransactionRow
import com.example.domain.reporting.ReportPeriodBucket
import com.example.domain.reporting.ReportingMath
import com.example.domain.reporting.SalesPeriodSummary
import com.example.domain.reporting.SalesTrendReport
import com.example.domain.reporting.ShiftPerformanceItem
import com.example.domain.reporting.ShiftPerformancePage
import com.example.domain.reporting.TrendGranularity
import com.example.domain.staff.ShiftStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.TreeMap

/**
 * Centralized, read-only, business-isolated reporting repository for Batch 9.
 * All operations execute off the main thread on [Dispatchers.IO], enforce strict production
 * filtering (excluding drafts, failed writes, and debug preview rows), and use integer minor units.
 */
interface ReportingRepository {
  suspend fun getPeriodSummary(
    businessId: String,
    dateRange: ResolvedDateRange,
  ): SalesPeriodSummary

  suspend fun getSalesTrend(
    businessId: String,
    dateRange: ResolvedDateRange,
    granularity: TrendGranularity,
    timeZone: TimeZone = TimeZone.getDefault(),
    maxSourceRows: Int = DEFAULT_TREND_SCAN_LIMIT,
  ): SalesTrendReport

  suspend fun getProductPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    sort: ProductPerformanceSort = ProductPerformanceSort.BEST_SELLING,
    limit: Int = DEFAULT_PAGE_SIZE,
    offset: Int = 0,
  ): ProductPerformancePage

  suspend fun getCashierPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int = DEFAULT_PAGE_SIZE,
    offset: Int = 0,
  ): CashierPerformancePage

  suspend fun getShiftPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int = DEFAULT_PAGE_SIZE,
    offset: Int = 0,
  ): ShiftPerformancePage

  suspend fun getTransactionsForExport(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int = DEFAULT_EXPORT_LIMIT,
  ): Pair<List<ReportExportTransactionRow>, Boolean>

  companion object {
    const val DEFAULT_PAGE_SIZE = 20
    const val MAX_PAGE_SIZE = 100
    const val DEFAULT_TREND_SCAN_LIMIT = 2_000
    const val DEFAULT_EXPORT_LIMIT = 1_000
  }
}

class RoomReportingRepository(
  private val reportingDao: ReportingDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ReportingRepository {

  private data class CurrencyResolution(
    val primary: CurrencyConfig,
    val hasMixedCurrencies: Boolean,
    val excludedOtherCurrencyCount: Int,
  )

  private suspend fun resolveCurrency(
    businessId: String,
    dateRange: ResolvedDateRange,
  ): CurrencyResolution {
    val buckets = reportingDao.getCurrencyBuckets(
      businessId = businessId,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
    )
    if (buckets.isEmpty()) {
      return CurrencyResolution(
        primary = CurrencyConfig.ETB,
        hasMixedCurrencies = false,
        excludedOtherCurrencyCount = 0,
      )
    }
    val top = buckets.first()
    val otherCount = buckets.drop(1).sumOf { it.transactionCount }
    return CurrencyResolution(
      primary = CurrencyConfig(
        code = top.currencyCode.ifBlank { CurrencyConfig.ETB.code },
        fractionDigits = top.currencyFractionDigits.coerceIn(0, CurrencyConfig.MAX_FRACTION_DIGITS),
      ),
      hasMixedCurrencies = buckets.size > 1,
      excludedOtherCurrencyCount = otherCount,
    )
  }

  override suspend fun getPeriodSummary(
    businessId: String,
    dateRange: ResolvedDateRange,
  ): SalesPeriodSummary = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext SalesPeriodSummary()

    val currencyRes = resolveCurrency(cleanBiz, dateRange)
    val row = reportingDao.getPeriodSummary(
      businessId = cleanBiz,
      currencyCode = currencyRes.primary.code,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
    )
    SalesPeriodSummary(
      grossSalesMinor = row.grossSalesMinor,
      transactionCount = row.transactionCount,
      averageTransactionValueMinor = ReportingMath.averageTransactionValueMinor(
        totalGrossSalesMinor = row.grossSalesMinor,
        transactionCount = row.transactionCount,
      ),
      cashSalesMinor = row.cashSalesMinor,
      pendingSyncCount = row.pendingSyncCount,
      syncedCount = row.syncedCount,
      rejectedSyncCount = row.rejectedSyncCount,
      currencyConfig = currencyRes.primary,
      hasMixedCurrencies = currencyRes.hasMixedCurrencies,
      excludedOtherCurrencyCount = currencyRes.excludedOtherCurrencyCount,
    )
  }

  override suspend fun getSalesTrend(
    businessId: String,
    dateRange: ResolvedDateRange,
    granularity: TrendGranularity,
    timeZone: TimeZone,
    maxSourceRows: Int,
  ): SalesTrendReport = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext SalesTrendReport(granularity = granularity)

    val boundedScan = maxSourceRows.coerceIn(1, 5_000)
    val currencyRes = resolveCurrency(cleanBiz, dateRange)
    val rows = reportingDao.getTrendSourceRows(
      businessId = cleanBiz,
      currencyCode = currencyRes.primary.code,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      limit = boundedScan + 1,
    )
    val isTruncated = rows.size > boundedScan
    val visibleRows = if (isTruncated) rows.take(boundedScan) else rows

    data class Accumulator(
      val label: String,
      var grossMinor: Long = 0L,
      var cashMinor: Long = 0L,
      var txCount: Int = 0,
    )

    val grouped = TreeMap<String, Accumulator>()
    for (row in visibleRows) {
      val (key, label) = ReportDateBoundary.bucketKeyAndLabel(row.createdAtEpochMs, granularity, timeZone)
      val acc = grouped.getOrPut(key) { Accumulator(label = label) }
      acc.grossMinor = runCatching { FinancialEngine.safeAdd(acc.grossMinor, row.grandTotalMinor) }
        .getOrDefault(Long.MAX_VALUE)
      acc.cashMinor = runCatching { FinancialEngine.safeAdd(acc.cashMinor, row.cashSalesMinor) }
        .getOrDefault(Long.MAX_VALUE)
      acc.txCount += 1
    }

    val buckets = grouped.entries.map { (key, acc) ->
      ReportPeriodBucket(
        bucketKey = key,
        label = acc.label,
        grossSalesMinor = acc.grossMinor,
        cashSalesMinor = acc.cashMinor,
        transactionCount = acc.txCount,
        averageTransactionValueMinor = ReportingMath.averageTransactionValueMinor(acc.grossMinor, acc.txCount),
        currencyConfig = currencyRes.primary,
      )
    }

    SalesTrendReport(
      granularity = granularity,
      buckets = buckets,
      isTruncated = isTruncated,
      scannedRowsLimit = boundedScan,
      hasMixedCurrencies = currencyRes.hasMixedCurrencies,
      currencyConfig = currencyRes.primary,
    )
  }

  override suspend fun getProductPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    sort: ProductPerformanceSort,
    limit: Int,
    offset: Int,
  ): ProductPerformancePage = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext ProductPerformancePage()

    val boundedLimit = limit.coerceIn(1, ReportingRepository.MAX_PAGE_SIZE)
    val safeOffset = offset.coerceAtLeast(0)
    val currencyRes = resolveCurrency(cleanBiz, dateRange)
    val rows = reportingDao.getProductPerformancePage(
      businessId = cleanBiz,
      currencyCode = currencyRes.primary.code,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      sortBestSelling = sort == ProductPerformanceSort.BEST_SELLING,
      limit = boundedLimit + 1,
      offset = safeOffset,
    )
    val hasMore = rows.size > boundedLimit
    val visible = if (hasMore) rows.take(boundedLimit) else rows
    ProductPerformancePage(
      items = visible.map { row ->
        ProductPerformanceItem(
          productId = row.productId,
          productNameSnapshot = row.productNameSnapshot,
          productCodeSnapshot = row.productCodeSnapshot,
          categoryNameSnapshot = row.categoryNameSnapshot,
          quantitySold = row.quantitySold,
          grossSalesMinor = row.grossSalesMinor,
          transactionCount = row.transactionCount,
          currencyConfig = currencyRes.primary,
        )
      },
      hasMore = hasMore,
      nextOffset = safeOffset + visible.size,
    )
  }

  override suspend fun getCashierPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int,
    offset: Int,
  ): CashierPerformancePage = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext CashierPerformancePage()

    val boundedLimit = limit.coerceIn(1, ReportingRepository.MAX_PAGE_SIZE)
    val safeOffset = offset.coerceAtLeast(0)
    val currencyRes = resolveCurrency(cleanBiz, dateRange)
    val rows = reportingDao.getCashierPerformancePage(
      businessId = cleanBiz,
      currencyCode = currencyRes.primary.code,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      limit = boundedLimit + 1,
      offset = safeOffset,
    )
    val hasMore = rows.size > boundedLimit
    val visible = if (hasMore) rows.take(boundedLimit) else rows
    CashierPerformancePage(
      items = visible.map { row ->
        CashierPerformanceItem(
          cashierId = row.cashierId,
          cashierDisplayNameSnapshot = row.cashierDisplayNameSnapshot,
          transactionCount = row.transactionCount,
          grossSalesMinor = row.grossSalesMinor,
          cashSalesMinor = row.cashSalesMinor,
          averageTransactionValueMinor = ReportingMath.averageTransactionValueMinor(
            row.grossSalesMinor,
            row.transactionCount,
          ),
          pendingSyncCount = row.pendingSyncCount,
          syncedCount = row.syncedCount,
          currencyConfig = currencyRes.primary,
        )
      },
      hasMore = hasMore,
      nextOffset = safeOffset + visible.size,
    )
  }

  override suspend fun getShiftPerformance(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int,
    offset: Int,
  ): ShiftPerformancePage = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext ShiftPerformancePage()

    val boundedLimit = limit.coerceIn(1, ReportingRepository.MAX_PAGE_SIZE)
    val safeOffset = offset.coerceAtLeast(0)
    val currencyRes = resolveCurrency(cleanBiz, dateRange)
    val rows = if (safeOffset == 0) {
      reportingDao.getShiftPerformanceKeysetPage(
        businessId = cleanBiz,
        currencyCode = currencyRes.primary.code,
        startEpochMs = dateRange.startEpochMsInclusive,
        endEpochMsExclusive = dateRange.endEpochMsExclusive,
        beforeStartedAtEpochMs = null,
        beforeShiftId = "",
        limit = boundedLimit + 1,
      )
    } else {
      reportingDao.getShiftPerformancePage(
        businessId = cleanBiz,
        currencyCode = currencyRes.primary.code,
        startEpochMs = dateRange.startEpochMsInclusive,
        endEpochMsExclusive = dateRange.endEpochMsExclusive,
        limit = boundedLimit + 1,
        offset = safeOffset,
      )
    }
    val hasMore = rows.size > boundedLimit
    val visible = if (hasMore) rows.take(boundedLimit) else rows
    ShiftPerformancePage(
      items = visible.mapNotNull { row ->
        val status = ShiftStatus.entries.firstOrNull { it.name == row.status } ?: return@mapNotNull null
        ShiftPerformanceItem(
          shiftId = row.shiftId,
          localReference = row.localReference,
          cashierId = row.cashierId,
          cashierDisplayNameSnapshot = row.cashierDisplayNameSnapshot,
          status = status,
          startedAtEpochMs = row.startedAtEpochMs,
          endedAtEpochMs = row.endedAtEpochMs,
          durationFormatted = ReportingMath.formatShiftDuration(row.startedAtEpochMs, row.endedAtEpochMs),
          transactionCount = row.transactionCount,
          grossSalesMinor = row.grossSalesMinor,
          cashSalesMinor = row.cashSalesMinor,
          pendingSyncCount = row.pendingSyncCount,
          syncedCount = row.syncedCount,
          currencyConfig = currencyRes.primary,
        )
      },
      hasMore = hasMore,
      nextOffset = safeOffset + visible.size,
    )
  }

  override suspend fun getTransactionsForExport(
    businessId: String,
    dateRange: ResolvedDateRange,
    limit: Int,
  ): Pair<List<ReportExportTransactionRow>, Boolean> = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext emptyList<ReportExportTransactionRow>() to false

    val boundedLimit = limit.coerceIn(1, 5_000)
    val rows = reportingDao.getTransactionsForExport(
      businessId = cleanBiz,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      limit = boundedLimit + 1,
    )
    val isTruncated = rows.size > boundedLimit
    val visible = if (isTruncated) rows.take(boundedLimit) else rows
    val mapped = visible.map { r ->
      val methodLabel = r.paymentMethod?.let { code ->
        if (code == "MIXED") {
          "Mixed"
        } else {
          PaymentMethod.fromCodeOrNull(code)?.displayLabel ?: "Unknown"
        }
      } ?: "Unknown"
      ReportExportTransactionRow(
        localReference = r.localReference,
        paymentReference = r.paymentReference,
        createdAtEpochMs = r.createdAtEpochMs,
        cashierId = r.cashierId,
        cashierDisplayName = r.cashierDisplayName,
        paymentMethodLabel = methodLabel,
        itemCount = r.itemCount,
        subtotalMinor = r.subtotalMinor,
        discountAmountMinor = r.discountAmountMinor,
        grandTotalMinor = r.grandTotalMinor,
        currencyConfig = CurrencyConfig(
          code = r.currencyCode.ifBlank { CurrencyConfig.ETB.code },
          fractionDigits = r.currencyFractionDigits.coerceIn(0, CurrencyConfig.MAX_FRACTION_DIGITS),
        ),
        saleStatus = r.saleStatus,
        syncStatus = r.syncStatus,
      )
    }
    mapped to isTruncated
  }
}
