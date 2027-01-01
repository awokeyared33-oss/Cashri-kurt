package com.example.data.qr

import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.qr.BeaconInfo
import com.example.domain.qr.CustomerOrder
import com.example.domain.qr.CustomerOrderItem
import com.example.domain.qr.DiningTable
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.QrPaymentStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

sealed class WaiterRemoteResult<out T> {
  data class Success<T>(val value: T) : WaiterRemoteResult<T>()
  data class Failure(val code: String, val message: String, val httpCode: Int = 0) : WaiterRemoteResult<Nothing>()
}

/**
 * Lightweight raw-Socket HTTP/1.1 client allowing Waiter phones running the same Cashier APK
 * to communicate with the Cashier-hosted QR ordering server over local Wi-Fi or hotspot.
 *
 * Security invariants:
 * - Verifies `businessId` via `/api/qr/v1/beacon` before accepting any discovered host.
 * - Requires both `X-KJ-Staff-Token` and Waiter `X-KJ-Staff-Session` on staff calls.
 * - Intentionally exposes ZERO payment settlement / ledger modification / refund endpoints.
 * - Restricted to private LAN / hotspot IPv4 addresses (loopback permitted for tests).
 */
class WaiterRemoteClient(
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val connectTimeoutMs: Int = 3_500,
  private val readTimeoutMs: Int = 6_000,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  suspend fun fetchBeacon(host: String, port: Int): WaiterRemoteResult<BeaconInfo> =
    withContext(ioDispatcher) {
      if (!QrLocalNetworkHelper.isPrivateIpv4(host.trim())) {
        return@withContext WaiterRemoteResult.Failure("INVALID_HOST", "Only local LAN/hotspot IPv4 addresses are allowed.")
      }
      val res = execute(host.trim(), port, "GET", "/api/qr/v1/beacon", null, emptyMap())
        ?: return@withContext WaiterRemoteResult.Failure("NETWORK_ERROR", "Cannot reach Cashier host at $host:$port.")
      if (res.code !in 200..299) {
        return@withContext parseError(res)
      }
      val o = runCatching { JSONObject(res.body) }.getOrNull()
        ?: return@withContext WaiterRemoteResult.Failure("MALFORMED_RESPONSE", "Invalid beacon response.")
      WaiterRemoteResult.Success(
        BeaconInfo(
          contractVersion = o.optInt("contractVersion", 0),
          service = o.optString("service", ""),
          businessId = o.optString("businessId", ""),
          businessNameEnglish = o.optString("businessNameEnglish", ""),
          businessNameAmharic = o.optString("businessNameAmharic", ""),
          port = o.optInt("port", port),
          serverTimeEpochMs = o.optLong("serverTimeEpochMs", 0L),
          nsdServiceType = o.optString("nsdServiceType", QrOrderingContract.NSD_SERVICE_TYPE),
          hostRole = o.optString("hostRole", ""),
        ),
      )
    }

  suspend fun loginWaiter(
    host: String,
    port: Int,
    expectedBusinessId: String,
    staffToken: String,
    staffId: String,
    pin: CharArray,
    deviceId: String = "WAITER-PHONE",
  ): WaiterRemoteResult<Pair<CashierSession, String>> = try {
    withContext(ioDispatcher) {
      val beacon = fetchBeacon(host, port)
      if (beacon is WaiterRemoteResult.Failure) return@withContext beacon
      val info = (beacon as WaiterRemoteResult.Success).value
      if (expectedBusinessId.isNotBlank() && info.businessId != expectedBusinessId.trim()) {
        return@withContext WaiterRemoteResult.Failure(
          "BUSINESS_MISMATCH",
          "Host business (${info.businessId}) does not match expected business.",
        )
      }
      val body = JSONObject().apply {
        put("staffId", staffId.trim())
        put("pin", String(pin))
        put("deviceId", deviceId)
      }.toString()
      val res = executeStaffSecure(
        host = host.trim(),
        port = port,
        businessId = info.businessId,
        staffToken = staffToken.trim(),
        method = "POST",
        path = "/api/qr/v1/staff/auth/login",
        body = body,
        headers = mapOf(QrOrderingContract.STAFF_TOKEN_HEADER to staffToken.trim()),
      ) ?: return@withContext WaiterRemoteResult.Failure("NETWORK_ERROR", "Cannot reach Cashier host.")
      if (res.code !in 200..299) return@withContext parseError(res)
      val o = runCatching { JSONObject(res.body) }.getOrNull()
        ?: return@withContext WaiterRemoteResult.Failure("MALFORMED_RESPONSE", "Invalid login response.")
      val sessionToken = o.optString("staffSessionToken", "")
      val role = o.optString("role", "")
      val biz = o.optString("businessId", "")
      if (sessionToken.isBlank() || biz.isBlank() || (role != "WAITER" && role != "CASHIER")) {
        return@withContext WaiterRemoteResult.Failure("UNAUTHORIZED", "Incomplete staff session response.")
      }
      val session = CashierSession(
        sessionId = o.optString("sessionId", ""),
        cashierId = o.optString("staffId", staffId.trim()),
        displayName = o.optString("displayName", staffId.trim()),
        businessId = biz,
        role = role,
        source = SessionSource.LOCAL_STAFF_AUTHENTICATED,
        authenticatedAtEpochMs = System.currentTimeMillis(),
        expiresAtEpochMs = o.optLong("expiresAtMs", 0L).takeIf { it > 0L },
      )
      WaiterRemoteResult.Success(session to sessionToken)
    }
  } finally {
    pin.fill('\u0000')
  }

  suspend fun listOrders(
    config: WaiterHostConnectionConfig,
    statusFilter: String = "",
  ): WaiterRemoteResult<List<CustomerOrder>> = withContext(ioDispatcher) {
    val path = if (statusFilter.isBlank()) "/api/qr/v1/staff/orders"
    else "/api/qr/v1/staff/orders?status=$statusFilter"
    val res = executeStaffSecure(config.host, config.port, config.businessId, config.staffToken, "GET", path, null, authHeaders(config))
      ?: return@withContext WaiterRemoteResult.Failure("NETWORK_ERROR", "Lost connection to Cashier host.")
    if (res.code !in 200..299) return@withContext parseError(res)
    val arr = runCatching { JSONArray(res.body) }.getOrNull()
      ?: return@withContext WaiterRemoteResult.Failure("MALFORMED_RESPONSE", "Invalid orders list.")
    val list = ArrayList<CustomerOrder>(arr.length())
    for (i in 0 until arr.length()) {
      arr.optJSONObject(i)?.let { list.add(decodeOrder(it)) }
    }
    WaiterRemoteResult.Success(list)
  }

  suspend fun listTables(
    config: WaiterHostConnectionConfig,
  ): WaiterRemoteResult<List<DiningTable>> = withContext(ioDispatcher) {
    val res = executeStaffSecure(config.host, config.port, config.businessId, config.staffToken, "GET", "/api/qr/v1/staff/tables", null, authHeaders(config))
      ?: return@withContext WaiterRemoteResult.Failure("NETWORK_ERROR", "Lost connection to Cashier host.")
    if (res.code !in 200..299) return@withContext parseError(res)
    val arr = runCatching { JSONArray(res.body) }.getOrNull()
      ?: return@withContext WaiterRemoteResult.Failure("MALFORMED_RESPONSE", "Invalid tables list.")
    val list = ArrayList<DiningTable>(arr.length())
    for (i in 0 until arr.length()) {
      val t = arr.optJSONObject(i) ?: continue
      val tid = t.optString("tableId", "").trim()
      val name = t.optString("displayName", "").trim()
      if (tid.isEmpty() || name.isEmpty()) continue
      list.add(
        DiningTable(
          tableId = tid,
          businessId = t.optString("businessId", config.businessId),
          displayName = name,
          zoneLabel = t.optString("zoneLabel", ""),
          qrTokenSecret = "",
          qrVersion = t.optInt("qrVersion", 1),
          isActive = t.optBoolean("isActive", true),
          assignedWaiterId = t.optString("assignedWaiterId", "").takeIf { it.isNotBlank() && it != "null" },
          createdAtEpochMs = 0L,
          updatedAtEpochMs = t.optLong("updatedAtEpochMs", 0L),
        ),
      )
    }
    WaiterRemoteResult.Success(list)
  }

  suspend fun advanceOrderStatus(
    config: WaiterHostConnectionConfig,
    orderId: String,
    newStatus: QrOrderStatus,
    staffName: String,
    deviceId: String = "WAITER-PHONE",
    note: String = "",
  ): WaiterRemoteResult<CustomerOrder> = withContext(ioDispatcher) {
    val body = JSONObject().apply {
      put("orderId", orderId)
      put("newStatus", newStatus.name)
      put("staffName", staffName)
      put("deviceId", deviceId)
      put("note", note)
    }.toString()
    val res = executeStaffSecure(config.host, config.port, config.businessId, config.staffToken, "POST", "/api/qr/v1/staff/orders/status", body, authHeaders(config))
      ?: return@withContext WaiterRemoteResult.Failure("NETWORK_ERROR", "Lost connection to Cashier host.")
    if (res.code !in 200..299) return@withContext parseError(res)
    val o = runCatching { JSONObject(res.body) }.getOrNull()
      ?: return@withContext WaiterRemoteResult.Failure("MALFORMED_RESPONSE", "Invalid order response.")
    WaiterRemoteResult.Success(decodeOrder(o))
  }

  suspend fun reportPaymentCollected(
    config: WaiterHostConnectionConfig,
    orderId: String,
    paymentMethod: String,
    amountMinor: Long,
    note: String,
  ): WaiterRemoteResult<CustomerOrder> = withContext(ioDispatcher) {
    val body = JSONObject().apply {
      put("orderId", orderId)
      put("paymentMethod", paymentMethod)
      put("amountMinor", amountMinor)
      put("note", note)
    }.toString()
    val res = executeStaffSecure(config.host, config.port, config.businessId, config.staffToken, "POST", "/api/qr/v1/staff/orders/report-payment", body, authHeaders(config))
      ?: return@withContext WaiterRemoteResult.Failure("NETWORK_ERROR", "Lost connection to Cashier host.")
    if (res.code !in 200..299) return@withContext parseError(res)
    val o = runCatching { JSONObject(res.body) }.getOrNull()
      ?: return@withContext WaiterRemoteResult.Failure("MALFORMED_RESPONSE", "Invalid order response.")
    WaiterRemoteResult.Success(decodeOrder(o))
  }

  private fun authHeaders(config: WaiterHostConnectionConfig): Map<String, String> = buildMap {
    put(QrOrderingContract.STAFF_TOKEN_HEADER, config.staffToken.trim())
    if (config.staffSessionToken.isNotBlank()) {
      put(QrOrderingContract.STAFF_SESSION_HEADER, config.staffSessionToken.trim())
    }
  }

  private data class RawRes(val code: Int, val body: String)

  private fun executeStaffSecure(
    host: String,
    port: Int,
    businessId: String,
    staffToken: String,
    method: String,
    path: String,
    body: String?,
    headers: Map<String, String>,
  ): RawRes? {
    val cleanBiz = businessId.trim()
    val cleanToken = staffToken.trim()
    if (cleanBiz.isEmpty() || cleanToken.isEmpty()) {
      return RawRes(401, JSONObject().put("error", "UNAUTHORIZED").put("message", "Missing business or staff token.").toString())
    }
    val inner = JSONObject().apply {
      put("method", method)
      put("path", path)
      val h = JSONObject()
      headers.forEach { (k, v) -> h.put(k, v) }
      put("headers", h)
      if (body != null) put("body", body)
    }.toString()
    val sealed = StaffLanSecurity.sealRequest(cleanToken, cleanBiz, inner, timestampMs = clockMs())
    val expectedNonce = runCatching { JSONObject(sealed).optString("nonce", "") }.getOrDefault("")
    val raw = execute(host.trim(), port, "POST", StaffLanSecurity.SECURE_ENDPOINT, sealed, emptyMap()) ?: return null
    if (raw.code !in 200..299) return raw
    val opened = StaffLanSecurity.openResponse(cleanToken, cleanBiz, expectedNonce, raw.body, nowMs = clockMs())
    return opened.fold(
      onSuccess = { RawRes(it.statusCode, it.body) },
      onFailure = { RawRes(401, JSONObject().put("error", "UNAUTHORIZED").put("message", "Response authentication failed.").toString()) },
    )
  }

  private fun execute(
    host: String,
    port: Int,
    method: String,
    path: String,
    body: String?,
    headers: Map<String, String>,
  ): RawRes? = runCatching {
    val bodyBytes = body?.toByteArray(Charsets.UTF_8)
    Socket().use { sock ->
      sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
      sock.soTimeout = readTimeoutMs
      val req = buildString {
        append("$method $path HTTP/1.1\r\n")
        append("Host: $host:$port\r\n")
        append("Connection: close\r\n")
        headers.forEach { (k, v) -> append("$k: $v\r\n") }
        if (bodyBytes != null) {
          append("Content-Type: application/json; charset=utf-8\r\n")
          append("Content-Length: ${bodyBytes.size}\r\n")
        }
        append("\r\n")
      }
      val out = sock.getOutputStream()
      out.write(req.toByteArray(Charsets.US_ASCII))
      if (bodyBytes != null) out.write(bodyBytes)
      out.flush()

      val input = BufferedInputStream(sock.getInputStream())
      val statusLine = readLine(input) ?: return null
      val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: return null
      var contentLen = -1
      while (true) {
        val line = readLine(input) ?: break
        if (line.isEmpty()) break
        val idx = line.indexOf(':')
        if (idx > 0 && line.substring(0, idx).trim().lowercase(Locale.ROOT) == "content-length") {
          contentLen = line.substring(idx + 1).trim().toIntOrNull() ?: -1
        }
      }
      val outBytes = ByteArrayOutputStream()
      val buf = ByteArray(4096)
      while (outBytes.size() < MAX_RESPONSE_BYTES) {
        val remaining = if (contentLen >= 0) contentLen - outBytes.size() else buf.size
        if (remaining <= 0) break
        val n = input.read(buf, 0, minOf(buf.size, remaining))
        if (n < 0) break
        outBytes.write(buf, 0, n)
      }
      RawRes(code, outBytes.toString("UTF-8"))
    }
  }.getOrNull()

  private fun readLine(input: BufferedInputStream): String? {
    val out = ByteArrayOutputStream(128)
    while (out.size() < 8192) {
      val b = input.read()
      if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
      if (b == '\n'.code) break
      if (b != '\r'.code) out.write(b)
    }
    return out.toString("US-ASCII")
  }

  private fun parseError(res: RawRes): WaiterRemoteResult.Failure {
    val o = runCatching { JSONObject(res.body) }.getOrNull()
    return WaiterRemoteResult.Failure(
      code = o?.optString("error", "HTTP_${res.code}").orEmpty().ifBlank { "HTTP_${res.code}" },
      message = o?.optString("message", "Request failed (${res.code}).").orEmpty().ifBlank { "Request failed (${res.code})." },
      httpCode = res.code,
    )
  }

  private fun decodeOrder(o: JSONObject): CustomerOrder {
    val itemsArr = o.optJSONArray("items") ?: JSONArray()
    val items = ArrayList<CustomerOrderItem>(itemsArr.length())
    val orderId = o.optString("orderId", "")
    val biz = o.optString("businessId", "")
    for (i in 0 until itemsArr.length()) {
      val io = itemsArr.optJSONObject(i) ?: continue
      items.add(
        CustomerOrderItem(
          itemId = io.optString("itemId", "$orderId-$i"),
          orderId = orderId,
          businessId = biz,
          productId = io.optString("productId", ""),
          productNameSnapshot = io.optString("productName", ""),
          categoryIdSnapshot = io.optString("categoryId", ""),
          unitLabelSnapshot = "item",
          isWeightBased = io.optBoolean("isWeightBased", false),
          quantity = io.optInt("quantity", 1),
          weightKg = io.optDouble("weightKg", 0.0),
          weightGrams = io.optLong("weightGrams", -1L).takeIf { it > 0L },
          unitPriceSnapshotMinor = io.optLong("unitPriceSnapshotMinor", 0L),
          lineTotalMinor = io.optLong("lineTotalMinor", 0L),
          cookingStyle = io.optString("cookingStyle", ""),
          specialNotes = io.optString("specialNotes", ""),
        ),
      )
    }
    return CustomerOrder(
      orderId = orderId,
      businessId = biz,
      tableId = o.optString("tableId", ""),
      tableNameSnapshot = o.optString("tableName", ""),
      qrVersion = o.optInt("qrVersion", 1),
      sessionId = "",
      customerId = "",
      customerName = o.optString("customerName", ""),
      customerPhone = o.optString("customerPhone", ""),
      idempotencyKey = "",
      status = QrOrderStatus.fromWireOrNull(o.optString("status", "")) ?: QrOrderStatus.PENDING,
      paymentStatus = QrPaymentStatus.fromWireOrNull(o.optString("paymentStatus", "")) ?: QrPaymentStatus.UNPAID,
      currencyCode = o.optString("currencyCode", "ETB"),
      subtotalMinor = o.optLong("subtotalMinor", 0L),
      taxAmountMinor = o.optLong("taxAmountMinor", 0L),
      taxMode = o.optString("taxMode", "NONE"),
      taxRateBasisPoints = o.optInt("taxRateBasisPoints", 0),
      taxLabel = o.optString("taxLabel", ""),
      totalMinor = o.optLong("totalMinor", 0L),
      notes = o.optString("notes", ""),
      assignedWaiterId = o.optString("assignedWaiterId", "").takeIf { it.isNotBlank() && it != "null" },
      paymentReportedByWaiter = o.optBoolean("paymentReportedByWaiter", false),
      reportedPaymentMethod = o.optString("reportedPaymentMethod", "").takeIf { it.isNotBlank() && it != "null" },
      reportedAmountMinor = o.optLong("reportedAmountMinor", 0L).takeIf { it > 0L },
      reportedPaymentNote = o.optString("reportedPaymentNote", "").takeIf { it.isNotBlank() && it != "null" },
      reportedByStaffId = null,
      reportedByStaffName = o.optString("reportedByStaffName", "").takeIf { it.isNotBlank() && it != "null" },
      reportedAtEpochMs = null,
      linkedSaleId = o.optString("linkedSaleId", "").takeIf { it.isNotBlank() && it != "null" },
      linkedLocalReference = o.optString("linkedLocalReference", "").takeIf { it.isNotBlank() && it != "null" },
      inventoryDeducted = false,
      lastUpdatedByStaffName = o.optString("lastUpdatedByStaffName", "").takeIf { it.isNotBlank() && it != "null" },
      lastUpdatedByDeviceId = o.optString("lastUpdatedByDeviceId", "").takeIf { it.isNotBlank() && it != "null" },
      createdAtEpochMs = o.optLong("createdAtEpochMs", 0L),
      updatedAtEpochMs = o.optLong("updatedAtEpochMs", 0L),
      items = items,
    )
  }

  private companion object {
    const val MAX_RESPONSE_BYTES = 1024 * 1024
  }
}
