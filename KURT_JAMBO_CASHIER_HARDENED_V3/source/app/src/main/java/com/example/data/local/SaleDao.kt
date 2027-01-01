package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Lightweight SQLite projection for Transaction History rows.
 * Uses grouped subqueries so a sale can never be duplicated even if child rows multiply.
 */
data class TransactionHistoryRow(
  val saleId: String,
  val localReference: String,
  val paymentReference: String?,
  val businessId: String,
  val cashierId: String,
  val cashierDisplayName: String,
  val createdAtEpochMs: Long,
  val currencyCode: String,
  val currencyFractionDigits: Int,
  val grandTotalMinor: Long,
  val paymentMethod: String?,
  val itemCount: Int,
  val saleStatus: String,
  val syncStatus: String,
  val isProvisionalReference: Boolean,
)

/**
 * Aggregate projection over distinct finalized sales only (zero double-counting).
 */
data class TransactionSummaryRow(
  val transactionCount: Int,
  val totalSalesMinor: Long,
  val cashSalesMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
  val debugPreviewCount: Int,
)

/**
 * Lightweight SQLite aggregate over `sync_outbox` for the Sync tab (strictly business-scoped).
 */
data class OutboxCountsRow(
  val pendingCount: Int,
  val inProgressCount: Int,
  val syncedCount: Int,
  val failedCount: Int,
  val blockedDebugCount: Int,
)

/**
 * Per-currency daily sales aggregate so mixed currencies are never summed into one total.
 */
data class CurrencyDailySalesRow(
  val currencyCode: String,
  val currencyFractionDigits: Int,
  val totalAmountMinor: Long,
  val transactionCount: Int,
)

/**
 * Per-currency transaction summary bucket for honest multi-currency reporting.
 */
data class CurrencyTransactionSummaryRow(
  val currencyCode: String,
  val currencyFractionDigits: Int,
  val transactionCount: Int,
  val totalSalesMinor: Long,
  val cashSalesMinor: Long,
)

/**
 * Atomic, business-isolated Room DAO for Batch 5 sale finalization, payments, receipts,
 * sync outbox, and Batch 6 transaction history / reporting queries.
 * All queries are parameterized and strictly scoped by `businessId`.
 */
@Dao
interface SaleDao {

  @Query(
    """
    SELECT * FROM sales
    WHERE idempotencyKey = :idempotencyKey
    LIMIT 1
    """,
  )
  suspend fun findSaleByIdempotencyKey(idempotencyKey: String): LocalSaleEntity?

  @Query(
    """
    SELECT * FROM sales
    WHERE businessId = :businessId AND saleId = :saleId
    LIMIT 1
    """,
  )
  suspend fun getSaleById(businessId: String, saleId: String): LocalSaleEntity?

  @Query(
    """
    SELECT * FROM sales
    WHERE businessId = :businessId AND localReference = :localReference
    LIMIT 1
    """,
  )
  suspend fun getSaleByReference(businessId: String, localReference: String): LocalSaleEntity?

  @Query(
    """
    SELECT * FROM sale_items
    WHERE businessId = :businessId AND saleId = :saleId
    ORDER BY saleItemId ASC
    """,
  )
  suspend fun getSaleItems(businessId: String, saleId: String): List<LocalSaleItemEntity>

  @Query(
    """
    SELECT * FROM payments
    WHERE businessId = :businessId AND saleId = :saleId
    ORDER BY createdAtEpochMs ASC
    LIMIT 10
    """,
  )
  suspend fun getPaymentsForSale(businessId: String, saleId: String): List<LocalPaymentEntity>

  @Query(
    """
    SELECT * FROM sync_outbox
    WHERE businessId = :businessId AND entityId = :saleId
    LIMIT 1
    """,
  )
  suspend fun getOutboxEntryForSale(businessId: String, saleId: String): LocalSyncOutboxEntity?

  @Query(
    """
    SELECT * FROM sales
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentSales(businessId: String, limit: Int = 50): List<LocalSaleEntity>

  @Query(
    """
    SELECT COUNT(*) FROM sync_outbox
    WHERE businessId = :businessId AND status = 'PENDING'
    """,
  )
  suspend fun countPendingOutbox(businessId: String): Int

  /**
   * Bounded reactive query for Transaction History rows.
   * - Enforces strict business isolation (`businessId = :businessId`).
   * - Excludes draft, awaiting-tender, finalizing, and failed-local-persistence records.
   * - Isolates debug preview sales (`BLOCKED_DEBUG_PREVIEW`) unless explicitly requested.
   * - Groups payments and sale_items per saleId to mathematically prevent duplicate rows.
   * - Escapes SQLite LIKE wildcards using `\`.
   */
  @Query(
    """
    SELECT
      s.saleId AS saleId,
      s.localReference AS localReference,
      (SELECT MIN(pr.localPaymentReference) FROM payments pr WHERE pr.businessId = s.businessId AND pr.saleId = s.saleId) AS paymentReference,
      s.businessId AS businessId,
      s.cashierId AS cashierId,
      s.cashierDisplayName AS cashierDisplayName,
      s.createdAtEpochMs AS createdAtEpochMs,
      s.currencyCode AS currencyCode,
      s.currencyFractionDigits AS currencyFractionDigits,
      s.grandTotalMinor AS grandTotalMinor,
      (
        SELECT CASE
          WHEN COUNT(DISTINCT pf.method) = 1 THEN MIN(pf.method)
          WHEN COUNT(DISTINCT pf.method) > 1 THEN 'MIXED'
          ELSE NULL
        END
        FROM payments pf WHERE pf.businessId = s.businessId AND pf.saleId = s.saleId
      ) AS paymentMethod,
      COALESCE(
        (SELECT SUM(si.quantity) FROM sale_items si WHERE si.businessId = s.businessId AND si.saleId = s.saleId),
        0
      ) AS itemCount,
      s.saleStatus AS saleStatus,
      s.syncStatus AS syncStatus,
      s.isProvisionalReference AS isProvisionalReference
    FROM sales s
    WHERE s.businessId = :businessId
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      AND (
        :paymentMethod IS NULL
        OR EXISTS (
          SELECT 1 FROM payments pf
          WHERE pf.businessId = :businessId
            AND pf.saleId = s.saleId
            AND pf.method = :paymentMethod
        )
      )
      AND (
        :escapedQuery = ''
        OR s.localReferenceLower LIKE LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.localReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR EXISTS (
          SELECT 1 FROM payments pr
          WHERE pr.businessId = s.businessId
            AND pr.saleId = s.saleId
            AND LOWER(pr.localPaymentReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        )
        OR LOWER(s.cashierDisplayName) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.cashierId) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
      )
    ORDER BY s.createdAtEpochMs DESC, s.saleId DESC
    LIMIT :limit OFFSET :offset
    """,
  )
  fun observeTransactionHistory(
    businessId: String,
    escapedQuery: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    paymentMethod: String?,
    includeDebugPreview: Boolean,
    limit: Int,
    offset: Int = 0,
  ): Flow<List<TransactionHistoryRow>>

  /**
   * Direct suspend page query used for deterministic pagination tests and incremental loading.
   */
  @Query(
    """
    SELECT
      s.saleId AS saleId,
      s.localReference AS localReference,
      (SELECT MIN(pr.localPaymentReference) FROM payments pr WHERE pr.businessId = s.businessId AND pr.saleId = s.saleId) AS paymentReference,
      s.businessId AS businessId,
      s.cashierId AS cashierId,
      s.cashierDisplayName AS cashierDisplayName,
      s.createdAtEpochMs AS createdAtEpochMs,
      s.currencyCode AS currencyCode,
      s.currencyFractionDigits AS currencyFractionDigits,
      s.grandTotalMinor AS grandTotalMinor,
      (
        SELECT CASE
          WHEN COUNT(DISTINCT pf.method) = 1 THEN MIN(pf.method)
          WHEN COUNT(DISTINCT pf.method) > 1 THEN 'MIXED'
          ELSE NULL
        END
        FROM payments pf WHERE pf.businessId = s.businessId AND pf.saleId = s.saleId
      ) AS paymentMethod,
      COALESCE(
        (SELECT SUM(si.quantity) FROM sale_items si WHERE si.businessId = s.businessId AND si.saleId = s.saleId),
        0
      ) AS itemCount,
      s.saleStatus AS saleStatus,
      s.syncStatus AS syncStatus,
      s.isProvisionalReference AS isProvisionalReference
    FROM sales s
    WHERE s.businessId = :businessId
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      AND (
        :paymentMethod IS NULL
        OR EXISTS (
          SELECT 1 FROM payments pf
          WHERE pf.businessId = :businessId
            AND pf.saleId = s.saleId
            AND pf.method = :paymentMethod
        )
      )
      AND (
        :escapedQuery = ''
        OR s.localReferenceLower LIKE LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.localReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR EXISTS (
          SELECT 1 FROM payments pr
          WHERE pr.businessId = s.businessId
            AND pr.saleId = s.saleId
            AND LOWER(pr.localPaymentReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        )
        OR LOWER(s.cashierDisplayName) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.cashierId) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
      )
    ORDER BY s.createdAtEpochMs DESC, s.saleId DESC
    LIMIT :limit OFFSET :offset
    """,
  )
  suspend fun getTransactionHistoryPage(
    businessId: String,
    escapedQuery: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    paymentMethod: String?,
    includeDebugPreview: Boolean,
    limit: Int,
    offset: Int = 0,
  ): List<TransactionHistoryRow>

  /**
   * Authoritative SQLite aggregate summary computed over distinct finalized sales.
   * Excludes drafts, unfinalized checkouts, failed persistence attempts, and (when requested)
   * debug preview records. Never loads all sales into memory.
   */
  @Query(
    """
    SELECT
      COUNT(*) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS totalSalesMinor,
      COALESCE(SUM(MIN(COALESCE(
        (SELECT SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END)
         FROM payments pc WHERE pc.businessId = s.businessId AND pc.saleId = s.saleId),
        0
      ), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount,
      COALESCE(SUM(CASE WHEN s.syncStatus = 'BLOCKED_DEBUG_PREVIEW' THEN 1 ELSE 0 END), 0) AS debugPreviewCount
    FROM sales s
    WHERE s.businessId = :businessId
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      AND (
        :paymentMethod IS NULL
        OR EXISTS (
          SELECT 1 FROM payments pf
          WHERE pf.businessId = :businessId
            AND pf.saleId = s.saleId
            AND pf.method = :paymentMethod
        )
      )
      AND (
        :escapedQuery = ''
        OR s.localReferenceLower LIKE LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.localReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR EXISTS (
          SELECT 1 FROM payments pr
          WHERE pr.businessId = s.businessId
            AND pr.saleId = s.saleId
            AND LOWER(pr.localPaymentReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        )
        OR LOWER(s.cashierDisplayName) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.cashierId) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
      )
    """,
  )
  fun observeTransactionSummary(
    businessId: String,
    escapedQuery: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    paymentMethod: String?,
    includeDebugPreview: Boolean,
  ): Flow<TransactionSummaryRow>

  /**
   * Authoritative daily summary for the Sales screen "Today's Sales" header card.
   * Strictly excludes drafts, failed local persistence, and debug preview sales.
   */
  @Query(
    """
    SELECT
      COALESCE(SUM(grandTotalMinor), 0) AS totalAmountMinor,
      COUNT(*) AS transactionCount
    FROM sales
    WHERE businessId = :businessId
      AND saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND createdAtEpochMs >= :startOfDayEpochMs
      AND createdAtEpochMs < :endOfDayEpochMs
    """,
  )
  fun observeAuthoritativeDailySalesSummary(
    businessId: String,
    startOfDayEpochMs: Long,
    endOfDayEpochMs: Long,
  ): Flow<LocalDailySalesAggregate>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertSale(sale: LocalSaleEntity)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertSaleItems(items: List<LocalSaleItemEntity>)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertPayment(payment: LocalPaymentEntity)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertSaleSummary(summary: LocalSaleSummaryEntity)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertOutboxEntry(entry: LocalSyncOutboxEntity)

  @Query("DELETE FROM cart_items WHERE businessId = :businessId")
  suspend fun clearCartItemsForBusiness(businessId: String)

  @Query("DELETE FROM cart_headers WHERE businessId = :businessId")
  suspend fun clearCartHeaderForBusiness(businessId: String)

  /**
   * Executes complete sale commitment and active-cart clearing inside one atomic SQLite transaction.
   *
   * Returns `true` if a brand-new sale was committed, or `false` if a sale with the same
   * `idempotencyKey` already existed (no duplicate records written and no extra cart cleared).
   *
   * If any step throws, SQLite rolls back every table write and leaves the active cart intact.
   */
  @Transaction
  suspend fun finalizeSaleAtomically(
    sale: LocalSaleEntity,
    items: List<LocalSaleItemEntity>,
    payment: LocalPaymentEntity,
    saleSummary: LocalSaleSummaryEntity,
    outboxEntry: LocalSyncOutboxEntity,
    clearCart: Boolean = true,
  ): Boolean {
    val existing = findSaleByIdempotencyKey(sale.idempotencyKey)
    if (existing != null) {
      return false
    }
    insertSale(sale)
    insertSaleItems(items)
    insertPayment(payment)
    insertSaleSummary(saleSummary)
    insertOutboxEntry(outboxEntry)
    if (clearCart) {
      clearCartItemsForBusiness(sale.businessId)
      clearCartHeaderForBusiness(sale.businessId)
    }
    return true
  }

  // ---- Batch 7 Offline Synchronization Outbox Operations (Room v3 — zero schema changes) ----

  @Query(
    """
    SELECT
      COALESCE(SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END), 0) AS pendingCount,
      COALESCE(SUM(CASE WHEN status = 'IN_PROGRESS' THEN 1 ELSE 0 END), 0) AS inProgressCount,
      COALESCE(SUM(CASE WHEN status = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount,
      COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedCount,
      COALESCE(SUM(CASE WHEN status = 'BLOCKED_DEBUG_PREVIEW' THEN 1 ELSE 0 END), 0) AS blockedDebugCount
    FROM sync_outbox
    WHERE businessId = :businessId AND entityType = 'SALE'
    """,
  )
  fun observeOutboxCounts(businessId: String): Flow<OutboxCountsRow>

  @Query(
    """
    SELECT * FROM sync_outbox
    WHERE businessId = :businessId AND outboxId = :outboxId
    LIMIT 1
    """,
  )
  suspend fun getOutboxEntryById(businessId: String, outboxId: String): LocalSyncOutboxEntity?

  @Query(
    """
    SELECT o.* FROM sync_outbox o
    INNER JOIN sales s ON s.saleId = o.entityId AND s.businessId = o.businessId
    WHERE o.businessId = :businessId
      AND o.entityType = 'SALE'
      AND o.status = 'PENDING'
      AND s.saleStatus = 'PENDING_OWNER_SYNC'
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
    ORDER BY o.createdAtEpochMs ASC, o.outboxId ASC
    LIMIT :limit
    """,
  )
  suspend fun getClaimableOutboxEntries(
    businessId: String,
    limit: Int,
  ): List<LocalSyncOutboxEntity>

  @Query(
    """
    SELECT o.* FROM sync_outbox o
    INNER JOIN sales s ON s.saleId = o.entityId AND s.businessId = o.businessId
    WHERE o.businessId = :businessId
      AND o.entityType = 'SALE'
      AND o.status = 'FAILED'
      AND o.attemptCount < :maxAttempts
      AND s.saleStatus = 'PENDING_OWNER_SYNC'
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
    ORDER BY o.createdAtEpochMs ASC, o.outboxId ASC
    LIMIT :limit
    """,
  )
  suspend fun getRetryableFailedOutboxEntries(
    businessId: String,
    maxAttempts: Int,
    limit: Int,
  ): List<LocalSyncOutboxEntity>

  /**
   * Returns Owner-authenticated `PENDING_OWNER_SYNC` sales whose outbox row is in `FAILED`
   * due to transient connectivity/recovery errors, without cutting them off after `maxAttempts`.
   * Excludes permanent rejections (`REJECTED_BY_OWNER`, `LOCAL_INTEGRITY_FAILED`), synced rows,
   * and `BLOCKED_DEBUG_PREVIEW` records.
   */
  @Query(
    """
    SELECT o.* FROM sync_outbox o
    INNER JOIN sales s ON s.saleId = o.entityId AND s.businessId = o.businessId
    WHERE o.businessId = :businessId
      AND o.entityType = 'SALE'
      AND o.status = 'FAILED'
      AND s.saleStatus = 'PENDING_OWNER_SYNC'
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND (o.lastRejectionCode IS NULL OR o.lastRejectionCode = 'TRANSIENT_FAILURE')
    ORDER BY o.updatedAtEpochMs ASC, o.createdAtEpochMs ASC, o.outboxId ASC
    LIMIT :limit
    """,
  )
  suspend fun getRetryableTransientFailedOutboxEntries(
    businessId: String,
    limit: Int,
  ): List<LocalSyncOutboxEntity>

  @Query(
    """
    SELECT * FROM sync_outbox
    WHERE businessId = :businessId
      AND entityType = 'SALE'
      AND status = 'IN_PROGRESS'
      AND updatedAtEpochMs <= :staleBeforeEpochMs
    LIMIT :limit
    """,
  )
  suspend fun getStaleInProgressOutboxEntries(
    businessId: String,
    staleBeforeEpochMs: Long,
    limit: Int = 50,
  ): List<LocalSyncOutboxEntity>

  @Query(
    """
    UPDATE sync_outbox
    SET status = :newStatus,
        attemptCount = :attemptCount,
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND outboxId = :outboxId
    """,
  )
  suspend fun updateOutboxState(
    businessId: String,
    outboxId: String,
    newStatus: String,
    attemptCount: Int,
    updatedAtEpochMs: Long,
  ): Int

  @Query(
    """
    UPDATE sales
    SET saleStatus = :newSaleStatus,
        syncStatus = :newSyncStatus
    WHERE businessId = :businessId AND saleId = :saleId
    """,
  )
  suspend fun updateSaleSyncState(
    businessId: String,
    saleId: String,
    newSaleStatus: String,
    newSyncStatus: String,
  ): Int

  @Query(
    """
    UPDATE sales
    SET ownerReference = :ownerReference
    WHERE businessId = :businessId AND saleId = :saleId
    """,
  )
  suspend fun updateSaleOwnerReference(
    businessId: String,
    saleId: String,
    ownerReference: String?,
  ): Int

  @Query(
    """
    UPDATE sync_outbox
    SET ownerAckTimestampMs = :ownerAckTimestampMs,
        lastRejectionCode = NULL,
        lastRejectionReason = NULL
    WHERE businessId = :businessId AND outboxId = :outboxId
    """,
  )
  suspend fun updateOutboxAckMetadata(
    businessId: String,
    outboxId: String,
    ownerAckTimestampMs: Long?,
  ): Int

  @Query(
    """
    UPDATE sync_outbox
    SET lastRejectionCode = :reasonCode,
        lastRejectionReason = :reasonMessage
    WHERE businessId = :businessId AND outboxId = :outboxId
    """,
  )
  suspend fun updateOutboxRejectionMetadata(
    businessId: String,
    outboxId: String,
    reasonCode: String?,
    reasonMessage: String?,
  ): Int

  /**
   * Process-death recovery: resets outbox & sale rows stranded in `IN_PROGRESS` back to `PENDING`
   * without touching finalized totals, items, payments, or `saleStatus`.
   */
  @Transaction
  suspend fun recoverStaleInProgressEntries(
    businessId: String,
    staleBeforeEpochMs: Long,
    updatedAtEpochMs: Long,
    limit: Int = 50,
  ): Int {
    val stale = getStaleInProgressOutboxEntries(businessId, staleBeforeEpochMs, limit)
    var recovered = 0
    for (entry in stale) {
      val sale = getSaleById(businessId, entry.entityId) ?: continue
      if (sale.syncStatus == "BLOCKED_DEBUG_PREVIEW" || sale.syncStatus == "SYNCED") continue
      updateOutboxState(
        businessId = businessId,
        outboxId = entry.outboxId,
        newStatus = "PENDING",
        attemptCount = entry.attemptCount,
        updatedAtEpochMs = updatedAtEpochMs,
      )
      updateSaleSyncState(
        businessId = businessId,
        saleId = sale.saleId,
        newSaleStatus = sale.saleStatus,
        newSyncStatus = "PENDING",
      )
      recovered++
    }
    return recovered
  }

  /**
   * Atomically claims an eligible non-debug sale outbox item for upload and increments `attemptCount`.
   * Returns `false` if already claimed, synced, rejected, blocked, or belonging to another business.
   */
  @Transaction
  suspend fun claimOutboxEntryForUpload(
    businessId: String,
    outboxId: String,
    updatedAtEpochMs: Long,
  ): LocalSyncOutboxEntity? {
    val entry = getOutboxEntryById(businessId, outboxId) ?: return null
    if (entry.entityType != "SALE") return null
    if (entry.status != "PENDING" && entry.status != "FAILED") return null

    val sale = getSaleById(businessId, entry.entityId) ?: return null
    if (sale.sessionSource != "OWNER_AUTHENTICATED") return null
    if (sale.saleStatus != "PENDING_OWNER_SYNC") return null
    if (sale.syncStatus == "BLOCKED_DEBUG_PREVIEW" ||
      sale.syncStatus == "SYNCED" ||
      sale.syncStatus == "IN_PROGRESS"
    ) {
      return null
    }

    val nextAttempt = entry.attemptCount + 1
    updateOutboxState(
      businessId = businessId,
      outboxId = entry.outboxId,
      newStatus = "IN_PROGRESS",
      attemptCount = nextAttempt,
      updatedAtEpochMs = updatedAtEpochMs,
    )
    updateSaleSyncState(
      businessId = businessId,
      saleId = sale.saleId,
      newSaleStatus = sale.saleStatus,
      newSyncStatus = "IN_PROGRESS",
    )
    return entry.copy(
      status = "IN_PROGRESS",
      attemptCount = nextAttempt,
      updatedAtEpochMs = updatedAtEpochMs,
    )
  }

  /**
   * Atomically persists the Owner sync outcome on both `sync_outbox` and `sales`.
   * NEVER mutates financial totals, line items, payments, or receipt timestamps.
   */
  @Transaction
  suspend fun applySaleSyncOutcome(
    businessId: String,
    outboxId: String,
    saleId: String,
    newOutboxStatus: String,
    newSaleStatus: String,
    updatedAtEpochMs: Long,
    ownerReference: String? = null,
    ownerAckTimestampMs: Long? = null,
    rejectionCode: String? = null,
    rejectionReason: String? = null,
  ): Boolean {
    val entry = getOutboxEntryById(businessId, outboxId) ?: return false
    val sale = getSaleById(businessId, saleId) ?: return false
    if (entry.entityId != saleId) return false
    if (entry.status == "BLOCKED_DEBUG_PREVIEW" || sale.syncStatus == "BLOCKED_DEBUG_PREVIEW") {
      return false
    }
    if (entry.status == "SYNCED" || sale.syncStatus == "SYNCED") {
      return false
    }
    updateOutboxState(
      businessId = businessId,
      outboxId = outboxId,
      newStatus = newOutboxStatus,
      attemptCount = entry.attemptCount,
      updatedAtEpochMs = updatedAtEpochMs,
    )
    updateSaleSyncState(
      businessId = businessId,
      saleId = saleId,
      newSaleStatus = newSaleStatus,
      newSyncStatus = newOutboxStatus,
    )
    if (!ownerReference.isNullOrBlank()) {
      updateSaleOwnerReference(
        businessId = businessId,
        saleId = saleId,
        ownerReference = ownerReference,
      )
    }
    if (newOutboxStatus == "SYNCED") {
      updateOutboxAckMetadata(
        businessId = businessId,
        outboxId = outboxId,
        ownerAckTimestampMs = ownerAckTimestampMs,
      )
    } else if (!rejectionCode.isNullOrBlank() || !rejectionReason.isNullOrBlank()) {
      updateOutboxRejectionMetadata(
        businessId = businessId,
        outboxId = outboxId,
        reasonCode = rejectionCode?.take(80),
        reasonMessage = rejectionReason?.take(240),
      )
    }
    return true
  }

  /**
   * Explicitly re-queues retryable `FAILED` entries back to `PENDING` (skips permanently rejected
   * sales, exhausted attempts, and `BLOCKED_DEBUG_PREVIEW` records).
   */
  @Transaction
  suspend fun requeueFailedOutboxEntries(
    businessId: String,
    maxAttempts: Int,
    updatedAtEpochMs: Long,
    limit: Int = 50,
  ): Int {
    val retryable = getRetryableFailedOutboxEntries(businessId, maxAttempts, limit)
    var requeued = 0
    for (entry in retryable) {
      updateOutboxState(
        businessId = businessId,
        outboxId = entry.outboxId,
        newStatus = "PENDING",
        attemptCount = entry.attemptCount,
        updatedAtEpochMs = updatedAtEpochMs,
      )
      updateSaleSyncState(
        businessId = businessId,
        saleId = entry.entityId,
        newSaleStatus = "PENDING_OWNER_SYNC",
        newSyncStatus = "PENDING",
      )
      requeued++
    }
    return requeued
  }

  /**
   * Keyset-paginated Transaction History query (`ORDER BY createdAtEpochMs DESC, saleId DESC`).
   * Scales consistently in O(log N + limit) without OFFSET full-skip overhead on deep pages.
   */
  @Query(
    """
    SELECT
      s.saleId AS saleId,
      s.localReference AS localReference,
      (SELECT MIN(pr.localPaymentReference) FROM payments pr WHERE pr.businessId = s.businessId AND pr.saleId = s.saleId) AS paymentReference,
      s.businessId AS businessId,
      s.cashierId AS cashierId,
      s.cashierDisplayName AS cashierDisplayName,
      s.createdAtEpochMs AS createdAtEpochMs,
      s.currencyCode AS currencyCode,
      s.currencyFractionDigits AS currencyFractionDigits,
      s.grandTotalMinor AS grandTotalMinor,
      (
        SELECT CASE
          WHEN COUNT(DISTINCT pf.method) = 1 THEN MIN(pf.method)
          WHEN COUNT(DISTINCT pf.method) > 1 THEN 'MIXED'
          ELSE NULL
        END
        FROM payments pf WHERE pf.businessId = s.businessId AND pf.saleId = s.saleId
      ) AS paymentMethod,
      COALESCE(
        (SELECT SUM(si.quantity) FROM sale_items si WHERE si.businessId = s.businessId AND si.saleId = s.saleId),
        0
      ) AS itemCount,
      s.saleStatus AS saleStatus,
      s.syncStatus AS syncStatus,
      s.isProvisionalReference AS isProvisionalReference
    FROM sales s
    WHERE s.businessId = :businessId
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      AND (
        :beforeCreatedAtEpochMs IS NULL
        OR s.createdAtEpochMs < :beforeCreatedAtEpochMs
        OR (s.createdAtEpochMs = :beforeCreatedAtEpochMs AND s.saleId < :beforeSaleId)
      )
      AND (
        :paymentMethod IS NULL
        OR EXISTS (
          SELECT 1 FROM payments pf
          WHERE pf.businessId = :businessId
            AND pf.saleId = s.saleId
            AND pf.method = :paymentMethod
        )
      )
      AND (
        :escapedQuery = ''
        OR s.localReferenceLower LIKE LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.localReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR EXISTS (
          SELECT 1 FROM payments pr
          WHERE pr.businessId = s.businessId
            AND pr.saleId = s.saleId
            AND LOWER(pr.localPaymentReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        )
        OR LOWER(s.cashierDisplayName) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.cashierId) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
      )
    ORDER BY s.createdAtEpochMs DESC, s.saleId DESC
    LIMIT :limit
    """,
  )
  suspend fun getTransactionHistoryKeysetPage(
    businessId: String,
    escapedQuery: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    paymentMethod: String?,
    includeDebugPreview: Boolean,
    beforeCreatedAtEpochMs: Long? = null,
    beforeSaleId: String = "",
    limit: Int,
  ): List<TransactionHistoryRow>

  /**
   * Keyset-paginated outbox listing for bounded diagnostics & Sync history views.
   */
  @Query(
    """
    SELECT * FROM sync_outbox
    WHERE businessId = :businessId
      AND (:statusFilter IS NULL OR status = :statusFilter)
      AND (
        :beforeCreatedAtEpochMs IS NULL
        OR createdAtEpochMs < :beforeCreatedAtEpochMs
        OR (createdAtEpochMs = :beforeCreatedAtEpochMs AND outboxId < :beforeOutboxId)
      )
    ORDER BY createdAtEpochMs DESC, outboxId DESC
    LIMIT :limit
    """,
  )
  suspend fun getOutboxHistoryKeysetPage(
    businessId: String,
    statusFilter: String? = null,
    beforeCreatedAtEpochMs: Long? = null,
    beforeOutboxId: String = "",
    limit: Int = 50,
  ): List<LocalSyncOutboxEntity>

  /**
   * Per-currency daily sales totals so mixed-currency stores never sum different currencies together.
   */
  @Query(
    """
    SELECT
      currencyCode AS currencyCode,
      MAX(currencyFractionDigits) AS currencyFractionDigits,
      COALESCE(SUM(grandTotalMinor), 0) AS totalAmountMinor,
      COUNT(*) AS transactionCount
    FROM sales
    WHERE businessId = :businessId
      AND saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND createdAtEpochMs >= :startOfDayEpochMs
      AND createdAtEpochMs < :endOfDayEpochMs
    GROUP BY currencyCode
    ORDER BY COUNT(*) DESC, currencyCode ASC
    """,
  )
  fun observeDailySalesByCurrency(
    businessId: String,
    startOfDayEpochMs: Long,
    endOfDayEpochMs: Long,
  ): Flow<List<CurrencyDailySalesRow>>

  /**
   * Per-currency transaction history summary buckets over distinct finalized sales.
   */
  @Query(
    """
    SELECT
      s.currencyCode AS currencyCode,
      MAX(s.currencyFractionDigits) AS currencyFractionDigits,
      COUNT(*) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS totalSalesMinor,
      COALESCE(SUM(MIN(COALESCE(
        (SELECT SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END)
         FROM payments pc WHERE pc.businessId = s.businessId AND pc.saleId = s.saleId),
        0
      ), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor
    FROM sales s
    WHERE s.businessId = :businessId
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      AND (
        :paymentMethod IS NULL
        OR EXISTS (
          SELECT 1 FROM payments pf
          WHERE pf.businessId = :businessId
            AND pf.saleId = s.saleId
            AND pf.method = :paymentMethod
        )
      )
      AND (
        :escapedQuery = ''
        OR s.localReferenceLower LIKE LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.localReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR EXISTS (
          SELECT 1 FROM payments pr
          WHERE pr.businessId = s.businessId
            AND pr.saleId = s.saleId
            AND LOWER(pr.localPaymentReference) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        )
        OR LOWER(s.cashierDisplayName) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(s.cashierId) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
      )
    GROUP BY s.currencyCode
    ORDER BY COUNT(*) DESC, s.currencyCode ASC
    """,
  )
  fun observeTransactionCurrencyBuckets(
    businessId: String,
    escapedQuery: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    paymentMethod: String?,
    includeDebugPreview: Boolean,
  ): Flow<List<CurrencyTransactionSummaryRow>>

  /**
   * Prunes ONLY obsolete, Owner-acknowledged `sync_outbox` metadata entries older than
   * [cutoffEpochMs] while keeping at least [minRetainCount] newest synced metadata rows per business.
   * Uses a two-step retain-boundary lookup eliminating the quadratic correlated `NOT IN`.
   * NEVER deletes finalized `sales`, `sale_items`, `payments`, or any unsynced/failed/rejected/debug row.
   */
  @Query(
    """
    SELECT DISTINCT businessId FROM sync_outbox
    WHERE (:businessId IS NULL OR businessId = :businessId)
      AND entityType = 'SALE'
      AND status = 'SYNCED'
      AND ownerAckTimestampMs IS NOT NULL
      AND updatedAtEpochMs < :cutoffEpochMs
    """,
  )
  suspend fun findBusinessesWithPrunableOutbox(
    cutoffEpochMs: Long,
    businessId: String?,
  ): List<String>

  @Query(
    """
    SELECT updatedAtEpochMs, outboxId FROM sync_outbox
    WHERE businessId = :businessId
      AND entityType = 'SALE'
      AND status = 'SYNCED'
      AND ownerAckTimestampMs IS NOT NULL
    ORDER BY updatedAtEpochMs DESC, outboxId DESC
    LIMIT 1 OFFSET :retainOffset
    """,
  )
  suspend fun getSyncedOutboxRetainBoundary(
    businessId: String,
    retainOffset: Int,
  ): OutboxRetainBoundary?

  @Query(
    """
    DELETE FROM sync_outbox
    WHERE businessId = :businessId
      AND entityType = 'SALE'
      AND status = 'SYNCED'
      AND ownerAckTimestampMs IS NOT NULL
      AND updatedAtEpochMs < :cutoffEpochMs
      AND (
        updatedAtEpochMs < :boundaryUpdatedAtMs
        OR (updatedAtEpochMs = :boundaryUpdatedAtMs AND outboxId < :boundaryOutboxId)
      )
      AND EXISTS (
        SELECT 1 FROM sales s
        WHERE s.businessId = sync_outbox.businessId
          AND s.saleId = sync_outbox.entityId
          AND s.syncStatus = 'SYNCED'
          AND s.saleStatus = 'ACCEPTED_BY_OWNER'
      )
    """,
  )
  suspend fun deleteSyncedOutboxStrictlyBeforeBoundary(
    businessId: String,
    cutoffEpochMs: Long,
    boundaryUpdatedAtMs: Long,
    boundaryOutboxId: String,
  ): Int

  @Query(
    """
    DELETE FROM sync_outbox
    WHERE businessId = :businessId
      AND entityType = 'SALE'
      AND status = 'SYNCED'
      AND ownerAckTimestampMs IS NOT NULL
      AND updatedAtEpochMs < :cutoffEpochMs
      AND EXISTS (
        SELECT 1 FROM sales s
        WHERE s.businessId = sync_outbox.businessId
          AND s.saleId = sync_outbox.entityId
          AND s.syncStatus = 'SYNCED'
          AND s.saleStatus = 'ACCEPTED_BY_OWNER'
      )
    """,
  )
  suspend fun deleteAllSyncedOutboxBefore(
    businessId: String,
    cutoffEpochMs: Long,
  ): Int

  @Transaction
  suspend fun pruneSyncedOutboxBefore(
    cutoffEpochMs: Long,
    minRetainCount: Int = 500,
    businessId: String? = null,
  ): Int {
    val safeRetain = minRetainCount.coerceAtLeast(0)
    val targets = if (businessId != null) {
      listOf(businessId)
    } else {
      findBusinessesWithPrunableOutbox(cutoffEpochMs, null)
    }
    var deletedTotal = 0
    for (biz in targets) {
      if (safeRetain == 0) {
        deletedTotal += deleteAllSyncedOutboxBefore(biz, cutoffEpochMs)
      } else {
        val boundary = getSyncedOutboxRetainBoundary(biz, safeRetain - 1) ?: continue
        deletedTotal += deleteSyncedOutboxStrictlyBeforeBoundary(
          businessId = biz,
          cutoffEpochMs = cutoffEpochMs,
          boundaryUpdatedAtMs = boundary.updatedAtEpochMs,
          boundaryOutboxId = boundary.outboxId,
        )
      }
    }
    return deletedTotal
  }
}

data class OutboxRetainBoundary(
  val updatedAtEpochMs: Long,
  val outboxId: String,
)
