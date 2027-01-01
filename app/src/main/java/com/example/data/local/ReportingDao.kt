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

  @Query(PERIOD_SUMMARY_QUERY)
  suspend fun getPeriodSummary(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
  ): ReportPeriodSummaryRow

  @Query(TREND_SOURCE_ROWS_QUERY)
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

  @Query(CASHIER_PERFORMANCE_QUERY)
  suspend fun getCashierPerformancePage(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    limit: Int,
    offset: Int,
  ): List<ReportCashierRow>

  @Query(SHIFT_PERFORMANCE_PAGE_QUERY)
  suspend fun getShiftPerformancePage(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    limit: Int,
    offset: Int,
  ): List<ReportShiftRow>

  @Query(SHIFT_PERFORMANCE_KEYSET_QUERY)
  suspend fun getShiftPerformanceKeysetPage(
    businessId: String,
    currencyCode: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    beforeStartedAtEpochMs: Long? = null,
    beforeShiftId: String = "",
    limit: Int,
  ): List<ReportShiftRow>

  companion object {
    /**
     * API 24+ (SQLite 3.9+) non-correlated cashier performance aggregation.
     * Eliminates correlated tie-breaker subqueries by aggregating `(maxCreatedAt, maxSaleId)`
     * and joining back to `sales` by PRIMARY KEY `saleId`.
     * Bounded `OFFSET` is retained only for pagination over the small set of distinct cashiers.
     */
    const val CASHIER_PERFORMANCE_QUERY = """
    SELECT
      s.cashierId AS cashierId,
      COALESCE(latestName.cashierDisplayName, s.cashierId) AS cashierDisplayNameSnapshot,
      COUNT(*) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS grossSalesMinor,
      COALESCE(SUM(MIN(COALESCE(p.cashPaidMinor, 0), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount
    FROM sales s
    LEFT JOIN (
      SELECT
        pc.saleId AS saleId,
        SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END) AS cashPaidMinor
      FROM payments pc
      INNER JOIN sales sf ON sf.saleId = pc.saleId AND sf.businessId = pc.businessId
      WHERE sf.businessId = :businessId
        AND sf.currencyCode = :currencyCode
        AND sf.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND sf.sessionSource = 'OWNER_AUTHENTICATED'
        AND sf.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND (:startEpochMs IS NULL OR sf.createdAtEpochMs >= :startEpochMs)
        AND (:endEpochMsExclusive IS NULL OR sf.createdAtEpochMs < :endEpochMsExclusive)
      GROUP BY pc.saleId
    ) p ON p.saleId = s.saleId
    LEFT JOIN (
      SELECT
        latestTie.cashierId AS cashierId,
        s_name.cashierDisplayName AS cashierDisplayName
      FROM (
        SELECT
          s_t.cashierId AS cashierId,
          MAX(s_t.saleId) AS maxSaleId
        FROM sales s_t
        INNER JOIN (
          SELECT
            cashierId,
            MAX(createdAtEpochMs) AS maxCreatedAt
          FROM sales
          WHERE businessId = :businessId
            AND currencyCode = :currencyCode
            AND saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
            AND sessionSource = 'OWNER_AUTHENTICATED'
            AND syncStatus != 'BLOCKED_DEBUG_PREVIEW'
            AND (:startEpochMs IS NULL OR createdAtEpochMs >= :startEpochMs)
            AND (:endEpochMsExclusive IS NULL OR createdAtEpochMs < :endEpochMsExclusive)
          GROUP BY cashierId
        ) latestTs ON latestTs.cashierId = s_t.cashierId
          AND s_t.createdAtEpochMs = latestTs.maxCreatedAt
        WHERE s_t.businessId = :businessId
          AND s_t.currencyCode = :currencyCode
          AND s_t.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
          AND s_t.sessionSource = 'OWNER_AUTHENTICATED'
          AND s_t.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
          AND (:startEpochMs IS NULL OR s_t.createdAtEpochMs >= :startEpochMs)
          AND (:endEpochMsExclusive IS NULL OR s_t.createdAtEpochMs < :endEpochMsExclusive)
        GROUP BY s_t.cashierId
      ) latestTie
      INNER JOIN sales s_name ON s_name.saleId = latestTie.maxSaleId
    ) latestName ON latestName.cashierId = s.cashierId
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
    """

    /**
     * Single-pass non-correlated period summary: scans `sales` once via the reporting index,
     * probes `payments` by `(businessId, saleId)`, aggregates per sale, then rolls up totals.
     * Zero correlated subqueries and zero full-table payment materialization.
     */
    const val PERIOD_SUMMARY_QUERY = """
    SELECT
      COUNT(*) AS transactionCount,
      COALESCE(SUM(per_sale.grandTotalMinor), 0) AS grossSalesMinor,
      COALESCE(SUM(MIN(per_sale.cashPaidMinor, MAX(COALESCE(per_sale.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN per_sale.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN per_sale.saleStatus = 'ACCEPTED_BY_OWNER' AND per_sale.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount,
      COALESCE(SUM(CASE WHEN per_sale.saleStatus = 'REJECTED_BY_OWNER' THEN 1 ELSE 0 END), 0) AS rejectedSyncCount
    FROM (
      SELECT
        s.saleId AS saleId,
        s.grandTotalMinor AS grandTotalMinor,
        s.saleStatus AS saleStatus,
        s.syncStatus AS syncStatus,
        COALESCE(SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END), 0) AS cashPaidMinor
      FROM sales s
      LEFT JOIN payments pc
        ON pc.businessId = s.businessId AND pc.saleId = s.saleId
      WHERE s.businessId = :businessId
        AND s.currencyCode = :currencyCode
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
        AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      GROUP BY s.saleId
    ) per_sale
    """

    /**
     * Bounded non-correlated trend source rows: slices `sales` to `LIMIT :limit` first, then
     * probes `payments` solely for those `:limit` rows via `index_payments_businessId_saleId`.
     */
    const val TREND_SOURCE_ROWS_QUERY = """
    SELECT
      s.createdAtEpochMs AS createdAtEpochMs,
      s.grandTotalMinor AS grandTotalMinor,
      MIN(
        COALESCE(SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END), 0),
        MAX(COALESCE(s.grandTotalMinor, 0), 0)
      ) AS cashSalesMinor
    FROM (
      SELECT
        saleId,
        businessId,
        createdAtEpochMs,
        grandTotalMinor
      FROM sales
      WHERE businessId = :businessId
        AND currencyCode = :currencyCode
        AND saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND sessionSource = 'OWNER_AUTHENTICATED'
        AND syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND (:startEpochMs IS NULL OR createdAtEpochMs >= :startEpochMs)
        AND (:endEpochMsExclusive IS NULL OR createdAtEpochMs < :endEpochMsExclusive)
      ORDER BY createdAtEpochMs ASC, saleId ASC
      LIMIT :limit
    ) s
    LEFT JOIN payments pc
      ON pc.businessId = s.businessId AND pc.saleId = s.saleId
    GROUP BY s.saleId
    ORDER BY s.createdAtEpochMs ASC, s.saleId ASC
    """

    /**
     * Bounded offset-paginated shift performance report: probes `sales` and `payments` strictly
     * for the paged `:limit` shifts via two-level grouping `(shiftId, saleId) -> (shiftId)`.
     * Zero correlated subqueries and zero full-table payment materialization.
     */
    const val SHIFT_PERFORMANCE_PAGE_QUERY = """
    SELECT
      per_sale.shiftId AS shiftId,
      per_sale.localReference AS localReference,
      per_sale.cashierId AS cashierId,
      per_sale.cashierDisplayNameSnapshot AS cashierDisplayNameSnapshot,
      per_sale.status AS status,
      per_sale.startedAtEpochMs AS startedAtEpochMs,
      per_sale.endedAtEpochMs AS endedAtEpochMs,
      COUNT(per_sale.saleId) AS transactionCount,
      COALESCE(SUM(per_sale.grandTotalMinor), 0) AS grossSalesMinor,
      COALESCE(SUM(per_sale.cashSalesMinor), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN per_sale.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN per_sale.saleStatus = 'ACCEPTED_BY_OWNER' AND per_sale.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount
    FROM (
      SELECT
        sh.shiftId AS shiftId,
        sh.localReference AS localReference,
        sh.cashierId AS cashierId,
        sh.cashierDisplayNameSnapshot AS cashierDisplayNameSnapshot,
        sh.status AS status,
        sh.startedAtEpochMs AS startedAtEpochMs,
        sh.endedAtEpochMs AS endedAtEpochMs,
        s.saleId AS saleId,
        s.grandTotalMinor AS grandTotalMinor,
        s.syncStatus AS syncStatus,
        s.saleStatus AS saleStatus,
        CASE WHEN s.saleId IS NULL THEN 0 ELSE MIN(
          COALESCE(SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END), 0),
          MAX(COALESCE(s.grandTotalMinor, 0), 0)
        ) END AS cashSalesMinor
      FROM (
        SELECT *
        FROM cashier_shifts
        WHERE businessId = :businessId
          AND sessionSource = 'OWNER_AUTHENTICATED'
          AND (:startEpochMs IS NULL OR startedAtEpochMs >= :startEpochMs)
          AND (:endEpochMsExclusive IS NULL OR startedAtEpochMs < :endEpochMsExclusive)
        ORDER BY startedAtEpochMs DESC, shiftId DESC
        LIMIT :limit OFFSET :offset
      ) sh
      LEFT JOIN sales s
        ON s.businessId = sh.businessId
        AND s.cashierId = sh.cashierId
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.currencyCode = :currencyCode
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND s.createdAtEpochMs >= sh.startedAtEpochMs
        AND (sh.endedAtEpochMs IS NULL OR s.createdAtEpochMs <= sh.endedAtEpochMs)
      LEFT JOIN payments pc
        ON pc.businessId = s.businessId AND pc.saleId = s.saleId
      GROUP BY sh.shiftId, s.saleId
    ) per_sale
    GROUP BY per_sale.shiftId
    ORDER BY per_sale.startedAtEpochMs DESC, per_sale.shiftId DESC
    """

    /**
     * Keyset-paginated shift performance report avoiding deep `OFFSET` scans, correlated
     * payment subqueries, and full-table payment materializations.
     */
    const val SHIFT_PERFORMANCE_KEYSET_QUERY = """
    SELECT
      per_sale.shiftId AS shiftId,
      per_sale.localReference AS localReference,
      per_sale.cashierId AS cashierId,
      per_sale.cashierDisplayNameSnapshot AS cashierDisplayNameSnapshot,
      per_sale.status AS status,
      per_sale.startedAtEpochMs AS startedAtEpochMs,
      per_sale.endedAtEpochMs AS endedAtEpochMs,
      COUNT(per_sale.saleId) AS transactionCount,
      COALESCE(SUM(per_sale.grandTotalMinor), 0) AS grossSalesMinor,
      COALESCE(SUM(per_sale.cashSalesMinor), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN per_sale.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN per_sale.saleStatus = 'ACCEPTED_BY_OWNER' AND per_sale.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount
    FROM (
      SELECT
        sh.shiftId AS shiftId,
        sh.localReference AS localReference,
        sh.cashierId AS cashierId,
        sh.cashierDisplayNameSnapshot AS cashierDisplayNameSnapshot,
        sh.status AS status,
        sh.startedAtEpochMs AS startedAtEpochMs,
        sh.endedAtEpochMs AS endedAtEpochMs,
        s.saleId AS saleId,
        s.grandTotalMinor AS grandTotalMinor,
        s.syncStatus AS syncStatus,
        s.saleStatus AS saleStatus,
        CASE WHEN s.saleId IS NULL THEN 0 ELSE MIN(
          COALESCE(SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END), 0),
          MAX(COALESCE(s.grandTotalMinor, 0), 0)
        ) END AS cashSalesMinor
      FROM (
        SELECT *
        FROM cashier_shifts
        WHERE businessId = :businessId
          AND sessionSource = 'OWNER_AUTHENTICATED'
          AND (:startEpochMs IS NULL OR startedAtEpochMs >= :startEpochMs)
          AND (:endEpochMsExclusive IS NULL OR startedAtEpochMs < :endEpochMsExclusive)
          AND (
            :beforeStartedAtEpochMs IS NULL
            OR startedAtEpochMs < :beforeStartedAtEpochMs
            OR (startedAtEpochMs = :beforeStartedAtEpochMs AND shiftId < :beforeShiftId)
          )
        ORDER BY startedAtEpochMs DESC, shiftId DESC
        LIMIT :limit
      ) sh
      LEFT JOIN sales s
        ON s.businessId = sh.businessId
        AND s.cashierId = sh.cashierId
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.currencyCode = :currencyCode
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND s.createdAtEpochMs >= sh.startedAtEpochMs
        AND (sh.endedAtEpochMs IS NULL OR s.createdAtEpochMs <= sh.endedAtEpochMs)
      LEFT JOIN payments pc
        ON pc.businessId = s.businessId AND pc.saleId = s.saleId
      GROUP BY sh.shiftId, s.saleId
    ) per_sale
    GROUP BY per_sale.shiftId
    ORDER BY per_sale.startedAtEpochMs DESC, per_sale.shiftId DESC
    """

    /**
     * Bounded non-correlated transaction export query:
     * - Inner slice selects at most `:limit` sales via `index_sales_businessId_createdAtEpochMs`.
     * - Probes `sale_items` for those `:limit` rows via `GROUP BY s.saleId`.
     * - Probes `payments` once for those `:limit` rows, replacing `COUNT(DISTINCT method)`
     *   temp B-tree with `MIN(method) = MAX(method)` (exact equivalence for NOT NULL `method`).
     */
    const val TRANSACTIONS_FOR_EXPORT_QUERY = """
    SELECT
      si_rolled.localReference AS localReference,
      MIN(pr.localPaymentReference) AS paymentReference,
      si_rolled.createdAtEpochMs AS createdAtEpochMs,
      si_rolled.cashierId AS cashierId,
      si_rolled.cashierDisplayName AS cashierDisplayName,
      CASE
        WHEN MIN(pr.method) IS NULL THEN NULL
        WHEN MIN(pr.method) = MAX(pr.method) THEN MIN(pr.method)
        ELSE 'MIXED'
      END AS paymentMethod,
      si_rolled.itemCount AS itemCount,
      si_rolled.subtotalMinor AS subtotalMinor,
      si_rolled.discountAmountMinor AS discountAmountMinor,
      si_rolled.grandTotalMinor AS grandTotalMinor,
      si_rolled.currencyCode AS currencyCode,
      si_rolled.currencyFractionDigits AS currencyFractionDigits,
      si_rolled.saleStatus AS saleStatus,
      si_rolled.syncStatus AS syncStatus
    FROM (
      SELECT
        s.saleId AS saleId,
        s.businessId AS businessId,
        s.localReference AS localReference,
        s.createdAtEpochMs AS createdAtEpochMs,
        s.cashierId AS cashierId,
        s.cashierDisplayName AS cashierDisplayName,
        COALESCE(SUM(si.quantity), 0) AS itemCount,
        s.subtotalMinor AS subtotalMinor,
        s.discountAmountMinor AS discountAmountMinor,
        s.grandTotalMinor AS grandTotalMinor,
        s.currencyCode AS currencyCode,
        s.currencyFractionDigits AS currencyFractionDigits,
        s.saleStatus AS saleStatus,
        s.syncStatus AS syncStatus
      FROM (
        SELECT
          saleId,
          businessId,
          localReference,
          createdAtEpochMs,
          cashierId,
          cashierDisplayName,
          subtotalMinor,
          discountAmountMinor,
          grandTotalMinor,
          currencyCode,
          currencyFractionDigits,
          saleStatus,
          syncStatus
        FROM sales
        WHERE businessId = :businessId
          AND saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
          AND sessionSource = 'OWNER_AUTHENTICATED'
          AND syncStatus != 'BLOCKED_DEBUG_PREVIEW'
          AND (:startEpochMs IS NULL OR createdAtEpochMs >= :startEpochMs)
          AND (:endEpochMsExclusive IS NULL OR createdAtEpochMs < :endEpochMsExclusive)
        ORDER BY createdAtEpochMs DESC, saleId DESC
        LIMIT :limit
      ) s
      LEFT JOIN sale_items si
        ON si.businessId = s.businessId AND si.saleId = s.saleId
      GROUP BY s.saleId
    ) si_rolled
    LEFT JOIN payments pr
      ON pr.businessId = si_rolled.businessId AND pr.saleId = si_rolled.saleId
    GROUP BY si_rolled.saleId
    ORDER BY si_rolled.createdAtEpochMs DESC, si_rolled.saleId DESC
    """
  }

  @Query(TRANSACTIONS_FOR_EXPORT_QUERY)
  suspend fun getTransactionsForExport(
    businessId: String,
    startEpochMs: Long?,
    endEpochMsExclusive: Long?,
    limit: Int,
  ): List<ReportExportTxRow>
}
