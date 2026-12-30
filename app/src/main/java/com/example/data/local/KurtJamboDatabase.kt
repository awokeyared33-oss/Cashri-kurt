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
  version = 7,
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

    const val SCHEMA_VERSION = 7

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
        com.example.data.backup.PortableBackupManager.recoverInterruptedRestoreIfNeeded(dbFile)
        if (com.example.data.backup.PortableBackupManager.hasPendingRecoveryMarker(dbFile)) {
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
