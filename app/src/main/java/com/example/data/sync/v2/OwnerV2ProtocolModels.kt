package com.example.data.sync.v2

import org.json.JSONArray
import org.json.JSONObject

/**
 * Exact wire DTOs and strict org.json codecs for Kurt & Jambo Owner LAN Sync Protocol v2.
 * Mirrors `SyncPayloadModels.kt` from the authoritative Owner reference bundle without adding
 * Moshi/Gson reflection overhead or altering any wire field names or semantics.
 */
object OwnerV2RejectionReasons {
  const val SPOOFED_IDENTITY = "SPOOFED_IDENTITY"
  const val INVALID_FINANCIAL_MATH = "INVALID_FINANCIAL_MATH"
  const val MISSING_CHECKSUM = "MISSING_CHECKSUM"
  const val CHECKSUM_MISMATCH = "CHECKSUM_MISMATCH"
  const val UNKNOWN_PRODUCT = "UNKNOWN_PRODUCT"
  const val PRICE_TAMPER_MISMATCH = "PRICE_TAMPER_MISMATCH"
  const val TAX_MISMATCH = "TAX_MISMATCH"
  const val CREDIT_CUSTOMER_REQUIRED = "CREDIT_CUSTOMER_REQUIRED"
  const val CREDIT_CUSTOMER_UNREGISTERED = "CREDIT_CUSTOMER_UNREGISTERED"
  const val CREDIT_CUSTOMER_AMBIGUOUS = "CREDIT_CUSTOMER_AMBIGUOUS"
  const val CREDIT_LIMIT_EXCEEDED = "CREDIT_LIMIT_EXCEEDED"
  const val DEVICE_REVOKED_OR_PENDING = "DEVICE_REVOKED_OR_PENDING"
  const val INGESTION_ERROR = "INGESTION_ERROR"
}

object OwnerV2ErrorCodes {
  const val CLOCK_SKEW_EXCEEDED = "CLOCK_SKEW_EXCEEDED"
  const val SESSION_EXPIRED = "SESSION_EXPIRED"
  const val REAUTH_REQUIRED = "REAUTH_REQUIRED"
  const val REFRESH_REPLAY_DETECTED = "REFRESH_REPLAY_DETECTED"
  const val CHALLENGE_INVALID = "CHALLENGE_INVALID"
  const val CHALLENGE_EXPIRED = "CHALLENGE_EXPIRED"
  const val RECOVERY_IN_PROGRESS = "RECOVERY_IN_PROGRESS"
  const val IMAGE_REPLACED = "IMAGE_REPLACED"
  const val IMAGE_REMOVED = "IMAGE_REMOVED"
  const val ASSET_REPLACED = "ASSET_REPLACED"
  const val ASSET_REMOVED = "ASSET_REMOVED"
  const val RANGE_NOT_SATISFIABLE = "RANGE_NOT_SATISFIABLE"
  const val PAYLOAD_TOO_LARGE = "PAYLOAD_TOO_LARGE"
  const val RATE_LIMITED = "RATE_LIMITED"
}

data class OwnerV2ApiError(
  val code: String?,
  val message: String?,
  val serverTimestamp: Long? = null,
  val retryAfterSeconds: Int? = null,
  val rehandshakeRequired: Boolean = false,
  val retryable: Boolean = false,
  val pairingPreserved: Boolean = false,
)

enum class OwnerV2DeviceStatus {
  NOT_PAIRED,
  PENDING_APPROVAL,
  APPROVED,
  REVOKED,
  REJECTED,
  ;

  companion object {
    fun fromPersistedOrDefault(raw: String?): OwnerV2DeviceStatus =
      entries.firstOrNull { it.name == raw } ?: NOT_PAIRED
  }
}

data class OwnerStatusDto(
  val status: String,
  val role: String,
  val businessId: String,
  val businessName: String,
  val keyThumbprint: String,
  val protocolVersion: Int,
  val cipherSuite: String,
  val requiresEncryptedV2: Boolean,
  val serverTimestamp: Long,
)

data class AuthChallengeResponseDto(
  val nonce: String,
  val serverTimestamp: Long,
  val serverPublicKey: String,
  val businessId: String,
  val businessName: String,
  val serverSignature: String,
  val protocolVersion: Int,
  val cipherSuite: String,
  val serverEphemeralPublicKey: String,
  val serverEphemeralSignature: String,
)

data class DeviceRegistrationRequestDto(
  val deviceId: String,
  val deviceName: String,
  val cashierName: String,
  val pin: String = "",
  val businessId: String = "",
  val publicKey: String = "",
  val signature: String = "",
  val pairingNonce: String = "",
)

data class DeviceRegistrationResponseDto(
  val status: String, // APPROVED, PENDING_APPROVAL, REJECTED
  val authToken: String,
  val businessName: String,
  val businessId: String,
  val serverPublicKey: String,
  val message: String,
)

data class EncryptedRegisterEnvelopeDto(
  val protocolVersion: Int = LanV2SecureChannel.PROTOCOL_VERSION,
  val challengeNonce: String,
  val deviceId: String,
  val businessId: String,
  val clientPublicKey: String,
  val clientEphemeralPublicKey: String,
  val clientSignature: String,
  val frameNonce: String,
  val ciphertextB64: String,
)

data class EncryptedHandshakeCompleteRequestDto(
  val protocolVersion: Int = LanV2SecureChannel.PROTOCOL_VERSION,
  val challengeNonce: String,
  val deviceId: String,
  val businessId: String,
  val clientPublicKey: String,
  val clientEphemeralPublicKey: String,
  val clientSignature: String,
  val clientTimestamp: Long,
)

data class AuthChallengeVerifyResponseDto(
  val authorized: Boolean,
  val authToken: String,
  val message: String,
  val refreshRecommended: Boolean = false,
  val sessionExpiresAtMs: Long? = null,
)

data class SessionRefreshRequestWireDto(
  val deviceId: String,
  val businessId: String,
  val clientTimestamp: Long,
  val oldSessionId: String = "",
  val refreshNonce: String = "",
  val clientEphemeralPublicKey: String = "",
  val clientSignature: String = "",
)

data class SessionRefreshResponseWireDto(
  val authorized: Boolean,
  val authToken: String = "",
  val message: String,
  val serverTimestamp: Long = 0L,
  val sessionExpiresAtMs: Long = 0L,
  val clockOffsetMs: Long = 0L,
  val refreshNonce: String = "",
  val serverNonce: String = "",
  val serverEphemeralPublicKey: String = "",
  val serverSignature: String = "",
)

data class SyncStateRequestWireDto(
  val deviceId: String,
  val businessId: String,
  val clientTimestamp: Long,
  val lastKnownCatalogVersion: Long = 0L,
  val lastKnownProductsVersion: Long = 0L,
  val lastKnownCategoriesVersion: Long = 0L,
  val lastKnownImagesVersion: Long = 0L,
  val lastKnownSettingsVersion: Long = 0L,
  val lastKnownTablesVersion: Long = 0L,
  val lastKnownMenuCmsVersion: Long = 0L,
)

data class SyncStateResponseWireDto(
  val businessId: String,
  val catalogVersion: Long,
  val productsVersion: Long,
  val categoriesVersion: Long,
  val imagesVersion: Long,
  val settingsVersion: Long,
  val recoveryInProgress: Boolean = false,
  val serverTimestamp: Long = 0L,
  val refreshRecommended: Boolean = false,
  val sessionExpiresAtMs: Long? = null,
  val tablesVersion: Long = 0L,
  val hasCatalogChanges: Boolean = false,
  val hasProductChanges: Boolean = false,
  val hasCategoryChanges: Boolean = false,
  val hasImageChanges: Boolean = false,
  val hasSettingsChanges: Boolean = false,
  val deletedProductIds: List<String> = emptyList(),
  val hasTableChanges: Boolean = false,
  val menuCmsVersion: Long = 0L,
  val hasMenuCmsChanges: Boolean = false,
)

data class SecureFrameEnvelopeDto(
  val protocolVersion: Int = LanV2SecureChannel.PROTOCOL_VERSION,
  val sessionId: String,
  val deviceId: String,
  val businessId: String,
  val endpoint: String,
  val seq: Long,
  val frameNonce: String,
  val ciphertextB64: String,
)

enum class CashierCredentialVerifyStatus {
  VERIFIED,
  INVALID_CREDENTIALS,
  ACCOUNT_INACTIVE,
  RATE_LIMITED,
  ;

  companion object {
    fun fromWireOrNull(raw: String): CashierCredentialVerifyStatus? =
      entries.firstOrNull { it.name == raw }
  }
}

data class CashierCredentialVerifyRequestDto(
  val deviceId: String,
  val businessId: String,
  val clientTimestamp: Long,
  val cashierId: String,
  val pin: String,
) {
  override fun toString(): String =
    "CashierCredentialVerifyRequestDto(deviceId=$deviceId, businessId=$businessId, " +
      "clientTimestamp=$clientTimestamp, cashierId=$cashierId, pin=[REDACTED])"
}

data class CashierCredentialVerifyResponseDto(
  val authorized: Boolean,
  val status: String,
  val cashierId: String,
  val cashierName: String,
  val credentialVersion: Int,
  val businessId: String,
  val deviceId: String,
  val verifiedAtMs: Long,
  val retryAfterSeconds: Int,
  val message: String,
) {
  val parsedStatus: CashierCredentialVerifyStatus?
    get() = CashierCredentialVerifyStatus.fromWireOrNull(status)
}

data class CatalogSyncRequestWireDto(
  val deviceId: String,
  val businessId: String,
  val timestamp: Long,
  val clientTimestamp: Long = timestamp,
  val sinceCatalogVersion: Long? = null,
  val includeUnchanged: Boolean = false,
  val includeQrSecrets: Boolean = false,
)

data class ProductSyncWireDto(
  val id: String,
  val nameAmharic: String,
  val nameEnglish: String,
  val categoryId: String,
  val price: Double,
  val costPrice: Double = 0.0,
  val unit: String,
  val isWeightBased: Boolean,
  val stockQty: Double,
  val sku: String,
  val emojiIcon: String,
  val badge: String? = null,
  val requiresCrateReturn: Boolean = false,
  val customUnitName: String? = null,
  val packagingUnitName: String? = null,
  val packagingFactor: Double = 0.0,
  // Optional backwards-compatible product image transfer metadata (zero private Owner paths/URIs)
  val imageId: String? = null,
  val imageMimeType: String? = null,
  val imageSizeBytes: Long? = null,
  val imageSha256: String? = null,
  val imageVersion: String? = null,
  val imageEndpoint: String? = null,
  val imageRemoved: Boolean = false,
  val imageUpdatedAtMs: Long? = null,
  val isAvailable: Boolean = true,
  val isActive: Boolean = true,
  val updatedAtEpochMs: Long? = null,
  // Optional backwards-compatible bilingual customer-menu CMS fields (ignored safely when absent)
  val descriptionAmharic: String = "",
  val descriptionEnglish: String = "",
  val unitLabelAmharic: String = "",
  val unitLabelEnglish: String = "",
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

data class MenuBannerSyncWireDto(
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

data class ProductImageSyncRequestWireDto(
  val deviceId: String,
  val businessId: String,
  val productId: String,
  val imageId: String,
  val offsetBytes: Long = 0L,
  val maxChunkBytes: Int = DEFAULT_IMAGE_CHUNK_BYTES,
  val clientTimestamp: Long,
) {
  companion object {
    const val DEFAULT_IMAGE_CHUNK_BYTES = 128 * 1024
  }
}

data class ProductImageSyncResponseWireDto(
  val businessId: String,
  val productId: String,
  val imageId: String,
  val mimeType: String?,
  val totalSizeBytes: Long,
  val sha256: String?,
  val version: String?,
  val offsetBytes: Long,
  val chunkSizeBytes: Int,
  val hasMore: Boolean,
  val nextOffsetBytes: Long,
  val dataB64: String,
  val serverTimestamp: Long,
)

data class CategorySyncWireDto(
  val id: String,
  val amharicName: String,
  val englishName: String,
  val emojiIcon: String,
  val displayOrder: Int,
  val isActive: Boolean = true,
)

data class DiningTableSyncWireDto(
  val tableId: String,
  val businessId: String? = null,
  val displayName: String,
  val zoneLabel: String = "",
  val qrTokenSecret: String? = null,
  val qrVersion: Int = 1,
  val isActive: Boolean = true,
  val assignedWaiterId: String? = null,
  val createdAtEpochMs: Long = 0L,
  val updatedAtEpochMs: Long = 0L,
) {
  override fun toString(): String =
    "DiningTableSyncWireDto(tableId=$tableId, businessId=$businessId, displayName=$displayName, " +
      "qrVersion=$qrVersion, hasSecret=${!qrTokenSecret.isNullOrBlank()}, isActive=$isActive)"
}

data class CatalogSyncResponseWireDto(
  val businessId: String,
  val businessNameEnglish: String,
  val businessNameAmharic: String,
  val branch: String,
  val taxRate: Double,
  val currencyCode: String,
  val currencySymbol: String,
  val serverPublicKey: String,
  val products: List<ProductSyncWireDto>,
  val categories: List<CategorySyncWireDto>,
  val timestamp: Long,
  val taxPolicy: String? = null,
  val discountPolicy: String? = null,
  val roundingMode: String? = null,
  val currencyFractionDigits: Int? = null,
  val taxMode: String? = null,
  val taxRateBasisPoints: Int? = null,
  val taxCalculationMode: String? = null,
  val financialConfigComplete: Boolean? = null,
  val catalogVersion: Long = 0L,
  val productsVersion: Long = 0L,
  val categoriesVersion: Long = 0L,
  val imagesVersion: Long = 0L,
  val settingsVersion: Long = 0L,
  val deletedProductIds: List<String> = emptyList(),
  val deletedCategoryIds: List<String> = emptyList(),
  val upToDate: Boolean = false,
  val recoveryInProgress: Boolean = false,
  val refreshRecommended: Boolean = false,
  val sessionExpiresAtMs: Long? = null,
  val tables: List<DiningTableSyncWireDto> = emptyList(),
  val tablesVersion: Long = 0L,
  // Optional backwards-compatible CMS config fields if supplied in /api/v2/catalog
  val defaultLanguage: String = "am",
  val banners: List<MenuBannerSyncWireDto> = emptyList(),
  val hasExplicitBanners: Boolean = false,
)

data class SyncCartItemWireDto(
  val id: String,
  val productId: String,
  val productNameAmharic: String,
  val productNameEnglish: String,
  val productCategoryId: String,
  val unitPrice: Double,
  val costPrice: Double,
  val unit: String,
  val isWeightBased: Boolean,
  val quantity: Int,
  val weightKg: Double,
  val servingLabel: String,
  val cookingStyle: String,
  val customPriceMultiplier: Double = 1.0,
  val totalPrice: Double,
)

data class CashierTransactionPushWireDto(
  val id: String,
  val orderNumber: String,
  val sequenceNumber: Long,
  val timestamp: Long,
  val cashierId: String,
  val cashierName: String,
  val deviceId: String,
  val customerName: String?,
  val subtotal: Double,
  val tax: Double,
  val total: Double,
  val totalCost: Double,
  val paymentMethod: String,
  val amountTendered: Double,
  val changeDue: Double,
  val telebirrRef: String?,
  val cashAmount: Double,
  val telebirrAmount: Double,
  val cbeAmount: Double,
  val creditAmount: Double,
  val items: List<SyncCartItemWireDto>,
  val checksum: String = "",
  val expectedTaxRate: Double? = null,
)

data class PushTransactionsRequestWireDto(
  val deviceId: String,
  val cashierName: String,
  val authToken: String,
  val businessId: String,
  val signature: String,
  val transactions: List<CashierTransactionPushWireDto>,
  val clientTimestamp: Long,
  val batchDigest: String,
)

data class RejectedTransactionInfoWireDto(
  val transactionId: String,
  val orderNumber: String = "",
  val reasonCode: String,
  val reasonMessage: String,
)

data class PushTransactionsResponseWireDto(
  val success: Boolean,
  val acknowledgedIds: List<String>,
  val rejectedIds: List<String>,
  val message: String,
  val serverTimestamp: Long,
  val rejectedReasons: List<RejectedTransactionInfoWireDto>,
)

object OwnerV2JsonCodec {

  fun decodeStatus(json: String): OwnerStatusDto? = runCatching {
    val o = JSONObject(json)
    OwnerStatusDto(
      status = o.optString("status", ""),
      role = o.optString("role", ""),
      businessId = o.optString("businessId", ""),
      businessName = o.optString("businessName", ""),
      keyThumbprint = o.optString("keyThumbprint", ""),
      protocolVersion = o.optInt("protocolVersion", 0),
      cipherSuite = o.optString("cipherSuite", ""),
      requiresEncryptedV2 = o.optBoolean("requiresEncryptedV2", true),
      serverTimestamp = o.optLong("serverTimestamp", 0L),
    )
  }.getOrNull()

  fun decodeAuthChallenge(json: String): AuthChallengeResponseDto? = runCatching {
    val o = JSONObject(json)
    AuthChallengeResponseDto(
      nonce = o.optString("nonce", ""),
      serverTimestamp = o.optLong("serverTimestamp", 0L),
      serverPublicKey = o.optString("serverPublicKey", ""),
      businessId = o.optString("businessId", ""),
      businessName = o.optString("businessName", ""),
      serverSignature = o.optString("serverSignature", ""),
      protocolVersion = o.optInt("protocolVersion", 0),
      cipherSuite = o.optString("cipherSuite", ""),
      serverEphemeralPublicKey = o.optString("serverEphemeralPublicKey", ""),
      serverEphemeralSignature = o.optString("serverEphemeralSignature", ""),
    )
  }.getOrNull()

  fun encodeRegistrationRequest(dto: DeviceRegistrationRequestDto): String = JSONObject().apply {
    put("deviceId", dto.deviceId)
    put("deviceName", dto.deviceName)
    put("cashierName", dto.cashierName)
    put("pin", dto.pin)
    put("businessId", dto.businessId)
    put("publicKey", dto.publicKey)
    put("signature", dto.signature)
    put("pairingNonce", dto.pairingNonce)
  }.toString()

  fun decodeRegistrationResponse(json: String): DeviceRegistrationResponseDto? = runCatching {
    val o = JSONObject(json)
    DeviceRegistrationResponseDto(
      status = o.optString("status", ""),
      authToken = o.optString("authToken", ""),
      businessName = o.optString("businessName", ""),
      businessId = o.optString("businessId", ""),
      serverPublicKey = o.optString("serverPublicKey", ""),
      message = o.optString("message", ""),
    )
  }.getOrNull()

  fun encodeRegisterEnvelope(env: EncryptedRegisterEnvelopeDto): String = JSONObject().apply {
    put("protocolVersion", env.protocolVersion)
    put("challengeNonce", env.challengeNonce)
    put("deviceId", env.deviceId)
    put("businessId", env.businessId)
    put("clientPublicKey", env.clientPublicKey)
    put("clientEphemeralPublicKey", env.clientEphemeralPublicKey)
    put("clientSignature", env.clientSignature)
    put("frameNonce", env.frameNonce)
    put("ciphertextB64", env.ciphertextB64)
  }.toString()

  fun encodeHandshakeComplete(req: EncryptedHandshakeCompleteRequestDto): String = JSONObject().apply {
    put("protocolVersion", req.protocolVersion)
    put("challengeNonce", req.challengeNonce)
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    put("clientPublicKey", req.clientPublicKey)
    put("clientEphemeralPublicKey", req.clientEphemeralPublicKey)
    put("clientSignature", req.clientSignature)
    put("clientTimestamp", req.clientTimestamp)
  }.toString()

  fun decodeHandshakeVerifyResponse(json: String): AuthChallengeVerifyResponseDto? = runCatching {
    val o = JSONObject(json)
    val expiresAt = if (o.has("sessionExpiresAtMs") && !o.isNull("sessionExpiresAtMs")) {
      o.optLong("sessionExpiresAtMs", 0L).takeIf { it > 0L }
    } else if (o.has("expiresAtMs") && !o.isNull("expiresAtMs")) {
      o.optLong("expiresAtMs", 0L).takeIf { it > 0L }
    } else {
      null
    }
    AuthChallengeVerifyResponseDto(
      authorized = o.optBoolean("authorized", false),
      authToken = o.optString("authToken", ""),
      message = o.optString("message", ""),
      refreshRecommended = o.optBoolean("refreshRecommended", false),
      sessionExpiresAtMs = expiresAt,
    )
  }.getOrNull()

  fun encodeSessionRefreshRequest(req: SessionRefreshRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    put("clientTimestamp", req.clientTimestamp)
    put("oldSessionId", req.oldSessionId)
    put("refreshNonce", req.refreshNonce)
    put("clientEphemeralPublicKey", req.clientEphemeralPublicKey)
    put("clientSignature", req.clientSignature)
  }.toString()

  fun decodeSessionRefreshResponse(json: String): SessionRefreshResponseWireDto? = runCatching {
    val o = JSONObject(json)
    if (!o.has("authorized") || o.isNull("authorized") || o.get("authorized") !is Boolean) {
      return@runCatching null
    }
    if (!o.has("message") || o.isNull("message") || o.get("message") !is String) {
      return@runCatching null
    }
    SessionRefreshResponseWireDto(
      authorized = o.getBoolean("authorized"),
      authToken = if (o.has("authToken") && !o.isNull("authToken")) o.getString("authToken") else "",
      message = o.getString("message"),
      serverTimestamp = if (o.has("serverTimestamp") && !o.isNull("serverTimestamp")) o.getLong("serverTimestamp") else 0L,
      sessionExpiresAtMs = if (o.has("sessionExpiresAtMs") && !o.isNull("sessionExpiresAtMs")) o.getLong("sessionExpiresAtMs") else 0L,
      clockOffsetMs = if (o.has("clockOffsetMs") && !o.isNull("clockOffsetMs")) o.getLong("clockOffsetMs") else 0L,
      refreshNonce = if (o.has("refreshNonce") && !o.isNull("refreshNonce")) o.getString("refreshNonce") else "",
      serverNonce = if (o.has("serverNonce") && !o.isNull("serverNonce")) o.getString("serverNonce") else "",
      serverEphemeralPublicKey = if (o.has("serverEphemeralPublicKey") && !o.isNull("serverEphemeralPublicKey")) o.getString("serverEphemeralPublicKey") else "",
      serverSignature = if (o.has("serverSignature") && !o.isNull("serverSignature")) o.getString("serverSignature") else "",
    )
  }.getOrNull()

  fun encodeSyncStateRequest(req: SyncStateRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    put("clientTimestamp", req.clientTimestamp)
    put("lastKnownCatalogVersion", req.lastKnownCatalogVersion.coerceAtLeast(0L))
    put("lastKnownProductsVersion", req.lastKnownProductsVersion.coerceAtLeast(0L))
    put("lastKnownCategoriesVersion", req.lastKnownCategoriesVersion.coerceAtLeast(0L))
    put("lastKnownImagesVersion", req.lastKnownImagesVersion.coerceAtLeast(0L))
    put("lastKnownSettingsVersion", req.lastKnownSettingsVersion.coerceAtLeast(0L))
    put("lastKnownTablesVersion", req.lastKnownTablesVersion.coerceAtLeast(0L))
    put("lastKnownMenuCmsVersion", req.lastKnownMenuCmsVersion.coerceAtLeast(0L))
  }.toString()

  fun decodeSyncStateResponse(json: String): SyncStateResponseWireDto? = runCatching {
    val o = JSONObject(json)
    val businessId = o.optString("businessId", "").trim()
    if (businessId.isEmpty()) return@runCatching null
    val expiresAt = if (o.has("sessionExpiresAtMs") && !o.isNull("sessionExpiresAtMs")) {
      o.optLong("sessionExpiresAtMs", 0L).takeIf { it > 0L }
    } else {
      null
    }
    val delArr = o.optJSONArray("deletedProductIds")
    val deletedProductIds = ArrayList<String>(delArr?.length() ?: 0)
    if (delArr != null) {
      for (i in 0 until delArr.length()) {
        val id = delArr.optString(i, "").trim()
        if (id.isNotEmpty()) deletedProductIds.add(id)
      }
    }
    SyncStateResponseWireDto(
      businessId = businessId,
      catalogVersion = o.optLong("catalogVersion", 0L).coerceAtLeast(0L),
      productsVersion = o.optLong("productsVersion", 0L).coerceAtLeast(0L),
      categoriesVersion = o.optLong("categoriesVersion", 0L).coerceAtLeast(0L),
      imagesVersion = o.optLong("imagesVersion", 0L).coerceAtLeast(0L),
      settingsVersion = o.optLong("settingsVersion", 0L).coerceAtLeast(0L),
      recoveryInProgress = o.optBoolean("recoveryInProgress", false),
      serverTimestamp = o.optLong("serverTimestamp", 0L).coerceAtLeast(0L),
      refreshRecommended = o.optBoolean("refreshRecommended", false),
      sessionExpiresAtMs = expiresAt,
      tablesVersion = o.optLong("tablesVersion", 0L).coerceAtLeast(0L),
      hasCatalogChanges = o.optBoolean("hasCatalogChanges", false),
      hasProductChanges = o.optBoolean("hasProductChanges", false),
      hasCategoryChanges = o.optBoolean("hasCategoryChanges", false),
      hasImageChanges = o.optBoolean("hasImageChanges", false),
      hasSettingsChanges = o.optBoolean("hasSettingsChanges", false),
      deletedProductIds = deletedProductIds,
      hasTableChanges = o.optBoolean("hasTableChanges", false),
      menuCmsVersion = o.optLong("menuCmsVersion", 0L).coerceAtLeast(0L),
      hasMenuCmsChanges = o.optBoolean("hasMenuCmsChanges", false),
    )
  }.getOrNull()

  fun encodeSecureFrame(env: SecureFrameEnvelopeDto): String = JSONObject().apply {
    put("protocolVersion", env.protocolVersion)
    put("sessionId", env.sessionId)
    put("deviceId", env.deviceId)
    put("businessId", env.businessId)
    put("endpoint", env.endpoint)
    put("seq", env.seq)
    put("frameNonce", env.frameNonce)
    put("ciphertextB64", env.ciphertextB64)
  }.toString()

  fun decodeSecureFrame(json: String): SecureFrameEnvelopeDto? = runCatching {
    val o = JSONObject(json)
    if (!o.has("sessionId") || !o.has("ciphertextB64") || !o.has("frameNonce")) {
      return@runCatching null
    }
    SecureFrameEnvelopeDto(
      protocolVersion = o.optInt("protocolVersion", 0),
      sessionId = o.optString("sessionId", ""),
      deviceId = o.optString("deviceId", ""),
      businessId = o.optString("businessId", ""),
      endpoint = o.optString("endpoint", ""),
      seq = o.optLong("seq", 0L),
      frameNonce = o.optString("frameNonce", ""),
      ciphertextB64 = o.optString("ciphertextB64", ""),
    )
  }.getOrNull()

  fun encodeCashierCredentialVerifyRequest(req: CashierCredentialVerifyRequestDto): String =
    JSONObject().apply {
      put("deviceId", req.deviceId)
      put("businessId", req.businessId)
      put("clientTimestamp", req.clientTimestamp)
      put("cashierId", req.cashierId)
      put("pin", req.pin)
    }.toString()

  fun decodeCashierCredentialVerifyResponse(json: String): CashierCredentialVerifyResponseDto? =
    runCatching {
      val o = JSONObject(json)
      if (!o.has("authorized") || !o.has("status") || !o.has("businessId") || !o.has("deviceId")) {
        return@runCatching null
      }
      CashierCredentialVerifyResponseDto(
        authorized = o.optBoolean("authorized", false),
        status = o.optString("status", "").trim(),
        cashierId = o.optString("cashierId", "").trim(),
        cashierName = o.optString("cashierName", "").trim(),
        credentialVersion = o.optInt("credentialVersion", 0),
        businessId = o.optString("businessId", "").trim(),
        deviceId = o.optString("deviceId", "").trim(),
        verifiedAtMs = o.optLong("verifiedAtMs", 0L),
        retryAfterSeconds = o.optInt("retryAfterSeconds", 0),
        message = o.optString("message", "").trim(),
      )
    }.getOrNull()

  fun encodeCatalogRequest(req: CatalogSyncRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    // Owner bundle uses `timestamp` (Moshi required field); newer handoff uses `clientTimestamp`
    // for ±5 min skew validation. Sending both keeps compatibility with Moshi default adapters.
    put("timestamp", req.timestamp)
    put("clientTimestamp", req.clientTimestamp)
    if (req.sinceCatalogVersion != null && req.sinceCatalogVersion > 0L) {
      put("sinceCatalogVersion", req.sinceCatalogVersion)
    }
    put("includeUnchanged", req.includeUnchanged)
    if (req.includeQrSecrets) {
      put("includeQrSecrets", true)
    }
  }.toString()

  private val VALID_UNIT_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]{0,31}$")

  fun decodeCatalogResponse(json: String): CatalogSyncResponseWireDto? = runCatching {
    val o = JSONObject(json)
    val businessId = o.optString("businessId", "").trim()
    val serverPublicKey = o.optString("serverPublicKey", "").trim()
    if (businessId.isEmpty() || serverPublicKey.isEmpty()) return@runCatching null

    val taxRate = if (o.has("taxRate") && !o.isNull("taxRate")) {
      val rate = o.optDouble("taxRate", Double.NaN)
      if (!rate.isFinite() || rate < 0.0 || rate > 1.0) return@runCatching null
      rate
    } else {
      0.0
    }

    val upToDate = o.optBoolean("upToDate", false)
    val recoveryInProgress = o.optBoolean("recoveryInProgress", false)

    val categoriesJson = o.optJSONArray("categories") ?: if (upToDate || recoveryInProgress) JSONArray() else return@runCatching null
    val categories = ArrayList<CategorySyncWireDto>(categoriesJson.length())
    val seenCategoryIds = HashSet<String>(categoriesJson.length())
    for (i in 0 until categoriesJson.length()) {
      val c = categoriesJson.optJSONObject(i) ?: return@runCatching null
      val id = c.optString("id", "").trim()
      if (id.isEmpty() || !seenCategoryIds.add(id)) return@runCatching null
      categories.add(
        CategorySyncWireDto(
          id = id,
          amharicName = c.optString("amharicName", ""),
          englishName = c.optString("englishName", ""),
          emojiIcon = c.optString("emojiIcon", ""),
          displayOrder = c.optInt("displayOrder", i),
          isActive = if (c.has("isActive") && !c.isNull("isActive")) c.optBoolean("isActive", true) else true,
        ),
      )
    }

    val productsJson = o.optJSONArray("products") ?: if (upToDate || recoveryInProgress) JSONArray() else return@runCatching null
    val products = ArrayList<ProductSyncWireDto>(productsJson.length())
    val seenProductIds = HashSet<String>(productsJson.length())
    for (i in 0 until productsJson.length()) {
      val p = productsJson.optJSONObject(i) ?: return@runCatching null
      val id = p.optString("id", "").trim()
      if (id.isEmpty() || !seenProductIds.add(id)) return@runCatching null

      val price = p.optDouble("price", Double.NaN)
      if (!price.isFinite() || price < 0.0) return@runCatching null

      val costPrice = if (p.has("costPrice") && !p.isNull("costPrice")) {
        val cp = p.optDouble("costPrice", Double.NaN)
        if (!cp.isFinite() || cp < 0.0) return@runCatching null
        cp
      } else {
        0.0
      }

      val stockQty = if (p.has("stockQty") && !p.isNull("stockQty")) {
        val sq = p.optDouble("stockQty", Double.NaN)
        if (!sq.isFinite() || sq < 0.0) return@runCatching null
        sq
      } else {
        0.0
      }

      val unit = p.optString("unit", "PIECE").trim()
      if (unit.isEmpty() || !VALID_UNIT_REGEX.matches(unit)) return@runCatching null

      val packagingFactor = if (p.has("packagingFactor") && !p.isNull("packagingFactor")) {
        val pf = p.optDouble("packagingFactor", Double.NaN)
        if (!pf.isFinite() || pf < 0.0) return@runCatching null
        pf
      } else {
        0.0
      }

      products.add(
        ProductSyncWireDto(
          id = id,
          nameAmharic = p.optString("nameAmharic", ""),
          nameEnglish = p.optString("nameEnglish", ""),
          categoryId = p.optString("categoryId", ""),
          price = price,
          costPrice = costPrice,
          unit = unit,
          isWeightBased = p.optBoolean("isWeightBased", false),
          stockQty = stockQty,
          sku = p.optString("sku", ""),
          emojiIcon = p.optString("emojiIcon", ""),
          badge = p.optNullableString("badge"),
          requiresCrateReturn = p.optBoolean("requiresCrateReturn", false),
          customUnitName = p.optNullableString("customUnitName"),
          packagingUnitName = p.optNullableString("packagingUnitName"),
          packagingFactor = packagingFactor,
          imageId = p.optNullableString("imageId"),
          imageMimeType = p.optNullableString("imageMimeType"),
          imageSizeBytes = if (p.has("imageSizeBytes") && !p.isNull("imageSizeBytes")) {
            p.optLong("imageSizeBytes", -1L).takeIf { it >= 0L }
          } else {
            null
          },
          imageSha256 = p.optNullableString("imageSha256")?.lowercase(),
          imageVersion = p.optNullableString("imageVersion"),
          imageEndpoint = p.optNullableString("imageEndpoint"),
          imageRemoved = p.optBoolean("imageRemoved", false),
          imageUpdatedAtMs = if (p.has("imageUpdatedAtMs") && !p.isNull("imageUpdatedAtMs")) {
            p.optLong("imageUpdatedAtMs", 0L).takeIf { it > 0L }
          } else {
            null
          },
          isAvailable = if (p.has("isAvailable") && !p.isNull("isAvailable")) p.optBoolean("isAvailable", true) else true,
          isActive = if (p.has("isActive") && !p.isNull("isActive")) p.optBoolean("isActive", true) else true,
          updatedAtEpochMs = if (p.has("updatedAtEpochMs") && !p.isNull("updatedAtEpochMs")) {
            p.optLong("updatedAtEpochMs", 0L).takeIf { it > 0L }
          } else {
            null
          },
          descriptionAmharic = p.optString("descriptionAmharic", "").ifBlank { p.optString("amharicDescription", "") },
          descriptionEnglish = p.optString("descriptionEnglish", "").ifBlank { p.optString("description", "") },
          unitLabelAmharic = p.optString("unitLabelAmharic", ""),
          unitLabelEnglish = p.optString("unitLabelEnglish", ""),
          ingredients = p.optString("ingredients", ""),
          allergens = p.optString("allergens", ""),
          prepTimeMinutes = if (p.has("prepTimeMinutes") && !p.isNull("prepTimeMinutes")) {
            p.optInt("prepTimeMinutes", 0).takeIf { it > 0 }
          } else {
            null
          },
          servingSizeLabel = p.optString("servingSizeLabel", ""),
          caloriesKcal = if (p.has("caloriesKcal") && !p.isNull("caloriesKcal")) {
            p.optInt("caloriesKcal", -1).takeIf { it >= 0 }
          } else {
            null
          },
          proteinGrams = p.optNonNegativeDoubleOrNull("proteinGrams"),
          carbsGrams = p.optNonNegativeDoubleOrNull("carbsGrams"),
          fatGrams = p.optNonNegativeDoubleOrNull("fatGrams"),
          nutritionNotes = p.optString("nutritionNotes", ""),
          rating = p.optNonNegativeDoubleOrNull("rating")?.takeIf { it in 0.0..5.0 },
          isFeatured = p.optBoolean("isFeatured", false),
          displayOrder = if (p.has("displayOrder") && !p.isNull("displayOrder")) {
            p.optInt("displayOrder", i)
          } else {
            null
          },
        ),
      )
    }

    val currencyCode = o.optString("currencyCode", "ETB").trim().ifBlank { "ETB" }
    val currencySymbol = o.optString("currencySymbol", currencyCode).trim().ifBlank { currencyCode }
    val currencyFractionDigits = if (o.has("currencyFractionDigits") && !o.isNull("currencyFractionDigits")) {
      val rawFd = o.opt("currencyFractionDigits")
      val parsedFd = when (rawFd) {
        is Int -> rawFd.takeIf { it in 0..6 }
        is Long -> rawFd.toInt().takeIf { rawFd in 0L..6L }
        is Number -> {
          val d = rawFd.toDouble()
          if (d.isFinite() && d == kotlin.math.floor(d) && d in 0.0..6.0) d.toInt() else null
        }
        is String -> rawFd.trim().toIntOrNull()?.takeIf { it in 0..6 }
        else -> null
      } ?: return@runCatching null
      parsedFd
    } else {
      null
    }
    val taxRateBasisPoints = if (o.has("taxRateBasisPoints") && !o.isNull("taxRateBasisPoints")) {
      val rawBps = o.opt("taxRateBasisPoints")
      val parsedBps = when (rawBps) {
        is Int -> rawBps.takeIf { it in 0..10_000 }
        is Long -> rawBps.toInt().takeIf { rawBps in 0L..10_000L }
        is Number -> {
          val d = rawBps.toDouble()
          if (d.isFinite() && d == kotlin.math.floor(d) && d in 0.0..10_000.0) d.toInt() else null
        }
        is String -> rawBps.trim().toIntOrNull()?.takeIf { it in 0..10_000 }
        else -> null
      } ?: return@runCatching null
      parsedBps
    } else {
      null
    }
    val financialConfigComplete = if (o.has("financialConfigComplete") && !o.isNull("financialConfigComplete")) {
      when (val rawFlag = o.opt("financialConfigComplete")) {
        is Boolean -> rawFlag
        is String -> when (rawFlag.trim().lowercase()) {
          "true" -> true
          "false" -> false
          else -> return@runCatching null
        }
        else -> return@runCatching null
      }
    } else {
      null
    }

    val deletedArr = o.optJSONArray("deletedProductIds")
    val deletedProductIds = ArrayList<String>(deletedArr?.length() ?: 0)
    if (deletedArr != null) {
      for (i in 0 until deletedArr.length()) {
        val id = deletedArr.optString(i, "").trim()
        if (id.isNotEmpty()) deletedProductIds.add(id)
      }
    }
    val deletedCatArr = o.optJSONArray("deletedCategoryIds")
    val deletedCategoryIds = ArrayList<String>(deletedCatArr?.length() ?: 0)
    if (deletedCatArr != null) {
      for (i in 0 until deletedCatArr.length()) {
        val id = deletedCatArr.optString(i, "").trim()
        if (id.isNotEmpty()) deletedCategoryIds.add(id)
      }
    }
    val sessionExpiresAtMs = if (o.has("sessionExpiresAtMs") && !o.isNull("sessionExpiresAtMs")) {
      o.optLong("sessionExpiresAtMs", 0L).takeIf { it > 0L }
    } else {
      null
    }

    val tablesJson = o.optJSONArray("tables") ?: o.optJSONArray("diningTables")
    val tables = ArrayList<DiningTableSyncWireDto>(tablesJson?.length() ?: 0)
    if (tablesJson != null) {
      val seenTableIds = HashSet<String>(tablesJson.length())
      for (i in 0 until tablesJson.length()) {
        val t = tablesJson.optJSONObject(i) ?: return@runCatching null
        val tableId = t.optString("tableId", "").trim().ifBlank { t.optString("id", "").trim() }
        if (tableId.isEmpty() || !seenTableIds.add(tableId)) return@runCatching null
        val displayName = t.optString("displayName", "").trim().ifBlank { t.optString("name", "").trim() }
        if (displayName.isEmpty()) return@runCatching null
        val qrVersion = if (t.has("qrVersion") && !t.isNull("qrVersion")) {
          when (val rawQv = t.opt("qrVersion")) {
            is Int -> rawQv
            is Long -> if (rawQv in 1L..Int.MAX_VALUE.toLong()) rawQv.toInt() else -1
            is Number -> {
              val d = rawQv.toDouble()
              if (d.isFinite() && d == kotlin.math.floor(d) && d in 1.0..Int.MAX_VALUE.toDouble()) d.toInt() else -1
            }
            is String -> rawQv.trim().toIntOrNull() ?: -1
            else -> -1
          }
        } else {
          1
        }
        if (qrVersion < 1) return@runCatching null
        val tableBiz = t.optNullableString("businessId")
        val tableZone = t.optString("zoneLabel", "").ifBlank { t.optString("zone", "") }.trim()
        val tableSecret = t.optNullableString("qrTokenSecret")
        val isActive = if (t.has("isActive") && !t.isNull("isActive")) t.optBoolean("isActive", true) else true
        val assignedWaiterId = t.optNullableString("assignedWaiterId")
        val createdAt = t.optLong("createdAtEpochMs", 0L).coerceAtLeast(0L)
        val updatedAt = t.optLong("updatedAtEpochMs", 0L).coerceAtLeast(0L)
        tables.add(
          DiningTableSyncWireDto(
            tableId = tableId,
            businessId = tableBiz,
            displayName = displayName,
            zoneLabel = tableZone,
            qrTokenSecret = tableSecret,
            qrVersion = qrVersion,
            isActive = isActive,
            assignedWaiterId = assignedWaiterId,
            createdAtEpochMs = createdAt,
            updatedAtEpochMs = updatedAt,
          ),
        )
      }
    }

    val hasExplicitBanners = o.has("banners") && !o.isNull("banners")
    val bannersJson = if (hasExplicitBanners) o.optJSONArray("banners") else null
    val banners = ArrayList<MenuBannerSyncWireDto>(bannersJson?.length() ?: 0)
    if (bannersJson != null) {
      for (i in 0 until bannersJson.length()) {
        val b = bannersJson.optJSONObject(i) ?: continue
        val bannerId = b.optString("bannerId", "").trim().ifBlank { b.optString("id", "").trim() }
        if (bannerId.isEmpty()) continue
        banners.add(
          MenuBannerSyncWireDto(
            bannerId = bannerId,
            titleAmharic = b.optString("titleAmharic", ""),
            titleEnglish = b.optString("titleEnglish", ""),
            subtitleAmharic = b.optString("subtitleAmharic", ""),
            subtitleEnglish = b.optString("subtitleEnglish", ""),
            ctaLabelAmharic = b.optString("ctaLabelAmharic", ""),
            ctaLabelEnglish = b.optString("ctaLabelEnglish", ""),
            imageProductId = b.optNullableString("imageProductId"),
            imageUrl = com.example.data.qr.FileQrMenuCmsStore.sanitizeRelativeImageUrl(b.optNullableString("imageUrl")),
            targetCategoryId = b.optNullableString("targetCategoryId"),
            targetProductId = b.optNullableString("targetProductId"),
            displayOrder = b.optInt("displayOrder", i),
            isActive = if (b.has("isActive") && !b.isNull("isActive")) b.optBoolean("isActive", true) else true,
          ),
        )
      }
    }
    val defaultLanguage = com.example.domain.qr.QrMenuCmsSnapshot.normalizeLanguage(
      o.optNullableString("defaultLanguage")
        ?: o.optJSONObject("cmsConfig")?.optNullableString("defaultLanguage"),
    )

    CatalogSyncResponseWireDto(
      businessId = businessId,
      businessNameEnglish = o.optString("businessNameEnglish", ""),
      businessNameAmharic = o.optString("businessNameAmharic", ""),
      branch = o.optString("branch", ""),
      taxRate = taxRate,
      currencyCode = currencyCode,
      currencySymbol = currencySymbol,
      serverPublicKey = serverPublicKey,
      products = products,
      categories = categories,
      timestamp = o.optLong("timestamp", 0L),
      taxPolicy = o.optNullableString("taxPolicy"),
      discountPolicy = o.optNullableString("discountPolicy"),
      roundingMode = o.optNullableString("roundingMode"),
      currencyFractionDigits = currencyFractionDigits,
      taxMode = o.optNullableString("taxMode"),
      taxRateBasisPoints = taxRateBasisPoints,
      taxCalculationMode = o.optNullableString("taxCalculationMode"),
      financialConfigComplete = financialConfigComplete,
      catalogVersion = o.optLong("catalogVersion", 0L).coerceAtLeast(0L),
      productsVersion = o.optLong("productsVersion", 0L).coerceAtLeast(0L),
      categoriesVersion = o.optLong("categoriesVersion", 0L).coerceAtLeast(0L),
      imagesVersion = o.optLong("imagesVersion", 0L).coerceAtLeast(0L),
      settingsVersion = o.optLong("settingsVersion", 0L).coerceAtLeast(0L),
      deletedProductIds = deletedProductIds,
      deletedCategoryIds = deletedCategoryIds,
      upToDate = upToDate,
      recoveryInProgress = recoveryInProgress,
      refreshRecommended = o.optBoolean("refreshRecommended", false),
      sessionExpiresAtMs = sessionExpiresAtMs,
      tables = tables,
      tablesVersion = o.optLong("tablesVersion", 0L).coerceAtLeast(0L),
      defaultLanguage = defaultLanguage,
      banners = banners,
      hasExplicitBanners = hasExplicitBanners,
    )
  }.getOrNull()

  fun encodePushRequest(req: PushTransactionsRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("cashierName", req.cashierName)
    put("authToken", req.authToken)
    put("businessId", req.businessId)
    put("signature", req.signature)
    put("clientTimestamp", req.clientTimestamp)
    put("batchDigest", req.batchDigest)
    put(
      "transactions",
      JSONArray().apply {
        for (tx in req.transactions) {
          put(encodeTransaction(tx))
        }
      },
    )
  }.toString()

  private fun encodeTransaction(tx: CashierTransactionPushWireDto): JSONObject = JSONObject().apply {
    put("id", tx.id)
    put("orderNumber", tx.orderNumber)
    put("sequenceNumber", tx.sequenceNumber)
    put("timestamp", tx.timestamp)
    put("cashierId", tx.cashierId)
    put("cashierName", tx.cashierName)
    put("deviceId", tx.deviceId)
    put("customerName", tx.customerName ?: JSONObject.NULL)
    put("subtotal", tx.subtotal)
    put("tax", tx.tax)
    put("total", tx.total)
    put("totalCost", tx.totalCost)
    put("paymentMethod", tx.paymentMethod)
    put("amountTendered", tx.amountTendered)
    put("changeDue", tx.changeDue)
    put("telebirrRef", tx.telebirrRef ?: JSONObject.NULL)
    put("cashAmount", tx.cashAmount)
    put("telebirrAmount", tx.telebirrAmount)
    put("cbeAmount", tx.cbeAmount)
    put("creditAmount", tx.creditAmount)
    put("checksum", tx.checksum)
    if (tx.expectedTaxRate != null) {
      put("expectedTaxRate", tx.expectedTaxRate)
    }
    put(
      "items",
      JSONArray().apply {
        for (item in tx.items) {
          put(
            JSONObject().apply {
              put("id", item.id)
              put("productId", item.productId)
              put("productNameAmharic", item.productNameAmharic)
              put("productNameEnglish", item.productNameEnglish)
              put("productCategoryId", item.productCategoryId)
              put("unitPrice", item.unitPrice)
              put("costPrice", item.costPrice)
              put("unit", item.unit)
              put("isWeightBased", item.isWeightBased)
              put("quantity", item.quantity)
              put("weightKg", item.weightKg)
              put("servingLabel", item.servingLabel)
              put("cookingStyle", item.cookingStyle)
              put("customPriceMultiplier", item.customPriceMultiplier)
              put("totalPrice", item.totalPrice)
            },
          )
        }
      },
    )
  }

  fun decodePushResponse(json: String): PushTransactionsResponseWireDto? = runCatching {
    val o = JSONObject(json)
    val ackArr = o.optJSONArray("acknowledgedIds") ?: JSONArray()
    val acknowledged = ArrayList<String>(ackArr.length())
    for (i in 0 until ackArr.length()) {
      val id = ackArr.optString(i, "").trim()
      if (id.isNotEmpty()) acknowledged.add(id)
    }
    val rejArr = o.optJSONArray("rejectedIds") ?: JSONArray()
    val rejected = ArrayList<String>(rejArr.length())
    for (i in 0 until rejArr.length()) {
      val id = rejArr.optString(i, "").trim()
      if (id.isNotEmpty()) rejected.add(id)
    }
    val reasonsArr = o.optJSONArray("rejectedReasons") ?: JSONArray()
    val reasons = ArrayList<RejectedTransactionInfoWireDto>(reasonsArr.length())
    for (i in 0 until reasonsArr.length()) {
      val r = reasonsArr.optJSONObject(i) ?: continue
      val txId = r.optString("transactionId", "").trim()
      if (txId.isEmpty()) continue
      reasons.add(
        RejectedTransactionInfoWireDto(
          transactionId = txId,
          orderNumber = r.optString("orderNumber", ""),
          reasonCode = r.optString("reasonCode", OwnerV2RejectionReasons.INGESTION_ERROR),
          reasonMessage = r.optString("reasonMessage", ""),
        ),
      )
    }
    PushTransactionsResponseWireDto(
      success = o.optBoolean("success", false),
      acknowledgedIds = acknowledged,
      rejectedIds = rejected,
      message = o.optString("message", ""),
      serverTimestamp = o.optLong("serverTimestamp", 0L),
      rejectedReasons = reasons,
    )
  }.getOrNull()

  fun encodeProductImageRequest(req: ProductImageSyncRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    put("productId", req.productId)
    put("imageId", req.imageId)
    put("offsetBytes", req.offsetBytes)
    put("maxChunkBytes", req.maxChunkBytes)
    put("clientTimestamp", req.clientTimestamp)
  }.toString()

  fun decodeProductImageResponse(json: String): ProductImageSyncResponseWireDto? = runCatching {
    val o = JSONObject(json)
    val businessId = o.optString("businessId", "").trim()
    val productId = o.optString("productId", "").trim()
    val imageId = o.optString("imageId", "").trim()
    if (businessId.isEmpty() || productId.isEmpty() || imageId.isEmpty()) return@runCatching null
    if (!o.has("dataB64") || o.isNull("dataB64")) return@runCatching null
    if (!o.has("hasMore") || o.isNull("hasMore")) return@runCatching null
    if (!o.has("offsetBytes") || o.isNull("offsetBytes")) return@runCatching null
    if (!o.has("nextOffsetBytes") || o.isNull("nextOffsetBytes")) return@runCatching null
    val totalSize = o.optLong("totalSizeBytes", -1L)
    if (totalSize < 0L) return@runCatching null
    val offsetBytes = o.optLong("offsetBytes", -1L)
    val chunkSizeBytes = o.optInt("chunkSizeBytes", -1)
    val nextOffsetBytes = o.optLong("nextOffsetBytes", -1L)
    if (offsetBytes < 0L || chunkSizeBytes < 0 || nextOffsetBytes < offsetBytes) return@runCatching null
    val hasMore = o.optBoolean("hasMore", false)
    val dataB64 = o.optString("dataB64", "")
    val serverTimestamp = o.optLong("serverTimestamp", 0L).coerceAtLeast(0L)
    ProductImageSyncResponseWireDto(
      businessId = businessId,
      productId = productId,
      imageId = imageId,
      mimeType = o.optNullableString("mimeType"),
      totalSizeBytes = totalSize,
      sha256 = o.optNullableString("sha256")?.lowercase(),
      version = o.optNullableString("version"),
      offsetBytes = offsetBytes,
      chunkSizeBytes = chunkSizeBytes,
      hasMore = hasMore,
      nextOffsetBytes = nextOffsetBytes,
      dataB64 = dataB64,
      serverTimestamp = serverTimestamp,
    )
  }.getOrNull()

  fun decodeApiError(json: String): OwnerV2ApiError? = runCatching {
    val o = JSONObject(json)
    val rawCode = o.optString("code", "").ifBlank { o.optString("errorCode", "") }.trim()
    val code = rawCode.takeIf { it.isNotEmpty() }?.uppercase(java.util.Locale.ROOT)
    val msg = o.optString("message", "").ifBlank { o.optString("error", "") }.trim()
      .takeIf { it.isNotEmpty() }
    val serverTimestamp = if (o.has("serverTimestamp") && !o.isNull("serverTimestamp")) {
      o.optLong("serverTimestamp", 0L).takeIf { it > 0L }
    } else {
      null
    }
    val retryAfterSeconds = if (o.has("retryAfterSeconds") && !o.isNull("retryAfterSeconds")) {
      o.optInt("retryAfterSeconds", -1).takeIf { it >= 0 }
    } else {
      null
    }
    val rehandshakeRequired = o.has("rehandshakeRequired") && !o.isNull("rehandshakeRequired") &&
      o.optBoolean("rehandshakeRequired", false)
    val retryable = o.has("retryable") && !o.isNull("retryable") &&
      o.optBoolean("retryable", false)
    val pairingPreserved = o.has("pairingPreserved") && !o.isNull("pairingPreserved") &&
      o.optBoolean("pairingPreserved", false)
    val hasAnyReauthFlag = o.has("rehandshakeRequired") || o.has("retryable") || o.has("pairingPreserved")
    if (code == null && msg == null && serverTimestamp == null && retryAfterSeconds == null && !hasAnyReauthFlag) {
      return@runCatching null
    }
    OwnerV2ApiError(
      code = code,
      message = msg,
      serverTimestamp = serverTimestamp,
      retryAfterSeconds = retryAfterSeconds,
      rehandshakeRequired = rehandshakeRequired,
      retryable = retryable,
      pairingPreserved = pairingPreserved,
    )
  }.getOrNull()

  fun decodeErrorMessage(json: String): String? = decodeApiError(json)?.message

  fun encodeMenuCmsRequest(req: SmartBusinessMenuCmsSyncRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    put("clientTimestamp", req.clientTimestamp)
    put("sinceMenuCmsVersion", req.sinceMenuCmsVersion.coerceAtLeast(0L))
    put("includeUnchanged", req.includeUnchanged)
  }.toString()

  fun decodeMenuCmsResponse(json: String): SmartBusinessMenuCmsSyncResponseWireDto? = runCatching {
    val o = JSONObject(json)
    val businessId = o.optString("businessId", "").trim()
    if (businessId.isEmpty()) return@runCatching null
    val serverTimestamp = o.optLong("serverTimestamp", 0L).coerceAtLeast(0L)
    val menuCmsVersion = o.optLong("menuCmsVersion", 0L).coerceAtLeast(0L)
    val upToDate = o.optBoolean("upToDate", false)

    val config = o.optJSONObject("config")?.let { c ->
      val cfgBiz = c.optString("businessId", businessId).trim().ifBlank { businessId }
      SmartBusinessMenuConfigSyncWireDto(
        businessId = cfgBiz,
        restaurantNameEnglish = c.optString("restaurantNameEnglish", ""),
        restaurantNameAmharic = c.optString("restaurantNameAmharic", ""),
        restaurantSubtitleEnglish = c.optString("restaurantSubtitleEnglish", ""),
        restaurantSubtitleAmharic = c.optString("restaurantSubtitleAmharic", ""),
        welcomeHeadlineAmharic = c.optString("welcomeHeadlineAmharic", ""),
        welcomeHeadlineEnglish = c.optString("welcomeHeadlineEnglish", ""),
        welcomeDescriptionAmharic = c.optString("welcomeDescriptionAmharic", ""),
        welcomeDescriptionEnglish = c.optString("welcomeDescriptionEnglish", ""),
        contactPhone = c.optString("contactPhone", ""),
        contactAddress = c.optString("contactAddress", ""),
        contactHours = c.optString("contactHours", ""),
        contactEmail = c.optString("contactEmail", ""),
        contactSocial = c.optString("contactSocial", ""),
        logoAssetKey = c.optString("logoAssetKey", ""),
        logoImageId = c.optString("logoImageId", ""),
        logoImageVersion = c.optLong("logoImageVersion", 0L).coerceAtLeast(0L),
        logoSha256 = c.optString("logoSha256", "").lowercase(),
        coverAssetKey = c.optString("coverAssetKey", ""),
        coverImageId = c.optString("coverImageId", ""),
        coverImageVersion = c.optLong("coverImageVersion", 0L).coerceAtLeast(0L),
        coverSha256 = c.optString("coverSha256", "").lowercase(),
        defaultLanguage = c.optString("defaultLanguage", "AM"),
        secondaryLanguage = c.optString("secondaryLanguage", "EN"),
        showBanners = if (c.has("showBanners") && !c.isNull("showBanners")) c.optBoolean("showBanners", true) else true,
        showPrices = if (c.has("showPrices") && !c.isNull("showPrices")) c.optBoolean("showPrices", true) else true,
        showIngredients = if (c.has("showIngredients") && !c.isNull("showIngredients")) c.optBoolean("showIngredients", true) else true,
        showAllergens = if (c.has("showAllergens") && !c.isNull("showAllergens")) c.optBoolean("showAllergens", true) else true,
        showPrepTime = if (c.has("showPrepTime") && !c.isNull("showPrepTime")) c.optBoolean("showPrepTime", true) else true,
        showCalories = c.optBoolean("showCalories", false),
        showFeaturedSection = if (c.has("showFeaturedSection") && !c.isNull("showFeaturedSection")) c.optBoolean("showFeaturedSection", true) else true,
        orderingInstructionsAmharic = c.optString("orderingInstructionsAmharic", ""),
        orderingInstructionsEnglish = c.optString("orderingInstructionsEnglish", ""),
        currencySymbol = c.optString("currencySymbol", "ብር").ifBlank { "ብር" },
        contentVersion = c.optLong("contentVersion", 1L).coerceAtLeast(0L),
        updatedAtMs = c.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
      )
    }

    val bannersArr = o.optJSONArray("banners")
    val banners = ArrayList<SmartBusinessBannerSyncWireDto>(bannersArr?.length() ?: 0)
    if (bannersArr != null) {
      for (i in 0 until bannersArr.length()) {
        val b = bannersArr.optJSONObject(i) ?: continue
        val bannerId = b.optString("bannerId", "").trim()
        if (bannerId.isEmpty()) continue
        banners.add(
          SmartBusinessBannerSyncWireDto(
            bannerId = bannerId,
            businessId = b.optString("businessId", businessId).trim().ifBlank { businessId },
            headlineAmharic = b.optString("headlineAmharic", ""),
            headlineEnglish = b.optString("headlineEnglish", ""),
            subtitleAmharic = b.optString("subtitleAmharic", ""),
            subtitleEnglish = b.optString("subtitleEnglish", ""),
            buttonTextAmharic = b.optString("buttonTextAmharic", ""),
            buttonTextEnglish = b.optString("buttonTextEnglish", ""),
            targetCategoryId = b.optString("targetCategoryId", ""),
            assetKey = b.optString("assetKey", ""),
            imageId = b.optString("imageId", ""),
            imageVersion = b.optLong("imageVersion", 0L).coerceAtLeast(0L),
            imageSha256 = b.optString("imageSha256", "").lowercase(),
            isEnabled = if (b.has("isEnabled") && !b.isNull("isEnabled")) b.optBoolean("isEnabled", true) else true,
            displayOrder = b.optInt("displayOrder", i),
            updatedAtMs = b.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
          ),
        )
      }
    }

    val catsArr = o.optJSONArray("categories")
    val categories = ArrayList<SmartBusinessCategorySyncWireDto>(catsArr?.length() ?: 0)
    if (catsArr != null) {
      for (i in 0 until catsArr.length()) {
        val cat = catsArr.optJSONObject(i) ?: continue
        val catId = cat.optString("categoryId", "").trim()
        if (catId.isEmpty()) continue
        categories.add(
          SmartBusinessCategorySyncWireDto(
            categoryId = catId,
            businessId = cat.optString("businessId", businessId).trim().ifBlank { businessId },
            nameAmharic = cat.optString("nameAmharic", ""),
            nameEnglish = cat.optString("nameEnglish", ""),
            iconEmoji = cat.optString("iconEmoji", "🍽️").ifBlank { "🍽️" },
            displayOrder = cat.optInt("displayOrder", i),
            isVisible = if (cat.has("isVisible") && !cat.isNull("isVisible")) cat.optBoolean("isVisible", true) else true,
            isBuiltIn = cat.optBoolean("isBuiltIn", false),
            updatedAtMs = cat.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
          ),
        )
      }
    }

    val detailsArr = o.optJSONArray("itemDetails")
    val itemDetails = ArrayList<SmartBusinessMenuItemMetaSyncWireDto>(detailsArr?.length() ?: 0)
    if (detailsArr != null) {
      for (i in 0 until detailsArr.length()) {
        val d = detailsArr.optJSONObject(i) ?: continue
        val prodId = d.optString("productId", "").trim()
        if (prodId.isEmpty()) continue
        itemDetails.add(
          SmartBusinessMenuItemMetaSyncWireDto(
            productId = prodId,
            businessId = d.optString("businessId", businessId).trim().ifBlank { businessId },
            descriptionEnglish = d.optString("descriptionEnglish", ""),
            descriptionAmharic = d.optString("descriptionAmharic", ""),
            ingredients = d.optString("ingredients", ""),
            allergens = d.optString("allergens", ""),
            caloriesKcal = if (d.has("caloriesKcal") && !d.isNull("caloriesKcal")) {
              d.optInt("caloriesKcal", -1).takeIf { it >= 0 }
            } else null,
            proteinGrams = d.optNonNegativeDoubleOrNull("proteinGrams"),
            carbsGrams = d.optNonNegativeDoubleOrNull("carbsGrams"),
            fatGrams = d.optNonNegativeDoubleOrNull("fatGrams"),
            nutritionNotes = d.optString("nutritionNotes", ""),
            prepTimeMinutes = d.optInt("prepTimeMinutes", 0).coerceAtLeast(0),
            prepNotes = d.optString("prepNotes", ""),
            servingSizeLabel = d.optString("servingSizeLabel", ""),
            isAvailableOnDigitalMenu = if (d.has("isAvailableOnDigitalMenu") && !d.isNull("isAvailableOnDigitalMenu")) {
              d.optBoolean("isAvailableOnDigitalMenu", true)
            } else true,
            isFeatured = d.optBoolean("isFeatured", false),
            isPopular = d.optBoolean("isPopular", false),
            ratingScore = d.optNonNegativeDoubleOrNull("ratingScore")?.takeIf { it in 0.0..5.0 },
            customCategoryId = d.optString("customCategoryId", ""),
            currencyOverride = d.optString("currencyOverride", ""),
            displayOrder = d.optInt("displayOrder", i),
            status = d.optString("status", "ACTIVE").ifBlank { "ACTIVE" },
            imageId = d.optString("imageId", ""),
            imageVersion = d.optLong("imageVersion", 0L).coerceAtLeast(0L),
            updatedAtMs = d.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
          ),
        )
      }
    }

    SmartBusinessMenuCmsSyncResponseWireDto(
      businessId = businessId,
      serverTimestamp = serverTimestamp,
      menuCmsVersion = menuCmsVersion,
      upToDate = upToDate,
      config = config,
      banners = banners,
      categories = categories,
      itemDetails = itemDetails,
    )
  }.getOrNull()

  fun encodeCmsAssetChunkRequest(req: SmartBusinessAssetChunkRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    put("clientTimestamp", req.clientTimestamp)
    put("assetKey", req.assetKey)
    put("imageId", req.imageId)
    put("offsetBytes", req.offsetBytes)
    put("maxChunkBytes", req.maxChunkBytes)
  }.toString()

  fun decodeCmsAssetChunkResponse(json: String): SmartBusinessAssetChunkResponseWireDto? = runCatching {
    val o = JSONObject(json)
    val businessId = o.optString("businessId", "").trim()
    val assetKey = o.optString("assetKey", "").trim()
    val imageId = o.optString("imageId", "").trim()
    if (businessId.isEmpty() || assetKey.isEmpty() || imageId.isEmpty()) return@runCatching null
    if (!o.has("dataB64") || o.isNull("dataB64")) return@runCatching null
    if (!o.has("hasMore") || o.isNull("hasMore")) return@runCatching null
    if (!o.has("offsetBytes") || o.isNull("offsetBytes")) return@runCatching null
    if (!o.has("nextOffsetBytes") || o.isNull("nextOffsetBytes")) return@runCatching null
    val totalSize = o.optLong("totalSizeBytes", -1L)
    val offsetBytes = o.optLong("offsetBytes", -1L)
    val chunkSizeBytes = o.optInt("chunkSizeBytes", -1)
    val nextOffsetBytes = o.optLong("nextOffsetBytes", -1L)
    if (totalSize < 0L || offsetBytes < 0L || chunkSizeBytes < 0 || nextOffsetBytes < offsetBytes) {
      return@runCatching null
    }
    SmartBusinessAssetChunkResponseWireDto(
      businessId = businessId,
      assetKey = assetKey,
      imageId = imageId,
      mimeType = o.optString("mimeType", ""),
      totalSizeBytes = totalSize,
      sha256 = o.optString("sha256", "").lowercase(),
      version = o.optLong("version", 0L).coerceAtLeast(0L),
      offsetBytes = offsetBytes,
      chunkSizeBytes = chunkSizeBytes,
      hasMore = o.optBoolean("hasMore", false),
      nextOffsetBytes = nextOffsetBytes,
      dataB64 = o.optString("dataB64", ""),
      serverTimestamp = o.optLong("serverTimestamp", 0L).coerceAtLeast(0L),
    )
  }.getOrNull()

  private fun JSONObject.optNullableString(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

  private fun JSONObject.optNonNegativeDoubleOrNull(key: String): Double? =
    if (!has(key) || isNull(key)) null else optDouble(key, Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
}

// ============================================================================
// Exact Owner v6 SmartBusiness Menu CMS & Asset Chunk Wire DTOs
// (Mirrors `03_CMS_AND_SYNC_DATA_MODELS` verbatim — zero secrets/PINs/TIN/costPrice)
// ============================================================================

data class SmartBusinessMenuConfigSyncWireDto(
  val businessId: String,
  val restaurantNameEnglish: String,
  val restaurantNameAmharic: String,
  val restaurantSubtitleEnglish: String,
  val restaurantSubtitleAmharic: String,
  val welcomeHeadlineAmharic: String,
  val welcomeHeadlineEnglish: String,
  val welcomeDescriptionAmharic: String,
  val welcomeDescriptionEnglish: String,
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
  val defaultLanguage: String = "AM",
  val secondaryLanguage: String = "EN",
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
  val contentVersion: Long = 1L,
  val updatedAtMs: Long = 0L,
)

data class SmartBusinessBannerSyncWireDto(
  val bannerId: String,
  val businessId: String,
  val headlineAmharic: String,
  val headlineEnglish: String,
  val subtitleAmharic: String,
  val subtitleEnglish: String,
  val buttonTextAmharic: String,
  val buttonTextEnglish: String,
  val targetCategoryId: String = "",
  val assetKey: String = "",
  val imageId: String = "",
  val imageVersion: Long = 0L,
  val imageSha256: String = "",
  val isEnabled: Boolean = true,
  val displayOrder: Int = 0,
  val updatedAtMs: Long = 0L,
)

data class SmartBusinessCategorySyncWireDto(
  val categoryId: String,
  val businessId: String,
  val nameAmharic: String,
  val nameEnglish: String,
  val iconEmoji: String = "🍽️",
  val displayOrder: Int = 0,
  val isVisible: Boolean = true,
  val isBuiltIn: Boolean = false,
  val updatedAtMs: Long = 0L,
)

data class SmartBusinessMenuItemMetaSyncWireDto(
  val productId: String,
  val businessId: String,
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
  val status: String = "ACTIVE",
  val imageId: String = "",
  val imageVersion: Long = 0L,
  val updatedAtMs: Long = 0L,
)

data class SmartBusinessMenuCmsSyncRequestWireDto(
  val deviceId: String,
  val businessId: String,
  val clientTimestamp: Long,
  val sinceMenuCmsVersion: Long = 0L,
  val includeUnchanged: Boolean = true,
)

data class SmartBusinessMenuCmsSyncResponseWireDto(
  val businessId: String,
  val serverTimestamp: Long,
  val menuCmsVersion: Long,
  val upToDate: Boolean = false,
  val config: SmartBusinessMenuConfigSyncWireDto? = null,
  val banners: List<SmartBusinessBannerSyncWireDto> = emptyList(),
  val categories: List<SmartBusinessCategorySyncWireDto> = emptyList(),
  val itemDetails: List<SmartBusinessMenuItemMetaSyncWireDto> = emptyList(),
)

data class SmartBusinessAssetChunkRequestWireDto(
  val deviceId: String,
  val businessId: String,
  val clientTimestamp: Long,
  val assetKey: String,
  val imageId: String = "",
  val offsetBytes: Long = 0L,
  val maxChunkBytes: Int = ProductImageSyncRequestWireDto.DEFAULT_IMAGE_CHUNK_BYTES,
)

data class SmartBusinessAssetChunkResponseWireDto(
  val businessId: String,
  val assetKey: String,
  val imageId: String,
  val mimeType: String,
  val totalSizeBytes: Long,
  val sha256: String,
  val version: Long,
  val offsetBytes: Long,
  val chunkSizeBytes: Int,
  val hasMore: Boolean,
  val nextOffsetBytes: Long,
  val dataB64: String,
  val serverTimestamp: Long,
)
