package com.example.domain.qr

import java.security.MessageDigest

/**
 * Exact Owner v6 CMS asset-key derivation and identifier security validators.
 * Mirrors `SmartBusinessRepository.kt` and `ProductImageStore.kt` verbatim so
 * Cashier and Owner agree on every `assetKey`, `businessId`, and `productId` check.
 */
object CmsAssetKeys {
  val BUSINESS_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,64}$")
  val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_.-]{1,80}$")

  fun isValidBusinessId(raw: String?): Boolean {
    if (raw.isNullOrBlank()) return false
    val trimmed = raw.trim()
    return BUSINESS_ID_REGEX.matches(trimmed)
  }

  fun isSafeIdentifier(raw: String?): Boolean {
    if (raw.isNullOrBlank()) return false
    if (raw.contains("..") || raw.contains('/') || raw.contains('\\') || raw.contains('\u0000')) {
      return false
    }
    return SAFE_ID_REGEX.matches(raw)
  }

  /**
   * Computes `"cms_" + first 4 bytes (8 lowercase hex chars) of SHA-256(businessId.trim())`.
   */
  fun cmsAssetPrefix(businessId: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
      .digest(businessId.trim().toByteArray(Charsets.UTF_8))
    val hex = digest.take(4).joinToString("") { "%02x".format(it) }
    return "cms_$hex"
  }

  fun cmsLogoAssetKey(businessId: String): String = "${cmsAssetPrefix(businessId)}_logo"

  fun cmsCoverAssetKey(businessId: String): String = "${cmsAssetPrefix(businessId)}_cover"

  fun cmsBannerAssetKey(businessId: String, bannerId: String): String {
    val clean = bannerId.replace(Regex("[^A-Za-z0-9_-]"), "").take(16).ifBlank { "default" }
    return "${cmsAssetPrefix(businessId)}_b_$clean"
  }

  fun isAllowedCmsAssetKey(businessId: String, assetKey: String): Boolean {
    val cleanBiz = businessId.trim()
    val cleanKey = assetKey.trim()
    if (cleanBiz.isEmpty() || cleanKey.isEmpty()) return false
    val prefix = cmsAssetPrefix(cleanBiz)
    return isSafeIdentifier(cleanKey) && cleanKey.startsWith("${prefix}_")
  }
}
