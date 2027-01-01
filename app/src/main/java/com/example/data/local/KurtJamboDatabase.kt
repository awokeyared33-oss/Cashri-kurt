package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
  entities = [
    LocalProductCategoryEntity::class,
    LocalProductEntity::class,
    LocalSaleSummaryEntity::class,
    LocalCartHeaderEntity::class,
    LocalCartItemEntity::class,
    LocalSaleEntity::class,
    LocalSaleItemEntity::class,
    LocalPaymentEntity::class,
    LocalSyncOutboxEntity::class,
    LocalStaffProfileEntity::class,
    LocalShiftEntity::class,
    CustomerEntity::class,
    InventoryMovementEntity::class,
    StockTransferEntity::class,
    StockTransferItemEntity::class,
    RefundEntity::class,
    RefundItemEntity::class,
    SecurityAuditLogEntity::class,
    BusinessEventEntity::class,
    OwnerV2PendingSequenceEntity::class,
    ProductImageSyncMetaEntity::class,
    DailySalesRollupEntity::class,
  ],
  version = 8,
  exportSchema = true,
)
abstract class KurtJamboDatabase : RoomDatabase() {
  abstract fun catalogDao(): CatalogDao
  abstract fun cartDao(): CartDao
  abstract fun saleDao(): SaleDao
  abstract fun staffShiftDao(): StaffShiftDao
  abstract fun reportingDao(): ReportingDao
  abstract fun customerDao(): CustomerDao
  abstract fun inventoryMovementDao(): InventoryMovementDao
  abstract fun stockTransferDao(): StockTransferDao
  abstract fun refundDao(): RefundDao
  abstract fun auditAndEventDao(): AuditAndEventDao
  abstract fun syncMetadataDao(): SyncMetadataDao

  companion object {
    const val DATABASE_NAME = "kurt_jambo_cashier.db"

    /**
     * Explicit non-destructive migration from Batch 3 (v1) to Batch 4 (v2).
     * Creates business-isolated cart tables while preserving all existing catalog & sales data.
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `cart_headers` (
            `cartId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `currencyCode` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`cartId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE UNIQUE INDEX IF NOT EXISTS `index_cart_headers_businessId` ON `cart_headers` (`businessId`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_cart_headers_updatedAtEpochMs` ON `cart_headers` (`updatedAtEpochMs`)",
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `cart_items` (
            `lineId` TEXT NOT NULL,
            `cartId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `productId` TEXT NOT NULL,
            `productName` TEXT NOT NULL,
            `categoryName` TEXT NOT NULL,
            `currencyCode` TEXT NOT NULL,
            `imageResName` TEXT,
            `configurationKey` TEXT NOT NULL,
            `encodedSelectedOptions` TEXT NOT NULL,
            `capturedBasePriceMinor` INTEGER NOT NULL,
            `capturedOptionsDeltaMinor` INTEGER NOT NULL,
            `currentCatalogPriceMinor` INTEGER,
            `quantity` INTEGER NOT NULL,
            `isAvailableInCatalog` INTEGER NOT NULL,
            `trackStock` INTEGER NOT NULL,
            `stockQuantity` INTEGER,
            `isTaxable` INTEGER NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`lineId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_cart_items_businessId_cartId` ON `cart_items` (`businessId`, `cartId`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_cart_items_businessId_productId` ON `cart_items` (`businessId`, `productId`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_cart_items_updatedAtEpochMs` ON `cart_items` (`updatedAtEpochMs`)",
        )
      }
    }

    /**
     * Explicit non-destructive migration from Batch 4 (v2) to Batch 5 (v3).
     * Creates immutable sales, sale_items, payments, and durable sync_outbox tables
     * while preserving all existing catalog, summary, and active cart records.
     */
    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `sales` (
            `saleId` TEXT NOT NULL,
            `idempotencyKey` TEXT NOT NULL,
            `localReference` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `cashierId` TEXT NOT NULL,
            `cashierDisplayName` TEXT NOT NULL,
            `sessionSource` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            `currencyCode` TEXT NOT NULL,
            `currencyFractionDigits` INTEGER NOT NULL,
            `subtotalMinor` INTEGER NOT NULL,
            `discountAmountMinor` INTEGER NOT NULL,
            `discountLabel` TEXT,
            `taxableBaseMinor` INTEGER NOT NULL,
            `taxAmountMinor` INTEGER NOT NULL,
            `taxMode` TEXT,
            `taxRateBasisPoints` INTEGER,
            `taxLabel` TEXT,
            `grandTotalMinor` INTEGER NOT NULL,
            `roundingMode` TEXT NOT NULL,
            `saleStatus` TEXT NOT NULL,
            `syncStatus` TEXT NOT NULL,
            `isProvisionalReference` INTEGER NOT NULL,
            `receiptCreatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`saleId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_idempotencyKey` ON `sales` (`idempotencyKey`)",
        )
        db.execSQL(
          "CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_localReference` ON `sales` (`localReference`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sales_businessId_createdAtEpochMs` ON `sales` (`businessId`, `createdAtEpochMs`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sales_businessId_syncStatus` ON `sales` (`businessId`, `syncStatus`)",
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `sale_items` (
            `saleItemId` TEXT NOT NULL,
            `saleId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `productId` TEXT NOT NULL,
            `productNameSnapshot` TEXT NOT NULL,
            `productCodeSnapshot` TEXT,
            `categoryNameSnapshot` TEXT NOT NULL,
            `configurationSummary` TEXT NOT NULL,
            `encodedSelectedOptions` TEXT NOT NULL,
            `quantity` INTEGER NOT NULL,
            `unitPriceSnapshotMinor` INTEGER NOT NULL,
            `lineSubtotalMinor` INTEGER NOT NULL,
            `discountAllocationMinor` INTEGER NOT NULL,
            `taxAllocationMinor` INTEGER NOT NULL,
            `finalLineTotalMinor` INTEGER NOT NULL,
            `isTaxable` INTEGER NOT NULL,
            PRIMARY KEY(`saleItemId`),
            FOREIGN KEY(`saleId`) REFERENCES `sales`(`saleId`) ON UPDATE NO ACTION ON DELETE RESTRICT
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sale_items_saleId` ON `sale_items` (`saleId`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sale_items_businessId_saleId` ON `sale_items` (`businessId`, `saleId`)",
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `payments` (
            `paymentId` TEXT NOT NULL,
            `saleId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `method` TEXT NOT NULL,
            `amountDueMinor` INTEGER NOT NULL,
            `amountReceivedMinor` INTEGER NOT NULL,
            `changeDueMinor` INTEGER NOT NULL,
            `currencyCode` TEXT NOT NULL,
            `paymentStatus` TEXT NOT NULL,
            `localPaymentReference` TEXT NOT NULL,
            `providerReference` TEXT,
            `createdAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`paymentId`),
            FOREIGN KEY(`saleId`) REFERENCES `sales`(`saleId`) ON UPDATE NO ACTION ON DELETE RESTRICT
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_payments_saleId` ON `payments` (`saleId`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_payments_businessId_saleId` ON `payments` (`businessId`, `saleId`)",
        )
        db.execSQL(
          "CREATE UNIQUE INDEX IF NOT EXISTS `index_payments_localPaymentReference` ON `payments` (`localPaymentReference`)",
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `sync_outbox` (
            `outboxId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `entityType` TEXT NOT NULL,
            `entityId` TEXT NOT NULL,
            `idempotencyKey` TEXT NOT NULL,
            `operationType` TEXT NOT NULL,
            `payloadSummary` TEXT NOT NULL,
            `status` TEXT NOT NULL,
            `attemptCount` INTEGER NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`outboxId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_outbox_idempotencyKey` ON `sync_outbox` (`idempotencyKey`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sync_outbox_businessId_status_createdAtEpochMs` ON `sync_outbox` (`businessId`, `status`, `createdAtEpochMs`)",
        )
      }
    }

    /**
     * Explicit non-destructive migration from Batch 5–7 (v3) to Batch 8 (v4).
     * Adds business-isolated `staff_profiles` and `cashier_shifts` tables without altering
     * or deleting any existing catalog, cart, finalized sale, payment, or sync outbox records.
     */
    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `staff_profiles` (
            `businessId` TEXT NOT NULL,
            `staffId` TEXT NOT NULL,
            `displayName` TEXT NOT NULL,
            `roleLabel` TEXT NOT NULL,
            `isActive` INTEGER NOT NULL,
            `lastSeenAtEpochMs` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`businessId`, `staffId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_staff_profiles_businessId_isActive` ON `staff_profiles` (`businessId`, `isActive`)",
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `cashier_shifts` (
            `shiftId` TEXT NOT NULL,
            `localReference` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `cashierId` TEXT NOT NULL,
            `cashierDisplayNameSnapshot` TEXT NOT NULL,
            `sessionSource` TEXT NOT NULL,
            `status` TEXT NOT NULL,
            `startedAtEpochMs` INTEGER NOT NULL,
            `endedAtEpochMs` INTEGER,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`shiftId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE UNIQUE INDEX IF NOT EXISTS `index_cashier_shifts_localReference` ON `cashier_shifts` (`localReference`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_cashier_shifts_businessId_status_startedAtEpochMs` ON `cashier_shifts` (`businessId`, `status`, `startedAtEpochMs`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_cashier_shifts_businessId_cashierId_startedAtEpochMs` ON `cashier_shifts` (`businessId`, `cashierId`, `startedAtEpochMs`)",
        )
      }
    }

    /**
     * Explicit non-destructive migration from Batch 8–10 (v4) to Phase A (v5).
     * Adds `products.isTaxable` with backward-compatible SQLite default `1` (true) to preserve
     * existing catalog rows and match pre-migration domain behavior without activating tax policy.
     */
    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "ALTER TABLE `products` ADD COLUMN `isTaxable` INTEGER NOT NULL DEFAULT 1",
        )
      }
    }

    /**
     * Explicit non-destructive migration from v5 to v6 for Owner v2 LAN sync metadata.
     * Adds nullable acknowledgement and structured rejection columns while keeping all
     * existing catalog, customer, finalized sale, payment, outbox, and shift records intact.
     */
    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `sales` ADD COLUMN `ownerReference` TEXT")
        db.execSQL("ALTER TABLE `sync_outbox` ADD COLUMN `ownerAckTimestampMs` INTEGER")
        db.execSQL("ALTER TABLE `sync_outbox` ADD COLUMN `lastRejectionCode` TEXT")
        db.execSQL("ALTER TABLE `sync_outbox` ADD COLUMN `lastRejectionReason` TEXT")
      }
    }

    /**
     * Explicit non-destructive migration from v6 to v7 for long-term scalability.
     * Adds composite indexes for cashier reporting, multi-currency filtering, and outbox lookups
     * without modifying, dropping, or deleting any existing business records.
     */
    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sales_businessId_cashierId_createdAtEpochMs` " +
            "ON `sales` (`businessId`, `cashierId`, `createdAtEpochMs`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sales_businessId_currencyCode_createdAtEpochMs` " +
            "ON `sales` (`businessId`, `currencyCode`, `createdAtEpochMs`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sync_outbox_businessId_entityId` " +
            "ON `sync_outbox` (`businessId`, `entityId`)",
        )
      }
    }

    /**
     * Explicit non-destructive migration from v7 to v8 for 3-year high-volume production hardening.
     * Adds:
     * - nullable/defaulted columns on `sales`, `sale_items`, and `products` (zero row loss)
     * - lowercase search helper columns backfilled cleanly for API 24+ prefix index scans
     * - `customers`, `inventory_movements`, `stock_transfers`, `stock_transfer_items`,
     *   `refunds`, `refund_items`, `security_audit_logs`, `business_events`,
     *   `owner_v2_pending_sequences`, `product_image_sync_meta`, and `daily_sales_rollups`
     */
    val MIGRATION_7_8: Migration = object : Migration(7, 8) {
      override fun migrate(db: SupportSQLiteDatabase) {
        // Additive columns on existing tables
        db.execSQL("ALTER TABLE `sales` ADD COLUMN `shiftId` TEXT")
        db.execSQL("ALTER TABLE `sales` ADD COLUMN `customerId` TEXT")
        db.execSQL("ALTER TABLE `sales` ADD COLUMN `localReferenceLower` TEXT")
        db.execSQL("UPDATE `sales` SET `localReferenceLower` = LOWER(`localReference`) WHERE `localReferenceLower` IS NULL")
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sales_businessId_shiftId_createdAtEpochMs` ON `sales` (`businessId`, `shiftId`, `createdAtEpochMs`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sales_businessId_customerId_createdAtEpochMs` ON `sales` (`businessId`, `customerId`, `createdAtEpochMs`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sales_businessId_localReferenceLower` ON `sales` (`businessId`, `localReferenceLower`)",
        )

        db.execSQL("ALTER TABLE `sale_items` ADD COLUMN `costPriceSnapshotMinor` INTEGER")
        db.execSQL("ALTER TABLE `sale_items` ADD COLUMN `isWeightBased` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `sale_items` ADD COLUMN `weightGrams` INTEGER")
        db.execSQL("ALTER TABLE `sale_items` ADD COLUMN `weightLabel` TEXT")

        db.execSQL("ALTER TABLE `products` ADD COLUMN `costPriceMinor` INTEGER")
        db.execSQL("ALTER TABLE `products` ADD COLUMN `nameLower` TEXT")
        db.execSQL("UPDATE `products` SET `nameLower` = LOWER(`name`) WHERE `nameLower` IS NULL")
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_products_businessId_nameLower` ON `products` (`businessId`, `nameLower`)",
        )

        // 1. customers
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `customers` (
            `customerId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `fullName` TEXT NOT NULL,
            `nameLower` TEXT NOT NULL,
            `phoneRaw` TEXT NOT NULL,
            `phoneNormalized` TEXT NOT NULL,
            `email` TEXT,
            `notes` TEXT,
            `totalSpentMinor` INTEGER NOT NULL,
            `visitCount` INTEGER NOT NULL,
            `lastVisitAtEpochMs` INTEGER,
            `status` TEXT NOT NULL,
            `mergedIntoCustomerId` TEXT,
            `createdAtEpochMs` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`customerId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_businessId_phoneNormalized` ON `customers` (`businessId`, `phoneNormalized`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_businessId_nameLower` ON `customers` (`businessId`, `nameLower`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_businessId_lastVisitAtEpochMs` ON `customers` (`businessId`, `lastVisitAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_businessId_status` ON `customers` (`businessId`, `status`)")

        // 2. inventory_movements
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `inventory_movements` (
            `movementId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `productId` TEXT NOT NULL,
            `movementType` TEXT NOT NULL,
            `quantityDelta` INTEGER NOT NULL,
            `quantityBefore` INTEGER NOT NULL,
            `quantityAfter` INTEGER NOT NULL,
            `unitLabel` TEXT NOT NULL,
            `sourceTransactionType` TEXT NOT NULL,
            `sourceTransactionId` TEXT NOT NULL,
            `staffId` TEXT NOT NULL,
            `staffName` TEXT NOT NULL,
            `reason` TEXT NOT NULL,
            `idempotencyKey` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`movementId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_inventory_movements_businessId_idempotencyKey` ON `inventory_movements` (`businessId`, `idempotencyKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_inventory_movements_businessId_productId_createdAtEpochMs` ON `inventory_movements` (`businessId`, `productId`, `createdAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_inventory_movements_businessId_movementType_createdAtEpochMs` ON `inventory_movements` (`businessId`, `movementType`, `createdAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_inventory_movements_businessId_sourceTransactionId` ON `inventory_movements` (`businessId`, `sourceTransactionId`)")

        // 3. stock_transfers & stock_transfer_items
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `stock_transfers` (
            `transferId` TEXT NOT NULL,
            `transferReference` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `idempotencyKey` TEXT NOT NULL,
            `sourceLocationId` TEXT NOT NULL,
            `destinationLocationId` TEXT NOT NULL,
            `status` TEXT NOT NULL,
            `requestedByStaffId` TEXT NOT NULL,
            `requestedByStaffName` TEXT NOT NULL,
            `authorizedByStaffId` TEXT,
            `authorizedByStaffName` TEXT,
            `dispatchedByStaffId` TEXT,
            `receivedByStaffId` TEXT,
            `notes` TEXT NOT NULL,
            `rejectionReason` TEXT,
            `createdAtEpochMs` INTEGER NOT NULL,
            `authorizedAtEpochMs` INTEGER,
            `dispatchedAtEpochMs` INTEGER,
            `receivedAtEpochMs` INTEGER,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`transferId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_stock_transfers_businessId_idempotencyKey` ON `stock_transfers` (`businessId`, `idempotencyKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_transfers_businessId_status_createdAtEpochMs` ON `stock_transfers` (`businessId`, `status`, `createdAtEpochMs`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_stock_transfers_businessId_transferReference` ON `stock_transfers` (`businessId`, `transferReference`)")

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `stock_transfer_items` (
            `transferItemId` TEXT NOT NULL,
            `transferId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `productId` TEXT NOT NULL,
            `productNameSnapshot` TEXT NOT NULL,
            `requestedQuantity` INTEGER NOT NULL,
            `dispatchedQuantity` INTEGER NOT NULL,
            `receivedQuantity` INTEGER NOT NULL,
            `discrepancyQuantity` INTEGER NOT NULL,
            `unitLabel` TEXT NOT NULL,
            `notes` TEXT NOT NULL,
            PRIMARY KEY(`transferItemId`),
            FOREIGN KEY(`transferId`) REFERENCES `stock_transfers`(`transferId`) ON UPDATE NO ACTION ON DELETE RESTRICT
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_transfer_items_transferId` ON `stock_transfer_items` (`transferId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_transfer_items_businessId_transferId` ON `stock_transfer_items` (`businessId`, `transferId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_transfer_items_businessId_productId` ON `stock_transfer_items` (`businessId`, `productId`)")

        // 4. refunds & refund_items
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `refunds` (
            `refundId` TEXT NOT NULL,
            `refundReference` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `idempotencyKey` TEXT NOT NULL,
            `originalSaleId` TEXT NOT NULL,
            `originalPaymentId` TEXT NOT NULL,
            `recordType` TEXT NOT NULL,
            `currencyCode` TEXT NOT NULL,
            `totalRefundMinor` INTEGER NOT NULL,
            `taxRefundMinor` INTEGER NOT NULL,
            `reason` TEXT NOT NULL,
            `authorizedByStaffId` TEXT NOT NULL,
            `authorizedByStaffName` TEXT NOT NULL,
            `deviceId` TEXT NOT NULL,
            `syncStatus` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`refundId`),
            FOREIGN KEY(`originalSaleId`) REFERENCES `sales`(`saleId`) ON UPDATE NO ACTION ON DELETE RESTRICT
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_refunds_businessId_idempotencyKey` ON `refunds` (`businessId`, `idempotencyKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_refunds_businessId_originalSaleId_createdAtEpochMs` ON `refunds` (`businessId`, `originalSaleId`, `createdAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_refunds_businessId_createdAtEpochMs` ON `refunds` (`businessId`, `createdAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_refunds_businessId_recordType` ON `refunds` (`businessId`, `recordType`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_refunds_originalSaleId` ON `refunds` (`originalSaleId`)")

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `refund_items` (
            `refundItemId` TEXT NOT NULL,
            `refundId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `originalSaleItemId` TEXT NOT NULL,
            `productId` TEXT NOT NULL,
            `productNameSnapshot` TEXT NOT NULL,
            `refundedQuantity` INTEGER NOT NULL,
            `refundedAmountMinor` INTEGER NOT NULL,
            `taxAllocationRefundMinor` INTEGER NOT NULL,
            `restoreStock` INTEGER NOT NULL,
            PRIMARY KEY(`refundItemId`),
            FOREIGN KEY(`refundId`) REFERENCES `refunds`(`refundId`) ON UPDATE NO ACTION ON DELETE RESTRICT
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_refund_items_refundId` ON `refund_items` (`refundId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_refund_items_businessId_originalSaleItemId` ON `refund_items` (`businessId`, `originalSaleItemId`)")

        // 5. security_audit_logs
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `security_audit_logs` (
            `auditId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `actorStaffId` TEXT NOT NULL,
            `actorRole` TEXT NOT NULL,
            `actorName` TEXT NOT NULL,
            `deviceId` TEXT NOT NULL,
            `actionType` TEXT NOT NULL,
            `outcome` TEXT NOT NULL,
            `sourceEntityType` TEXT NOT NULL,
            `sourceEntityId` TEXT NOT NULL,
            `redactedDetails` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`auditId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_security_audit_logs_businessId_createdAtEpochMs` ON `security_audit_logs` (`businessId`, `createdAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_security_audit_logs_businessId_actionType_createdAtEpochMs` ON `security_audit_logs` (`businessId`, `actionType`, `createdAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_security_audit_logs_businessId_actorStaffId_createdAtEpochMs` ON `security_audit_logs` (`businessId`, `actorStaffId`, `createdAtEpochMs`)")

        // 6. business_events
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `business_events` (
            `eventId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `deviceId` TEXT NOT NULL,
            `eventType` TEXT NOT NULL,
            `sourceTransactionId` TEXT NOT NULL,
            `idempotencyKey` TEXT NOT NULL,
            `schemaVersion` INTEGER NOT NULL,
            `payloadJson` TEXT NOT NULL,
            `syncStatus` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`eventId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_business_events_businessId_idempotencyKey` ON `business_events` (`businessId`, `idempotencyKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_business_events_businessId_eventType_createdAtEpochMs` ON `business_events` (`businessId`, `eventType`, `createdAtEpochMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_business_events_businessId_sourceTransactionId` ON `business_events` (`businessId`, `sourceTransactionId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_business_events_businessId_createdAtEpochMs` ON `business_events` (`businessId`, `createdAtEpochMs`)")

        // 7. owner_v2_pending_sequences
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `owner_v2_pending_sequences` (
            `clientTransactionId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `sequenceNumber` INTEGER NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`clientTransactionId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_owner_v2_pending_sequences_businessId_createdAtEpochMs` ON `owner_v2_pending_sequences` (`businessId`, `createdAtEpochMs`)")

        // 8. product_image_sync_meta
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `product_image_sync_meta` (
            `businessId` TEXT NOT NULL,
            `productId` TEXT NOT NULL,
            `imageUpdatedAtMs` INTEGER NOT NULL,
            `contentSha256` TEXT,
            `updatedAtMs` INTEGER NOT NULL,
            PRIMARY KEY(`businessId`, `productId`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_image_sync_meta_businessId_updatedAtMs` ON `product_image_sync_meta` (`businessId`, `updatedAtMs`)")

        // 9. daily_sales_rollups
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `daily_sales_rollups` (
            `businessId` TEXT NOT NULL,
            `dayKey` TEXT NOT NULL,
            `currencyCode` TEXT NOT NULL,
            `transactionCount` INTEGER NOT NULL,
            `grossSalesMinor` INTEGER NOT NULL,
            `discountTotalMinor` INTEGER NOT NULL,
            `taxTotalMinor` INTEGER NOT NULL,
            `refundCount` INTEGER NOT NULL,
            `refundTotalMinor` INTEGER NOT NULL,
            `netSalesMinor` INTEGER NOT NULL,
            `totalItemsSold` INTEGER NOT NULL DEFAULT 0,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`businessId`, `dayKey`, `currencyCode`)
          )
          """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_daily_sales_rollups_businessId_currencyCode_dayKey` ON `daily_sales_rollups` (`businessId`, `currencyCode`, `dayKey`)")
      }
    }

    const val SCHEMA_VERSION = 8

    /**
     * Builds the production [RoomDatabase.Callback] that enforces `PRAGMA synchronous = FULL`
     * and `PRAGMA foreign_keys = ON` outside any transaction on every database open, and
     * verifies post-migration integrity when [pendingMigrationSnapshot] is present.
     */
    fun createDurabilityCallback(
      dbFile: java.io.File? = null,
      migrationGuard: DatabaseMigrationGuard? = null,
      pendingMigrationSnapshot: (() -> MigrationSnapshotInfo?)? = null,
      onMigrationVerified: (() -> Unit)? = null,
      onIntegrityResult: ((IntegrityCheckResult) -> Unit)? = null,
      onPragmaSnapshot: ((SqlitePragmaSnapshot) -> Unit)? = null,
    ): RoomDatabase.Callback = object : RoomDatabase.Callback() {
      override fun onOpen(db: SupportSQLiteDatabase) {
        super.onOpen(db)
        DatabaseDurabilityHelper.applyDurabilityPragmas(db)
        onPragmaSnapshot?.invoke(DatabaseDurabilityHelper.readPragmaSnapshot(db))
        val snapshot = pendingMigrationSnapshot?.invoke()
        if (snapshot != null && dbFile != null && migrationGuard != null) {
          val check = DatabaseDurabilityHelper.runQuickCheck(db)
          onIntegrityResult?.invoke(check)
          if (check is IntegrityCheckResult.Healthy) {
            migrationGuard.markMigrationVerified(dbFile, snapshot)
            onMigrationVerified?.invoke()
          } else if (check is IntegrityCheckResult.Corrupted) {
            throw IllegalStateException(
              "Post-migration database integrity check failed: ${check.detail}",
            )
          }
        }
      }
    }

    @Volatile
    private var instance: KurtJamboDatabase? = null

    @Volatile
    var lastMigrationPrepResult: MigrationPrepResult? = null
      private set

    @Volatile
    var lastPragmaSnapshot: SqlitePragmaSnapshot? = null
      private set

    @Volatile
    var lastIntegrityCheckResult: IntegrityCheckResult? = null
      private set

    fun getInstance(context: Context): KurtJamboDatabase {
      return instance ?: synchronized(this) {
        instance ?: buildProtectedInstance(context.applicationContext)
          .also { instance = it }
      }
    }

    fun closeAndResetInstanceForRestore() {
      synchronized(this) {
        instance?.let { db ->
          runCatching { db.close() }
        }
        instance = null
      }
    }

    private fun buildProtectedInstance(appContext: Context): KurtJamboDatabase =
      DatabaseRecoveryGate.runExclusiveMigrationBlocking {
        val dbFile = appContext.getDatabasePath(DATABASE_NAME)
        val qrDbFile = appContext.getDatabasePath(com.example.data.qr.KjQrOrderingDatabase.DATABASE_NAME)
        val productImagesDir = java.io.File(appContext.filesDir, com.example.data.catalog.ProductImageStorage.MEDIA_SUBDIR_PATH)
        com.example.data.backup.FullBackupArchiveV3.recoverInterruptedV3RestoreIfNeeded(
          mainDbFile = dbFile,
          qrDbFile = qrDbFile,
          productImagesDir = productImagesDir,
        )
        com.example.data.backup.PortableBackupManager.recoverInterruptedRestoreIfNeeded(dbFile)
        if (com.example.data.backup.PortableBackupManager.hasPendingRecoveryMarker(dbFile) ||
          com.example.data.backup.FullBackupArchiveV3.hasPendingV3RecoveryMarker(dbFile)
        ) {
          throw IllegalStateException(
            "An interrupted database restore could not be verified automatically. " +
              "Recovery files have been preserved safely; do not delete app data.",
          )
        }
        val guard = DatabaseMigrationGuard()
        val prep = guard.prepareBeforeMigration(dbFile, targetVersion = SCHEMA_VERSION)
        lastMigrationPrepResult = prep
        val pendingSnapshot = (prep as? MigrationPrepResult.SnapshotReady)?.info

        if (prep is MigrationPrepResult.InsufficientStorage) {
          throw InsufficientStorageException(prep.check)
        }
        if (prep is MigrationPrepResult.SnapshotFailed) {
          throw IllegalStateException(prep.reason)
        }

        var snapshotRef: MigrationSnapshotInfo? = pendingSnapshot
        val db = Room.databaseBuilder(
          appContext,
          KurtJamboDatabase::class.java,
          DATABASE_NAME,
        )
          .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
          .addMigrations(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
          )
          .addCallback(
            createDurabilityCallback(
              dbFile = dbFile,
              migrationGuard = guard,
              pendingMigrationSnapshot = { snapshotRef },
              onMigrationVerified = { snapshotRef = null },
              onIntegrityResult = { lastIntegrityCheckResult = it },
              onPragmaSnapshot = { lastPragmaSnapshot = it },
            ),
          )
          .build()

        // If an upgrade snapshot was prepared, eagerly open & verify migration now so any failure
        // triggers an immediate, safe rollback before returning a database handle to the UI.
        if (pendingSnapshot != null) {
          try {
            val liveDb = db.openHelper.writableDatabase
            lastPragmaSnapshot = DatabaseDurabilityHelper.readPragmaSnapshot(liveDb)
          } catch (t: Throwable) {
            runCatching { db.close() }
            val rollback = guard.rollbackToSnapshot(dbFile, pendingSnapshot)
            val message = when (rollback) {
              is MigrationRollbackResult.RolledBack ->
                "Database upgrade failed and the previous database was safely restored. " +
                  "No business data was deleted."
              is MigrationRollbackResult.Failed ->
                "Database upgrade failed and automatic rollback could not finish: ${rollback.reason}. " +
                  "Safety snapshot kept at ${pendingSnapshot.snapshotFilePath}."
            }
            throw IllegalStateException(message, t)
          }
        }
        db
      }
  }
}
