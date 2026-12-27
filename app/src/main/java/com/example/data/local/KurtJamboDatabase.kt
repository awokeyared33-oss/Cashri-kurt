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
  ],
  version = 6,
  exportSchema = true,
)
abstract class KurtJamboDatabase : RoomDatabase() {
  abstract fun catalogDao(): CatalogDao
  abstract fun cartDao(): CartDao
  abstract fun saleDao(): SaleDao
  abstract fun staffShiftDao(): StaffShiftDao
  abstract fun reportingDao(): ReportingDao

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

    @Volatile
    private var instance: KurtJamboDatabase? = null

    fun getInstance(context: Context): KurtJamboDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          KurtJamboDatabase::class.java,
          DATABASE_NAME,
        )
          .addMigrations(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
          )
          .build()
          .also { instance = it }
      }
    }
  }
}
