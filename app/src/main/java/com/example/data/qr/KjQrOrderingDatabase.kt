package com.example.data.qr

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.DatabaseDurabilityHelper

/**
 * Dedicated durable SQLite database for KJ SMART BUSINESS 3Y Customer QR Ordering & Waiter role.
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
  ],
  version = 1,
  exportSchema = true,
)
abstract class KjQrOrderingDatabase : RoomDatabase() {
  abstract fun qrOrderingDao(): QrOrderingDao

  companion object {
    const val DATABASE_NAME = "kj_qr_ordering.db"
    const val SCHEMA_VERSION = 1

    @Volatile
    private var instance: KjQrOrderingDatabase? = null

    fun getInstance(context: Context): KjQrOrderingDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          KjQrOrderingDatabase::class.java,
          DATABASE_NAME,
        )
          .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
          .addCallback(
            object : RoomDatabase.Callback() {
              override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                DatabaseDurabilityHelper.applyDurabilityPragmas(db)
              }
            },
          )
          .build()
          .also { instance = it }
      }
    }
  }
}
