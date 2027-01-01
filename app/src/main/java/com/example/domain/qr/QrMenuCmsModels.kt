package com.example.domain.qr

/**
 * Bilingual customer-menu CMS metadata synchronized from Owner over encrypted LAN v2
 * (`POST /api/v2/catalog` + optional backwards-compatible CMS fields) and cached locally
 * on the Cashier device for offline menu hosting on HTTP port 8091.
 *
 * Security invariants:
 * - Contains ZERO secrets, ZERO `costPrice`, ZERO margins, ZERO QR HMAC keys, and ZERO private file paths.
 * - Optional fields (`rating`, `ingredients`, `banners`, etc.) remain null/empty when Owner does not supply them;
 *   never fabricate fake ratings or fake reviews.
 */
data class QrMenuBanner(
  val bannerId: String,
  val titleAmharic: String = "",
  val titleEnglish: String = "",
  val subtitleAmharic: String = "",
  val subtitleEnglish: String = "",
  val ctaLabelAmharic: String = "",
  val ctaLabelEnglish: String = "",
  val imageProductId: String? = null,
  val imageUrl: String? = null,
  val targetCategoryId: String? = null,
  val targetProductId: String? = null,
  val displayOrder: Int = 0,
  val isActive: Boolean = true,
)

data class QrMenuCategoryMeta(
  val categoryId: String,
  val nameAmharic: String = "",
  val nameEnglish: String = "",
  val emojiIcon: String = "",
  val displayOrder: Int = 0,
  val isActive: Boolean = true,
)

data class QrMenuProductMeta(
  val productId: String,
  val nameAmharic: String = "",
  val nameEnglish: String = "",
  val descriptionAmharic: String = "",
  val descriptionEnglish: String = "",
  val unitLabelAmharic: String = "",
  val unitLabelEnglish: String = "",
  val isWeightBased: Boolean = false,
  val emojiIcon: String = "",
  val badge: String? = null,
  val ingredients: String = "",
  val allergens: String = "",
  val prepTimeMinutes: Int? = null,
  val servingSizeLabel: String = "",
  val caloriesKcal: Int? = null,
  val proteinGrams: Double? = null,
  val carbsGrams: Double? = null,
  val fatGrams: Double? = null,
  val nutritionNotes: String = "",
  val rating: Double? = null,
  val isFeatured: Boolean = false,
  val displayOrder: Int? = null,
)

data class QrMenuCmsSnapshot(
  val businessId: String,
  val businessNameEnglish: String = "",
  val businessNameAmharic: String = "",
  val branch: String = "",
  val currencyCode: String = "ETB",
  val currencySymbol: String = "ETB",
  val defaultLanguage: String = DEFAULT_LANGUAGE_AMHARIC,
  val catalogVersion: Long = 0L,
  val imagesVersion: Long = 0L,
  val updatedAtEpochMs: Long = 0L,
  val banners: List<QrMenuBanner> = emptyList(),
  val hasExplicitBanners: Boolean = false,
  val categories: Map<String, QrMenuCategoryMeta> = emptyMap(),
  val products: Map<String, QrMenuProductMeta> = emptyMap(),
) {
  companion object {
    const val DEFAULT_LANGUAGE_AMHARIC = "am"
    const val LANGUAGE_ENGLISH = "en"

    fun normalizeLanguage(raw: String?): String = when (raw?.trim()?.lowercase()) {
      "en", "english" -> LANGUAGE_ENGLISH
      else -> DEFAULT_LANGUAGE_AMHARIC
    }
  }
}

data class PublicMenuCategoryDto(
  val categoryId: String,
  val nameEnglish: String,
  val nameAmharic: String,
  val emojiIcon: String = "",
  val displayOrder: Int = 0,
)

data class PublicMenuConfigDto(
  val restaurantNameEnglish: String = "",
  val restaurantNameAmharic: String = "",
  val restaurantSubtitleEnglish: String = "",
  val restaurantSubtitleAmharic: String = "",
  val welcomeHeadlineAmharic: String = "",
  val welcomeHeadlineEnglish: String = "",
  val welcomeDescriptionAmharic: String = "",
  val welcomeDescriptionEnglish: String = "",
  val contactPhone: String = "",
  val contactAddress: String = "",
  val contactHours: String = "",
  val contactEmail: String = "",
  val contactSocial: String = "",
  val logoImageUrl: String? = null,
  val coverImageUrl: String? = null,
  val defaultLanguage: String = "am",
  val secondaryLanguage: String = "en",
  val showBanners: Boolean = true,
  val showPrices: Boolean = true,
  val showIngredients: Boolean = true,
  val showAllergens: Boolean = true,
  val showPrepTime: Boolean = true,
  val showCalories: Boolean = false,
  val showFeaturedSection: Boolean = true,
  val orderingInstructionsAmharic: String = "",
  val orderingInstructionsEnglish: String = "",
  val currencySymbol: String = "ብር",
)

data class PublicMenuBundle(
  val table: DiningTable,
  val businessId: String,
  val businessNameEnglish: String,
  val businessNameAmharic: String,
  val currencyCode: String,
  val currencySymbol: String,
  val defaultLanguage: String,
  val cmsUpdatedAtEpochMs: Long,
  val catalogVersion: Long,
  val imagesVersion: Long,
  val categories: List<PublicMenuCategoryDto>,
  val banners: List<QrMenuBanner>,
  val items: List<PublicMenuItemDto>,
  val config: PublicMenuConfigDto? = null,
)
