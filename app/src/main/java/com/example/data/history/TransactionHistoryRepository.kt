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
import com.example.domain.history.OutboxRecordInfo
import com.example.domain.history.ResolvedDateRange
import com.example.domain.history.SqlSearchEscaper
import com.example.domain.history.TransactionDetailRecord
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
        TransactionHistoryPage(
          items = visibleRows.map { it.toDomain() },
          hasMore = hasMore,
          nextOffset = visibleRows.size,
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
    TransactionHistoryPage(
      items = visibleRows.map { it.toDomain() },
      hasMore = hasMore,
      nextOffset = safeOffset + visibleRows.size,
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

    return saleDao.observeTransactionSummary(
      businessId = cleanBiz,
      escapedQuery = escapedQuery,
      startEpochMs = dateRange.startEpochMsInclusive,
      endEpochMsExclusive = dateRange.endEpochMsExclusive,
      paymentMethod = paymentMethod?.code,
      includeDebugPreview = includeDebugPreview,
    )
      .map { it.toDomain() }
      .flowOn(ioDispatcher)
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
    val saleStatus = runCatching { SaleStatus.valueOf(sale.saleStatus) }
      .getOrDefault(SaleStatus.FAILED_LOCAL_PERSISTENCE)
    if (saleStatus !in FINALIZED_SALE_STATUSES) return null

    val syncStatus = runCatching { SyncOutboxStatus.valueOf(sale.syncStatus) }
      .getOrDefault(SyncOutboxStatus.PENDING)
    if (!includeDebugPreview && syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW) return null

    val items = saleDao.getSaleItems(cleanBiz, sale.saleId)
    val payment = saleDao.getPaymentsForSale(cleanBiz, sale.saleId).firstOrNull() ?: return null
    val outbox = saleDao.getOutboxEntryForSale(cleanBiz, sale.saleId)

    val domainSale = toFinalizedSale(sale, items, payment)
    val outboxInfo = outbox?.let {
      OutboxRecordInfo(
        status = runCatching { SyncOutboxStatus.valueOf(it.status) }.getOrDefault(SyncOutboxStatus.PENDING),
        attemptCount = it.attemptCount,
        updatedAtEpochMs = it.updatedAtEpochMs,
      )
    }
    return TransactionDetailRecord(
      sale = domainSale,
      outboxInfo = outboxInfo,
    )
  }

  private fun TransactionHistoryRow.toDomain(): TransactionHistoryItem = TransactionHistoryItem(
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
    paymentMethod = paymentMethod?.let { code -> PaymentMethod.entries.firstOrNull { it.code == code } },
    itemCount = itemCount,
    saleStatus = runCatching { SaleStatus.valueOf(saleStatus) }.getOrDefault(SaleStatus.COMPLETED_LOCAL),
    syncStatus = runCatching { SyncOutboxStatus.valueOf(syncStatus) }.getOrDefault(SyncOutboxStatus.PENDING),
    isProvisionalReference = isProvisionalReference,
  )

  private fun TransactionSummaryRow.toDomain(): TransactionHistorySummary = TransactionHistorySummary(
    transactionCount = transactionCount,
    totalSalesMinor = totalSalesMinor,
    cashSalesMinor = cashSalesMinor,
    pendingSyncCount = pendingSyncCount,
    syncedCount = syncedCount,
    debugPreviewCount = debugPreviewCount,
    currencyConfig = CurrencyConfig.ETB,
  )

  private fun toFinalizedSale(
    sale: LocalSaleEntity,
    items: List<LocalSaleItemEntity>,
    payment: LocalPaymentEntity,
  ): FinalizedSale = FinalizedSale(
    saleId = sale.saleId,
    idempotencyKey = sale.idempotencyKey,
    localReference = sale.localReference,
    businessId = sale.businessId,
    cashierId = sale.cashierId,
    cashierDisplayName = sale.cashierDisplayName,
    sessionSource = runCatching { SessionSource.valueOf(sale.sessionSource) }
      .getOrDefault(SessionSource.OWNER_AUTHENTICATED),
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
    taxMode = sale.taxMode?.let { runCatching { TaxMode.valueOf(it) }.getOrNull() },
    taxRateBasisPoints = sale.taxRateBasisPoints,
    taxLabel = sale.taxLabel,
    grandTotalMinor = sale.grandTotalMinor,
    roundingMode = runCatching { FinancialRoundingMode.valueOf(sale.roundingMode) }
      .getOrDefault(FinancialRoundingMode.HALF_UP),
    saleStatus = runCatching { SaleStatus.valueOf(sale.saleStatus) }
      .getOrDefault(SaleStatus.COMPLETED_LOCAL),
    syncStatus = runCatching { SyncOutboxStatus.valueOf(sale.syncStatus) }
      .getOrDefault(SyncOutboxStatus.PENDING),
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
      method = runCatching { PaymentMethod.entries.firstOrNull { it.code == payment.method } }
        .getOrNull() ?: PaymentMethod.CASH,
      amountDueMinor = payment.amountDueMinor,
      amountReceivedMinor = payment.amountReceivedMinor,
      changeDueMinor = payment.changeDueMinor,
      currencyCode = payment.currencyCode,
      paymentStatus = runCatching { PaymentStatus.valueOf(payment.paymentStatus) }
        .getOrDefault(PaymentStatus.COMPLETED_LOCAL),
      localPaymentReference = payment.localPaymentReference,
      providerReference = payment.providerReference,
      createdAtEpochMs = payment.createdAtEpochMs,
    ),
  )

  private companion object {
    val FINALIZED_SALE_STATUSES = setOf(
      SaleStatus.COMPLETED_LOCAL,
      SaleStatus.PENDING_OWNER_SYNC,
      SaleStatus.ACCEPTED_BY_OWNER,
      SaleStatus.REJECTED_BY_OWNER,
    )
  }
}
