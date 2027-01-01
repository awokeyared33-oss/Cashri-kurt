package com.example.data.qr

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.DatabaseDurabilityHelper

/**
 * Dedicated durable SQLite database for KJ SMART BUSINESS 3Y Customer QR Ordering, Waiter role,
 * and Owner v6-synchronized Customer QR Menu CMS tables.
 *
 * Intentionally kept separate from [com.example.data.local.KurtJamboDatabase] (v7) so all existing
 * financial records, migrations (v1..v7), backups, and exported schemas remain 100% untouched.
 */
@Database(
  entities = [
    QrDiningTableEntity::class,
    QrCustomerSessionEntity::class,
    QrCustomerOrderEntity::class,
    QrCustomerOrderItemEntity::class,
    QrOrderAuditEventEntity::class,
    LocalStaffAccountEntity::class,
    LocalStaffSessionEntity::class,
    QrServerSettingsEntity::class,
    CustomerMenuConfigEntity::class,
    CustomerMenuBannerEntity::class,
    CustomerMenuCategoryEntity::class,
    MenuItemDetailEntity::class,
    CmsAssetMetadataEntity::class,
  ],
  version = 3,
  exportSchema = true,
)
abstract class KjQrOrderingDatabase : RoomDatabase() {
  abstract fun qrOrderingDao(): QrOrderingDao
  abstract fun qrMenuCmsDao(): QrMenuCmsDao

  companion object {
    const val DATABASE_NAME = "kj_qr_ordering.db"
    const val SCHEMA_VERSION = 3

    /**
     * Lossless additive migration from v1 to v2.
     * Adds Owner v6 Customer Menu CMS tables (`customer_menu_config`, `customer_menu_banners`,
     * `customer_menu_categories`, `menu_item_details`, `cms_asset_metadata`) without modifying or
     * dropping any existing QR ordering, table secret, session, order, or staff records.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `customer_menu_config` (
            `businessId` TEXT NOT NULL,
            `restaurantNameEnglish` TEXT NOT NULL,
            `restaurantNameAmharic` TEXT NOT NULL,
            `restaurantSubtitleEnglish` TEXT NOT NULL,
            `restaurantSubtitleAmharic` TEXT NOT NULL,
            `welcomeHeadlineAmharic` TEXT NOT NULL,
            `welcomeHeadlineEnglish` TEXT NOT NULL,
            `welcomeDescriptionAmharic` TEXT NOT NULL,
            `welcomeDescriptionEnglish` TEXT NOT NULL,
            `contactPhone` TEXT NOT NULL,
            `contactAddress` TEXT NOT NULL,
            `contactHours` TEXT NOT NULL,
            `contactEmail` TEXT NOT NULL,
            `contactSocial` TEXT NOT NULL,
            `logoAssetKey` TEXT NOT NULL,
            `logoImageId` TEXT NOT NULL,
            `logoImageVersion` INTEGER NOT NULL,
            `logoSha256` TEXT NOT NULL,
            `coverAssetKey` TEXT NOT NULL,
            `coverImageId` TEXT NOT NULL,
            `coverImageVersion` INTEGER NOT NULL,
            `coverSha256` TEXT NOT NULL,
            `defaultLanguage` TEXT NOT NULL,
            `secondaryLanguage` TEXT NOT NULL,
            `showBanners` INTEGER NOT NULL,
            `showPrices` INTEGER NOT NULL,
            `showIngredients` INTEGER NOT NULL,
            `showAllergens` INTEGER NOT NULL,
            `showPrepTime` INTEGER NOT NULL,
            `showCalories` INTEGER NOT NULL,
            `showFeaturedSection` INTEGER NOT NULL,
            `orderingInstructionsAmharic` TEXT NOT NULL,
            `orderingInstructionsEnglish` TEXT NOT NULL,
            `currencySymbol` TEXT NOT NULL,
            `contentVersion` INTEGER NOT NULL,
            `updatedAtMs` INTEGER NOT NULL,
            PRIMARY KEY(`businessId`)
          )
          """.trimIndent(),
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `customer_menu_banners` (
            `bannerId` TEXT NOT NULL,
            `businessId` TEXT NOT NULL,
            `headlineAmharic` TEXT NOT NULL,
            `headlineEnglish` TEXT NOT NULL,
            `subtitleAmharic` TEXT NOT NULL,
            `subtitleEnglish` TEXT NOT NULL,
            `buttonTextAmharic` TEXT NOT NULL,
            `buttonTextEnglish` TEXT NOT NULL,
            `targetCategoryId` TEXT NOT NULL,
            `assetKey` TEXT NOT NULL,
            `imageId` TEXT NOT NULL,
            `imageVersion` INTEGER NOT NULL,
            `imageSha256` TEXT NOT NULL,
            `isEnabled` INTEGER NOT NULL,
            `displayOrder` INTEGER NOT NULL,
            `updatedAtMs` INTEGER NOT NULL,
            PRIMARY KEY(`bannerId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_customer_menu_banners_businessId_displayOrder` ON `customer_menu_banners` (`businessId`, `displayOrder`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_customer_menu_banners_businessId_isEnabled` ON `customer_menu_banners` (`businessId`, `isEnabled`)",
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `customer_menu_categories` (
            `businessId` TEXT NOT NULL,
            `categoryId` TEXT NOT NULL,
            `nameAmharic` TEXT NOT NULL,
            `nameEnglish` TEXT NOT NULL,
            `iconEmoji` TEXT NOT NULL,
            `displayOrder` INTEGER NOT NULL,
            `isVisible` INTEGER NOT NULL,
            `isBuiltIn` INTEGER NOT NULL,
            `updatedAtMs` INTEGER NOT NULL,
            PRIMARY KEY(`businessId`, `categoryId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_customer_menu_categories_businessId_displayOrder` ON `customer_menu_categories` (`businessId`, `displayOrder`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_customer_menu_categories_businessId_isVisible` ON `customer_menu_categories` (`businessId`, `isVisible`)",
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `menu_item_details` (
            `businessId` TEXT NOT NULL,
            `productId` TEXT NOT NULL,
            `descriptionEnglish` TEXT NOT NULL,
            `descriptionAmharic` TEXT NOT NULL,
            `ingredients` TEXT NOT NULL,
            `allergens` TEXT NOT NULL,
            `caloriesKcal` INTEGER,
            `proteinGrams` REAL,
            `carbsGrams` REAL,
            `fatGrams` REAL,
            `nutritionNotes` TEXT NOT NULL,
            `prepTimeMinutes` INTEGER NOT NULL,
            `prepNotes` TEXT NOT NULL,
            `servingSizeLabel` TEXT NOT NULL,
            `isAvailableOnDigitalMenu` INTEGER NOT NULL,
            `isFeatured` INTEGER NOT NULL,
            `isPopular` INTEGER NOT NULL,
            `ratingScore` REAL,
            `customCategoryId` TEXT NOT NULL,
            `currencyOverride` TEXT NOT NULL,
            `displayOrder` INTEGER NOT NULL,
            `status` TEXT NOT NULL,
            `imageId` TEXT NOT NULL,
            `imageVersion` INTEGER NOT NULL,
            `updatedAtMs` INTEGER NOT NULL,
            PRIMARY KEY(`businessId`, `productId`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_menu_item_details_businessId_isAvailableOnDigitalMenu_displayOrder` ON `menu_item_details` (`businessId`, `isAvailableOnDigitalMenu`, `displayOrder`)",
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_menu_item_details_businessId_status` ON `menu_item_details` (`businessId`, `status`)",
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `cms_asset_metadata` (
            `businessId` TEXT NOT NULL,
            `assetKey` TEXT NOT NULL,
            `imageId` TEXT NOT NULL,
            `mimeType` TEXT NOT NULL,
            `sizeBytes` INTEGER NOT NULL,
            `sha256` TEXT NOT NULL,
            `version` INTEGER NOT NULL,
            `localPath` TEXT NOT NULL,
            `updatedAtMs` INTEGER NOT NULL,
            PRIMARY KEY(`businessId`, `assetKey`)
          )
          """.trimIndent(),
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_cms_asset_metadata_businessId` ON `cms_asset_metadata` (`businessId`)",
        )
      }
    }

    /**
     * Lossless additive migration from v2 to v3.
     * Adds tax preview snapshot columns, exact `weightGrams` storage, normalized customer phone
     * lookup, and composite status/payment filtering indexes without touching existing rows.
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `qr_customer_sessions` ADD COLUMN `customerPhoneNormalized` TEXT NOT NULL DEFAULT ''")
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_qr_customer_sessions_businessId_customerPhoneNormalized` ON `qr_customer_sessions` (`businessId`, `customerPhoneNormalized`)",
        )
        db.execSQL("ALTER TABLE `qr_customer_orders` ADD COLUMN `taxAmountMinor` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `qr_customer_orders` ADD COLUMN `taxMode` TEXT")
        db.execSQL("ALTER TABLE `qr_customer_orders` ADD COLUMN `taxRateBasisPoints` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `qr_customer_orders` ADD COLUMN `taxLabel` TEXT")
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_qr_customer_orders_businessId_paymentStatus_status_createdAtEpochMs` ON `qr_customer_orders` (`businessId`, `paymentStatus`, `status`, `createdAtEpochMs`)",
        )
        db.execSQL("ALTER TABLE `qr_customer_order_items` ADD COLUMN `weightGrams` INTEGER")
      }
    }

    @Volatile
    private var instance: KjQrOrderingDatabase? = null

    fun closeAndResetInstanceForRestore() {
      synchronized(this) {
        instance?.let { db ->
          runCatching { db.close() }
        }
        instance = null
      }
    }

    fun getInstance(context: Context): KjQrOrderingDatabase {
      return instance ?: synchronized(this) {
        instance ?: buildProtectedInstance(context.applicationContext)
          .also { instance = it }
      }
    }

    private fun buildProtectedInstance(appContext: Context): KjQrOrderingDatabase =
      com.example.data.local.DatabaseRecoveryGate.runExclusiveMigrationBlocking {
        val dbFile = appContext.getDatabasePath(DATABASE_NAME)
        val mainDbFile = appContext.getDatabasePath(com.example.data.local.KurtJamboDatabase.DATABASE_NAME)
        com.example.data.backup.FullBackupArchiveV3.recoverInterruptedV3RestoreIfNeeded(
          mainDbFile = mainDbFile,
          qrDbFile = dbFile,
          productImagesDir = java.io.File(appContext.filesDir, com.example.data.catalog.ProductImageStorage.MEDIA_SUBDIR_PATH),
        )
        com.example.data.backup.PortableBackupManager.recoverInterruptedRestoreIfNeeded(dbFile)
        if (com.example.data.backup.PortableBackupManager.hasPendingRecoveryMarker(dbFile) ||
          com.example.data.backup.FullBackupArchiveV3.hasPendingV3RecoveryMarker(mainDbFile)
        ) {
          throw IllegalStateException(
            "An interrupted QR database restore could not be verified automatically. " +
              "Recovery files have been preserved safely; do not delete app data.",
          )
        }
        val guard = com.example.data.local.DatabaseMigrationGuard()
        val prep = guard.prepareBeforeMigration(dbFile, targetVersion = SCHEMA_VERSION)
        if (prep is com.example.data.local.MigrationPrepResult.InsufficientStorage) {
          throw com.example.data.local.InsufficientStorageException(prep.check)
        }
        if (prep is com.example.data.local.MigrationPrepResult.SnapshotFailed) {
          throw IllegalStateException(prep.reason)
        }
        var pendingSnapshot = (prep as? com.example.data.local.MigrationPrepResult.SnapshotReady)?.info

        val db = Room.databaseBuilder(
          appContext,
          KjQrOrderingDatabase::class.java,
          DATABASE_NAME,
        )
          .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
          .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
          .addCallback(
            object : RoomDatabase.Callback() {
              override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                DatabaseDurabilityHelper.applyDurabilityPragmas(db)
                val snap = pendingSnapshot
                if (snap != null) {
                  val check = DatabaseDurabilityHelper.runQuickCheck(db)
                  if (check is com.example.data.local.IntegrityCheckResult.Healthy) {
                    guard.markMigrationVerified(dbFile, snap)
                    pendingSnapshot = null
                  } else if (check is com.example.data.local.IntegrityCheckResult.Corrupted) {
                    throw IllegalStateException("QR database post-migration integrity check failed: ${check.detail}")
                  }
                }
              }
            },
          )
          .build()

        val snapToVerify = pendingSnapshot
        if (snapToVerify != null) {
          try {
            db.openHelper.writableDatabase
          } catch (t: Throwable) {
            runCatching { db.close() }
            val rollback = guard.rollbackToSnapshot(dbFile, snapToVerify)
            val msg = when (rollback) {
              is com.example.data.local.MigrationRollbackResult.RolledBack ->
                "QR database upgrade failed and the previous database was safely restored."
              is com.example.data.local.MigrationRollbackResult.Failed ->
                "QR database upgrade failed and automatic rollback could not finish: ${rollback.reason}."
            }
            throw IllegalStateException(msg, t)
          }
        }
        db
      }
  }
}
