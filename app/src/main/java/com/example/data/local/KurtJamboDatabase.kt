package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
  entities = [
    LocalProductCategoryEntity::class,
    LocalProductEntity::class,
    LocalSaleSummaryEntity::class,
  ],
  version = 1,
  exportSchema = false,
)
abstract class KurtJamboDatabase : RoomDatabase() {
  abstract fun catalogDao(): CatalogDao

  companion object {
    const val DATABASE_NAME = "kurt_jambo_cashier.db"

    @Volatile
    private var instance: KurtJamboDatabase? = null

    fun getInstance(context: Context): KurtJamboDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          KurtJamboDatabase::class.java,
          DATABASE_NAME,
        ).build().also { instance = it }
      }
    }
  }
}
