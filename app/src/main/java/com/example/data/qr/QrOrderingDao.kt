package com.example.data.qr

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface QrOrderingDao {

  // --- Dining Tables ---

  @Query(
    """
    SELECT * FROM qr_dining_tables
    WHERE businessId = :businessId
    ORDER BY isActive DESC, displayName COLLATE NOCASE ASC
    """,
  )
  fun observeTables(businessId: String): Flow<List<QrDiningTableEntity>>

  @Query(
    """
    SELECT * FROM qr_dining_tables
    WHERE businessId = :businessId
    ORDER BY isActive DESC, displayName COLLATE NOCASE ASC
    """,
  )
  suspend fun getTables(businessId: String): List<QrDiningTableEntity>

  @Query(
    """
    SELECT * FROM qr_dining_tables
    WHERE businessId = :businessId AND tableId = :tableId
    LIMIT 1
    """,
  )
  suspend fun getTable(businessId: String, tableId: String): QrDiningTableEntity?

  @Query(
    """
    SELECT * FROM qr_dining_tables
    WHERE tableId = :tableId
    LIMIT 1
    """,
  )
  suspend fun getTableByIdAnyBusiness(tableId: String): QrDiningTableEntity?

  @Query(
    """
    SELECT COUNT(*) FROM qr_dining_tables
    WHERE businessId = :businessId
    """,
  )
  suspend fun getTableCount(businessId: String): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTable(table: QrDiningTableEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTables(tables: List<QrDiningTableEntity>)

  @Transaction
  suspend fun upsertTablesAtomically(tables: List<QrDiningTableEntity>) {
    if (tables.isNotEmpty()) {
      upsertTables(tables)
    }
  }

  @Query(
    """
    UPDATE qr_dining_tables
    SET qrTokenSecret = :newSecret, qrVersion = :newVersion, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND tableId = :tableId
    """,
  )
  suspend fun rotateTableSecret(
    businessId: String,
    tableId: String,
    newSecret: String,
    newVersion: Int,
    updatedAtEpochMs: Long,
  )

  @Query(
    """
    UPDATE qr_dining_tables
    SET isActive = :isActive, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND tableId = :tableId
    """,
  )
  suspend fun setTableActive(
    businessId: String,
    tableId: String,
    isActive: Boolean,
    updatedAtEpochMs: Long,
  )

  @Query(
    """
    UPDATE qr_dining_tables
    SET assignedWaiterId = :waiterId, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND tableId = :tableId
    """,
  )
  suspend fun assignWaiterToTable(
    businessId: String,
    tableId: String,
    waiterId: String?,
    updatedAtEpochMs: Long,
  )

  // --- Customer Sessions ---

  @Query(
    """
    SELECT * FROM qr_customer_sessions
    WHERE businessId = :businessId AND tokenHashSha256 = :tokenHash
    LIMIT 1
    """,
  )
  suspend fun findCustomerSessionByTokenHash(
    businessId: String,
    tokenHash: String,
  ): QrCustomerSessionEntity?

  @Query(
    """
    SELECT * FROM qr_customer_sessions
    WHERE businessId = :businessId AND customerPhone = :phone
    ORDER BY lastActiveAtEpochMs DESC
    LIMIT 1
    """,
  )
  suspend fun findLatestCustomerSessionByPhone(
    businessId: String,
    phone: String,
  ): QrCustomerSessionEntity?

  @Query(
    """
    SELECT * FROM qr_customer_sessions
    WHERE businessId = :businessId AND customerPhoneNormalized = :phoneNormalized AND :phoneNormalized != ''
    ORDER BY lastActiveAtEpochMs DESC
    LIMIT 1
    """,
  )
  suspend fun findLatestCustomerSessionByNormalizedPhone(
    businessId: String,
    phoneNormalized: String,
  ): QrCustomerSessionEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertCustomerSession(session: QrCustomerSessionEntity)

  @Query(
    """
    UPDATE qr_customer_sessions
    SET previousOrderCount = previousOrderCount + 1,
        lastTableId = :tableId,
        lastActiveAtEpochMs = :nowMs
    WHERE businessId = :businessId AND sessionId = :sessionId
    """,
  )
  suspend fun incrementSessionOrderCount(
    businessId: String,
    sessionId: String,
    tableId: String,
    nowMs: Long,
  )

  @Query(
    """
    SELECT COUNT(*) FROM qr_customer_orders
    WHERE businessId = :businessId AND customerId = :customerId
    """,
  )
  suspend fun countOrdersByCustomer(businessId: String, customerId: String): Int

  // --- Customer Orders & Items ---

  @Query(
    """
    SELECT * FROM qr_customer_orders
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs DESC
    LIMIT :limit
    """,
  )
  fun observeOrders(businessId: String, limit: Int = 200): Flow<List<QrCustomerOrderEntity>>

  @Query(
    """
    SELECT COUNT(*) FROM qr_customer_orders
    WHERE businessId = :businessId AND status = 'PENDING'
    """,
  )
  fun observePendingOrderCount(businessId: String): Flow<Int>

  @Query(
    """
    SELECT * FROM qr_customer_orders
    WHERE businessId = :businessId
    ORDER BY createdAtEpochMs DESC
    LIMIT :limit
    """,
  )
  suspend fun getOrders(businessId: String, limit: Int = 200): List<QrCustomerOrderEntity>

  @Query(
    """
    SELECT * FROM qr_customer_orders
    WHERE businessId = :businessId
      AND (:filterByStatus = 0 OR status IN (:statuses))
      AND (:waiterFilterId IS NULL OR assignedWaiterId IS NULL OR assignedWaiterId = :waiterFilterId)
    ORDER BY createdAtEpochMs DESC, orderId DESC
    LIMIT :limit
    """,
  )
  suspend fun getOrdersFiltered(
    businessId: String,
    filterByStatus: Boolean,
    statuses: List<String>,
    waiterFilterId: String?,
    limit: Int = 200,
  ): List<QrCustomerOrderEntity>

  @Query(
    """
    SELECT * FROM qr_customer_orders
    WHERE businessId = :businessId
      AND paymentStatus = 'UNPAID'
      AND status != 'CANCELLED'
      AND (
        :beforeCreatedAtEpochMs IS NULL
        OR createdAtEpochMs < :beforeCreatedAtEpochMs
        OR (createdAtEpochMs = :beforeCreatedAtEpochMs AND orderId < :beforeOrderId)
      )
    ORDER BY createdAtEpochMs DESC, orderId DESC
    LIMIT :limit
    """,
  )
  suspend fun getUnpaidActiveOrdersKeyset(
    businessId: String,
    beforeCreatedAtEpochMs: Long? = null,
    beforeOrderId: String = "",
    limit: Int = 500,
  ): List<QrCustomerOrderEntity>

  @Query(
    """
    SELECT * FROM qr_customer_orders
    WHERE businessId = :businessId
      AND paymentStatus = 'PAID'
      AND inventoryDeducted = 0
      AND linkedSaleId IS NOT NULL
      AND (
        :beforeCreatedAtEpochMs IS NULL
        OR createdAtEpochMs < :beforeCreatedAtEpochMs
        OR (createdAtEpochMs = :beforeCreatedAtEpochMs AND orderId < :beforeOrderId)
      )
    ORDER BY createdAtEpochMs DESC, orderId DESC
    LIMIT :limit
    """,
  )
  suspend fun getPaidOrdersPendingInventoryKeyset(
    businessId: String,
    beforeCreatedAtEpochMs: Long? = null,
    beforeOrderId: String = "",
    limit: Int = 500,
  ): List<QrCustomerOrderEntity>

  @Query(
    """
    SELECT * FROM qr_customer_orders
    WHERE businessId = :businessId AND orderId = :orderId
    LIMIT 1
    """,
  )
  suspend fun getOrder(businessId: String, orderId: String): QrCustomerOrderEntity?

  @Query(
    """
    SELECT * FROM qr_customer_orders
    WHERE businessId = :businessId AND idempotencyKey = :idempotencyKey
    LIMIT 1
    """,
  )
  suspend fun findOrderByIdempotencyKey(
    businessId: String,
    idempotencyKey: String,
  ): QrCustomerOrderEntity?

  @Query(
    """
    SELECT * FROM qr_customer_order_items
    WHERE businessId = :businessId AND orderId = :orderId
    ORDER BY itemId ASC
    """,
  )
  suspend fun getOrderItems(businessId: String, orderId: String): List<QrCustomerOrderItemEntity>

  @Query(
    """
    SELECT * FROM qr_customer_order_items
    WHERE businessId = :businessId AND orderId IN (:orderIds)
    ORDER BY itemId ASC
    """,
  )
  suspend fun getOrderItemsByOrderIds(
    businessId: String,
    orderIds: List<String>,
  ): List<QrCustomerOrderItemEntity>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertOrder(order: QrCustomerOrderEntity)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertOrderItems(items: List<QrCustomerOrderItemEntity>)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertAuditEvent(event: QrOrderAuditEventEntity)

  @Query(
    """
    SELECT * FROM qr_order_audit_events
    WHERE businessId = :businessId AND orderId = :orderId
    ORDER BY createdAtEpochMs ASC
    """,
  )
  suspend fun getAuditEvents(businessId: String, orderId: String): List<QrOrderAuditEventEntity>

  @Transaction
  suspend fun createOrderAtomically(
    order: QrCustomerOrderEntity,
    items: List<QrCustomerOrderItemEntity>,
    auditEvent: QrOrderAuditEventEntity,
  ) {
    insertOrder(order)
    insertOrderItems(items)
    insertAuditEvent(auditEvent)
    incrementSessionOrderCount(order.businessId, order.sessionId, order.tableId, order.createdAtEpochMs)
  }

  @Query(
    """
    UPDATE qr_customer_orders
    SET status = :newStatus,
        lastUpdatedByStaffName = :staffName,
        lastUpdatedByDeviceId = :deviceId,
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND orderId = :orderId AND status = :expectedCurrentStatus
    """,
  )
  suspend fun updateOrderStatusIfMatches(
    businessId: String,
    orderId: String,
    expectedCurrentStatus: String,
    newStatus: String,
    staffName: String,
    deviceId: String,
    updatedAtEpochMs: Long,
  ): Int

  @Transaction
  suspend fun advanceOrderStatusAtomically(
    businessId: String,
    orderId: String,
    expectedCurrentStatus: String,
    newStatus: String,
    auditEvent: QrOrderAuditEventEntity,
    staffName: String,
    deviceId: String,
    updatedAtEpochMs: Long,
  ): Boolean {
    val updated = updateOrderStatusIfMatches(
      businessId = businessId,
      orderId = orderId,
      expectedCurrentStatus = expectedCurrentStatus,
      newStatus = newStatus,
      staffName = staffName,
      deviceId = deviceId,
      updatedAtEpochMs = updatedAtEpochMs,
    )
    if (updated != 1) return false
    insertAuditEvent(auditEvent)
    return true
  }

  /**
   * Waiter payment report: records that Waiter reported receiving cash/transfer from customer.
   * NEVER sets paymentStatus = PAID and NEVER marks order COMPLETED.
   */
  @Query(
    """
    UPDATE qr_customer_orders
    SET paymentReportedByWaiter = 1,
        reportedPaymentMethod = :method,
        reportedAmountMinor = :amountMinor,
        reportedPaymentNote = :note,
        reportedByStaffId = :staffId,
        reportedByStaffName = :staffName,
        reportedAtEpochMs = :reportedAtEpochMs,
        updatedAtEpochMs = :reportedAtEpochMs
    WHERE businessId = :businessId AND orderId = :orderId AND paymentStatus = 'UNPAID'
    """,
  )
  suspend fun recordWaiterPaymentReport(
    businessId: String,
    orderId: String,
    method: String,
    amountMinor: Long,
    note: String,
    staffId: String,
    staffName: String,
    reportedAtEpochMs: Long,
  ): Int

  /**
   * Marks an order paid and linked to an immutable POS SaleTransaction.
   * Conditional on `paymentStatus = 'UNPAID'` so duplicate settlement calls never overwrite.
   */
  @Query(
    """
    UPDATE qr_customer_orders
    SET paymentStatus = 'PAID',
        status = 'COMPLETED',
        linkedSaleId = :saleId,
        linkedLocalReference = :localReference,
        lastUpdatedByStaffName = :staffName,
        lastUpdatedByDeviceId = :deviceId,
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId
      AND orderId = :orderId
      AND paymentStatus = 'UNPAID'
      AND status != 'CANCELLED'
    """,
  )
  suspend fun markOrderPaidAndCompleted(
    businessId: String,
    orderId: String,
    saleId: String,
    localReference: String,
    staffName: String,
    deviceId: String,
    updatedAtEpochMs: Long,
  ): Int

  /**
   * Atomic compare-and-swap flag ensuring inventory is deducted EXACTLY ONCE per QR order.
   */
  @Query(
    """
    UPDATE qr_customer_orders
    SET inventoryDeducted = 1, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND orderId = :orderId AND inventoryDeducted = 0
    """,
  )
  suspend fun claimInventoryDeduction(
    businessId: String,
    orderId: String,
    updatedAtEpochMs: Long,
  ): Int

  // --- Local Staff Accounts & Sessions ---

  @Query(
    """
    SELECT * FROM local_staff_accounts
    WHERE businessId = :businessId
    ORDER BY isActive DESC, role ASC, displayName COLLATE NOCASE ASC
    """,
  )
  fun observeStaffAccounts(businessId: String): Flow<List<LocalStaffAccountEntity>>

  @Query(
    """
    SELECT * FROM local_staff_accounts
    WHERE businessId = :businessId AND staffId = :staffId
    LIMIT 1
    """,
  )
  suspend fun getStaffAccount(businessId: String, staffId: String): LocalStaffAccountEntity?

  @Query(
    """
    SELECT * FROM local_staff_accounts
    WHERE businessId = :businessId AND isActive = 1
    ORDER BY role ASC, displayName COLLATE NOCASE ASC
    """,
  )
  suspend fun getActiveStaffAccounts(businessId: String): List<LocalStaffAccountEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertStaffAccount(account: LocalStaffAccountEntity)

  @Query(
    """
    UPDATE local_staff_accounts
    SET isActive = :isActive, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND staffId = :staffId
    """,
  )
  suspend fun setStaffAccountActive(
    businessId: String,
    staffId: String,
    isActive: Boolean,
    updatedAtEpochMs: Long,
  )

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertStaffSession(session: LocalStaffSessionEntity)

  @Query(
    """
    SELECT * FROM local_staff_sessions
    WHERE tokenHashSha256 = :tokenHash
    LIMIT 1
    """,
  )
  suspend fun findStaffSessionByTokenHash(tokenHash: String): LocalStaffSessionEntity?

  @Query("DELETE FROM local_staff_sessions WHERE expiresAtEpochMs < :nowMs")
  suspend fun deleteExpiredStaffSessions(nowMs: Long)

  @Query("DELETE FROM local_staff_sessions WHERE businessId = :businessId AND staffId = :staffId")
  suspend fun revokeStaffSessions(businessId: String, staffId: String)

  // --- Server Settings ---

  @Query("SELECT * FROM qr_server_settings WHERE businessId = :businessId LIMIT 1")
  suspend fun getServerSettings(businessId: String): QrServerSettingsEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertServerSettings(settings: QrServerSettingsEntity)
}
