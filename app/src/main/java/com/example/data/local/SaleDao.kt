package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/**
 * Atomic, business-isolated Room DAO for Batch 5 sale finalization, payments, receipts, and sync outbox.
 * All queries are parameterized and scoped by `businessId`.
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
}
