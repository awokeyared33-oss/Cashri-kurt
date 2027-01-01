package com.example.data.qr

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "qr_dining_tables",
  indices = [
    Index(value = ["businessId", "isActive", "displayName"]),
    Index(value = ["businessId", "assignedWaiterId"]),
  ],
)
data class QrDiningTableEntity(
  @PrimaryKey val tableId: String,
  val businessId: String,
  val displayName: String,
  val zoneLabel: String,
  val qrTokenSecret: String,
  val qrVersion: Int,
  val isActive: Boolean,
  val assignedWaiterId: String?,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
)

@Entity(
  tableName = "qr_customer_sessions",
  indices = [
    Index(value = ["tokenHashSha256"], unique = true),
    Index(value = ["businessId", "customerPhone"]),
    Index(value = ["businessId", "customerPhoneNormalized"]),
    Index(value = ["businessId", "expiresAtEpochMs"]),
  ],
)
data class QrCustomerSessionEntity(
  @PrimaryKey val sessionId: String,
  val businessId: String,
  /** Stores ONLY SHA-256 hex hash of the opaque customer sessionToken. Raw token never stored. */
  val tokenHashSha256: String,
  val customerId: String,
  val customerName: String,
  val customerPhone: String,
  val lastTableId: String,
  val previousOrderCount: Int,
  val createdAtEpochMs: Long,
  val expiresAtEpochMs: Long,
  val lastActiveAtEpochMs: Long,
  @androidx.room.ColumnInfo(defaultValue = "")
  val customerPhoneNormalized: String = "",
)

@Entity(
  tableName = "qr_customer_orders",
  indices = [
    Index(value = ["businessId", "idempotencyKey"], unique = true),
    Index(value = ["businessId", "status", "createdAtEpochMs"]),
    Index(value = ["businessId", "tableId", "createdAtEpochMs"]),
    Index(value = ["businessId", "sessionId", "createdAtEpochMs"]),
    Index(value = ["businessId", "assignedWaiterId", "status"]),
    Index(value = ["businessId", "paymentStatus", "status", "createdAtEpochMs"]),
  ],
)
data class QrCustomerOrderEntity(
  @PrimaryKey val orderId: String,
  val businessId: String,
  val tableId: String,
  val tableNameSnapshot: String,
  val qrVersion: Int,
  val sessionId: String,
  val customerId: String,
  val customerName: String,
  val customerPhone: String,
  val idempotencyKey: String,
  val status: String,
  val paymentStatus: String,
  val currencyCode: String,
  val subtotalMinor: Long,
  val totalMinor: Long,
  val notes: String,
  val assignedWaiterId: String?,
  val paymentReportedByWaiter: Boolean,
  val reportedPaymentMethod: String?,
  val reportedAmountMinor: Long?,
  val reportedPaymentNote: String?,
  val reportedByStaffId: String?,
  val reportedByStaffName: String?,
  val reportedAtEpochMs: Long?,
  val linkedSaleId: String?,
  val linkedLocalReference: String?,
  val inventoryDeducted: Boolean,
  val lastUpdatedByStaffName: String?,
  val lastUpdatedByDeviceId: String?,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
  @androidx.room.ColumnInfo(defaultValue = "0")
  val taxAmountMinor: Long = 0L,
  val taxMode: String? = null,
  @androidx.room.ColumnInfo(defaultValue = "0")
  val taxRateBasisPoints: Int = 0,
  val taxLabel: String? = null,
)

@Entity(
  tableName = "qr_customer_order_items",
  foreignKeys = [
    ForeignKey(
      entity = QrCustomerOrderEntity::class,
      parentColumns = ["orderId"],
      childColumns = ["orderId"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [
    Index(value = ["orderId"]),
    Index(value = ["businessId", "orderId"]),
  ],
)
data class QrCustomerOrderItemEntity(
  @PrimaryKey val itemId: String,
  val orderId: String,
  val businessId: String,
  val productId: String,
  val productNameSnapshot: String,
  val categoryIdSnapshot: String,
  val unitLabelSnapshot: String,
  val isWeightBased: Boolean,
  val quantity: Int,
  val weightKg: Double,
  val unitPriceSnapshotMinor: Long,
  val lineTotalMinor: Long,
  val cookingStyle: String,
  val specialNotes: String,
  val isTaxable: Boolean,
  val weightGrams: Long? = null,
)

@Entity(
  tableName = "qr_order_audit_events",
  foreignKeys = [
    ForeignKey(
      entity = QrCustomerOrderEntity::class,
      parentColumns = ["orderId"],
      childColumns = ["orderId"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [
    Index(value = ["orderId", "createdAtEpochMs"]),
    Index(value = ["businessId", "createdAtEpochMs"]),
  ],
)
data class QrOrderAuditEventEntity(
  @PrimaryKey val eventId: String,
  val orderId: String,
  val businessId: String,
  val fromStatus: String,
  val toStatus: String,
  val actorRole: String,
  val actorStaffId: String,
  val actorName: String,
  val deviceId: String,
  val note: String,
  val createdAtEpochMs: Long,
)

/**
 * Local staff directory supporting both Cashier and Waiter accounts inside the single APK.
 * PINs are strictly PBKDF2-HMAC-SHA256 salted hashes; zero plaintext PINs are ever persisted.
 */
@Entity(
  tableName = "local_staff_accounts",
  indices = [
    Index(value = ["businessId", "role", "isActive"]),
  ],
)
data class LocalStaffAccountEntity(
  @PrimaryKey val staffId: String,
  val businessId: String,
  val displayName: String,
  val role: String,
  val pinAlgorithm: String,
  val pinIterations: Int,
  val pinSaltHex: String,
  val pinHashHex: String,
  val assignedTableIdsCsv: String,
  val isActive: Boolean,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
)

/**
 * Durable server-side staff session records for remote Waiter devices talking over local Wi-Fi.
 * Stores ONLY SHA-256 hash of the session token.
 */
@Entity(
  tableName = "local_staff_sessions",
  indices = [
    Index(value = ["tokenHashSha256"], unique = true),
    Index(value = ["businessId", "staffId"]),
    Index(value = ["expiresAtEpochMs"]),
  ],
)
data class LocalStaffSessionEntity(
  @PrimaryKey val sessionId: String,
  val businessId: String,
  val staffId: String,
  val displayName: String,
  val role: String,
  val tokenHashSha256: String,
  val deviceId: String,
  val createdAtEpochMs: Long,
  val expiresAtEpochMs: Long,
)

@Entity(
  tableName = "qr_server_settings",
)
data class QrServerSettingsEntity(
  @PrimaryKey val businessId: String,
  val staffTokenHashSha256: String,
  val hostEnabled: Boolean,
  val preferredPort: Int,
  val businessNameEnglish: String,
  val businessNameAmharic: String,
  val updatedAtEpochMs: Long,
)
