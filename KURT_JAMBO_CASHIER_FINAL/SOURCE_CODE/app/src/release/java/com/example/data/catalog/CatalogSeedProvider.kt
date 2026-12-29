package com.example.data.catalog

import com.example.data.local.CatalogRepository

/**
 * Release no-op catalog seed provider.
 * Guarantees release APKs contain zero fabricated sample menu records.
 */
object CatalogSeedProvider {
  const val DEBUG_PREVIEW_BUSINESS_ID: String = ""
  val isDebugSeedSupported: Boolean = false

  @Suppress("UNUSED_PARAMETER")
  suspend fun seedDebugCatalog(repository: CatalogRepository, businessId: String) = Unit

  @Suppress("UNUSED_PARAMETER")
  suspend fun clearDebugCatalog(repository: CatalogRepository, businessId: String) = Unit
}
