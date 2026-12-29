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
    dao.saveCatalogAtomically(
      categories = categories.map { it.toEntity(updatedAtEpochMs) },
      products = products.map { it.toEntity(updatedAtEpochMs) },
    )
  }

  override suspend fun saveFullCatalogSnapshot(
    businessId: String,
    categories: List<CatalogCategory>,
    products: List<CatalogProduct>,
    updatedAtEpochMs: Long,
  ) = withContext(ioDispatcher) {
    if (businessId.isBlank()) return@withContext
    dao.saveCatalogAtomically(
      categories = categories.map { it.toEntity(updatedAtEpochMs) },
      products = products.map { it.toEntity(updatedAtEpochMs) },
      reconcileBusinessId = businessId,
      updatedAtEpochMs = updatedAtEpochMs,
    )
  }

  override suspend fun clearCatalogForBusiness(businessId: String) = withContext(ioDispatcher) {
    if (businessId.isBlank()) return@withContext
    dao.clearProductsForBusiness(businessId)
    dao.clearCategoriesForBusiness(businessId)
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
    val sourceFlow = if (saleDao != null) {
      saleDao.observeAuthoritativeDailySalesSummary(
        businessId = businessId,
        startOfDayEpochMs = startOfDay,
        endOfDayEpochMs = endOfDay,
      )
    } else {
      dao.observeDailySalesSummary(
        businessId = businessId,
        startOfDayEpochMs = startOfDay,
        endOfDayEpochMs = endOfDay,
      )
    }
    return sourceFlow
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
    val start = Calendar.getInstance().apply {
      timeInMillis = nowMs
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val end = Calendar.getInstance().apply {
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
)
