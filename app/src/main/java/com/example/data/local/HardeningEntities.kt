package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Business-isolated customer directory with normalized phone lookup for fast deduplication & merge.
 */
@Entity(
  tableName = "customers",
  indices = [
    Index(value = ["businessId", "phoneNormalized"]),
    Index(value = ["businessId", "nameLower"]),
    Index(value = ["businessId", "lastVisitAtEpochMs"]),
    Index(value = ["businessId", "status"]),
  ],
)
data class CustomerEntity(
  @PrimaryKey val customerId: String,
  val businessId: String,
  val fullName: String,
  val nameLower: String,
  val phoneRaw: String,
  val phoneNormalized: String,
  val email: String? = null,
  val notes: String? = null,
  val totalSpentMinor: Long = 0L,
  val visitCount: Int = 0,
  val lastVisitAtEpochMs: Long? = null,
  val status: String = CustomerStatus.ACTIVE,
  val mergedIntoCustomerId: String? = null,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
)

object CustomerStatus {
  const val ACTIVE = "ACTIVE"
  const val MERGED = "MERGED"
  const val ARCHIVED = "ARCHIVED"
}

/**
 * Append-only inventory movement ledger tracing every stock change across the 3-year lifecycle.
 * Strictly isolated by [businessId] and protected against duplicates via [idempotencyKey].
 */
@Entity(
  tableName = "inventory_movements",
  indices = [
    Index(value = ["businessId", "idempotencyKey"], unique = true),
    Index(value = ["businessId", "productId", "createdAtEpochMs"]),
    Index(value = ["businessId", "movementType", "createdAtEpochMs"]),
    Index(value = ["businessId", "sourceTransactionId"]),
  ],
)
data class InventoryMovementEntity(
  @PrimaryKey val movementId: String,
  val businessId: String,
  val productId: String,
  val movementType: String,
  val quantityDelta: Int,
  val quantityBefore: Int,
  val quantityAfter: Int,
  val unitLabel: String = "unit",
  val sourceTransactionType: String,
  val sourceTransactionId: String,
  val staffId: String,
  val staffName: String,
  val reason: String,
  val idempotencyKey: String,
  val createdAtEpochMs: Long,
)

object InventoryMovementType {
  const val OPENING_STOCK = "OPENING_STOCK"
  const val PURCHASE_RECEIVED = "PURCHASE_RECEIVED"
  const val POS_SALE = "POS_SALE"
  const val QR_ORDER_SETTLEMENT = "QR_ORDER_SETTLEMENT"
  const val ADJUSTMENT = "ADJUSTMENT"
  const val WASTE_DAMAGED = "WASTE_DAMAGED"
  const val RETURN = "RETURN"
  const val TRANSFER_IN = "TRANSFER_IN"
  const val TRANSFER_OUT = "TRANSFER_OUT"
  const val REVERSAL_CORRECTION = "REVERSAL_CORRECTION"
}

/**
 * Auditable stock transfer header supporting create, authorize, dispatch, receive/partial receive,
 * reject, and reverse workflows with strict idempotency.
 */
@Entity(
  tableName = "stock_transfers",
  indices = [
    Index(value = ["businessId", "idempotencyKey"], unique = true),
    Index(value = ["businessId", "status", "createdAtEpochMs"]),
    Index(value = ["businessId", "transferReference"], unique = true),
  ],
)
data class StockTransferEntity(
  @PrimaryKey val transferId: String,
  val transferReference: String,
  val businessId: String,
  val idempotencyKey: String,
  val sourceLocationId: String,
  val destinationLocationId: String,
  val status: String,
  val requestedByStaffId: String,
  val requestedByStaffName: String,
  val authorizedByStaffId: String? = null,
  val authorizedByStaffName: String? = null,
  val dispatchedByStaffId: String? = null,
  val receivedByStaffId: String? = null,
  val notes: String = "",
  val rejectionReason: String? = null,
  val createdAtEpochMs: Long,
  val authorizedAtEpochMs: Long? = null,
  val dispatchedAtEpochMs: Long? = null,
  val receivedAtEpochMs: Long? = null,
  val updatedAtEpochMs: Long,
)

object StockTransferStatus {
  const val DRAFT = "DRAFT"
  const val AUTHORIZED = "AUTHORIZED"
  const val DISPATCHED = "DISPATCHED"
  const val PARTIALLY_RECEIVED = "PARTIALLY_RECEIVED"
  const val RECEIVED = "RECEIVED"
  const val REJECTED = "REJECTED"
  const val REVERSED = "REVERSED"
}

@Entity(
  tableName = "stock_transfer_items",
  foreignKeys = [
    ForeignKey(
      entity = StockTransferEntity::class,
      parentColumns = ["transferId"],
      childColumns = ["transferId"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [
    Index(value = ["transferId"]),
    Index(value = ["businessId", "transferId"]),
    Index(value = ["businessId", "productId"]),
  ],
)
data class StockTransferItemEntity(
  @PrimaryKey val transferItemId: String,
  val transferId: String,
  val businessId: String,
  val productId: String,
  val productNameSnapshot: String,
  val requestedQuantity: Int,
  val dispatchedQuantity: Int = 0,
  val receivedQuantity: Int = 0,
  val discrepancyQuantity: Int = 0,
  val unitLabel: String = "unit",
  val notes: String = "",
)

/**
 * Immutable refund / void reversal header referencing the original sale and payment.
 * Original sales and payments are NEVER overwritten or deleted.
 */
@Entity(
  tableName = "refunds",
  foreignKeys = [
    ForeignKey(
      entity = LocalSaleEntity::class,
      parentColumns = ["saleId"],
      childColumns = ["originalSaleId"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [
    Index(value = ["businessId", "idempotencyKey"], unique = true),
    Index(value = ["businessId", "originalSaleId", "createdAtEpochMs"]),
    Index(value = ["businessId", "createdAtEpochMs"]),
    Index(value = ["businessId", "recordType"]),
    Index(value = ["originalSaleId"]),
  ],
)
data class RefundEntity(
  @PrimaryKey val refundId: String,
  val refundReference: String,
  val businessId: String,
  val idempotencyKey: String,
  val originalSaleId: String,
  val originalPaymentId: String,
  val recordType: String, // "FULL_REFUND", "PARTIAL_REFUND", "VOID"
  val currencyCode: String,
  val totalRefundMinor: Long,
  val taxRefundMinor: Long = 0L,
  val reason: String,
  val authorizedByStaffId: String,
  val authorizedByStaffName: String,
  val deviceId: String,
  val syncStatus: String = "PENDING",
  val createdAtEpochMs: Long,
)

object RefundRecordType {
  const val FULL_REFUND = "FULL_REFUND"
  const val PARTIAL_REFUND = "PARTIAL_REFUND"
  const val VOID = "VOID"
}

@Entity(
  tableName = "refund_items",
  foreignKeys = [
    ForeignKey(
      entity = RefundEntity::class,
      parentColumns = ["refundId"],
      childColumns = ["refundId"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [
    Index(value = ["refundId"]),
    Index(value = ["businessId", "originalSaleItemId"]),
  ],
)
data class RefundItemEntity(
  @PrimaryKey val refundItemId: String,
  val refundId: String,
  val businessId: String,
  val originalSaleItemId: String,
  val productId: String,
  val productNameSnapshot: String,
  val refundedQuantity: Int,
  val refundedAmountMinor: Long,
  val taxAllocationRefundMinor: Long = 0L,
  val restoreStock: Boolean = true,
)

/**
 * Append-only security & sensitive-operation audit log.
 * STRICT RULE: NEVER store PINs, passwords, tokens, private keys, or full payment credentials.
 */
@Entity(
  tableName = "security_audit_logs",
  indices = [
    Index(value = ["businessId", "createdAtEpochMs"]),
    Index(value = ["businessId", "actionType", "createdAtEpochMs"]),
    Index(value = ["businessId", "actorStaffId", "createdAtEpochMs"]),
  ],
)
data class SecurityAuditLogEntity(
  @PrimaryKey val auditId: String,
  val businessId: String,
  val actorStaffId: String,
  val actorRole: String,
  val actorName: String,
  val deviceId: String,
  val actionType: String,
  val outcome: String, // "SUCCESS", "DENIED", "FAILED"
  val sourceEntityType: String = "",
  val sourceEntityId: String = "",
  val redactedDetails: String = "",
  val createdAtEpochMs: Long,
)

/**
 * Immutable local business event ledger designed for reliable offline replay and future sync.
 */
@Entity(
  tableName = "business_events",
  indices = [
    Index(value = ["businessId", "idempotencyKey"], unique = true),
    Index(value = ["businessId", "eventType", "createdAtEpochMs"]),
    Index(value = ["businessId", "sourceTransactionId"]),
    Index(value = ["businessId", "createdAtEpochMs"]),
  ],
)
data class BusinessEventEntity(
  @PrimaryKey val eventId: String,
  val businessId: String,
  val deviceId: String,
  val eventType: String,
  val sourceTransactionId: String,
  val idempotencyKey: String,
  val schemaVersion: Int = 1,
  val payloadJson: String,
  val syncStatus: String = "PENDING",
  val createdAtEpochMs: Long,
)

/**
 * Durable Room storage replacing unbounded SharedPreferences JSON for Owner v2 pending sale sequences.
 */
@Entity(
  tableName = "owner_v2_pending_sequences",
  indices = [
    Index(value = ["businessId", "createdAtEpochMs"]),
  ],
)
data class OwnerV2PendingSequenceEntity(
  @PrimaryKey val clientTransactionId: String,
  val businessId: String,
  val sequenceNumber: Long,
  val createdAtEpochMs: Long,
)

/**
 * Durable Room storage replacing unbounded SharedPreferences `img_ts_*` entries.
 */
@Entity(
  tableName = "product_image_sync_meta",
  primaryKeys = ["businessId", "productId"],
  indices = [
    Index(value = ["businessId", "updatedAtMs"]),
  ],
)
data class ProductImageSyncMetaEntity(
  val businessId: String,
  val productId: String,
  val imageUpdatedAtMs: Long,
  val contentSha256: String? = null,
  val updatedAtMs: Long,
)

/**
 * Rebuildable daily sales rollup projection for fast multi-year dashboards without scanning millions of rows.
 */
@Entity(
  tableName = "daily_sales_rollups",
  primaryKeys = ["businessId", "dayKey", "currencyCode"],
  indices = [
    Index(value = ["businessId", "currencyCode", "dayKey"]),
  ],
)
data class DailySalesRollupEntity(
  val businessId: String,
  /** UTC or business-local calendar day in `YYYY-MM-DD` format for lexicographic range queries. */
  val dayKey: String,
  val currencyCode: String,
  val transactionCount: Long = 0L,
  val grossSalesMinor: Long = 0L,
  val discountTotalMinor: Long = 0L,
  val taxTotalMinor: Long = 0L,
  val refundCount: Long = 0L,
  val refundTotalMinor: Long = 0L,
  val netSalesMinor: Long = 0L,
  @ColumnInfo(defaultValue = "0")
  val totalItemsSold: Long = 0L,
  val updatedAtEpochMs: Long,
)
