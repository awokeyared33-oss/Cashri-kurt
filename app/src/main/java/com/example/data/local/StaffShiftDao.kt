package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Authoritative SQLite aggregate projection for a cashier shift window.
 * Computed over distinct finalized sales using grouped child subqueries (zero double-counting).
 */
data class ShiftSalesSummaryRow(
  val transactionCount: Int,
  val totalSalesMinor: Long,
  val cashSalesMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
)

/**
 * Single-query reactive projection combining a bounded shift page with authoritative SQLite
 * sales/payment aggregates to eliminate per-shift N+1 round trips.
 */
data class ShiftSummaryQueryRow(
  val shiftId: String,
  val localReference: String,
  val businessId: String,
  val cashierId: String,
  val cashierDisplayNameSnapshot: String,
  val sessionSource: String,
  val status: String,
  val startedAtEpochMs: Long,
  val endedAtEpochMs: Long?,
  val updatedAtEpochMs: Long,
  val transactionCount: Int,
  val totalSalesMinor: Long,
  val cashSalesMinor: Long,
  val pendingSyncCount: Int,
  val syncedCount: Int,
)

/**
 * Business-isolated DAO for Batch 8 local staff identity records, cashier shifts,
 * and authoritative shift reporting queries. All queries use bound parameters.
 */
@Dao
interface StaffShiftDao {

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertStaffProfile(profile: LocalStaffProfileEntity)

  @Query(
    """
    SELECT * FROM staff_profiles
    WHERE businessId = :businessId AND staffId = :staffId
    LIMIT 1
    """,
  )
  suspend fun getStaffProfile(businessId: String, staffId: String): LocalStaffProfileEntity?

  @Query(
    """
    SELECT * FROM staff_profiles
    WHERE businessId = :businessId
    ORDER BY isActive DESC, displayName COLLATE NOCASE ASC
    LIMIT :limit
    """,
  )
  fun observeStaffForBusiness(
    businessId: String,
    limit: Int = 50,
  ): Flow<List<LocalStaffProfileEntity>>

  @Query(
    """
    SELECT * FROM cashier_shifts
    WHERE businessId = :businessId
      AND cashierId = :cashierId
      AND sessionSource = :sessionSource
      AND status = 'OPEN'
    ORDER BY startedAtEpochMs DESC
    LIMIT 1
    """,
  )
  fun observeActiveShift(
    businessId: String,
    cashierId: String,
    sessionSource: String,
  ): Flow<LocalShiftEntity?>

  @Query(
    """
    SELECT * FROM cashier_shifts
    WHERE businessId = :businessId
      AND cashierId = :cashierId
      AND sessionSource = :sessionSource
      AND status = 'OPEN'
    ORDER BY startedAtEpochMs DESC
    LIMIT 1
    """,
  )
  suspend fun getActiveShift(
    businessId: String,
    cashierId: String,
    sessionSource: String,
  ): LocalShiftEntity?

  @Query(
    """
    SELECT * FROM cashier_shifts
    WHERE businessId = :businessId AND shiftId = :shiftId
    LIMIT 1
    """,
  )
  suspend fun getShiftById(
    businessId: String,
    shiftId: String,
  ): LocalShiftEntity?

  @Query(
    """
    SELECT * FROM cashier_shifts
    WHERE businessId = :businessId
      AND (:includeDebugPreview = 1 OR sessionSource != 'DEBUG_PREVIEW')
    ORDER BY startedAtEpochMs DESC, shiftId DESC
    LIMIT :limit
    """,
  )
  fun observeRecentShifts(
    businessId: String,
    includeDebugPreview: Boolean,
    limit: Int = 25,
  ): Flow<List<LocalShiftEntity>>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertShift(shift: LocalShiftEntity)

  @Query(
    """
    UPDATE cashier_shifts
    SET status = 'CLOSED',
        endedAtEpochMs = :endedAtEpochMs,
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId
      AND shiftId = :shiftId
      AND status = 'OPEN'
    """,
  )
  suspend fun closeShiftRow(
    businessId: String,
    shiftId: String,
    endedAtEpochMs: Long,
    updatedAtEpochMs: Long,
  ): Int

  /**
   * Atomically starts a new shift only if no `OPEN` shift already exists for
   * `(businessId, cashierId, sessionSource)`.
   * Returns `true` when inserted, `false` if a duplicate active shift was prevented.
   */
  @Transaction
  suspend fun startShiftAtomically(shift: LocalShiftEntity): Boolean {
    val existing = getActiveShift(shift.businessId, shift.cashierId, shift.sessionSource)
    if (existing != null) return false
    insertShift(shift)
    return true
  }

  /**
   * Authoritative SQLite sales summary for a shift window.
   * Excludes drafts, unfinalized checkouts, failed local persistence, and (when not viewing a
   * debug preview shift) `BLOCKED_DEBUG_PREVIEW` records.
   */
  @Query(
    """
    SELECT
      COUNT(*) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS totalSalesMinor,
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
      AND s.cashierId = :cashierId
      AND s.sessionSource = :sessionSource
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
      AND s.createdAtEpochMs >= :startedAtEpochMs
      AND (:endedAtEpochMs IS NULL OR s.createdAtEpochMs <= :endedAtEpochMs)
    """,
  )
  fun observeShiftSalesSummary(
    businessId: String,
    cashierId: String,
    sessionSource: String,
    startedAtEpochMs: Long,
    endedAtEpochMs: Long?,
    includeDebugPreview: Boolean,
  ): Flow<ShiftSalesSummaryRow>

  @Query(
    """
    SELECT
      COUNT(*) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS totalSalesMinor,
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
      AND s.cashierId = :cashierId
      AND s.sessionSource = :sessionSource
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
      AND s.createdAtEpochMs >= :startedAtEpochMs
      AND (:endedAtEpochMs IS NULL OR s.createdAtEpochMs <= :endedAtEpochMs)
    """,
  )
  suspend fun getShiftSalesSummary(
    businessId: String,
    cashierId: String,
    sessionSource: String,
    startedAtEpochMs: Long,
    endedAtEpochMs: Long?,
    includeDebugPreview: Boolean,
  ): ShiftSalesSummaryRow

  /**
   * Single-query replacement for per-shift N+1 summary lookups.
   * Bounds the outer shift selection via subquery `LIMIT :limit`, preserves empty shifts via
   * `LEFT JOIN`, prevents double-counting via grouped `payments`, and isolates debug preview rows.
   * Uses only SQLite 3.9+ constructs for Android 7.0+ (API 24) compatibility.
   */
  @Query(
    """
    SELECT
      sh.shiftId AS shiftId,
      sh.localReference AS localReference,
      sh.businessId AS businessId,
      sh.cashierId AS cashierId,
      sh.cashierDisplayNameSnapshot AS cashierDisplayNameSnapshot,
      sh.sessionSource AS sessionSource,
      sh.status AS status,
      sh.startedAtEpochMs AS startedAtEpochMs,
      sh.endedAtEpochMs AS endedAtEpochMs,
      sh.updatedAtEpochMs AS updatedAtEpochMs,
      COUNT(s.saleId) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS totalSalesMinor,
      COALESCE(SUM(MIN(COALESCE(p.cashAmountMinor, 0), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount
    FROM (
      SELECT *
      FROM cashier_shifts
      WHERE businessId = :businessId
        AND (:includeDebugPreview = 1 OR sessionSource != 'DEBUG_PREVIEW')
      ORDER BY startedAtEpochMs DESC, shiftId DESC
      LIMIT :limit
    ) sh
    LEFT JOIN sales s
      ON s.businessId = sh.businessId
      AND s.cashierId = sh.cashierId
      AND s.sessionSource = sh.sessionSource
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (sh.sessionSource = 'DEBUG_PREVIEW' OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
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
    GROUP BY sh.shiftId
    ORDER BY sh.startedAtEpochMs DESC, sh.shiftId DESC
    """,
  )
  fun observeRecentShiftSummaries(
    businessId: String,
    includeDebugPreview: Boolean,
    limit: Int = 25,
  ): Flow<List<ShiftSummaryQueryRow>>

  /**
   * Keyset-paginated shift summaries (`ORDER BY startedAtEpochMs DESC, shiftId DESC`).
   */
  @Query(
    """
    SELECT
      sh.shiftId AS shiftId,
      sh.localReference AS localReference,
      sh.businessId AS businessId,
      sh.cashierId AS cashierId,
      sh.cashierDisplayNameSnapshot AS cashierDisplayNameSnapshot,
      sh.sessionSource AS sessionSource,
      sh.status AS status,
      sh.startedAtEpochMs AS startedAtEpochMs,
      sh.endedAtEpochMs AS endedAtEpochMs,
      sh.updatedAtEpochMs AS updatedAtEpochMs,
      COUNT(s.saleId) AS transactionCount,
      COALESCE(SUM(s.grandTotalMinor), 0) AS totalSalesMinor,
      COALESCE(SUM(MIN(COALESCE(p.cashAmountMinor, 0), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
      COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
      COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount
    FROM (
      SELECT *
      FROM cashier_shifts
      WHERE businessId = :businessId
        AND (:includeDebugPreview = 1 OR sessionSource != 'DEBUG_PREVIEW')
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
      AND s.sessionSource = sh.sessionSource
      AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
      AND (sh.sessionSource = 'DEBUG_PREVIEW' OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')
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
    GROUP BY sh.shiftId
    ORDER BY sh.startedAtEpochMs DESC, sh.shiftId DESC
    """,
  )
  suspend fun getShiftsKeysetPage(
    businessId: String,
    includeDebugPreview: Boolean,
    beforeStartedAtEpochMs: Long? = null,
    beforeShiftId: String = "",
    limit: Int = 25,
  ): List<ShiftSummaryQueryRow>
}
