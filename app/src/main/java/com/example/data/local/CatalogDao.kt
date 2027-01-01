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

data class LocalProductImagePathRef(
  val id: String,
  val imageLocalPath: String?,
)

data class LocalProductCategoryIdRef(
  val id: String,
  val categoryId: String,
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
        OR nameLower LIKE LOWER(:escapedQuery) || '%' ESCAPE '\'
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

  /**
   * Keyset-paginated product lookup (`ORDER BY name COLLATE NOCASE ASC, id ASC`).
   * Safe for catalogs with 10,000+ SKUs without OFFSET scanning.
   */
  @Query(
    """
    SELECT * FROM products
    WHERE businessId = :businessId
      AND isActive = 1
      AND (:categoryId IS NULL OR categoryId = :categoryId)
      AND (:availableOnly = 0 OR (isAvailable = 1 AND (trackStock = 0 OR stockQuantity IS NULL OR stockQuantity > 0)))
      AND (
        :escapedQuery = ''
        OR nameLower LIKE LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(name) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(COALESCE(code, '')) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(COALESCE(barcode, '')) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
        OR LOWER(categoryName) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\'
      )
      AND (
        :afterName IS NULL
        OR LOWER(name) > LOWER(:afterName)
        OR (LOWER(name) = LOWER(:afterName) AND id > :afterId)
      )
    ORDER BY name COLLATE NOCASE ASC, id ASC
    LIMIT :limit
    """,
  )
  suspend fun getProductsKeysetPageByEscapedQuery(
    businessId: String,
    categoryId: String?,
    escapedQuery: String,
    availableOnly: Boolean,
    afterName: String? = null,
    afterId: String = "",
    limit: Int = 100,
  ): List<LocalProductEntity>

  suspend fun getProductsKeysetPage(
    businessId: String,
    categoryId: String? = null,
    query: String = "",
    availableOnly: Boolean = false,
    afterName: String? = null,
    afterId: String = "",
    limit: Int = 100,
  ): List<LocalProductEntity> = getProductsKeysetPageByEscapedQuery(
    businessId = businessId,
    categoryId = categoryId,
    escapedQuery = SqlSearchEscaper.sanitizeAndEscapeLike(query),
    availableOnly = availableOnly,
    afterName = afterName,
    afterId = afterId,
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
    SELECT id FROM products
    WHERE businessId = :businessId AND isActive = 1
    """,
  )
  suspend fun getActiveProductIds(businessId: String): List<String>

  @Query(
    """
    SELECT id, imageLocalPath FROM products
    WHERE businessId = :businessId AND imageLocalPath IS NOT NULL
    """,
  )
  suspend fun getProductImagePaths(businessId: String): List<LocalProductImagePathRef>

  @Query(
    """
    SELECT id, categoryId FROM products
    WHERE businessId = :businessId AND id IN (:ids)
    """,
  )
  suspend fun getProductCategoryIdsByIds(
    businessId: String,
    ids: List<String>,
  ): List<LocalProductCategoryIdRef>

  suspend fun getProductCategoryIds(
    businessId: String,
    ids: Collection<String>,
  ): Map<String, String> {
    val cleanIds = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (businessId.isBlank() || cleanIds.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>(cleanIds.size)
    for (chunk in cleanIds.chunked(SQL_IN_BATCH_SIZE)) {
      for (ref in getProductCategoryIdsByIds(businessId, chunk)) {
        val catId = ref.categoryId.trim()
        if (catId.isNotEmpty()) {
          result[ref.id] = catId
        }
      }
    }
    return result
  }

  @Query(
    """
    UPDATE products
    SET imageLocalPath = :imageLocalPath, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND id = :productId
    """,
  )
  suspend fun updateProductImageLocalPath(
    businessId: String,
    productId: String,
    imageLocalPath: String?,
    updatedAtEpochMs: Long,
  )

  @Query(
    """
    UPDATE products
    SET isActive = 0, isAvailable = 0, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND isActive = 1 AND id IN (:ids)
    """,
  )
  suspend fun deactivateProductsByIds(
    businessId: String,
    ids: List<String>,
    updatedAtEpochMs: Long,
  )

  /**
   * Deactivates active products for [businessId] whose IDs are absent from [activeIds].
   * Uses an in-transaction set difference + bounded 500-ID `IN (:ids)` batches so it never
   * exceeds SQLite's 999 bind-parameter limit on Android 7–9 (API 24–29).
   */
  @Transaction
  suspend fun deactivateProductsNotIn(
    businessId: String,
    activeIds: List<String>,
    updatedAtEpochMs: Long,
  ) {
    if (activeIds.isEmpty()) {
      deactivateAllProductsForBusiness(businessId, updatedAtEpochMs)
      return
    }
    val activeSet = HashSet<String>(activeIds.size * 2)
    activeSet.addAll(activeIds)
    val toDeactivate = getActiveProductIds(businessId).filter { it !in activeSet }
    if (toDeactivate.isEmpty()) return
    for (chunk in toDeactivate.chunked(SQL_IN_BATCH_SIZE)) {
      deactivateProductsByIds(businessId, chunk, updatedAtEpochMs)
    }
  }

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
    SELECT id FROM product_categories
    WHERE businessId = :businessId AND isActive = 1
    """,
  )
  suspend fun getActiveCategoryIds(businessId: String): List<String>

  @Query(
    """
    UPDATE product_categories
    SET isActive = 0, updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId AND isActive = 1 AND id IN (:ids)
    """,
  )
  suspend fun deactivateCategoriesByIds(
    businessId: String,
    ids: List<String>,
    updatedAtEpochMs: Long,
  )

  /**
   * Deactivates active categories for [businessId] whose IDs are absent from [activeIds].
   * Uses an in-transaction set difference + bounded 500-ID `IN (:ids)` batches so it never
   * exceeds SQLite's 999 bind-parameter limit on Android 7–9 (API 24–29).
   */
  @Transaction
  suspend fun deactivateCategoriesNotIn(
    businessId: String,
    activeIds: List<String>,
    updatedAtEpochMs: Long,
  ) {
    if (activeIds.isEmpty()) {
      deactivateAllCategoriesForBusiness(businessId, updatedAtEpochMs)
      return
    }
    val activeSet = HashSet<String>(activeIds.size * 2)
    activeSet.addAll(activeIds)
    val toDeactivate = getActiveCategoryIds(businessId).filter { it !in activeSet }
    if (toDeactivate.isEmpty()) return
    for (chunk in toDeactivate.chunked(SQL_IN_BATCH_SIZE)) {
      deactivateCategoriesByIds(businessId, chunk, updatedAtEpochMs)
    }
  }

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
   * Safe for 0 to 5,000+ items on SQLite < 3.32.0 (Android API 24–29).
   */
  @Transaction
  suspend fun saveCatalogAtomically(
    categories: List<LocalProductCategoryEntity>,
    products: List<LocalProductEntity>,
    reconcileBusinessId: String? = null,
    updatedAtEpochMs: Long = 0L,
  ) {
    if (categories.isNotEmpty()) {
      for (chunk in categories.chunked(UPSERT_BATCH_SIZE)) {
        upsertCategories(chunk)
      }
    }
    if (products.isNotEmpty()) {
      for (chunk in products.chunked(UPSERT_BATCH_SIZE)) {
        upsertProducts(chunk)
      }
    }
    if (!reconcileBusinessId.isNullOrBlank()) {
      val categoryIds = categories
        .filter { it.businessId == reconcileBusinessId }
        .map { it.id }
      if (categoryIds.isEmpty()) {
        deactivateAllCategoriesForBusiness(reconcileBusinessId, updatedAtEpochMs)
      } else {
        deactivateCategoriesNotIn(reconcileBusinessId, categoryIds, updatedAtEpochMs)
      }
      val productIds = products
        .filter { it.businessId == reconcileBusinessId }
        .map { it.id }
      if (productIds.isEmpty()) {
        deactivateAllProductsForBusiness(reconcileBusinessId, updatedAtEpochMs)
      } else {
        deactivateProductsNotIn(reconcileBusinessId, productIds, updatedAtEpochMs)
      }
    }
  }

  /**
   * Atomically applies an incremental catalog delta (category/product upserts plus soft
   * deactivation of deleted products and categories) in a single SQLite transaction.
   * Any failure rolls back the entire delta so upserts and deletions never diverge.
   */
  @Transaction
  suspend fun applyIncrementalCatalogDeltaAtomically(
    businessId: String,
    categories: List<LocalProductCategoryEntity>,
    products: List<LocalProductEntity>,
    deletedProductIds: List<String>,
    deletedCategoryIds: List<String> = emptyList(),
    updatedAtEpochMs: Long,
  ) {
    if (categories.isNotEmpty()) {
      for (chunk in categories.chunked(UPSERT_BATCH_SIZE)) {
        upsertCategories(chunk)
      }
    }
    if (products.isNotEmpty()) {
      for (chunk in products.chunked(UPSERT_BATCH_SIZE)) {
        upsertProducts(chunk)
      }
    }
    val cleanDeletedProducts = deletedProductIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (cleanDeletedProducts.isNotEmpty()) {
      for (chunk in cleanDeletedProducts.chunked(SQL_IN_BATCH_SIZE)) {
        deactivateProductsByIds(
          businessId = businessId,
          ids = chunk,
          updatedAtEpochMs = updatedAtEpochMs,
        )
      }
    }
    val cleanDeletedCategories = deletedCategoryIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (cleanDeletedCategories.isNotEmpty()) {
      for (chunk in cleanDeletedCategories.chunked(SQL_IN_BATCH_SIZE)) {
        deactivateCategoriesByIds(
          businessId = businessId,
          ids = chunk,
          updatedAtEpochMs = updatedAtEpochMs,
        )
      }
    }
  }

  @Query(
    """
    SELECT * FROM products
    WHERE businessId = :businessId AND id = :productId
    LIMIT 1
    """,
  )
  suspend fun getProductById(businessId: String, productId: String): LocalProductEntity?

  @Query(
    """
    SELECT * FROM products
    WHERE businessId = :businessId AND isActive = 1
    ORDER BY categoryName COLLATE NOCASE ASC, name COLLATE NOCASE ASC
    LIMIT :limit
    """,
  )
  suspend fun getAllActiveProducts(businessId: String, limit: Int = 500): List<LocalProductEntity>

  @Query(
    """
    SELECT * FROM products
    WHERE businessId = :businessId AND isActive = 1
      AND id > :afterProductId
    ORDER BY id ASC
    LIMIT :limit
    """,
  )
  suspend fun getActiveProductsKeysetById(
    businessId: String,
    afterProductId: String = "",
    limit: Int = 500,
  ): List<LocalProductEntity>

  /**
   * Loads active products in bounded keyset pages up to [maxTotal] (default 5,000),
   * eliminating the silent 500-item QR menu truncation while keeping heap usage bounded.
   */
  suspend fun getAllActiveProductsBatched(
    businessId: String,
    pageSize: Int = 500,
    maxTotal: Int = 5_000,
  ): List<LocalProductEntity> {
    val result = ArrayList<LocalProductEntity>()
    var cursor = ""
    val step = pageSize.coerceIn(1, 500)
    while (result.size < maxTotal) {
      val page = getActiveProductsKeysetById(businessId, cursor, step)
      if (page.isEmpty()) break
      result.addAll(page)
      cursor = page.last().id
      if (page.size < step) break
    }
    return result.sortedWith(
      compareBy<LocalProductEntity, String>(String.CASE_INSENSITIVE_ORDER) { it.categoryName }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
    )
  }

  /**
   * Atomically decrements stock only for tracked products with sufficient available quantity.
   * Returns 1 when decremented, 0 when product is untracked, missing, or has insufficient stock.
   */
  @Query(
    """
    UPDATE products
    SET stockQuantity = stockQuantity - :decrementBy,
        isAvailable = CASE WHEN (stockQuantity - :decrementBy) <= 0 THEN 0 ELSE isAvailable END,
        updatedAtEpochMs = :updatedAtEpochMs
    WHERE businessId = :businessId
      AND id = :productId
      AND trackStock = 1
      AND stockQuantity IS NOT NULL
      AND stockQuantity >= :decrementBy
    """,
  )
  suspend fun decrementStockIfTracked(
    businessId: String,
    productId: String,
    decrementBy: Int,
    updatedAtEpochMs: Long,
  ): Int

  @Query("DELETE FROM products WHERE businessId = :businessId")
  suspend fun clearProductsForBusiness(businessId: String)

  @Query("DELETE FROM product_categories WHERE businessId = :businessId")
  suspend fun clearCategoriesForBusiness(businessId: String)

  companion object {
    /** Strictly below SQLite's 999 bind-parameter limit on API 24–29 (leaving headroom for businessId + updatedAt). */
    const val SQL_IN_BATCH_SIZE: Int = 500
    const val UPSERT_BATCH_SIZE: Int = 500
  }
}
