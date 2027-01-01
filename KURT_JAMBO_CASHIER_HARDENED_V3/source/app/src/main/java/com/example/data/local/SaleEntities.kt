package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Immutable local finalized sale header scoped strictly to [businessId].
 * Zero PINs, passwords, tokens, or card secrets are stored here.
 */
@Entity(
  tableName = "sales",
  indices = [
    Index(value = ["idempotencyKey"], unique = true),
    Index(value = ["localReference"], unique = true),
    Index(value = ["businessId", "createdAtEpochMs"]),
    Index(value = ["businessId", "syncStatus"]),
    Index(value = ["businessId", "cashierId", "createdAtEpochMs"]),
    Index(value = ["businessId", "currencyCode", "createdAtEpochMs"]),
    Index(value = ["businessId", "shiftId", "createdAtEpochMs"]),
    Index(value = ["businessId", "customerId", "createdAtEpochMs"]),
    Index(value = ["businessId", "localReferenceLower"]),
  ],
)
data class LocalSaleEntity(
  @PrimaryKey val saleId: String,
  val idempotencyKey: String,
  val localReference: String,
  val businessId: String,
  val cashierId: String,
  val cashierDisplayName: String,
  val sessionSource: String,
  val createdAtEpochMs: Long,
  val currencyCode: String,
  val currencyFractionDigits: Int,
  val subtotalMinor: Long,
  val discountAmountMinor: Long,
  val discountLabel: String?,
  val taxableBaseMinor: Long,
  val taxAmountMinor: Long,
  val taxMode: String?,
  val taxRateBasisPoints: Int?,
  val taxLabel: String?,
  val grandTotalMinor: Long,
  val roundingMode: String,
  val saleStatus: String,
  val syncStatus: String,
  val isProvisionalReference: Boolean,
  val receiptCreatedAtEpochMs: Long,
  val ownerReference: String? = null,
  val shiftId: String? = null,
  val customerId: String? = null,
  val localReferenceLower: String? = null,
)

/**
 * Immutable line-item snapshot belonging to a finalized [LocalSaleEntity].
 * Subsequent catalog price or name edits never mutate these records.
 */
@Entity(
  tableName = "sale_items",
  foreignKeys = [
    ForeignKey(
      entity = LocalSaleEntity::class,
      parentColumns = ["saleId"],
      childColumns = ["saleId"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [
    Index(value = ["saleId"]),
    Index(value = ["businessId", "saleId"]),
  ],
)
data class LocalSaleItemEntity(
  @PrimaryKey val saleItemId: String,
  val saleId: String,
  val businessId: String,
  val productId: String,
  val productNameSnapshot: String,
  val productCodeSnapshot: String?,
  val categoryNameSnapshot: String,
  val configurationSummary: String,
  val encodedSelectedOptions: String,
  val quantity: Int,
  val unitPriceSnapshotMinor: Long,
  val lineSubtotalMinor: Long,
  val discountAllocationMinor: Long,
  val taxAllocationMinor: Long,
  val finalLineTotalMinor: Long,
  val isTaxable: Boolean,
  val costPriceSnapshotMinor: Long? = null,
  @androidx.room.ColumnInfo(defaultValue = "0")
  val isWeightBased: Boolean = false,
  val weightGrams: Long? = null,
  val weightLabel: String? = null,
)

/**
 * Immutable local payment record linked to a finalized [LocalSaleEntity].
 * Never stores sensitive card numbers, CVVs, or credentials.
 */
@Entity(
  tableName = "payments",
  foreignKeys = [
    ForeignKey(
      entity = LocalSaleEntity::class,
      parentColumns = ["saleId"],
      childColumns = ["saleId"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [
    Index(value = ["saleId"]),
    Index(value = ["businessId", "saleId"]),
    Index(value = ["localPaymentReference"], unique = true),
  ],
)
data class LocalPaymentEntity(
  @PrimaryKey val paymentId: String,
  val saleId: String,
  val businessId: String,
  val method: String,
  val amountDueMinor: Long,
  val amountReceivedMinor: Long,
  val changeDueMinor: Long,
  val currencyCode: String,
  val paymentStatus: String,
  val localPaymentReference: String,
  val providerReference: String?,
  val createdAtEpochMs: Long,
)

/**
 * Durable local sync outbox entry awaiting future authenticated Owner synchronization (Batch 7).
 */
@Entity(
  tableName = "sync_outbox",
  indices = [
    Index(value = ["idempotencyKey"], unique = true),
    Index(value = ["businessId", "status", "createdAtEpochMs"]),
    Index(value = ["businessId", "entityId"]),
  ],
)
data class LocalSyncOutboxEntity(
  @PrimaryKey val outboxId: String,
  val businessId: String,
  val entityType: String,
  val entityId: String,
  val idempotencyKey: String,
  val operationType: String,
  val payloadSummary: String,
  val status: String,
  val attemptCount: Int,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
  val ownerAckTimestampMs: Long? = null,
  val lastRejectionCode: String? = null,
  val lastRejectionReason: String? = null,
)
