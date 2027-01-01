package com.example.data.qr

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface QrMenuCmsDao {

  // --- Config ---
  @Query("SELECT * FROM customer_menu_config WHERE businessId = :businessId LIMIT 1")
  fun observeConfig(businessId: String): Flow<CustomerMenuConfigEntity?>

  @Query("SELECT * FROM customer_menu_config WHERE businessId = :businessId LIMIT 1")
  suspend fun getConfig(businessId: String): CustomerMenuConfigEntity?

  @Query("SELECT * FROM customer_menu_config WHERE businessId = :businessId LIMIT 1")
  fun getConfigSync(businessId: String): CustomerMenuConfigEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertConfig(config: CustomerMenuConfigEntity)

  @Query("DELETE FROM customer_menu_config WHERE businessId = :businessId")
  suspend fun deleteConfigForBusiness(businessId: String)

  // --- Banners ---
  @Query("SELECT * FROM customer_menu_banners WHERE businessId = :businessId ORDER BY displayOrder ASC, bannerId ASC")
  fun observeBanners(businessId: String): Flow<List<CustomerMenuBannerEntity>>

  @Query("SELECT * FROM customer_menu_banners WHERE businessId = :businessId ORDER BY displayOrder ASC, bannerId ASC")
  suspend fun getBanners(businessId: String): List<CustomerMenuBannerEntity>

  @Query("SELECT * FROM customer_menu_banners WHERE businessId = :businessId ORDER BY displayOrder ASC, bannerId ASC")
  fun getBannersSync(businessId: String): List<CustomerMenuBannerEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertBanners(banners: List<CustomerMenuBannerEntity>)

  @Query("DELETE FROM customer_menu_banners WHERE businessId = :businessId")
  suspend fun deleteAllBannersForBusiness(businessId: String)

  @Query("DELETE FROM customer_menu_banners WHERE businessId = :businessId AND bannerId NOT IN (:keepBannerIds)")
  suspend fun deleteStaleBannersForBusiness(businessId: String, keepBannerIds: List<String>)

  // --- Categories ---
  @Query("SELECT * FROM customer_menu_categories WHERE businessId = :businessId ORDER BY displayOrder ASC, categoryId ASC")
  fun observeCategories(businessId: String): Flow<List<CustomerMenuCategoryEntity>>

  @Query("SELECT * FROM customer_menu_categories WHERE businessId = :businessId ORDER BY displayOrder ASC, categoryId ASC")
  suspend fun getCategories(businessId: String): List<CustomerMenuCategoryEntity>

  @Query("SELECT * FROM customer_menu_categories WHERE businessId = :businessId ORDER BY displayOrder ASC, categoryId ASC")
  fun getCategoriesSync(businessId: String): List<CustomerMenuCategoryEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertCategories(categories: List<CustomerMenuCategoryEntity>)

  @Query("DELETE FROM customer_menu_categories WHERE businessId = :businessId")
  suspend fun deleteAllCategoriesForBusiness(businessId: String)

  @Query("DELETE FROM customer_menu_categories WHERE businessId = :businessId AND categoryId NOT IN (:keepCategoryIds)")
  suspend fun deleteStaleCategoriesForBusiness(businessId: String, keepCategoryIds: List<String>)

  // --- Menu Item Details ---
  @Query("SELECT * FROM menu_item_details WHERE businessId = :businessId ORDER BY displayOrder ASC, productId ASC")
  fun observeItemDetails(businessId: String): Flow<List<MenuItemDetailEntity>>

  @Query("SELECT * FROM menu_item_details WHERE businessId = :businessId ORDER BY displayOrder ASC, productId ASC")
  suspend fun getItemDetails(businessId: String): List<MenuItemDetailEntity>

  @Query("SELECT * FROM menu_item_details WHERE businessId = :businessId ORDER BY displayOrder ASC, productId ASC")
  fun getItemDetailsSync(businessId: String): List<MenuItemDetailEntity>

  @Query("SELECT * FROM menu_item_details WHERE businessId = :businessId AND productId = :productId LIMIT 1")
  suspend fun getItemDetail(businessId: String, productId: String): MenuItemDetailEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertItemDetails(details: List<MenuItemDetailEntity>)

  @Query("DELETE FROM menu_item_details WHERE businessId = :businessId")
  suspend fun deleteAllItemDetailsForBusiness(businessId: String)

  @Query("DELETE FROM menu_item_details WHERE businessId = :businessId AND productId NOT IN (:keepProductIds)")
  suspend fun deleteStaleItemDetailsForBusiness(businessId: String, keepProductIds: List<String>)

  @Query("DELETE FROM menu_item_details WHERE businessId = :businessId AND productId IN (:productIds)")
  suspend fun deleteItemDetailsByIds(businessId: String, productIds: List<String>)

  @Query("DELETE FROM customer_menu_categories WHERE businessId = :businessId AND categoryId IN (:categoryIds)")
  suspend fun deleteCategoriesByIds(businessId: String, categoryIds: List<String>)

  // --- CMS Asset Metadata (logo, cover, banners) ---
  @Query("SELECT * FROM cms_asset_metadata WHERE businessId = :businessId")
  suspend fun getAssetMetadataForBusiness(businessId: String): List<CmsAssetMetadataEntity>

  @Query("SELECT * FROM cms_asset_metadata WHERE businessId = :businessId AND assetKey = :assetKey LIMIT 1")
  suspend fun getAssetMetadata(businessId: String, assetKey: String): CmsAssetMetadataEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertAssetMetadata(entity: CmsAssetMetadataEntity)

  @Query("DELETE FROM cms_asset_metadata WHERE businessId = :businessId AND assetKey = :assetKey")
  suspend fun deleteAssetMetadata(businessId: String, assetKey: String)

  @Query("DELETE FROM cms_asset_metadata WHERE businessId = :businessId")
  suspend fun deleteAllAssetMetadataForBusiness(businessId: String)

  // --- Counts ---
  @Query("SELECT COUNT(*) FROM customer_menu_config WHERE businessId = :businessId")
  suspend fun countConfig(businessId: String): Int

  @Query("SELECT COUNT(*) FROM customer_menu_banners WHERE businessId = :businessId")
  suspend fun countBanners(businessId: String): Int

  @Query("SELECT COUNT(*) FROM customer_menu_categories WHERE businessId = :businessId")
  suspend fun countCategories(businessId: String): Int

  @Query("SELECT COUNT(*) FROM menu_item_details WHERE businessId = :businessId")
  suspend fun countItemDetails(businessId: String): Int

  /**
   * Atomically replaces the full Customer Menu CMS snapshot for [businessId] only.
   * Never touches rows belonging to any other businessId.
   * On failure the entire Room transaction rolls back, preserving the previous valid snapshot.
   */
  @Transaction
  suspend fun replaceFullCmsSnapshotAtomically(
    businessId: String,
    config: CustomerMenuConfigEntity?,
    banners: List<CustomerMenuBannerEntity>,
    categories: List<CustomerMenuCategoryEntity>,
    itemDetails: List<MenuItemDetailEntity>,
  ) {
    require(config == null || config.businessId == businessId) { "Config businessId mismatch" }
    require(banners.all { it.businessId == businessId }) { "Banner businessId mismatch" }
    require(categories.all { it.businessId == businessId }) { "Category businessId mismatch" }
    require(itemDetails.all { it.businessId == businessId }) { "Item detail businessId mismatch" }

    if (config != null) {
      upsertConfig(config)
    }

    if (banners.isEmpty()) {
      deleteAllBannersForBusiness(businessId)
    } else {
      upsertBanners(banners)
      deleteStaleBannersForBusiness(businessId, banners.map { it.bannerId })
    }

    if (categories.isEmpty()) {
      deleteAllCategoriesForBusiness(businessId)
    } else {
      upsertCategories(categories)
      deleteStaleCategoriesForBusiness(businessId, categories.map { it.categoryId })
    }

    if (itemDetails.isEmpty()) {
      deleteAllItemDetailsForBusiness(businessId)
    } else {
      upsertItemDetails(itemDetails)
      deleteStaleItemDetailsForBusiness(businessId, itemDetails.map { it.productId })
    }
  }

  /**
   * Atomically applies an incremental CMS update for [businessId] only without deleting omitted rows.
   */
  @Transaction
  suspend fun applyIncrementalCmsAtomically(
    businessId: String,
    config: CustomerMenuConfigEntity?,
    banners: List<CustomerMenuBannerEntity>,
    categories: List<CustomerMenuCategoryEntity>,
    itemDetails: List<MenuItemDetailEntity>,
    deletedProductIds: List<String> = emptyList(),
    deletedCategoryIds: List<String> = emptyList(),
  ) {
    require(config == null || config.businessId == businessId) { "Config businessId mismatch" }
    require(banners.all { it.businessId == businessId }) { "Banner businessId mismatch" }
    require(categories.all { it.businessId == businessId }) { "Category businessId mismatch" }
    require(itemDetails.all { it.businessId == businessId }) { "Item detail businessId mismatch" }

    if (config != null) upsertConfig(config)
    if (banners.isNotEmpty()) upsertBanners(banners)
    if (categories.isNotEmpty()) upsertCategories(categories)
    if (itemDetails.isNotEmpty()) upsertItemDetails(itemDetails)
    if (deletedProductIds.isNotEmpty()) deleteItemDetailsByIds(businessId, deletedProductIds)
    if (deletedCategoryIds.isNotEmpty()) deleteCategoriesByIds(businessId, deletedCategoryIds)
  }

  @Transaction
  suspend fun clearAllCmsForBusiness(businessId: String) {
    deleteConfigForBusiness(businessId)
    deleteAllBannersForBusiness(businessId)
    deleteAllCategoriesForBusiness(businessId)
    deleteAllItemDetailsForBusiness(businessId)
    deleteAllAssetMetadataForBusiness(businessId)
  }
}
