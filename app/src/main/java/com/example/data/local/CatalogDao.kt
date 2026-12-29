package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.domain.history.SqlSearchEscaper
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
        :escapedQuery = ''
        OR LOWER(name) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(COALESCE(code, '')) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(COALESCE(barcode, '')) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(categoryName) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
      )
    ORDER BY name COLLATE NOCASE ASC
    LIMIT :limit
    """,
  )
  fun observeProductsByEscapedQuery(
    businessId: String,
    categoryId: String?,
    escapedQuery: String,
    availableOnly: Boolean,
    limit: Int = 200,
  ): Flow<List<LocalProductEntity>>

  /**
   * Searches active products using literal substring matching by escaping SQLite LIKE wildcards
   * (`%`, `_`, `\`) before executing the parameterized query.
   */
  fun observeProducts(
    businessId: String,
    categoryId: String?,
    query: String,
    availableOnly: Boolean,
    limit: Int = 200,
  ): Flow<List<LocalProductEntity>> = observeProductsByEscapedQuery(
    businessId = businessId,
    categoryId = categoryId,
    escapedQuery = SqlSearchEscaper.sanitizeAndEscapeLike(query),
    availableOnly = availableOnly,
    limit = limit,
  )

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

  @Query(
    """
    UPDATE products
    SET isActive = 0, isAvailable = 0, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND isActive = 1 AND id NOT IN (:activeIds)
    """,
  )
  suspend fun deactivateProductsNotIn(
    businessId: String,
    activeIds: List<String>,
    updatedAtEpochMs: Long,
  )

  @Query(
    """
    UPDATE products
    SET isActive = 0, isAvailable = 0, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND isActive = 1
    """,
  )
  suspend fun deactivateAllProductsForBusiness(
    businessId: String,
    updatedAtEpochMs: Long,
  )

  @Query(
    """
    UPDATE product_categories
    SET isActive = 0, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND isActive = 1 AND id NOT IN (:activeIds)
    """,
  )
  suspend fun deactivateCategoriesNotIn(
    businessId: String,
    activeIds: List<String>,
    updatedAtEpochMs: Long,
  )

  @Query(
    """
    UPDATE product_categories
    SET isActive = 0, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND isActive = 1
    """,
  )
  suspend fun deactivateAllCategoriesForBusiness(
    businessId: String,
    updatedAtEpochMs: Long,
  )

  /**
   * Atomically persists categories and products inside a single SQLite transaction so any failure
   * rolls back partial writes cleanly. When [reconcileBusinessId] is non-null, products and
   * categories absent from the authoritative full snapshot are marked inactive/unavailable
   * without deleting rows so historical sale references remain intact.
   */
  @Transaction
  suspend fun saveCatalogAtomically(
    categories: List<LocalProductCategoryEntity>,
    products: List<LocalProductEntity>,
    reconcileBusinessId: String? = null,
    updatedAtEpochMs: Long = 0L,
  ) {
    if (categories.isNotEmpty()) {
      upsertCategories(categories)
    }
    if (products.isNotEmpty()) {
      upsertProducts(products)
    }
    if (!reconcileBusinessId.isNullOrBlank()) {
      val categoryIds = categories.map { it.id }
      if (categoryIds.isEmpty()) {
        deactivateAllCategoriesForBusiness(reconcileBusinessId, updatedAtEpochMs)
      } else {
        deactivateCategoriesNotIn(reconcileBusinessId, categoryIds, updatedAtEpochMs)
      }
      val productIds = products.map { it.id }
      if (productIds.isEmpty()) {
        deactivateAllProductsForBusiness(reconcileBusinessId, updatedAtEpochMs)
      } else {
        deactivateProductsNotIn(reconcileBusinessId, productIds, updatedAtEpochMs)
      }
    }
  }

  @Query("DELETE FROM products WHERE businessId = :businessId")
  suspend fun clearProductsForBusiness(businessId: String)

  @Query("DELETE FROM product_categories WHERE businessId = :businessId")
  suspend fun clearCategoriesForBusiness(businessId: String)
}
