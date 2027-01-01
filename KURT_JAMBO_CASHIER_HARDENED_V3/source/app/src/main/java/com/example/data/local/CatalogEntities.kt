package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "product_categories",
  indices = [
    Index(value = ["businessId", "isActive", "sortOrder"]),
  ],
)
data class LocalProductCategoryEntity(
  @PrimaryKey val id: String,
  val businessId: String,
  val name: String,
  val sortOrder: Int,
  val isActive: Boolean,
  val updatedAtEpochMs: Long,
)

@Entity(
  tableName = "products",
  indices = [
    Index(value = ["businessId", "isActive", "categoryId"]),
    Index(value = ["businessId", "name"]),
    Index(value = ["businessId", "code"]),
    Index(value = ["businessId", "barcode"]),
    Index(value = ["businessId", "nameLower"]),
  ],
)
data class LocalProductEntity(
  @PrimaryKey val id: String,
  val businessId: String,
  val categoryId: String,
  val categoryName: String,
  val name: String,
  val code: String?,
  val barcode: String?,
  val description: String?,
  val unitPriceMinor: Long,
  val currencyCode: String,
  val imageResName: String?,
  val imageLocalPath: String?,
  val isAvailable: Boolean,
  val isActive: Boolean,
  val trackStock: Boolean,
  val stockQuantity: Int?,
  @ColumnInfo(defaultValue = "1")
  val isTaxable: Boolean = true,
  val updatedAtEpochMs: Long,
  val costPriceMinor: Long? = null,
  val nameLower: String? = null,
)

/**
 * Read-only local completed sales summary table backing the Sales header card honestly.
 * Batch 5 will populate real records on sale completion; until then queries naturally return 0.
 */
@Entity(
  tableName = "local_sale_records",
  indices = [
    Index(value = ["businessId", "completedAtEpochMs"]),
  ],
)
data class LocalSaleSummaryEntity(
  @PrimaryKey val saleId: String,
  val businessId: String,
  val totalAmountMinor: Long,
  val currencyCode: String,
  val completedAtEpochMs: Long,
)
