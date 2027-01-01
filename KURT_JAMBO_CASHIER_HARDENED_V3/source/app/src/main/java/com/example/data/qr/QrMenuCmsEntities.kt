package com.example.data.qr

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Authoritative Owner-managed Customer QR Menu CMS tables stored in [KjQrOrderingDatabase] (v2),
 * matching Owner's `SmartBusinessEntities.kt` schema verbatim while keeping
 * [com.example.data.local.KurtJamboDatabase] (v7) completely untouched.
 *
 * Security invariants:
 * - Zero secrets, zero PINs, zero password hashes, zero QR HMAC keys, zero `costPrice`, zero TIN.
 * - Strictly isolated by `businessId`.
 */
@Entity(tableName = "customer_menu_config")
data class CustomerMenuConfigEntity(
  @PrimaryKey val businessId: String,
  val restaurantNameEnglish: String = "Kurt & Jambo",
  val restaurantNameAmharic: String = "ኩርት እና ጃምቦ",
  val restaurantSubtitleEnglish: String = "Restaurant & Cafe",
  val restaurantSubtitleAmharic: String = "ሬስቶራንት እና ካፌ",
  val welcomeHeadlineAmharic: String = "እንኳን ደህና መጣችሁ!",
  val welcomeHeadlineEnglish: String = "Welcome!",
  val welcomeDescriptionAmharic: String = "ጥሩ ምግብ፣ ጥሩ አከባቢ!",
  val welcomeDescriptionEnglish: String = "Great food, great atmosphere!",
  val contactPhone: String = "",
  val contactAddress: String = "",
  val contactHours: String = "",
  val contactEmail: String = "",
  val contactSocial: String = "",
  val logoAssetKey: String = "",
  val logoImageId: String = "",
  val logoImageVersion: Long = 0L,
  val logoSha256: String = "",
  val coverAssetKey: String = "",
  val coverImageId: String = "",
  val coverImageVersion: Long = 0L,
  val coverSha256: String = "",
  val defaultLanguage: String = LANG_AMHARIC,
  val secondaryLanguage: String = LANG_ENGLISH,
  val showBanners: Boolean = true,
  val showPrices: Boolean = true,
  val showIngredients: Boolean = true,
  val showAllergens: Boolean = true,
  val showPrepTime: Boolean = true,
  val showCalories: Boolean = false,
  val showFeaturedSection: Boolean = true,
  val orderingInstructionsAmharic: String = "ትዕዛዝዎን ከመረጡ በኋላ ያረጋግጡ። ክፍያ በካሺየር ወይም በአስተናጋጅ በኩል ይፈጸማል።",
  val orderingInstructionsEnglish: String = "Select your items and confirm your order. Payment is completed directly with your Cashier or Waiter.",
  val currencySymbol: String = "ብር",
  val contentVersion: Long = 1L,
  val updatedAtMs: Long = 0L,
) {
  companion object {
    const val LANG_AMHARIC = "AM"
    const val LANG_ENGLISH = "EN"
  }
}

@Entity(
  tableName = "customer_menu_banners",
  indices = [
    Index(value = ["businessId", "displayOrder"]),
    Index(value = ["businessId", "isEnabled"]),
  ],
)
data class CustomerMenuBannerEntity(
  @PrimaryKey val bannerId: String,
  val businessId: String,
  val headlineAmharic: String = "",
  val headlineEnglish: String = "",
  val subtitleAmharic: String = "",
  val subtitleEnglish: String = "",
  val buttonTextAmharic: String = "",
  val buttonTextEnglish: String = "",
  val targetCategoryId: String = "",
  val assetKey: String = "",
  val imageId: String = "",
  val imageVersion: Long = 0L,
  val imageSha256: String = "",
  val isEnabled: Boolean = true,
  val displayOrder: Int = 0,
  val updatedAtMs: Long = 0L,
)

@Entity(
  tableName = "customer_menu_categories",
  primaryKeys = ["businessId", "categoryId"],
  indices = [
    Index(value = ["businessId", "displayOrder"]),
    Index(value = ["businessId", "isVisible"]),
  ],
)
data class CustomerMenuCategoryEntity(
  val businessId: String,
  val categoryId: String,
  val nameAmharic: String,
  val nameEnglish: String,
  val iconEmoji: String = "🍽️",
  val displayOrder: Int = 0,
  val isVisible: Boolean = true,
  val isBuiltIn: Boolean = false,
  val updatedAtMs: Long = 0L,
)

@Entity(
  tableName = "menu_item_details",
  primaryKeys = ["businessId", "productId"],
  indices = [
    Index(value = ["businessId", "isAvailableOnDigitalMenu", "displayOrder"]),
    Index(value = ["businessId", "status"]),
  ],
)
data class MenuItemDetailEntity(
  val businessId: String,
  val productId: String,
  val descriptionEnglish: String = "",
  val descriptionAmharic: String = "",
  val ingredients: String = "",
  val allergens: String = "",
  val caloriesKcal: Int? = null,
  val proteinGrams: Double? = null,
  val carbsGrams: Double? = null,
  val fatGrams: Double? = null,
  val nutritionNotes: String = "",
  val prepTimeMinutes: Int = 0,
  val prepNotes: String = "",
  val servingSizeLabel: String = "",
  val isAvailableOnDigitalMenu: Boolean = true,
  val isFeatured: Boolean = false,
  val isPopular: Boolean = false,
  val ratingScore: Double? = null,
  val customCategoryId: String = "",
  val currencyOverride: String = "",
  val displayOrder: Int = 0,
  val status: String = MENU_STATUS_ACTIVE,
  val imageId: String = "",
  val imageVersion: Long = 0L,
  val updatedAtMs: Long = 0L,
) {
  companion object {
    const val MENU_STATUS_ACTIVE = "ACTIVE"
    const val MENU_STATUS_OUT_OF_STOCK = "OUT_OF_STOCK"
    const val MENU_STATUS_HIDDEN = "HIDDEN"
    const val MENU_STATUS_ARCHIVED = "ARCHIVED"
  }
}

/**
 * Tracks locally downloaded CMS branding/banner assets (logo, cover, banners) stored in
 * app-private media storage. Kept strictly keyed by `(businessId, assetKey)` so branding
 * assets can never collide with product photos or leak across businesses.
 */
@Entity(
  tableName = "cms_asset_metadata",
  primaryKeys = ["businessId", "assetKey"],
  indices = [
    Index(value = ["businessId"]),
  ],
)
data class CmsAssetMetadataEntity(
  val businessId: String,
  val assetKey: String,
  val imageId: String,
  val mimeType: String,
  val sizeBytes: Long,
  val sha256: String,
  val version: Long,
  val localPath: String,
  val updatedAtMs: Long,
)
