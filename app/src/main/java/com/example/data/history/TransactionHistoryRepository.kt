package com.example.data.history

import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.SaleDao
import com.example.data.local.TransactionHistoryRow
import com.example.data.local.TransactionSummaryRow
import com.example.domain.auth.SessionSource
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxMode
import com.example.domain.history.CurrencySummaryBucket
import com.example.domain.history.OutboxRecordInfo
import com.example.domain.history.ResolvedDateRange
import com.example.domain.history.SqlSearchEscaper
import com.example.domain.history.TransactionDetailRecord
import com.example.domain.history.TransactionHistoryCursor
import com.example.domain.history.TransactionHistoryItem
import com.example.domain.history.TransactionHistoryPage
import com.example.domain.history.TransactionHistorySummary
import com.example.domain.payment.FinalizedPayment
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.FinalizedSaleItem
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.PaymentStatus
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.receipt.ReceiptDocument
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Business-isolated, offline-first repository for Batch 6 Transaction History,
 * Details, Summary aggregates, and immutable Receipt snapshots.
 *
 * Strictly read-only: never mutates finalized sales, never joins live catalog records,
 * and never triggers Owner synchronization.
 */
interface TransactionHistoryRepository {
  fun observeHistory(
    businessId: String,
    query: String = "",
    dateRange: ResolvedDateRange = ResolvedDateRange(null, null),
    paymentMethod: PaymentMethod? = null,
    includeDebugPreview: Boolean = false,
    limit: Int = DEFAULT_PAGE_SIZE,
  ): Flow<TransactionHistoryPage>

  suspend fun getHistoryPage(
    businessId: String,
    query: String = "",
    dateRange: ResolvedDateRange = ResolvedDateRange(null, null),
    paymentMethod: PaymentMethod? = null,
    includeDebugPreview: Boolean = false,
    limit: Int = DEFAULT_PAGE_SIZE,
    offset: Int = 0,
  ): TransactionHistoryPage

  suspend fun getHistoryKeysetPage(
    businessId: String,
    query: String = "",
    dateRange: ResolvedDateRange = ResolvedDateRange(null, null),
    paymentMethod: PaymentMethod? = null,
    includeDebugPreview: Boolean = false,
    cursor: TransactionHistoryCursor? = null,
    limit: Int = DEFAULT_PAGE_SIZE,
  ): TransactionHistoryPage = getHistoryPage(
    businessId = businessId,
    query = query,
    dateRange = dateRange,
    paymentMethod = paymentMethod,
    includeDebugPreview = includeDebugPreview,
    limit = limit,
    offset = 0,
  )

  fun observeSummary(
    businessId: String,
    query: String = "",
    dateRange: ResolvedDateRange = ResolvedDateRange(null, null),
    paymentMethod: PaymentMethod? = null,
    includeDebugPreview: Boolean = false,
  ): Flow<TransactionHistorySummary>

  suspend fun getTransactionDetail(
    businessId: String,
    saleId: String,
    includeDebugPreview: Boolean = false,
  ): TransactionDetailRecord?

  suspend fun getTransactionDetailByReference(
    businessId: String,
    localReference: String,
    includeDebugPreview: Boolean = false,
  ): TransactionDetailRecord?

  suspend fun getReceiptForTransaction(
    businessId: String,
    saleId: String,
    includeDebugPreview: Boolean = false,
  ): ReceiptDocument?

  companion object {
    const val DEFAULT_PAGE_SIZE = 30
    const val MAX_PAGE_LIMIT = 500
  }
}

class RoomTransactionHistoryRepository(
  private val saleDao: SaleDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TransactionHistoryRepository {

  override fun observeHistory(
    businessId: String,
    query: String,
    dateRange: ResolvedDateRange,
    paymentMethod: PaymentMethod?,
    includeDebugPreview: Boolean,
    limit: Int,
  ): Flow<TransactionHistoryPage> {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) {
      return flowOf(TransactionHistoryPage(emptyList(), hasMore = false, nextOffset = 0))
    }
    val boundedLimit = limit.coerceIn(1, TransactionHistoryRepository.MAX_PAGE_LIMIT)
    // Fetch one extra sentinel row to detect whether more history exists without an extra COUNT query.
    val fetchLimit = (boundedLimit + 1).coerceAtMost(TransactionHistoryRepository.MAX_PAGE_LIMIT + 1)
    val escapedQuery = SqlSearchEscaper.sanitizeAndEscapeLike(query)

    return saleDao.observeTransactionHistory(
      businessId = cleanBiz,
      escapedQuery = escapedQuery,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      paymentMethod = paymentMethod?.code,
      includeDebugPreview = includeDebugPreview,
      limit = fetchLimit,
      offset = 0,
    )
      .map { rows ->
        val hasMore = rows.size > boundedLimit
        val visibleRows = if (hasMore) rows.take(boundedLimit) else rows
        val items = visibleRows.mapNotNull { it.toDomainOrNull() }
        val last = items.lastOrNull()
        TransactionHistoryPage(
          items = items,
          hasMore = hasMore,
          nextOffset = visibleRows.size,
          nextCursor = if (hasMore && last != null) {
            TransactionHistoryCursor(last.createdAtEpochMs, last.saleId)
          } else {
            null
          },
        )
      }
      .flowOn(ioDispatcher)
  }

  override suspend fun getHistoryPage(
    businessId: String,
    query: String,
    dateRange: ResolvedDateRange,
    paymentMethod: PaymentMethod?,
    includeDebugPreview: Boolean,
    limit: Int,
    offset: Int,
  ): TransactionHistoryPage = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) {
      return@withContext TransactionHistoryPage(emptyList(), hasMore = false, nextOffset = 0)
    }
    val boundedLimit = limit.coerceIn(1, TransactionHistoryRepository.MAX_PAGE_LIMIT)
    val safeOffset = offset.coerceAtLeast(0)
    val escapedQuery = SqlSearchEscaper.sanitizeAndEscapeLike(query)
    val rows = saleDao.getTransactionHistoryPage(
      businessId = cleanBiz,
      escapedQuery = escapedQuery,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      paymentMethod = paymentMethod?.code,
      includeDebugPreview = includeDebugPreview,
      limit = boundedLimit + 1,
      offset = safeOffset,
    )
    val hasMore = rows.size > boundedLimit
    val visibleRows = if (hasMore) rows.take(boundedLimit) else rows
    val items = visibleRows.mapNotNull { it.toDomainOrNull() }
    val last = items.lastOrNull()
    TransactionHistoryPage(
      items = items,
      hasMore = hasMore,
      nextOffset = safeOffset + visibleRows.size,
      nextCursor = if (hasMore && last != null) {
        TransactionHistoryCursor(last.createdAtEpochMs, last.saleId)
      } else {
        null
      },
    )
  }

  override suspend fun getHistoryKeysetPage(
    businessId: String,
    query: String,
    dateRange: ResolvedDateRange,
    paymentMethod: PaymentMethod?,
    includeDebugPreview: Boolean,
    cursor: TransactionHistoryCursor?,
    limit: Int,
  ): TransactionHistoryPage = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) {
      return@withContext TransactionHistoryPage(emptyList(), hasMore = false, nextOffset = 0, nextCursor = null)
    }
    val boundedLimit = limit.coerceIn(1, TransactionHistoryRepository.MAX_PAGE_LIMIT)
    val escapedQuery = SqlSearchEscaper.sanitizeAndEscapeLike(query)
    val rows = saleDao.getTransactionHistoryKeysetPage(
      businessId = cleanBiz,
      escapedQuery = escapedQuery,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      paymentMethod = paymentMethod?.code,
      includeDebugPreview = includeDebugPreview,
      beforeCreatedAtEpochMs = cursor?.createdAtEpochMs,
      beforeSaleId = cursor?.saleId.orEmpty(),
      limit = boundedLimit + 1,
    )
    val hasMore = rows.size > boundedLimit
    val visibleRows = if (hasMore) rows.take(boundedLimit) else rows
    val items = visibleRows.mapNotNull { it.toDomainOrNull() }
    val last = items.lastOrNull()
    TransactionHistoryPage(
      items = items,
      hasMore = hasMore,
      nextOffset = items.size,
      nextCursor = if (hasMore && last != null) {
        TransactionHistoryCursor(last.createdAtEpochMs, last.saleId)
      } else {
        null
      },
    )
  }

  override fun observeSummary(
    businessId: String,
    query: String,
    dateRange: ResolvedDateRange,
    paymentMethod: PaymentMethod?,
    includeDebugPreview: Boolean,
  ): Flow<TransactionHistorySummary> {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return flowOf(TransactionHistorySummary())
    val escapedQuery = SqlSearchEscaper.sanitizeAndEscapeLike(query)

    val summaryFlow = saleDao.observeTransactionSummary(
      businessId = cleanBiz,
      escapedQuery = escapedQuery,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      paymentMethod = paymentMethod?.code,
      includeDebugPreview = includeDebugPreview,
    )
    val currencyFlow = saleDao.observeTransactionCurrencyBuckets(
      businessId = cleanBiz,
      escapedQuery = escapedQuery,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      paymentMethod = paymentMethod?.code,
      includeDebugPreview = includeDebugPreview,
    )
    return combine(summaryFlow, currencyFlow) { row, bucketRows ->
      val buckets = bucketRows.map { bucket ->
        CurrencySummaryBucket(
          currencyConfig = CurrencyConfig(
            code = bucket.currencyCode,
            fractionDigits = bucket.currencyFractionDigits,
          ),
          transactionCount = bucket.transactionCount,
          totalSalesMinor = bucket.totalSalesMinor,
          cashSalesMinor = bucket.cashSalesMinor,
        )
      }
      val hasMixed = buckets.size > 1
      val primaryBucket = buckets.firstOrNull()
      row.toDomain(
        currencyConfig = primaryBucket?.currencyConfig ?: CurrencyConfig.ETB,
        hasMixedCurrencies = hasMixed,
        currencyBuckets = buckets,
        overrideTotalMinor = if (hasMixed) primaryBucket?.totalSalesMinor else null,
        overrideCashMinor = if (hasMixed) primaryBucket?.cashSalesMinor else null,
      )
    }.flowOn(ioDispatcher)
  }

  override suspend fun getTransactionDetail(
    businessId: String,
    saleId: String,
    includeDebugPreview: Boolean,
  ): TransactionDetailRecord? = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val cleanSaleId = saleId.trim()
    if (cleanBiz.isEmpty() || cleanSaleId.isEmpty()) return@withContext null

    val sale = saleDao.getSaleById(cleanBiz, cleanSaleId) ?: return@withContext null
    loadDetailIfAllowed(sale, cleanBiz, includeDebugPreview)
  }

  override suspend fun getTransactionDetailByReference(
    businessId: String,
    localReference: String,
    includeDebugPreview: Boolean,
  ): TransactionDetailRecord? = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val cleanRef = localReference.trim()
    if (cleanBiz.isEmpty() || cleanRef.isEmpty()) return@withContext null

    val sale = saleDao.getSaleByReference(cleanBiz, cleanRef) ?: return@withContext null
    loadDetailIfAllowed(sale, cleanBiz, includeDebugPreview)
  }

  override suspend fun getReceiptForTransaction(
    businessId: String,
    saleId: String,
    includeDebugPreview: Boolean,
  ): ReceiptDocument? = getTransactionDetail(
    businessId = businessId,
    saleId = saleId,
    includeDebugPreview = includeDebugPreview,
  )?.let { ReceiptDocument.fromFinalizedSale(it.sale) }

  private suspend fun loadDetailIfAllowed(
    sale: LocalSaleEntity,
    cleanBiz: String,
    includeDebugPreview: Boolean,
  ): TransactionDetailRecord? {
    val saleStatus = SaleStatus.entries.firstOrNull { it.name == sale.saleStatus } ?: return null
    if (saleStatus !in FINALIZED_SALE_STATUSES) return null

    val syncStatus = SyncOutboxStatus.entries.firstOrNull { it.name == sale.syncStatus } ?: return null
    if (!includeDebugPreview && syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW) return null

    val items = saleDao.getSaleItems(cleanBiz, sale.saleId)
    val payment = saleDao.getPaymentsForSale(cleanBiz, sale.saleId).firstOrNull() ?: return null
    val outbox = saleDao.getOutboxEntryForSale(cleanBiz, sale.saleId)

    val domainSale = toFinalizedSale(sale, items, payment) ?: return null
    val outboxInfo = outbox?.let { entry ->
      val outboxStatus = SyncOutboxStatus.entries.firstOrNull { it.name == entry.status }
        ?: return@let null
      OutboxRecordInfo(
        status = outboxStatus,
        attemptCount = entry.attemptCount,
        updatedAtEpochMs = entry.updatedAtEpochMs,
      )
    }
    return TransactionDetailRecord(
      sale = domainSale,
      outboxInfo = outboxInfo,
    )
  }

  private fun TransactionHistoryRow.toDomainOrNull(): TransactionHistoryItem? {
    val parsedSaleStatus = SaleStatus.entries.firstOrNull { it.name == saleStatus } ?: return null
    val parsedSyncStatus = SyncOutboxStatus.entries.firstOrNull { it.name == syncStatus } ?: return null
    return TransactionHistoryItem(
      saleId = saleId,
      localReference = localReference,
      paymentReference = paymentReference,
      businessId = businessId,
      cashierId = cashierId,
      cashierDisplayName = cashierDisplayName,
      createdAtEpochMs = createdAtEpochMs,
      currencyConfig = CurrencyConfig(
        code = currencyCode,
        fractionDigits = currencyFractionDigits,
      ),
      grandTotalMinor = grandTotalMinor,
      paymentMethod = PaymentMethod.fromCodeOrNull(paymentMethod),
      itemCount = itemCount,
      saleStatus = parsedSaleStatus,
      syncStatus = parsedSyncStatus,
      isProvisionalReference = isProvisionalReference,
    )
  }

  private fun TransactionSummaryRow.toDomain(
    currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
    hasMixedCurrencies: Boolean = false,
    currencyBuckets: List<CurrencySummaryBucket> = emptyList(),
    overrideTotalMinor: Long? = null,
    overrideCashMinor: Long? = null,
  ): TransactionHistorySummary = TransactionHistorySummary(
    transactionCount = transactionCount,
    totalSalesMinor = overrideTotalMinor ?: totalSalesMinor,
    cashSalesMinor = overrideCashMinor ?: cashSalesMinor,
    pendingSyncCount = pendingSyncCount,
    syncedCount = syncedCount,
    debugPreviewCount = debugPreviewCount,
    currencyConfig = currencyConfig,
    hasMixedCurrencies = hasMixedCurrencies,
    currencyBuckets = currencyBuckets,
  )

  private fun toFinalizedSale(
    sale: LocalSaleEntity,
    items: List<LocalSaleItemEntity>,
    payment: LocalPaymentEntity,
  ): FinalizedSale? {
    val paymentMethod = PaymentMethod.fromCodeOrNull(payment.method) ?: return null
    val sessionSource = SessionSource.entries.firstOrNull { it.name == sale.sessionSource } ?: return null
    val taxMode = sale.taxMode?.let { raw ->
      TaxMode.entries.firstOrNull { it.name == raw } ?: return null
    }
    val roundingMode = FinancialRoundingMode.entries.firstOrNull { it.name == sale.roundingMode } ?: return null
    val saleStatus = SaleStatus.entries.firstOrNull { it.name == sale.saleStatus } ?: return null
    val syncStatus = SyncOutboxStatus.entries.firstOrNull { it.name == sale.syncStatus } ?: return null
    val paymentStatus = PaymentStatus.entries.firstOrNull { it.name == payment.paymentStatus } ?: return null
    return FinalizedSale(
      saleId = sale.saleId,
      idempotencyKey = sale.idempotencyKey,
      localReference = sale.localReference,
      businessId = sale.businessId,
      cashierId = sale.cashierId,
      cashierDisplayName = sale.cashierDisplayName,
      sessionSource = sessionSource,
      createdAtEpochMs = sale.createdAtEpochMs,
      currencyConfig = CurrencyConfig(
        code = sale.currencyCode,
        fractionDigits = sale.currencyFractionDigits,
      ),
      subtotalMinor = sale.subtotalMinor,
      discountAmountMinor = sale.discountAmountMinor,
      discountLabel = sale.discountLabel,
      taxableBaseMinor = sale.taxableBaseMinor,
      taxAmountMinor = sale.taxAmountMinor,
      taxMode = taxMode,
      taxRateBasisPoints = sale.taxRateBasisPoints,
      taxLabel = sale.taxLabel,
      grandTotalMinor = sale.grandTotalMinor,
      roundingMode = roundingMode,
      saleStatus = saleStatus,
      syncStatus = syncStatus,
      isProvisionalReference = sale.isProvisionalReference,
      receiptCreatedAtEpochMs = sale.receiptCreatedAtEpochMs,
      items = items.map { item ->
        FinalizedSaleItem(
          saleItemId = item.saleItemId,
          saleId = item.saleId,
          businessId = item.businessId,
          productId = item.productId,
          productNameSnapshot = item.productNameSnapshot,
          productCodeSnapshot = item.productCodeSnapshot,
          categoryNameSnapshot = item.categoryNameSnapshot,
          configurationSummary = item.configurationSummary,
          encodedSelectedOptions = item.encodedSelectedOptions,
          quantity = item.quantity,
          unitPriceSnapshotMinor = item.unitPriceSnapshotMinor,
          lineSubtotalMinor = item.lineSubtotalMinor,
          discountAllocationMinor = item.discountAllocationMinor,
          taxAllocationMinor = item.taxAllocationMinor,
          finalLineTotalMinor = item.finalLineTotalMinor,
          isTaxable = item.isTaxable,
        )
      },
      payment = FinalizedPayment(
        paymentId = payment.paymentId,
        saleId = payment.saleId,
        businessId = payment.businessId,
        method = paymentMethod,
        amountDueMinor = payment.amountDueMinor,
        amountReceivedMinor = payment.amountReceivedMinor,
        changeDueMinor = payment.changeDueMinor,
        currencyCode = payment.currencyCode,
        paymentStatus = paymentStatus,
        localPaymentReference = payment.localPaymentReference,
        providerReference = payment.providerReference,
        createdAtEpochMs = payment.createdAtEpochMs,
      ),
    )
  }

  private companion object {
    val FINALIZED_SALE_STATUSES = setOf(
      SaleStatus.COMPLETED_LOCAL,
      SaleStatus.PENDING_OWNER_SYNC,
      SaleStatus.ACCEPTED_BY_OWNER,
      SaleStatus.REJECTED_BY_OWNER,
    )
  }
}
