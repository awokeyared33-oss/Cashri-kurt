package com.example.data.local

import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.CatalogSyncStatus
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.catalog.SalesSummarySnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Business-scoped local product catalog contract.
 */
interface CatalogRepository {
  fun observeCategories(businessId: String): Flow<List<CatalogCategory>>

  fun observeProducts(
    businessId: String,
    categoryId: String? = null,
    query: String = "",
    availableOnly: Boolean = false,
  ): Flow<List<CatalogProduct>>

  fun observeTotalProductCount(businessId: String): Flow<Int>

  suspend fun saveCatalog(
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    updatedAtEpochMs: Long = System.currentTimeMillis(),
  )

  suspend fun saveFullCatalogSnapshot(
    businessId: String,
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    updatedAtEpochMs: Long = System.currentTimeMillis(),
  ) = saveCatalog(categories, products, updatedAtEpochMs)

  suspend fun saveIncrementalCatalogDelta(
    businessId: String,
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    deletedProductIds: List<String>,
    deletedCategoryIds: List<String> = emptyList(),
    updatedAtEpochMs: Long = System.currentTimeMillis(),
  ) = saveCatalog(categories, products, updatedAtEpochMs)

  suspend fun getProductImagePaths(businessId: String): Map<String, String> = emptyMap()

  suspend fun getProductCategoryIds(
    businessId: String,
    productIds: Collection<String>,
  ): Map<String, String> = emptyMap()

  suspend fun updateProductImageLocalPath(
    businessId: String,
    productId: String,
    imageLocalPath: String?,
    updatedAtEpochMs: Long = System.currentTimeMillis(),
  ) = Unit

  suspend fun clearCatalogForBusiness(businessId: String)
}

/**
 * Local completed sales summary contract used by the Sales header card.
 */
interface SalesSummaryRepository {
  fun observeTodaySummary(businessId: String): Flow<SalesSummarySnapshot>
}

/**
 * Honest Owner catalog sync boundary. Remains disconnected until Batch 7 defines Owner contracts.
 */
interface OwnerCatalogGateway {
  fun currentSyncStatus(): CatalogSyncStatus
}

object DisconnectedOwnerCatalogGateway : OwnerCatalogGateway {
  override fun currentSyncStatus(): CatalogSyncStatus = CatalogSyncStatus.OWNER_DISCONNECTED
}

/**
 * Room-backed local catalog repository executing database reads/writes strictly off the main thread.
 */
class RoomCatalogRepository(
  private val dao: CatalogDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val storageGuard: StorageGuard? = null,
  private val storageDir: java.io.File? = null,
  private val recoveryGate: DatabaseRecoveryGate = DatabaseRecoveryGate,
) : CatalogRepository {

  override fun observeCategories(businessId: String): Flow<List<CatalogCategory>> {
    if (businessId.isBlank()) return flowOf(emptyList())
    return dao.observeCategories(businessId)
      .map { rows -> rows.map { it.toDomain() } }
      .flowOn(ioDispatcher)
  }

  override fun observeProducts(
    businessId: String,
    categoryId: String?,
    query: String,
    availableOnly: Boolean,
  ): Flow<List<CatalogProduct>> {
    if (businessId.isBlank()) return flowOf(emptyList())
    val normalizedQuery = query.trim()
    return dao.observeProducts(
      businessId = businessId,
      categoryId = categoryId?.takeIf { it.isNotBlank() },
      query = normalizedQuery,
      availableOnly = availableOnly,
    )
      .map { rows -> rows.map { it.toDomain() } }
      .flowOn(ioDispatcher)
  }

  override fun observeTotalProductCount(businessId: String): Flow<Int> {
    if (businessId.isBlank()) return flowOf(0)
    return dao.observeTotalProductCount(businessId).flowOn(ioDispatcher)
  }

  override suspend fun saveCatalog(
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    updatedAtEpochMs: Long,
  ) = withContext(ioDispatcher) {
    if (categories.isEmpty() && products.isEmpty()) return@withContext
    val completed = recoveryGate.runWithWriteAccess {
      ensureStorageForSnapshot(categories.size, products.size)
      try {
        dao.saveCatalogAtomically(
          categories = categories.map { it.toEntity(updatedAtEpochMs) },
          products = products.map { it.toEntity(updatedAtEpochMs) },
        )
      } catch (e: Exception) {
        throw wrapStorageException(e, "Unable to save catalog update. Previous catalog kept.")
      }
    }
    if (completed == null) {
      throw IllegalStateException("Catalog update deferred while database maintenance or recovery is active.")
    }
  }

  override suspend fun getProductImagePaths(businessId: String): Map<String, String> =
    withContext(ioDispatcher) {
      if (businessId.isBlank()) return@withContext emptyMap()
      dao.getProductImagePaths(businessId)
        .mapNotNull { ref ->
          val p = ref.imageLocalPath?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
          ref.id to p
        }
        .toMap()
    }

  override suspend fun getProductCategoryIds(
    businessId: String,
    productIds: Collection<String>,
  ): Map<String, String> = withContext(ioDispatcher) {
    if (businessId.isBlank() || productIds.isEmpty()) return@withContext emptyMap()
    dao.getProductCategoryIds(businessId, productIds)
  }

  override suspend fun updateProductImageLocalPath(
    businessId: String,
    productId: String,
    imageLocalPath: String?,
    updatedAtEpochMs: Long,
  ) = withContext(ioDispatcher) {
    if (businessId.isBlank() || productId.isBlank()) return@withContext
    recoveryGate.runWithWriteAccess {
      dao.updateProductImageLocalPath(
        businessId = businessId,
        productId = productId,
        imageLocalPath = imageLocalPath?.takeIf { it.isNotBlank() },
        updatedAtEpochMs = updatedAtEpochMs,
      )
    }
    Unit
  }

  override suspend fun saveFullCatalogSnapshot(
    businessId: String,
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    updatedAtEpochMs: Long,
  ) = withContext(ioDispatcher) {
    if (businessId.isBlank()) return@withContext
    val completed = recoveryGate.runWithWriteAccess {
      ensureStorageForSnapshot(categories.size, products.size)
      try {
        val existingImagePaths = dao.getProductImagePaths(businessId)
          .mapNotNull { ref ->
            val p = ref.imageLocalPath?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ref.id to p
          }
          .toMap()
        val preservedProducts = products.map { product ->
          if (product.imageLocalPath.isNullOrBlank()) {
            val existing = existingImagePaths[product.id]
            if (existing != null) product.copy(imageLocalPath = existing) else product
          } else {
            product
          }
        }
        dao.saveCatalogAtomically(
          categories = categories.map { it.toEntity(updatedAtEpochMs) },
          products = preservedProducts.map { it.toEntity(it.updatedAtEpochMs ?: updatedAtEpochMs) },
          reconcileBusinessId = businessId,
          updatedAtEpochMs = updatedAtEpochMs,
        )
      } catch (e: Exception) {
        throw wrapStorageException(e, "Unable to save catalog snapshot. Previous catalog kept.")
      }
    }
    if (completed == null) {
      throw IllegalStateException("Catalog snapshot deferred while database maintenance or recovery is active.")
    }
  }

  override suspend fun saveIncrementalCatalogDelta(
    businessId: String,
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    deletedProductIds: List<String>,
    deletedCategoryIds: List<String>,
    updatedAtEpochMs: Long,
  ) = withContext(ioDispatcher) {
    if (businessId.isBlank()) return@withContext
    if (categories.isEmpty() && products.isEmpty() && deletedProductIds.isEmpty() && deletedCategoryIds.isEmpty()) {
      return@withContext
    }
    val completed = recoveryGate.runWithWriteAccess {
      ensureStorageForSnapshot(categories.size, products.size)
      try {
        val existingImagePaths = dao.getProductImagePaths(businessId)
          .mapNotNull { ref ->
            val p = ref.imageLocalPath?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ref.id to p
          }
          .toMap()
        val preservedProducts = products.map { product ->
          if (product.imageLocalPath.isNullOrBlank()) {
            val existing = existingImagePaths[product.id]
            if (existing != null) product.copy(imageLocalPath = existing) else product
          } else {
            product
          }
        }
        dao.applyIncrementalCatalogDeltaAtomically(
          businessId = businessId,
          categories = categories.map { it.toEntity(updatedAtEpochMs) },
          products = preservedProducts.map { it.toEntity(it.updatedAtEpochMs ?: updatedAtEpochMs) },
          deletedProductIds = deletedProductIds,
          deletedCategoryIds = deletedCategoryIds,
          updatedAtEpochMs = updatedAtEpochMs,
        )
      } catch (e: Exception) {
        throw wrapStorageException(e, "Unable to apply incremental catalog update. Previous catalog kept.")
      }
    }
    if (completed == null) {
      throw IllegalStateException("Incremental catalog update deferred while database maintenance or recovery is active.")
    }
  }

  private fun ensureStorageForSnapshot(categoryCount: Int, productCount: Int) {
    val guard = storageGuard ?: return
    val dir = storageDir ?: return
    val check = guard.checkForCatalogSnapshot(dir, categoryCount, productCount)
    if (check is StorageCheckResult.Insufficient) {
      throw InsufficientStorageException(check)
    }
  }

  private fun wrapStorageException(e: Exception, fallback: String): Exception =
    if (StorageGuard.isStorageFullError(e)) {
      java.io.IOException(StorageGuard.toOfflineErrorMessage(e, fallback), e)
    } else {
      e
    }

  override suspend fun clearCatalogForBusiness(businessId: String) = withContext(ioDispatcher) {
    if (businessId.isBlank()) return@withContext
    val completed = recoveryGate.runWithWriteAccess {
      dao.clearProductsForBusiness(businessId)
      dao.clearCategoriesForBusiness(businessId)
    }
    if (completed == null) {
      throw IllegalStateException("Catalog clear deferred while database maintenance or recovery is active.")
    }
  }
}

class RoomSalesSummaryRepository(
  private val dao: CatalogDao,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val saleDao: SaleDao? = null,
) : SalesSummaryRepository {

  override fun observeTodaySummary(businessId: String): Flow<SalesSummarySnapshot> {
    if (businessId.isBlank()) return flowOf(SalesSummarySnapshot())
    val (startOfDay, endOfDay) = todayBoundsEpochMs(clockMs())
    if (saleDao != null) {
      return saleDao.observeDailySalesByCurrency(
        businessId = businessId,
        startOfDayEpochMs = startOfDay,
        endOfDayEpochMs = endOfDay,
      )
        .map { rows ->
          when {
            rows.isEmpty() -> SalesSummarySnapshot()
            rows.size == 1 -> {
              val only = rows.first()
              SalesSummarySnapshot(
                totalAmountMinor = only.totalAmountMinor,
                transactionCount = only.transactionCount,
                currencyCode = only.currencyCode,
                currencyFractionDigits = only.currencyFractionDigits,
                hasMixedCurrencies = false,
              )
            }
            else -> {
              // Do not sum different currencies together without an authoritative FX rate.
              val primary = rows.first()
              SalesSummarySnapshot(
                totalAmountMinor = primary.totalAmountMinor,
                transactionCount = rows.sumOf { it.transactionCount },
                currencyCode = primary.currencyCode,
                currencyFractionDigits = primary.currencyFractionDigits,
                hasMixedCurrencies = true,
              )
            }
          }
        }
        .flowOn(ioDispatcher)
    }
    return dao.observeDailySalesSummary(
      businessId = businessId,
      startOfDayEpochMs = startOfDay,
      endOfDayEpochMs = endOfDay,
    )
      .map { aggregate ->
        SalesSummarySnapshot(
          totalAmountMinor = aggregate.totalAmountMinor,
          transactionCount = aggregate.transactionCount,
          currencyCode = MoneyFormatter.DEFAULT_CURRENCY_CODE,
        )
      }
      .flowOn(ioDispatcher)
  }

  private fun todayBoundsEpochMs(nowMs: Long): Pair<Long, Long> {
    val tz = DayKeyFormatter.ETHIOPIA_TIME_ZONE
    val start = Calendar.getInstance(tz).apply {
      timeInMillis = nowMs
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val end = Calendar.getInstance(tz).apply {
      timeInMillis = start
      add(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis
    return start to end
  }
}

private fun LocalProductCategoryEntity.toDomain() = CatalogCategory(
  id = id,
  businessId = businessId,
  name = name,
  sortOrder = sortOrder,
  isActive = isActive,
)

private fun CatalogCategory.toEntity(updatedAtEpochMs: Long) = LocalProductCategoryEntity(
  id = id,
  businessId = businessId,
  name = name,
  sortOrder = sortOrder,
  isActive = isActive,
  updatedAtEpochMs = updatedAtEpochMs,
)

private fun LocalProductEntity.toDomain() = CatalogProduct(
  id = id,
  businessId = businessId,
  categoryId = categoryId,
  categoryName = categoryName,
  name = name,
  code = code,
  barcode = barcode,
  description = description,
  unitPriceMinor = unitPriceMinor,
  currencyCode = currencyCode,
  imageResName = imageResName,
  imageLocalPath = imageLocalPath,
  isAvailable = isAvailable,
  isActive = isActive,
  trackStock = trackStock,
  stockQuantity = stockQuantity,
  isTaxable = isTaxable,
  updatedAtEpochMs = updatedAtEpochMs,
  costPriceMinor = costPriceMinor,
)

private fun CatalogProduct.toEntity(updatedAtEpochMs: Long) = LocalProductEntity(
  id = id,
  businessId = businessId,
  categoryId = categoryId,
  categoryName = categoryName,
  name = name,
  code = code,
  barcode = barcode,
  description = description,
  unitPriceMinor = unitPriceMinor,
  currencyCode = currencyCode,
  imageResName = imageResName,
  imageLocalPath = imageLocalPath,
  isAvailable = isAvailable,
  isActive = isActive,
  trackStock = trackStock,
  stockQuantity = stockQuantity,
  isTaxable = isTaxable,
  updatedAtEpochMs = updatedAtEpochMs,
  costPriceMinor = costPriceMinor,
  nameLower = name.lowercase(java.util.Locale.US),
)
