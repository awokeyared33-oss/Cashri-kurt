package com.example.data.qr

import com.example.domain.qr.CmsAssetKeys
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrMenuBanner
import com.example.domain.qr.QrMenuCategoryMeta
import com.example.domain.qr.QrMenuCmsSnapshot
import com.example.domain.qr.QrMenuProductMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Room-backed authoritative store for Owner v6 Customer QR Menu CMS tables and local CMS asset
 * metadata (`logo`, `cover`, `banners`).
 *
 * Guarantees:
 * - Strict per-business isolation across config, banners, categories, item details, and assets.
 * - Full snapshots commit atomically in a single Room transaction, removing stale rows for that
 *   `businessId` only.
 * - Throws on database error so the caller NEVER advances `menuCmsVersion` after a failed write.
 */
class RoomQrMenuCmsStore(
  private val cmsDao: QrMenuCmsDao,
) : QrMenuCmsStore {

  override fun load(businessId: String): QrMenuCmsSnapshot? {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return null
    return runCatching {
      val cfg = cmsDao.getConfigSync(cleanBiz)
      val banners = cmsDao.getBannersSync(cleanBiz)
      val categories = cmsDao.getCategoriesSync(cleanBiz)
      val details = cmsDao.getItemDetailsSync(cleanBiz)
      if (cfg == null && banners.isEmpty() && categories.isEmpty() && details.isEmpty()) {
        return@runCatching null
      }
      buildSnapshot(cleanBiz, cfg, banners, categories, details)
    }.getOrNull()
  }

  suspend fun loadAsync(businessId: String): QrMenuCmsSnapshot? = withContext(Dispatchers.IO) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext null
    val cfg = cmsDao.getConfig(cleanBiz)
    val banners = cmsDao.getBanners(cleanBiz)
    val categories = cmsDao.getCategories(cleanBiz)
    val details = cmsDao.getItemDetails(cleanBiz)
    if (cfg == null && banners.isEmpty() && categories.isEmpty() && details.isEmpty()) {
      return@withContext null
    }
    buildSnapshot(cleanBiz, cfg, banners, categories, details)
  }

  suspend fun isEmptyForBusiness(businessId: String): Boolean = withContext(Dispatchers.IO) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext true
    cmsDao.countConfig(cleanBiz) == 0 &&
      cmsDao.countBanners(cleanBiz) == 0 &&
      cmsDao.countCategories(cleanBiz) == 0 &&
      cmsDao.countItemDetails(cleanBiz) == 0
  }

  suspend fun getConfig(businessId: String): CustomerMenuConfigEntity? =
    withContext(Dispatchers.IO) { cmsDao.getConfig(businessId.trim()) }

  suspend fun getBanners(businessId: String): List<CustomerMenuBannerEntity> =
    withContext(Dispatchers.IO) { cmsDao.getBanners(businessId.trim()) }

  suspend fun getCategories(businessId: String): List<CustomerMenuCategoryEntity> =
    withContext(Dispatchers.IO) { cmsDao.getCategories(businessId.trim()) }

  suspend fun getItemDetails(businessId: String): List<MenuItemDetailEntity> =
    withContext(Dispatchers.IO) { cmsDao.getItemDetails(businessId.trim()) }

  suspend fun getAssetMetadata(businessId: String, assetKey: String): CmsAssetMetadataEntity? =
    withContext(Dispatchers.IO) {
      val cleanBiz = businessId.trim()
      val cleanKey = assetKey.trim()
      if (!CmsAssetKeys.isAllowedCmsAssetKey(cleanBiz, cleanKey)) return@withContext null
      cmsDao.getAssetMetadata(cleanBiz, cleanKey)
    }

  suspend fun getAllAssetMetadata(businessId: String): List<CmsAssetMetadataEntity> =
    withContext(Dispatchers.IO) { cmsDao.getAssetMetadataForBusiness(businessId.trim()) }

  suspend fun upsertAssetMetadata(entity: CmsAssetMetadataEntity) = withContext(Dispatchers.IO) {
    require(CmsAssetKeys.isAllowedCmsAssetKey(entity.businessId, entity.assetKey)) {
      "Rejected invalid CMS asset key"
    }
    cmsDao.upsertAssetMetadata(entity)
  }

  suspend fun deleteAssetMetadata(businessId: String, assetKey: String) =
    withContext(Dispatchers.IO) { cmsDao.deleteAssetMetadata(businessId.trim(), assetKey.trim()) }

  suspend fun replaceFullOwnerSnapshot(
    businessId: String,
    config: CustomerMenuConfigEntity?,
    banners: List<CustomerMenuBannerEntity>,
    categories: List<CustomerMenuCategoryEntity>,
    itemDetails: List<MenuItemDetailEntity>,
  ) = withContext(Dispatchers.IO) {
    cmsDao.replaceFullCmsSnapshotAtomically(
      businessId = businessId.trim(),
      config = config,
      banners = banners,
      categories = categories,
      itemDetails = itemDetails,
    )
  }

  suspend fun applyIncrementalOwnerSnapshot(
    businessId: String,
    config: CustomerMenuConfigEntity?,
    banners: List<CustomerMenuBannerEntity>,
    categories: List<CustomerMenuCategoryEntity>,
    itemDetails: List<MenuItemDetailEntity>,
    deletedProductIds: List<String> = emptyList(),
    deletedCategoryIds: List<String> = emptyList(),
  ) = withContext(Dispatchers.IO) {
    cmsDao.applyIncrementalCmsAtomically(
      businessId = businessId.trim(),
      config = config,
      banners = banners,
      categories = categories,
      itemDetails = itemDetails,
      deletedProductIds = deletedProductIds,
      deletedCategoryIds = deletedCategoryIds,
    )
  }

  suspend fun saveFullAsync(snapshot: QrMenuCmsSnapshot): Boolean = withContext(Dispatchers.IO) {
    val cleanBiz = snapshot.businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext false
    val clean = FileQrMenuCmsStore.sanitizeSnapshot(snapshot.copy(businessId = cleanBiz))
    runCatching {
      cmsDao.replaceFullCmsSnapshotAtomically(
        businessId = cleanBiz,
        config = clean.toConfigEntity(),
        banners = clean.banners.mapIndexed { idx, b -> b.toEntity(cleanBiz, idx, clean.updatedAtEpochMs) },
        categories = clean.categories.values.map { it.toEntity(cleanBiz, clean.updatedAtEpochMs) },
        itemDetails = clean.products.values.map { it.toEntity(cleanBiz, clean.updatedAtEpochMs) },
      )
      true
    }.getOrDefault(false)
  }

  suspend fun applyDeltaAsync(
    update: QrMenuCmsSnapshot,
    deletedProductIds: List<String> = emptyList(),
    deletedCategoryIds: List<String> = emptyList(),
  ): Boolean = withContext(Dispatchers.IO) {
    val cleanBiz = update.businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext false
    val clean = FileQrMenuCmsStore.sanitizeSnapshot(update.copy(businessId = cleanBiz))
    runCatching {
      val banners = if (clean.hasExplicitBanners) {
        clean.banners.mapIndexed { idx, b -> b.toEntity(cleanBiz, idx, clean.updatedAtEpochMs) }
      } else {
        emptyList()
      }
      cmsDao.applyIncrementalCmsAtomically(
        businessId = cleanBiz,
        config = if (clean.businessNameEnglish.isNotBlank() || clean.businessNameAmharic.isNotBlank()) {
          clean.toConfigEntity()
        } else {
          null
        },
        banners = banners,
        categories = clean.categories.values.map { it.toEntity(cleanBiz, clean.updatedAtEpochMs) },
        itemDetails = clean.products.values.map { it.toEntity(cleanBiz, clean.updatedAtEpochMs) },
        deletedProductIds = deletedProductIds,
        deletedCategoryIds = deletedCategoryIds,
      )
      true
    }.getOrDefault(false)
  }

  suspend fun clearAsync(businessId: String) = withContext(Dispatchers.IO) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) return@withContext
    runCatching { cmsDao.clearAllCmsForBusiness(cleanBiz) }
  }

  override fun saveFull(snapshot: QrMenuCmsSnapshot): Boolean =
    kotlinx.coroutines.runBlocking(Dispatchers.IO) { saveFullAsync(snapshot) }

  override fun applyDelta(
    update: QrMenuCmsSnapshot,
    deletedProductIds: List<String>,
    deletedCategoryIds: List<String>,
  ): Boolean = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
    applyDeltaAsync(update, deletedProductIds, deletedCategoryIds)
  }

  override fun clear(businessId: String) {
    kotlinx.coroutines.runBlocking(Dispatchers.IO) { clearAsync(businessId) }
  }

  private fun buildSnapshot(
    businessId: String,
    cfg: CustomerMenuConfigEntity?,
    banners: List<CustomerMenuBannerEntity>,
    categories: List<CustomerMenuCategoryEntity>,
    details: List<MenuItemDetailEntity>,
  ): QrMenuCmsSnapshot = QrMenuCmsSnapshot(
    businessId = businessId,
    businessNameEnglish = cfg?.restaurantNameEnglish.orEmpty(),
    businessNameAmharic = cfg?.restaurantNameAmharic.orEmpty(),
    currencyCode = "ETB",
    currencySymbol = cfg?.currencySymbol?.ifBlank { "ብር" } ?: "ብር",
    defaultLanguage = QrMenuCmsSnapshot.normalizeLanguage(cfg?.defaultLanguage),
    updatedAtEpochMs = maxOf(
      cfg?.updatedAtMs ?: 0L,
      banners.maxOfOrNull { it.updatedAtMs } ?: 0L,
      categories.maxOfOrNull { it.updatedAtMs } ?: 0L,
      details.maxOfOrNull { it.updatedAtMs } ?: 0L,
    ),
    banners = banners.map { b ->
      QrMenuBanner(
        bannerId = b.bannerId,
        titleAmharic = b.headlineAmharic,
        titleEnglish = b.headlineEnglish,
        subtitleAmharic = b.subtitleAmharic,
        subtitleEnglish = b.subtitleEnglish,
        ctaLabelAmharic = b.buttonTextAmharic,
        ctaLabelEnglish = b.buttonTextEnglish,
        imageUrl = if (b.assetKey.isNotBlank() && b.imageId.isNotBlank()) {
          "/api/qr/v1/menu/asset/${QrCryptoHelper.urlEncode(b.assetKey)}?biz=${QrCryptoHelper.urlEncode(businessId)}"
        } else {
          null
        },
        targetCategoryId = b.targetCategoryId.takeIf { it.isNotBlank() },
        displayOrder = b.displayOrder,
        isActive = b.isEnabled,
      )
    },
    hasExplicitBanners = banners.isNotEmpty(),
    categories = categories.associate { c ->
      c.categoryId to QrMenuCategoryMeta(
        categoryId = c.categoryId,
        nameAmharic = c.nameAmharic,
        nameEnglish = c.nameEnglish,
        emojiIcon = c.iconEmoji,
        displayOrder = c.displayOrder,
        isActive = c.isVisible,
      )
    },
    products = details.associate { d ->
      d.productId to QrMenuProductMeta(
        productId = d.productId,
        descriptionAmharic = d.descriptionAmharic,
        descriptionEnglish = d.descriptionEnglish,
        ingredients = d.ingredients,
        allergens = d.allergens,
        prepTimeMinutes = d.prepTimeMinutes.takeIf { it > 0 },
        servingSizeLabel = d.servingSizeLabel,
        caloriesKcal = d.caloriesKcal,
        proteinGrams = d.proteinGrams,
        carbsGrams = d.carbsGrams,
        fatGrams = d.fatGrams,
        nutritionNotes = d.nutritionNotes,
        rating = d.ratingScore,
        isFeatured = d.isFeatured,
        displayOrder = d.displayOrder,
      )
    },
  )

  private fun QrMenuCmsSnapshot.toConfigEntity() = CustomerMenuConfigEntity(
    businessId = businessId,
    restaurantNameEnglish = businessNameEnglish,
    restaurantNameAmharic = businessNameAmharic,
    defaultLanguage = if (defaultLanguage.equals("en", ignoreCase = true)) {
      CustomerMenuConfigEntity.LANG_ENGLISH
    } else {
      CustomerMenuConfigEntity.LANG_AMHARIC
    },
    currencySymbol = currencySymbol.ifBlank { "ብር" },
    updatedAtMs = updatedAtEpochMs,
  )

  private fun QrMenuBanner.toEntity(businessId: String, fallbackOrder: Int, updatedAtMs: Long) =
    CustomerMenuBannerEntity(
      bannerId = bannerId,
      businessId = businessId,
      headlineAmharic = titleAmharic,
      headlineEnglish = titleEnglish,
      subtitleAmharic = subtitleAmharic,
      subtitleEnglish = subtitleEnglish,
      buttonTextAmharic = ctaLabelAmharic,
      buttonTextEnglish = ctaLabelEnglish,
      targetCategoryId = targetCategoryId.orEmpty(),
      isEnabled = isActive,
      displayOrder = if (displayOrder >= 0) displayOrder else fallbackOrder,
      updatedAtMs = updatedAtMs,
    )

  private fun QrMenuCategoryMeta.toEntity(businessId: String, updatedAtMs: Long) =
    CustomerMenuCategoryEntity(
      businessId = businessId,
      categoryId = categoryId,
      nameAmharic = nameAmharic,
      nameEnglish = nameEnglish,
      iconEmoji = emojiIcon.ifBlank { "🍽️" },
      displayOrder = displayOrder,
      isVisible = isActive,
      updatedAtMs = updatedAtMs,
    )

  private fun QrMenuProductMeta.toEntity(businessId: String, updatedAtMs: Long) =
    MenuItemDetailEntity(
      businessId = businessId,
      productId = productId,
      descriptionEnglish = descriptionEnglish,
      descriptionAmharic = descriptionAmharic,
      ingredients = ingredients,
      allergens = allergens,
      caloriesKcal = caloriesKcal,
      proteinGrams = proteinGrams,
      carbsGrams = carbsGrams,
      fatGrams = fatGrams,
      nutritionNotes = nutritionNotes,
      prepTimeMinutes = prepTimeMinutes ?: 0,
      servingSizeLabel = servingSizeLabel,
      isFeatured = isFeatured,
      ratingScore = rating,
      displayOrder = displayOrder ?: 0,
      updatedAtMs = updatedAtMs,
    )
}
