package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Active draft cart header scoped strictly to a single [businessId].
 * Zero sensitive cashier credentials or tokens are persisted here.
 */
@Entity(
  tableName = "cart_headers",
  indices = [
    Index(value = ["businessId"], unique = true),
    Index(value = ["updatedAtEpochMs"]),
  ],
)
data class LocalCartHeaderEntity(
  @PrimaryKey val cartId: String,
  val businessId: String,
  val currencyCode: String,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
)

/**
 * Persisted cart line item supporting modifier/variation identity and immutable captured pricing.
 * [lineId] is a deterministic hash of (businessId, productId, canonical configurationKey).
 */
@Entity(
  tableName = "cart_items",
  indices = [
    Index(value = ["businessId", "cartId"]),
    Index(value = ["businessId", "productId"]),
    Index(value = ["updatedAtEpochMs"]),
  ],
)
data class LocalCartItemEntity(
  @PrimaryKey val lineId: String,
  val cartId: String,
  val businessId: String,
  val productId: String,
  val productName: String,
  val categoryName: String,
  val currencyCode: String,
  val imageResName: String?,
  val configurationKey: String,
  val encodedSelectedOptions: String,
  val capturedBasePriceMinor: Long,
  val capturedOptionsDeltaMinor: Long,
  val currentCatalogPriceMinor: Long?,
  val quantity: Int,
  val isAvailableInCatalog: Boolean,
  val trackStock: Boolean,
  val stockQuantity: Int?,
  val isTaxable: Boolean,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
)
