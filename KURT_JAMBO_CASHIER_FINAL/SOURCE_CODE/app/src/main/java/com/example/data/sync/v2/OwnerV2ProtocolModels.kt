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
  val pairingToken: String = "",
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

data class CatalogSyncRequestWireDto(
  val deviceId: String,
  val businessId: String,
  val timestamp: Long,
)

data class ProductSyncWireDto(
  val id: String,
  val nameAmharic: String,
  val nameEnglish: String,
  val categoryId: String,
  val price: Double,
  val costPrice: Double,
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
)

data class CategorySyncWireDto(
  val id: String,
  val amharicName: String,
  val englishName: String,
  val emojiIcon: String,
  val displayOrder: Int,
)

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
    put("pairingToken", dto.pairingToken)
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
    AuthChallengeVerifyResponseDto(
      authorized = o.optBoolean("authorized", false),
      authToken = o.optString("authToken", ""),
      message = o.optString("message", ""),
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

  fun encodeCatalogRequest(req: CatalogSyncRequestWireDto): String = JSONObject().apply {
    put("deviceId", req.deviceId)
    put("businessId", req.businessId)
    put("timestamp", req.timestamp)
  }.toString()

  fun decodeCatalogResponse(json: String): CatalogSyncResponseWireDto? = runCatching {
    val o = JSONObject(json)
    val productsJson = o.optJSONArray("products") ?: JSONArray()
    val products = ArrayList<ProductSyncWireDto>(productsJson.length())
    for (i in 0 until productsJson.length()) {
      val p = productsJson.optJSONObject(i) ?: continue
      val id = p.optString("id", "").trim()
      if (id.isEmpty()) continue
      products.add(
        ProductSyncWireDto(
          id = id,
          nameAmharic = p.optString("nameAmharic", ""),
          nameEnglish = p.optString("nameEnglish", ""),
          categoryId = p.optString("categoryId", ""),
          price = p.optDouble("price", Double.NaN),
          costPrice = p.optDouble("costPrice", 0.0),
          unit = p.optString("unit", "PIECE"),
          isWeightBased = p.optBoolean("isWeightBased", false),
          stockQty = p.optDouble("stockQty", 0.0),
          sku = p.optString("sku", ""),
          emojiIcon = p.optString("emojiIcon", ""),
          badge = p.optNullableString("badge"),
          requiresCrateReturn = p.optBoolean("requiresCrateReturn", false),
          customUnitName = p.optNullableString("customUnitName"),
          packagingUnitName = p.optNullableString("packagingUnitName"),
          packagingFactor = p.optDouble("packagingFactor", 0.0),
        ),
      )
    }

    val categoriesJson = o.optJSONArray("categories") ?: JSONArray()
    val categories = ArrayList<CategorySyncWireDto>(categoriesJson.length())
    for (i in 0 until categoriesJson.length()) {
      val c = categoriesJson.optJSONObject(i) ?: continue
      val id = c.optString("id", "").trim()
      if (id.isEmpty()) continue
      categories.add(
        CategorySyncWireDto(
          id = id,
          amharicName = c.optString("amharicName", ""),
          englishName = c.optString("englishName", ""),
          emojiIcon = c.optString("emojiIcon", ""),
          displayOrder = c.optInt("displayOrder", i),
        ),
      )
    }

    CatalogSyncResponseWireDto(
      businessId = o.optString("businessId", ""),
      businessNameEnglish = o.optString("businessNameEnglish", ""),
      businessNameAmharic = o.optString("businessNameAmharic", ""),
      branch = o.optString("branch", ""),
      taxRate = o.optDouble("taxRate", 0.0),
      currencyCode = o.optString("currencyCode", "ETB"),
      currencySymbol = o.optString("currencySymbol", "ETB"),
      serverPublicKey = o.optString("serverPublicKey", ""),
      products = products,
      categories = categories,
      timestamp = o.optLong("timestamp", 0L),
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

  fun decodeErrorMessage(json: String): String? = runCatching {
    val o = JSONObject(json)
    val msg = o.optString("message", "").ifBlank { o.optString("error", "") }
    msg.trim().takeIf { it.isNotEmpty() }
  }.getOrNull()

  private fun JSONObject.optNullableString(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
}
