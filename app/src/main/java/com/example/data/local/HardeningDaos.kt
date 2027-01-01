package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface CustomerDao {
  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertCustomer(customer: CustomerEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertCustomer(customer: CustomerEntity)

  @Query(
    """
    SELECT * FROM customers
    WHERE businessId = :businessId AND customerId = :customerId
    LIMIT 1
    """,
  )
  suspend fun getById(businessId: String, customerId: String): CustomerEntity?

  @Query(
    """
    SELECT * FROM customers
    WHERE businessId = :businessId
      AND phoneNormalized = :phoneNormalized
      AND status = 'ACTIVE'
    LIMIT 1
    """,
  )
  suspend fun findActiveByNormalizedPhone(
    businessId: String,
    phoneNormalized: String,
  ): CustomerEntity?

  @Query(
    """
    SELECT * FROM customers
    WHERE businessId = :businessId AND status = 'ACTIVE'
      AND (
        :queryPrefix = ''
        OR nameLower LIKE :queryPrefix || '%'
        OR phoneNormalized LIKE :queryPrefix || '%'
      )
    ORDER BY nameLower ASC, customerId ASC
    LIMIT :limit
    """,
  )
  suspend fun searchActiveCustomersPage(
    businessId: String,
    queryPrefix: String,
    limit: Int = 50,
  ): List<CustomerEntity>

  @Query(
    """
    SELECT * FROM customers
    WHERE businessId = :businessId AND status = 'ACTIVE'
      AND (nameLower > :afterNameLower OR (nameLower = :afterNameLower AND customerId > :afterCustomerId))
    ORDER BY nameLower ASC, customerId ASC
    LIMIT :limit
    """,
  )
  suspend fun getActiveCustomersKeysetPage(
    businessId: String,
    afterNameLower: String,
    afterCustomerId: String,
    limit: Int = 50,
  ): List<CustomerEntity>

  @Query(
    """
    UPDATE customers
    SET totalSpentMinor = totalSpentMinor + :spentDeltaMinor,
        visitCount = visitCount + :visitDelta,
        lastVisitAtEpochMs = CASE
          WHEN lastVisitAtEpochMs IS NULL OR :visitAtEpochMs > lastVisitAtEpochMs THEN :visitAtEpochMs
          ELSE lastVisitAtEpochMs
        END,
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND customerId = :customerId
    """,
  )
  suspend fun recordVisitAndSpend(
    businessId: String,
    customerId: String,
    spentDeltaMinor: Long,
    visitDelta: Int,
    visitAtEpochMs: Long,
    updatedAtEpochMs: Long,
  ): Int

  @Query(
    """
    UPDATE customers
    SET status = 'MERGED',
        mergedIntoCustomerId = :targetCustomerId,
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND customerId = :sourceCustomerId AND status = 'ACTIVE'
    """,
  )
  suspend fun markMerged(
    businessId: String,
    sourceCustomerId: String,
    targetCustomerId: String,
    updatedAtEpochMs: Long,
  ): Int

  @Query(
    """
    UPDATE sales
    SET customerId = :targetCustomerId
    WHERE businessId = :businessId AND customerId = :sourceCustomerId
    """,
  )
  suspend fun relinkSalesCustomer(
    businessId: String,
    sourceCustomerId: String,
    targetCustomerId: String,
  ): Int

  @Transaction
  suspend fun mergeCustomersAtomically(
    businessId: String,
    sourceCustomerId: String,
    targetCustomerId: String,
    updatedAtEpochMs: Long,
  ): Boolean {
    if (sourceCustomerId == targetCustomerId) return false
    val source = getById(businessId, sourceCustomerId) ?: return false
    val target = getById(businessId, targetCustomerId) ?: return false
    if (source.status != CustomerStatus.ACTIVE || target.status != CustomerStatus.ACTIVE) return false

    val mergedCount = markMerged(businessId, sourceCustomerId, targetCustomerId, updatedAtEpochMs)
    if (mergedCount != 1) return false

    val latestVisit = listOfNotNull(source.lastVisitAtEpochMs, target.lastVisitAtEpochMs).maxOrNull() ?: updatedAtEpochMs
    recordVisitAndSpend(
      businessId = businessId,
      customerId = targetCustomerId,
      spentDeltaMinor = source.totalSpentMinor,
      visitDelta = source.visitCount,
      visitAtEpochMs = latestVisit,
      updatedAtEpochMs = updatedAtEpochMs,
    )
    relinkSalesCustomer(businessId, sourceCustomerId, targetCustomerId)
    return true
  }

  @Query("SELECT COUNT(*) FROM customers WHERE businessId = :businessId AND status = 'ACTIVE'")
  suspend fun countActive(businessId: String): Int
}

@Dao
interface InventoryMovementDao {
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertIgnore(movement: InventoryMovementEntity): Long

  @Query(
    """
    SELECT * FROM inventory_movements
    WHERE businessId = :businessId AND idempotencyKey = :idempotencyKey
    LIMIT 1
    """,
  )
  suspend fun findByIdempotencyKey(
    businessId: String,
    idempotencyKey: String,
  ): InventoryMovementEntity?

  @Query(
    """
    SELECT * FROM inventory_movements
    WHERE businessId = :businessId AND productId = :productId
    ORDER BY createdAtEpochMs DESC, movementId DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentForProduct(
    businessId: String,
    productId: String,
    limit: Int = 100,
  ): List<InventoryMovementEntity>

  @Query(
    """
    SELECT * FROM inventory_movements
    WHERE businessId = :businessId AND productId = :productId
      AND (createdAtEpochMs < :beforeEpochMs OR (createdAtEpochMs = :beforeEpochMs AND movementId < :beforeMovementId))
    ORDER BY createdAtEpochMs DESC, movementId DESC
    LIMIT :limit
    """,
  )
  suspend fun getProductMovementsKeysetPage(
    businessId: String,
    productId: String,
    beforeEpochMs: Long,
    beforeMovementId: String,
    limit: Int = 100,
  ): List<InventoryMovementEntity>

  @Query(
    """
    SELECT COALESCE(SUM(quantityDelta), 0) FROM inventory_movements
    WHERE businessId = :businessId AND productId = :productId
    """,
  )
  suspend fun sumLedgerDeltaForProduct(businessId: String, productId: String): Int

  @Query(
    """
    SELECT COUNT(*) FROM inventory_movements
    WHERE businessId = :businessId AND productId = :productId
    """,
  )
  suspend fun countMovementsForProduct(businessId: String, productId: String): Int

  @Query(
    """
    SELECT productId, COALESCE(SUM(quantityDelta), 0) AS ledgerTotal
    FROM inventory_movements
    WHERE businessId = :businessId
    GROUP BY productId
    """,
  )
  suspend fun getLedgerSumsByProduct(businessId: String): List<ProductLedgerSumRow>

  @Query("SELECT COUNT(*) FROM inventory_movements WHERE businessId = :businessId")
  suspend fun countAll(businessId: String): Int
}

data class ProductLedgerSumRow(
  val productId: String,
  val ledgerTotal: Int,
)

@Dao
interface StockTransferDao {
  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertTransfer(transfer: StockTransferEntity)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertItems(items: List<StockTransferItemEntity>)

  @Query(
    """
    SELECT * FROM stock_transfers
    WHERE businessId = :businessId AND transferId = :transferId
    LIMIT 1
    """,
  )
  suspend fun getTransfer(businessId: String, transferId: String): StockTransferEntity?

  @Query(
    """
    SELECT * FROM stock_transfers
    WHERE businessId = :businessId AND idempotencyKey = :idempotencyKey
    LIMIT 1
    """,
  )
  suspend fun findByIdempotencyKey(businessId: String, idempotencyKey: String): StockTransferEntity?

  @Query(
    """
    SELECT * FROM stock_transfer_items
    WHERE businessId = :businessId AND transferId = :transferId
    ORDER BY transferItemId ASC
    """,
  )
  suspend fun getItems(businessId: String, transferId: String): List<StockTransferItemEntity>

  @Query(
    """
    SELECT * FROM stock_transfers
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs DESC, transferId DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentTransfers(businessId: String, limit: Int = 50): List<StockTransferEntity>

  @Query(
    """
    UPDATE stock_transfers
    SET status = :newStatus,
        authorizedByStaffId = COALESCE(:authorizedByStaffId, authorizedByStaffId),
        authorizedByStaffName = COALESCE(:authorizedByStaffName, authorizedByStaffName),
        authorizedAtEpochMs = COALESCE(:authorizedAtEpochMs, authorizedAtEpochMs),
        dispatchedByStaffId = COALESCE(:dispatchedByStaffId, dispatchedByStaffId),
        dispatchedAtEpochMs = COALESCE(:dispatchedAtEpochMs, dispatchedAtEpochMs),
        receivedByStaffId = COALESCE(:receivedByStaffId, receivedByStaffId),
        receivedAtEpochMs = COALESCE(:receivedAtEpochMs, receivedAtEpochMs),
        rejectionReason = COALESCE(:rejectionReason, rejectionReason),
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND transferId = :transferId AND status = :expectedStatus
    """,
  )
  suspend fun transitionTransferIfMatches(
    businessId: String,
    transferId: String,
    expectedStatus: String,
    newStatus: String,
    authorizedByStaffId: String? = null,
    authorizedByStaffName: String? = null,
    authorizedAtEpochMs: Long? = null,
    dispatchedByStaffId: String? = null,
    dispatchedAtEpochMs: Long? = null,
    receivedByStaffId: String? = null,
    receivedAtEpochMs: Long? = null,
    rejectionReason: String? = null,
    updatedAtEpochMs: Long,
  ): Int

  @Query(
    """
    UPDATE stock_transfer_items
    SET dispatchedQuantity = :dispatchedQuantity
    WHERE businessId = :businessId AND transferItemId = :transferItemId
    """,
  )
  suspend fun updateItemDispatched(
    businessId: String,
    transferItemId: String,
    dispatchedQuantity: Int,
  )

  @Query(
    """
    UPDATE stock_transfer_items
    SET receivedQuantity = :receivedQuantity,
        discrepancyQuantity = :discrepancyQuantity
    WHERE businessId = :businessId AND transferItemId = :transferItemId
    """,
  )
  suspend fun updateItemReceived(
    businessId: String,
    transferItemId: String,
    receivedQuantity: Int,
    discrepancyQuantity: Int,
  )
}

@Dao
interface RefundDao {
  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertRefund(refund: RefundEntity)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertRefundItems(items: List<RefundItemEntity>)

  @Query(
    """
    SELECT * FROM refunds
    WHERE businessId = :businessId AND idempotencyKey = :idempotencyKey
    LIMIT 1
    """,
  )
  suspend fun findByIdempotencyKey(businessId: String, idempotencyKey: String): RefundEntity?

  @Query(
    """
    SELECT * FROM refunds
    WHERE businessId = :businessId AND originalSaleId = :saleId
    ORDER BY createdAtEpochMs ASC
    """,
  )
  suspend fun getRefundsForSale(businessId: String, saleId: String): List<RefundEntity>

  @Query(
    """
    SELECT * FROM refund_items
    WHERE businessId = :businessId AND refundId = :refundId
    ORDER BY refundItemId ASC
    """,
  )
  suspend fun getRefundItems(businessId: String, refundId: String): List<RefundItemEntity>

  @Query(
    """
    SELECT COALESCE(SUM(ri.refundedQuantity), 0)
    FROM refund_items ri
    INNER JOIN refunds r ON r.refundId = ri.refundId
    WHERE r.businessId = :businessId AND ri.originalSaleItemId = :saleItemId
    """,
  )
  suspend fun getAlreadyRefundedQuantityForLine(businessId: String, saleItemId: String): Int

  @Query(
    """
    SELECT COALESCE(SUM(ri.refundedAmountMinor), 0)
    FROM refund_items ri
    INNER JOIN refunds r ON r.refundId = ri.refundId
    WHERE r.businessId = :businessId AND ri.originalSaleItemId = :saleItemId
    """,
  )
  suspend fun getAlreadyRefundedMinorForLine(businessId: String, saleItemId: String): Long

  @Query(
    """
    SELECT COALESCE(SUM(totalRefundMinor), 0)
    FROM refunds
    WHERE businessId = :businessId AND originalSaleId = :saleId
    """,
  )
  suspend fun getTotalRefundedForSale(businessId: String, saleId: String): Long

  @Query(
    """
    SELECT * FROM refunds
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs DESC, refundId DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentRefunds(businessId: String, limit: Int = 50): List<RefundEntity>

  @Query("SELECT COUNT(*) FROM refunds WHERE businessId = :businessId")
  suspend fun countAll(businessId: String): Int
}

@Dao
interface AuditAndEventDao {
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertAuditLog(entry: SecurityAuditLogEntity): Long

  @Query(
    """
    SELECT * FROM security_audit_logs
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs DESC, auditId DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentAuditLogs(businessId: String, limit: Int = 100): List<SecurityAuditLogEntity>

  @Query(
    """
    SELECT * FROM security_audit_logs
    WHERE businessId = :businessId AND outcome = 'DENIED'
    ORDER BY createdAtEpochMs DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentDeniedAuditLogs(businessId: String, limit: Int = 100): List<SecurityAuditLogEntity>

  @Query("SELECT COUNT(*) FROM security_audit_logs WHERE businessId = :businessId")
  suspend fun countAuditLogs(businessId: String): Int

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertBusinessEvent(event: BusinessEventEntity): Long

  @Query(
    """
    SELECT * FROM business_events
    WHERE businessId = :businessId AND idempotencyKey = :idempotencyKey
    LIMIT 1
    """,
  )
  suspend fun findEventByIdempotencyKey(
    businessId: String,
    idempotencyKey: String,
  ): BusinessEventEntity?

  @Query(
    """
    SELECT * FROM business_events
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs DESC, eventId DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentBusinessEvents(businessId: String, limit: Int = 100): List<BusinessEventEntity>

  @Query("SELECT COUNT(*) FROM business_events WHERE businessId = :businessId")
  suspend fun countBusinessEvents(businessId: String): Int
}

@Dao
interface SyncMetadataDao {
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertPendingSequence(entry: OwnerV2PendingSequenceEntity)

  @Query(
    """
    SELECT * FROM owner_v2_pending_sequences
    WHERE businessId = :businessId AND clientTransactionId = :clientTxId
    LIMIT 1
    """,
  )
  suspend fun getPendingSequence(businessId: String, clientTxId: String): OwnerV2PendingSequenceEntity?

  @Query("SELECT * FROM owner_v2_pending_sequences WHERE businessId = :businessId")
  suspend fun getAllPendingSequences(businessId: String): List<OwnerV2PendingSequenceEntity>

  @Query("DELETE FROM owner_v2_pending_sequences WHERE businessId = :businessId AND clientTransactionId = :clientTxId")
  suspend fun deletePendingSequence(businessId: String, clientTxId: String)

  @Query("DELETE FROM owner_v2_pending_sequences WHERE businessId = :businessId")
  suspend fun clearPendingSequences(businessId: String)

  @Query("SELECT COUNT(*) FROM owner_v2_pending_sequences WHERE businessId = :businessId")
  suspend fun countPendingSequences(businessId: String): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertImageSyncMeta(entry: ProductImageSyncMetaEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertImageSyncMetaBatch(entries: List<ProductImageSyncMetaEntity>)

  @Query(
    """
    SELECT imageUpdatedAtMs FROM product_image_sync_meta
    WHERE businessId = :businessId AND productId = :productId
    LIMIT 1
    """,
  )
  suspend fun getImageUpdatedAtMs(businessId: String, productId: String): Long?

  @Query("DELETE FROM product_image_sync_meta WHERE businessId = :businessId AND productId = :productId")
  suspend fun deleteImageSyncMeta(businessId: String, productId: String)

  @Query("DELETE FROM product_image_sync_meta WHERE businessId = :businessId")
  suspend fun clearImageSyncMeta(businessId: String)

  @Query("SELECT COUNT(*) FROM product_image_sync_meta WHERE businessId = :businessId")
  suspend fun countImageSyncMeta(businessId: String): Int

  @Query(
    """
    SELECT * FROM daily_sales_rollups
    WHERE businessId = :businessId AND dayKey = :dayKey AND currencyCode = :currencyCode
    LIMIT 1
    """,
  )
  suspend fun getDailyRollup(
    businessId: String,
    dayKey: String,
    currencyCode: String,
  ): DailySalesRollupEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertRollup(rollup: DailySalesRollupEntity)

  @Transaction
  suspend fun incrementDailySaleRollup(
    businessId: String,
    dayKey: String,
    currencyCode: String,
    grossMinor: Long,
    discountMinor: Long,
    taxMinor: Long,
    itemsSold: Long,
    updatedAtEpochMs: Long,
  ) {
    val existing = getDailyRollup(businessId, dayKey, currencyCode)
    val next = if (existing == null) {
      DailySalesRollupEntity(
        businessId = businessId,
        dayKey = dayKey,
        currencyCode = currencyCode,
        transactionCount = 1L,
        grossSalesMinor = grossMinor,
        discountTotalMinor = discountMinor,
        taxTotalMinor = taxMinor,
        refundCount = 0L,
        refundTotalMinor = 0L,
        netSalesMinor = grossMinor,
        totalItemsSold = itemsSold,
        updatedAtEpochMs = updatedAtEpochMs,
      )
    } else {
      existing.copy(
        transactionCount = existing.transactionCount + 1L,
        grossSalesMinor = existing.grossSalesMinor + grossMinor,
        discountTotalMinor = existing.discountTotalMinor + discountMinor,
        taxTotalMinor = existing.taxTotalMinor + taxMinor,
        netSalesMinor = existing.netSalesMinor + grossMinor,
        totalItemsSold = existing.totalItemsSold + itemsSold,
        updatedAtEpochMs = updatedAtEpochMs,
      )
    }
    upsertRollup(next)
  }

  @Transaction
  suspend fun incrementDailyRefundRollup(
    businessId: String,
    dayKey: String,
    currencyCode: String,
    refundMinor: Long,
    updatedAtEpochMs: Long,
  ) {
    val existing = getDailyRollup(businessId, dayKey, currencyCode)
    val next = if (existing == null) {
      DailySalesRollupEntity(
        businessId = businessId,
        dayKey = dayKey,
        currencyCode = currencyCode,
        transactionCount = 0L,
        grossSalesMinor = 0L,
        discountTotalMinor = 0L,
        taxTotalMinor = 0L,
        refundCount = 1L,
        refundTotalMinor = refundMinor,
        netSalesMinor = -refundMinor,
        totalItemsSold = 0L,
        updatedAtEpochMs = updatedAtEpochMs,
      )
    } else {
      existing.copy(
        refundCount = existing.refundCount + 1L,
        refundTotalMinor = existing.refundTotalMinor + refundMinor,
        netSalesMinor = existing.netSalesMinor - refundMinor,
        updatedAtEpochMs = updatedAtEpochMs,
      )
    }
    upsertRollup(next)
  }

  @Query(
    """
    SELECT * FROM daily_sales_rollups
    WHERE businessId = :businessId AND currencyCode = :currencyCode
      AND dayKey BETWEEN :fromDayKey AND :toDayKey
    ORDER BY dayKey ASC
    """,
  )
  suspend fun getDailyRollups(
    businessId: String,
    currencyCode: String,
    fromDayKey: String,
    toDayKey: String,
  ): List<DailySalesRollupEntity>

  @Query("SELECT * FROM daily_sales_rollups WHERE businessId = :businessId ORDER BY dayKey DESC LIMIT :limit")
  fun observeRecentRollups(businessId: String, limit: Int = 30): Flow<List<DailySalesRollupEntity>>

  @Query("DELETE FROM daily_sales_rollups WHERE businessId = :businessId")
  suspend fun clearRollupsForBusiness(businessId: String)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertRollups(rollups: List<DailySalesRollupEntity>)
}
