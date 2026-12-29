package com.example.data.local

import androidx.room.Dao
import androidx.room.Query

/**
 * Distinct currency count projection used to detect mixed currencies inside a reporting window
 * so totals are never silently summed across different currencies.
 */
data class ReportCurrencyBucketRow(
  val currencyCode: String,
  val currencyFractionDigits: Int,
  val transactionCount: Int,
)

/**
 * Authoritative SQLite aggregate projection over distinct finalized production sales.
 */
data class ReportPeriodSummaryRow(
  val transactionCount: Int,
  val grossSalesMinor: Long,
  val cashSalesMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
  val rejectedSyncCount: Int,
)

/**
 * Minimal header projection for DST-safe Day/Week/Month trend bucketing in Kotlin `Calendar`.
 * Strictly bounded by `LIMIT :limit` so memory stays small on 2 GB RAM devices.
 */
data class ReportTrendSourceRow(
  val createdAtEpochMs: Long,
  val grandTotalMinor: Long,
  val cashSalesMinor: Long,
)

/**
 * Product performance SQLite projection aggregated strictly from immutable `sale_items` snapshots.
 * Never joins the live `products` catalog table.
 */
data class ReportProductRow(
  val productId: String,
  val productNameSnapshot: String,
  val productCodeSnapshot: String?,
  val categoryNameSnapshot: String,
  val quantitySold: Int,
  val grossSalesMinor: Long,
  val transactionCount: Int,
)

/**
 * Cashier performance SQLite projection over distinct finalized production sales.
 */
data class ReportCashierRow(
  val cashierId: String,
  val cashierDisplayNameSnapshot: String,
  val transactionCount: Int,
  val grossSalesMinor: Long,
  val cashSalesMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
)

/**
 * Single-query shift performance projection eliminating N+1 queries.
 * Preserves immutable `cashierDisplayNameSnapshot` and enforces `sessionSource = 'OWNER_AUTHENTICATED'`.
 */
data class ReportShiftRow(
  val shiftId: String,
  val localReference: String,
  val cashierId: String,
  val cashierDisplayNameSnapshot: String,
  val status: String,
  val startedAtEpochMs: Long,
  val endedAtEpochMs: Long?,
  val transactionCount: Int,
  val grossSalesMinor: Long,
  val cashSalesMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
)

/**
 * Bounded transaction projection for authoritative CSV / plain-text export.
 * Contains zero credentials, PINs, tokens, or payment secrets.
 */
data class ReportExportTxRow(
  val localReference: String,
  val paymentReference: String?,
  val createdAtEpochMs: Long,
  val cashierId: String,
  val cashierDisplayName: String,
  val paymentMethod: String?,
  val itemCount: Int,
  val subtotalMinor: Long,
  val discountAmountMinor: Long,
  val grandTotalMinor: Long,
  val currencyCode: String,
  val currencyFractionDigits: Int,
  val saleStatus: String,
  val syncStatus: String,
)

/**
 * Centralized, read-only, business-isolated Room DAO for Batch 9 Advanced Reporting.
 *
 * Security & Integrity Invariants enforced on EVERY query:
 * - Strictly scoped by `businessId = :businessId`.
 * - Finalized sale statuses only (`COMPLETED_LOCAL`, `PENDING_OWNER_SYNC`, `ACCEPTED_BY_OWNER`, `REJECTED_BY_OWNER`).
 * - Production sessions only (`sessionSource = 'OWNER_AUTHENTICATED'`).
 * - Excludes debug preview records (`syncStatus != 'BLOCKED_DEBUG_PREVIEW'`).
 * - Uses grouped `payments` subqueries to mathematically prevent duplicate counting.
 * - Avoids SQLite window functions for Android 7.0+ (API 24 / SQLite 3.9+) compatibility.
 * - Uses bounded `LIMIT` / `OFFSET` on all list queries.
 */
@Dao
interface ReportingDao {

  @Query(
    """
    SELECT
      s.currencyCode AS currencyCode,
      s.currencyFractionDigits AS currencyFractionDigits,
      COUNT(*) AS transactionCount
    FROM sales s
    WHERE s.businessId = :businessId
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
    GROUP BY s.currencyCode, s.currencyFractionDigits
    ORDER BY transactionCount DESC, s.currencyCode ASC
    LIMIT 10
    """,
  )
  suspend fun getCurrencyBuckets(
    businessId: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
  ): List<ReportCurrencyBucketRow>

  @Query(
    """
    SELECT
      COUNT(*) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS grossSalesMinor,
      COALESCE(SUM(MIN(COALESCE(p.cashAmountMinor, 0), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'REJECTED_BY_OWNER' THEN 1 ELSE 0 END), 0) AS rejectedSyncCount
    FROM sales s
    LEFT JOIN (
      SELECT
        saleId,
        COALESCE(SUM(CASE WHEN method = 'CASH' AND paymentStatus = 'COMPLETED_LOCAL' THEN MAX(amountDueMinor, 0) ELSE 0 END), 0) AS cashAmountMinor
      FROM payments
      WHERE businessId = :businessId
      GROUP BY saleId
    ) p ON p.saleId = s.saleId
    WHERE s.businessId = :businessId
      AND s.currencyCode = :currencyCode
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
    """,
  )
  suspend fun getPeriodSummary(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
  ): ReportPeriodSummaryRow

  @Query(
    """
    SELECT
      s.createdAtEpochMs AS createdAtEpochMs,
      s.grandTotalMinor AS grandTotalMinor,
      MIN(COALESCE(p.cashAmountMinor, 0), MAX(COALESCE(s.grandTotalMinor, 0), 0)) AS cashSalesMinor
    FROM sales s
    LEFT JOIN (
      SELECT
        saleId,
        COALESCE(SUM(CASE WHEN method = 'CASH' AND paymentStatus = 'COMPLETED_LOCAL' THEN MAX(amountDueMinor, 0) ELSE 0 END), 0) AS cashAmountMinor
      FROM payments
      WHERE businessId = :businessId
      GROUP BY saleId
    ) p ON p.saleId = s.saleId
    WHERE s.businessId = :businessId
      AND s.currencyCode = :currencyCode
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
    ORDER BY s.createdAtEpochMs ASC, s.saleId ASC
    LIMIT :limit
    """,
  )
  suspend fun getTrendSourceRows(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    limit: Int,
  ): List<ReportTrendSourceRow>

  @Query(
    """
    SELECT
      si.productId AS productId,
      COALESCE(MAX(si.productNameSnapshot), si.productId) AS productNameSnapshot,
      MAX(si.productCodeSnapshot) AS productCodeSnapshot,
      COALESCE(MAX(si.categoryNameSnapshot), '') AS categoryNameSnapshot,
      COALESCE(SUM(si.quantity), 0) AS quantitySold,
      COALESCE(SUM(si.finalLineTotalMinor), 0) AS grossSalesMinor,
      COUNT(DISTINCT si.saleId) AS transactionCount
    FROM sale_items si
    INNER JOIN sales s ON s.saleId = si.saleId AND s.businessId = si.businessId
    WHERE si.businessId = :businessId
      AND s.currencyCode = :currencyCode
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
    GROUP BY si.productId
    ORDER BY
      CASE WHEN :sortBestSelling = 1 THEN SUM(si.quantity) END DESC,
      CASE WHEN :sortBestSelling = 1 THEN SUM(si.finalLineTotalMinor) END DESC,
      CASE WHEN :sortBestSelling = 0 THEN SUM(si.quantity) END ASC,
      CASE WHEN :sortBestSelling = 0 THEN SUM(si.finalLineTotalMinor) END ASC,
      si.productId ASC
    LIMIT :limit OFFSET :offset
    """,
  )
  suspend fun getProductPerformancePage(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    sortBestSelling: Boolean,
    limit: Int,
    offset: Int,
  ): List<ReportProductRow>

  @Query(
    """
    SELECT
      s.cashierId AS cashierId,
      COALESCE(
        (
          SELECT s2.cashierDisplayName
          FROM sales s2
          WHERE s2.businessId = :businessId
            AND s2.cashierId = s.cashierId
            AND s2.currencyCode = :currencyCode
            AND s2.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
            AND s2.sessionSource = 'OWNER_AUTHENTICATED'
            AND s2.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
            AND (:startEpochMs IS NULL OR s2.createdAtEpochMs >= :startEpochMs)
            AND (:endEpochMsExclusive IS NULL OR s2.createdAtEpochMs < :endEpochMsExclusive)
          ORDER BY s2.createdAtEpochMs DESC, s2.saleId DESC
          LIMIT 1
        ),
        s.cashierId
      ) AS cashierDisplayNameSnapshot,
      COUNT(*) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS grossSalesMinor,
      COALESCE(SUM(MIN(COALESCE(p.cashAmountMinor, 0), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount
    FROM sales s
    LEFT JOIN (
      SELECT
        saleId,
        COALESCE(SUM(CASE WHEN method = 'CASH' AND paymentStatus = 'COMPLETED_LOCAL' THEN MAX(amountDueMinor, 0) ELSE 0 END), 0) AS cashAmountMinor
      FROM payments
      WHERE businessId = :businessId
      GROUP BY saleId
    ) p ON p.saleId = s.saleId
    WHERE s.businessId = :businessId
      AND s.currencyCode = :currencyCode
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
    GROUP BY s.cashierId
    ORDER BY grossSalesMinor DESC, transactionCount DESC, s.cashierId ASC
    LIMIT :limit OFFSET :offset
    """,
  )
  suspend fun getCashierPerformancePage(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    limit: Int,
    offset: Int,
  ): List<ReportCashierRow>

  @Query(
    """
    SELECT
      sh.shiftId AS shiftId,
      sh.localReference AS localReference,
      sh.cashierId AS cashierId,
      sh.cashierDisplayNameSnapshot AS cashierDisplayNameSnapshot,
      sh.status AS status,
      sh.startedAtEpochMs AS startedAtEpochMs,
      sh.endedAtEpochMs AS endedAtEpochMs,
      COUNT(s.saleId) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS grossSalesMinor,
      COALESCE(SUM(MIN(COALESCE(p.cashAmountMinor, 0), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount
    FROM cashier_shifts sh
    LEFT JOIN sales s
      ON s.businessId = sh.businessId
      AND s.cashierId = sh.cashierId
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.currencyCode = :currencyCode
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND s.createdAtEpochMs >= sh.startedAtEpochMs
      AND (sh.endedAtEpochMs IS NULL OR s.createdAtEpochMs <= sh.endedAtEpochMs)
    LEFT JOIN (
      SELECT
        saleId,
        COALESCE(SUM(CASE WHEN method = 'CASH' AND paymentStatus = 'COMPLETED_LOCAL' THEN MAX(amountDueMinor, 0) ELSE 0 END), 0) AS cashAmountMinor
      FROM payments
      WHERE businessId = :businessId
      GROUP BY saleId
    ) p ON p.saleId = s.saleId
    WHERE sh.businessId = :businessId
      AND sh.sessionSource = 'OWNER_AUTHENTICATED'
      AND (:startEpochMs IS NULL OR sh.startedAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR sh.startedAtEpochMs < :endEpochMsExclusive)
    GROUP BY sh.shiftId
    ORDER BY sh.startedAtEpochMs DESC, sh.shiftId DESC
    LIMIT :limit OFFSET :offset
    """,
  )
  suspend fun getShiftPerformancePage(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    limit: Int,
    offset: Int,
  ): List<ReportShiftRow>

  @Query(
    """
    SELECT
      s.localReference AS localReference,
      p.localPaymentReference AS paymentReference,
      s.createdAtEpochMs AS createdAtEpochMs,
      s.cashierId AS cashierId,
      s.cashierDisplayName AS cashierDisplayName,
      p.method AS paymentMethod,
      COALESCE(si.itemCount, 0) AS itemCount,
      s.subtotalMinor AS subtotalMinor,
      s.discountAmountMinor AS discountAmountMinor,
      s.grandTotalMinor AS grandTotalMinor,
      s.currencyCode AS currencyCode,
      s.currencyFractionDigits AS currencyFractionDigits,
      s.saleStatus AS saleStatus,
      s.syncStatus AS syncStatus
    FROM sales s
    LEFT JOIN (
      SELECT
        saleId,
        CASE
          WHEN COUNT(DISTINCT method) = 1 THEN MIN(method)
          WHEN COUNT(DISTINCT method) > 1 THEN 'MIXED'
          ELSE NULL
        END AS method,
        MIN(localPaymentReference) AS localPaymentReference
      FROM payments
      WHERE businessId = :businessId
      GROUP BY saleId
    ) p ON p.saleId = s.saleId
    LEFT JOIN (
      SELECT
        saleId,
        COALESCE(SUM(quantity), 0) AS itemCount
      FROM sale_items
      WHERE businessId = :businessId
      GROUP BY saleId
    ) si ON si.saleId = s.saleId
    WHERE s.businessId = :businessId
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND s.sessionSource = 'OWNER_AUTHENTICATED'
      AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
      AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
      AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
    ORDER BY s.createdAtEpochMs DESC, s.saleId DESC
    LIMIT :limit
    """,
  )
  suspend fun getTransactionsForExport(
    businessId: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    limit: Int,
  ): List<ReportExportTxRow>
}
