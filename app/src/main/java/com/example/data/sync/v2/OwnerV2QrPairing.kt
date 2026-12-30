package com.example.data.sync.v2

import org.json.JSONObject
import java.net.URLDecoder

/**
 * Kurt & Jambo Owner LAN v2 QR pairing URI parser and manual pairing validator.
 *
 * Canonical QR format produced by Owner's `SyncSecurityManager.generatePairingQrPayloadWithNonce`:
 * `kurtjumbo://pair?v=2&biz=<businessId>&role=OWNER&dev=<urlEncodedName>&host=<lanIPv4>&port=8089&pk=<urlEncodedStdB64NoWrap>&n=<urlSafeUnpadded43Chars>&exp=<utcEpochMs>`
 *
 * Owner encodes query params with `URLEncoder.encode(value, "UTF-8").replace("+", "%20")`.
 * Each parameter is decoded exactly once here; `pk` and `n` also preserve literal `+` for legacy inputs.
 */
data class OwnerV2PairingData(
  val businessId: String,
  val role: String = "OWNER",
  val deviceName: String = "Owner Device",
  val host: String,
  val port: Int = LanV2SecureChannel.DEFAULT_PORT,
  val publicKey: String,
  val nonce: String = "",
  val pairingToken: String = "",
  val manualPin: String = "",
  val allowReplaceExistingOwner: Boolean = false,
  val protocolVersion: Int? = null,
  val expiresAtEpochMs: Long? = null,
) {
  val effectivePairingNonce: String
    get() = nonce.ifBlank { pairingToken }

  override fun toString(): String =
    "OwnerV2PairingData(biz=${businessId.take(4)}***, host=$host:$port, " +
      "hasPk=${publicKey.isNotBlank()}, hasNonce=${nonce.isNotBlank()}, hasToken=${pairingToken.isNotBlank()}, " +
      "hasPin=${manualPin.isNotBlank()}, version=${protocolVersion ?: "default"}, hasExpiry=${expiresAtEpochMs != null})"
}

sealed class OwnerV2PairingParseResult {
  data class Valid(val data: OwnerV2PairingData) : OwnerV2PairingParseResult()
  data class ConflictExistingOwner(
    val existingBusinessId: String,
    val incomingBusinessId: String,
    val data: OwnerV2PairingData,
  ) : OwnerV2PairingParseResult()
  data class Invalid(val reason: String) : OwnerV2PairingParseResult()
}

object OwnerV2QrPairing {
  const val SCHEME_PREFIX = "kurtjumbo://pair?"

  /**
   * Parses either a canonical `kurtjumbo://pair?...` URI or a manual JSON pairing envelope.
   */
  fun parsePairingPayload(
    rawInput: String,
    nowEpochMs: Long = System.currentTimeMillis(),
  ): OwnerV2PairingParseResult {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) {
      return OwnerV2PairingParseResult.Invalid("Enter an Owner QR pairing URI or pairing details.")
    }

    val parsed = when {
      trimmed.startsWith(SCHEME_PREFIX) -> parseQrUri(trimmed)
      trimmed.startsWith("{") -> parseManualJson(trimmed)
      else -> return OwnerV2PairingParseResult.Invalid(
        "Unrecognized pairing format. Scan the Owner QR code or paste a kurtjumbo://pair?... code.",
      )
    } ?: return OwnerV2PairingParseResult.Invalid("Malformed Owner pairing payload.")

    return validate(parsed, nowEpochMs = nowEpochMs)
  }

  /**
   * Builds and validates a manual pairing request from individual form fields.
   */
  fun fromManualFields(
    host: String,
    portRaw: String,
    businessId: String,
    ownerPublicKey: String,
    pairingToken: String = "",
    ownerPin: String = "",
    deviceName: String = "Owner Device",
    allowReplaceExistingOwner: Boolean = false,
  ): OwnerV2PairingParseResult {
    val port = if (portRaw.isBlank()) {
      LanV2SecureChannel.DEFAULT_PORT
    } else {
      portRaw.trim().toIntOrNull()
        ?: return OwnerV2PairingParseResult.Invalid("Port must be a number between 1 and 65535.")
    }
    return validate(
      OwnerV2PairingData(
        businessId = businessId.trim(),
        deviceName = deviceName.trim().ifBlank { "Owner Device" },
        host = host.trim(),
        port = port,
        publicKey = ownerPublicKey.trim(),
        pairingToken = pairingToken.trim(),
        manualPin = ownerPin.trim(),
        allowReplaceExistingOwner = allowReplaceExistingOwner,
      ),
    )
  }

  /**
   * Validates parsed pairing data against Owner v2 protocol and security constraints,
   * and detects whether it would overwrite a different already-pinned Owner identity.
   */
  fun validate(
    data: OwnerV2PairingData,
    existingConfig: OwnerV2ConnectionConfig? = null,
    nowEpochMs: Long = System.currentTimeMillis(),
  ): OwnerV2PairingParseResult {
    if (!data.role.equals("OWNER", ignoreCase = true)) {
      return OwnerV2PairingParseResult.Invalid(
        "Unsupported pairing QR role (${data.role}). Scan the QR code from the Owner device.",
      )
    }
    if (data.protocolVersion != null && data.protocolVersion != LanV2SecureChannel.PROTOCOL_VERSION) {
      return OwnerV2PairingParseResult.Invalid(
        "Unsupported pairing QR protocol version (${data.protocolVersion}). Owner LAN v2 is required.",
      )
    }
    if (data.expiresAtEpochMs != null && data.expiresAtEpochMs <= nowEpochMs) {
      return OwnerV2PairingParseResult.Invalid(
        "This temporary pairing QR code has expired (or the phones' clocks differ). Generate a fresh QR code on the Owner device and check date & time on both phones.",
      )
    }
    if (data.businessId.isBlank()) {
      return OwnerV2PairingParseResult.Invalid("Missing business ID in Owner pairing data.")
    }
    if (data.host.isBlank()) {
      return OwnerV2PairingParseResult.Invalid("Missing Owner LAN host address.")
    }
    if (!LanV2SecureChannel.isPrivateHotspotOrLanHost(data.host)) {
      return OwnerV2PairingParseResult.Invalid(
        "Owner host (${data.host}) must be a private local-network or hotspot IPv4 address.",
      )
    }
    if (data.port !in 1..65535) {
      return OwnerV2PairingParseResult.Invalid("Invalid Owner port (${data.port}). Must be 1–65535.")
    }
    if (!LanV2SecureChannel.isValidEcPublicKeyBase64(data.publicKey)) {
      return OwnerV2PairingParseResult.Invalid(
        "Missing or invalid Owner NIST P-256 public key.",
      )
    }
    if (data.nonce.isBlank() && data.pairingToken.isBlank() && data.manualPin.isBlank()) {
      return OwnerV2PairingParseResult.Invalid(
        "A one-time pairing nonce/token or Owner pairing PIN is required.",
      )
    }
    if (existingConfig != null && existingConfig.trustedOwnerPublicKey.isNotBlank()) {
      val pkMatches = LanV2SecureChannel.arePublicKeysEqual(
        existingConfig.trustedOwnerPublicKey,
        data.publicKey,
      )
      val bizMatches = existingConfig.businessId.isBlank() ||
        LanV2SecureChannel.areBusinessIdsEqual(existingConfig.businessId, data.businessId)
      if ((!pkMatches || !bizMatches) && !data.allowReplaceExistingOwner) {
        return OwnerV2PairingParseResult.ConflictExistingOwner(
          existingBusinessId = existingConfig.businessId,
          incomingBusinessId = data.businessId,
          data = data,
        )
      }
    }
    return OwnerV2PairingParseResult.Valid(data)
  }

  /**
   * Serializes manual fields into a compact JSON string so existing `OwnerPairingRequest.pairingPayload`
   * carries structured data cleanly without changing Batch 7 interfaces.
   */
  fun encodeManualPayloadJson(data: OwnerV2PairingData): String = JSONObject().apply {
    put("host", data.host)
    put("port", data.port)
    put("businessId", data.businessId)
    put("deviceName", data.deviceName)
    put("publicKey", data.publicKey)
    put("pairingToken", data.pairingToken)
    put("pin", data.manualPin)
    put("allowReplaceExistingOwner", data.allowReplaceExistingOwner)
  }.toString()

  /**
   * Parser aligned with Owner's `SyncSecurityManager.parsePairingQrPayload`:
   * each query parameter is URL-decoded exactly once; malformed percent-escapes and
   * non-integer ports fail closed. Literal `+` characters in `pk`/`n` are preserved.
   */
  fun parseQrUri(qrContent: String): OwnerV2PairingData? {
    if (!qrContent.startsWith(SCHEME_PREFIX)) return null
    return try {
      val query = qrContent.substringAfter("?")
      val params = LinkedHashMap<String, String>()
      for (entry in query.split("&")) {
        if (entry.isEmpty()) continue
        val parts = entry.split("=", limit = 2)
        val key = parts[0]
        val rawVal = parts.getOrNull(1) ?: ""
        val decodedVal = if (key == "pk" || key == "n") {
          URLDecoder.decode(rawVal.replace("+", "%2B"), Charsets.UTF_8.name())
        } else {
          URLDecoder.decode(rawVal, Charsets.UTF_8.name())
        }
        params[key] = decodedVal
      }
      val businessId = params["biz"] ?: return null
      val rawVersion = params["v"] ?: params["pv"]
      val parsedVersion = if (!rawVersion.isNullOrBlank()) {
        rawVersion.trim().toIntOrNull() ?: -1
      } else {
        null
      }
      val rawExp = params["exp"] ?: params["expiresAt"]
      val parsedExpMs = if (!rawExp.isNullOrBlank()) {
        normalizeExpiryEpochMs(rawExp.trim())
      } else {
        null
      }
      val rawPort = params["port"]?.trim()
      val parsedPort = if (rawPort.isNullOrEmpty()) {
        LanV2SecureChannel.DEFAULT_PORT
      } else {
        rawPort.toIntOrNull() ?: return null
      }
      OwnerV2PairingData(
        businessId = businessId.trim(),
        role = params["role"]?.trim().takeUnless { it.isNullOrBlank() } ?: "OWNER",
        deviceName = params["dev"]?.trim().takeUnless { it.isNullOrBlank() } ?: "Owner Device",
        host = params["host"]?.trim().orEmpty(),
        port = parsedPort,
        publicKey = params["pk"]?.trim().orEmpty(),
        nonce = params["n"]?.trim().orEmpty(),
        pairingToken = params["pt"]?.trim().orEmpty(),
        allowReplaceExistingOwner = params["replace"] == "1" || params["replace"].equals("true", ignoreCase = true),
        protocolVersion = parsedVersion,
        expiresAtEpochMs = parsedExpMs,
      )
    } catch (_: Exception) {
      null
    }
  }

  private fun normalizeExpiryEpochMs(raw: String): Long {
    val parsed = raw.toLongOrNull() ?: return 0L
    if (parsed <= 0L) return 0L
    // Interpret 10-digit Unix seconds safely into epoch milliseconds.
    return if (parsed < 10_000_000_000L) parsed * 1_000L else parsed
  }

  private fun parseManualJson(json: String): OwnerV2PairingData? = runCatching {
    val o = JSONObject(json)
    val parsedVersion = when {
      o.has("protocolVersion") && !o.isNull("protocolVersion") -> o.optInt("protocolVersion", -1)
      o.has("v") && !o.isNull("v") -> o.optInt("v", -1)
      else -> null
    }
    val parsedExpMs = when {
      o.has("expiresAtEpochMs") && !o.isNull("expiresAtEpochMs") ->
        normalizeExpiryEpochMs(o.optLong("expiresAtEpochMs", 0L).toString())
      o.has("exp") && !o.isNull("exp") ->
        normalizeExpiryEpochMs(o.opt("exp")?.toString().orEmpty())
      else -> null
    }
    OwnerV2PairingData(
      businessId = o.optString("businessId", "").trim(),
      role = o.optString("role", "OWNER").trim().ifBlank { "OWNER" },
      deviceName = o.optString("deviceName", "Owner Device").trim().ifBlank { "Owner Device" },
      host = o.optString("host", "").trim(),
      port = o.optInt("port", LanV2SecureChannel.DEFAULT_PORT),
      publicKey = o.optString("publicKey", "").trim(),
      nonce = o.optString("nonce", "").trim(),
      pairingToken = o.optString("pairingToken", "").trim(),
      manualPin = o.optString("pin", "").trim(),
      allowReplaceExistingOwner = o.optBoolean("allowReplaceExistingOwner", false),
      protocolVersion = parsedVersion,
      expiresAtEpochMs = parsedExpMs,
    )
  }.getOrNull()
}
