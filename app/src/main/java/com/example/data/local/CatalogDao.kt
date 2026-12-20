package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class LocalDailySalesAggregate(
  val totalAmountMinor: Long,
  val transactionCount: Int,
)

@Dao
interface CatalogDao {

  @Query(
    """
    SELECT * FROM product_categories
    WHERE businessId = :businessId AND isActive = 1
    ORDER BY sortOrder ASC, name COLLATE NOCASE ASC
    """,
  )
  fun observeCategories(businessId: String): Flow<List<LocalProductCategoryEntity>>

  @Query(
    """
    SELECT * FROM products
    WHERE businessId = :businessId
      AND isActive = 1
      AND (:categoryId IS NULL OR categoryId = :categoryId)
      AND (:availableOnly = 0 OR (isAvailable = 1 AND (trackStock = 0 OR stockQuantity IS NULL OR stockQuantity > 0)))
      AND (
        :query = ''
        OR LOWER(name) LIKE '%' || LOWER(:query) || '%'
        OR LOWER(COALESCE(code, '')) LIKE '%' || LOWER(:query) || '%'
        OR LOWER(COALESCE(barcode, '')) LIKE '%' || LOWER(:query) || '%'
        OR LOWER(categoryName) LIKE '%' || LOWER(:query) || '%'
      )
    ORDER BY name COLLATE NOCASE ASC
    LIMIT :limit
    """,
  )
  fun observeProducts(
    businessId: String,
    categoryId: String?,
    query: String,
    availableOnly: Boolean,
    limit: Int = 200,
  ): Flow<List<LocalProductEntity>>

  @Query(
    """
    SELECT COUNT(*) FROM products
    WHERE businessId = :businessId AND isActive = 1
    """,
  )
  fun observeTotalProductCount(businessId: String): Flow<Int>

  @Query(
    """
    SELECT COALESCE(SUM(totalAmountMinor), 0) AS totalAmountMinor,
           COUNT(*) AS transactionCount
    FROM local_sale_records
    WHERE businessId = :businessId
      AND completedAtEpochMs >= :startOfDayEpochMs
      AND completedAtEpochMs < :endOfDayEpochMs
    """,
  )
  fun observeDailySalesSummary(
    businessId: String,
    startOfDayEpochMs: Long,
    endOfDayEpochMs: Long,
  ): Flow<LocalDailySalesAggregate>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertCategories(categories: List<LocalProductCategoryEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertProducts(products: List<LocalProductEntity>)

  @Query("DELETE FROM products WHERE businessId = :businessId")
  suspend fun clearProductsForBusiness(businessId: String)

  @Query("DELETE FROM product_categories WHERE businessId = :businessId")
  suspend fun clearCategoriesForBusiness(businessId: String)
}
