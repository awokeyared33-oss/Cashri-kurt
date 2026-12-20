package com.example.data.catalog

import com.example.data.local.CatalogRepository
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.catalog.MoneyFormatter

/**
 * Debug-only sample catalog provider.
 * This file lives strictly in `app/src/debug/` so zero sample menu records or food images ever
 * enter release builds.
 */
object CatalogSeedProvider {
  const val DEBUG_PREVIEW_BUSINESS_ID: String = "debug-preview-business"
  val isDebugSeedSupported: Boolean = true

  fun debugCategories(businessId: String = DEBUG_PREVIEW_BUSINESS_ID): List<CatalogCategory> = listOf(
    CatalogCategory(id = "${businessId}_cat_food", businessId = businessId, name = "Food", sortOrder = 1, isActive = true),
    CatalogCategory(id = "${businessId}_cat_drinks", businessId = businessId, name = "Drinks", sortOrder = 2, isActive = true),
    CatalogCategory(id = "${businessId}_cat_desserts", businessId = businessId, name = "Desserts", sortOrder = 3, isActive = true),
    CatalogCategory(id = "${businessId}_cat_specials", businessId = businessId, name = "Specials", sortOrder = 4, isActive = true),
  )

  fun debugProducts(businessId: String = DEBUG_PREVIEW_BUSINESS_ID): List<CatalogProduct> = listOf(
    CatalogProduct(
      id = "${businessId}_prod_burger",
      businessId = businessId,
      categoryId = "${businessId}_cat_food",
      categoryName = "Food",
      name = "Burger",
      code = "KJ-001",
      barcode = "100001",
      description = "Juicy melt beef burger with cheddar, crisp lettuce, ripe tomato, and house sauce.",
      unitPriceMinor = MoneyFormatter.majorToMinor(400),
      imageResName = "img_sample_burger",
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_pizza",
      businessId = businessId,
      categoryId = "${businessId}_cat_food",
      categoryName = "Food",
      name = "Pizza",
      code = "KJ-002",
      barcode = "100002",
      description = "Wood-fired chicken pizza topped with golden mozzarella, peppers, and herbs.",
      unitPriceMinor = MoneyFormatter.majorToMinor(550),
      imageResName = "img_sample_pizza",
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_pasta",
      businessId = businessId,
      categoryId = "${businessId}_cat_food",
      categoryName = "Food",
      name = "Pasta",
      code = "KJ-003",
      barcode = "100003",
      description = "Creamy alfredo pasta finished with parmesan, black pepper, and fresh basil.",
      unitPriceMinor = MoneyFormatter.majorToMinor(280),
      imageResName = "img_sample_pasta",
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_juice",
      businessId = businessId,
      categoryId = "${businessId}_cat_drinks",
      categoryName = "Drinks",
      name = "Fresh Juice",
      code = "KJ-004",
      barcode = "100004",
      description = "Freshly blended orange and mango juice served chilled with garnish.",
      unitPriceMinor = MoneyFormatter.majorToMinor(120),
      imageResName = "img_sample_juice",
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_water",
      businessId = businessId,
      categoryId = "${businessId}_cat_drinks",
      categoryName = "Drinks",
      name = "Cold Water",
      code = "KJ-005",
      barcode = "100005",
      description = "Chilled bottled mineral water (500 ml).",
      unitPriceMinor = MoneyFormatter.majorToMinor(30),
      imageResName = null,
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_coffee",
      businessId = businessId,
      categoryId = "${businessId}_cat_drinks",
      categoryName = "Drinks",
      name = "Coffee",
      code = "KJ-006",
      barcode = "100006",
      description = "Freshly roasted Ethiopian espresso or macchiato.",
      unitPriceMinor = MoneyFormatter.majorToMinor(70),
      imageResName = null,
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_biryani",
      businessId = businessId,
      categoryId = "${businessId}_cat_food",
      categoryName = "Food",
      name = "Chicken Biryani",
      code = "KJ-007",
      barcode = "100007",
      description = "Spiced basmati rice layered with marinated grilled chicken and herbs.",
      unitPriceMinor = MoneyFormatter.majorToMinor(300),
      imageResName = null,
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_cake",
      businessId = businessId,
      categoryId = "${businessId}_cat_desserts",
      categoryName = "Desserts",
      name = "Chocolate Cake",
      code = "KJ-008",
      barcode = "100008",
      description = "Rich layered dark chocolate sponge slice.",
      unitPriceMinor = MoneyFormatter.majorToMinor(150),
      imageResName = null,
      isAvailable = true,
      isActive = true,
    ),
    CatalogProduct(
      id = "${businessId}_prod_salmon",
      businessId = businessId,
      categoryId = "${businessId}_cat_food",
      categoryName = "Food",
      name = "Grilled Salmon",
      code = "KJ-009",
      barcode = "100009",
      description = "Seasonal fillet currently sold out for debug availability verification.",
      unitPriceMinor = MoneyFormatter.majorToMinor(620),
      imageResName = null,
      isAvailable = false,
      isActive = true,
      trackStock = true,
      stockQuantity = 0,
    ),
  )

  suspend fun seedDebugCatalog(repository: CatalogRepository, businessId: String) {
    if (businessId != DEBUG_PREVIEW_BUSINESS_ID) return
    repository.saveCatalog(
      categories = debugCategories(businessId),
      products = debugProducts(businessId),
    )
  }

  suspend fun clearDebugCatalog(repository: CatalogRepository, businessId: String) {
    if (businessId != DEBUG_PREVIEW_BUSINESS_ID) return
    repository.clearCatalogForBusiness(businessId)
  }
}
