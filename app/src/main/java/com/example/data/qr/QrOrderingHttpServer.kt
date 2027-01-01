package com.example.data.qr

import com.example.data.catalog.ProductImageStorage
import com.example.domain.qr.CustomerOrder
import com.example.domain.qr.OrderSubmissionItemInput
import com.example.domain.qr.PublicMenuItemDto
import com.example.domain.qr.QrApiErrorCodes
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrOrderSubmitRequest
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.QrSessionHandshakeRequest
import com.example.domain.qr.StaffRole
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.math.BigDecimal
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight, hardened raw-ServerSocket HTTP/1.1 server implementing
 * `KJ_SMART_BUSINESS_3Y_CASHIER_WAITER_CONTRACT.md` (v1) directly on the Cashier device.
 *
 * Allows customer phones (camera -> browser, NO app install) and Waiter phones (same APK)
 * to operate 100% offline without the Owner phone being present or connected.
 *
 * Runs alongside the existing Owner LAN v2 sync port (8089) without altering or conflicting with it.
 */
class QrOrderingHttpServer(
  private val repository: QrOrderingRepository,
  private val businessIdProvider: () -> String,
  private val businessNameProvider: () -> Pair<String, String> = { "Kurt & Jambo" to "ኩርት እና ጃምቦ" },
  private val productImageStorage: ProductImageStorage? = null,
  private val bindAddress: InetAddress? = null,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val requireEncryptedRemoteStaffLan: Boolean = true,
  private val onStaffAuthEvent: ((businessId: String, action: String, outcome: String, actorId: String, details: String) -> Unit)? = null,
) {
  private val running = AtomicBoolean(false)
  private var serverSocket: ServerSocket? = null
  private var acceptThread: Thread? = null
  private var workerPool: ExecutorService? = null
  private val rateLimitMap = ConcurrentHashMap<String, IpWindow>()
  private val replayGuard = StaffReplayGuard()

  @Volatile
  var boundPort: Int = -1
    private set

  val isRunning: Boolean
    get() = running.get() && serverSocket?.isClosed == false

  fun start(port: Int = QrOrderingContract.QR_ORDERING_DEFAULT_PORT): Result<Int> = synchronized(this) {
    if (isRunning) return Result.success(boundPort)
    return runCatching {
      val sock = ServerSocket()
      sock.reuseAddress = true
      val addr = bindAddress ?: InetAddress.getByName("0.0.0.0")
      sock.bind(InetSocketAddress(addr, port), 50)
      serverSocket = sock
      boundPort = sock.localPort
      running.set(true)
      val pool = Executors.newFixedThreadPool(MAX_WORKER_THREADS) { r ->
        Thread(r, "kj-qr-http-worker").apply { isDaemon = true }
      }
      workerPool = pool
      val thread = Thread({ acceptLoop(sock, pool) }, "kj-qr-http-accept").apply {
        isDaemon = true
        start()
      }
      acceptThread = thread
      boundPort
    }.onFailure {
      stop()
    }
  }

  fun stop() = synchronized(this) {
    running.set(false)
    runCatching { serverSocket?.close() }
    serverSocket = null
    acceptThread?.interrupt()
    acceptThread = null
    workerPool?.shutdownNow()
    workerPool = null
    boundPort = -1
    rateLimitMap.clear()
  }

  private fun acceptLoop(sock: ServerSocket, pool: ExecutorService) {
    while (running.get() && !sock.isClosed) {
      val client = try {
        sock.accept()
      } catch (_: Exception) {
        if (!running.get()) break
        continue
      }
      try {
        pool.execute { handleClient(client) }
      } catch (_: Exception) {
        runCatching { client.close() }
      }
    }
  }

  private fun handleClient(socket: Socket) {
    try {
      socket.soTimeout = SOCKET_READ_TIMEOUT_MS
      val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
      if (isRateLimited(remoteIp)) {
        writeError(socket, 429, QrApiErrorCodes.RATE_LIMITED, "Too many requests. Please slow down.")
        return
      }
      val request = readHttpRequest(BufferedInputStream(socket.getInputStream()))
        ?: run {
          writeError(socket, 400, QrApiErrorCodes.INVALID_REQUEST, "Malformed HTTP request.")
          return
        }
      val isLoopback = socket.inetAddress?.isLoopbackAddress == true
      route(socket, request, isLoopback)
    } catch (_: Exception) {
      runCatching {
        writeError(socket, 500, QrApiErrorCodes.INTERNAL_ERROR, "Internal server error.")
      }
    } finally {
      runCatching { socket.close() }
    }
  }

  private fun interface StaffResponseSink {
    fun send(statusCode: Int, jsonBody: String)
  }

  private fun route(socket: Socket, req: ParsedHttpRequest, isLoopback: Boolean = true) {
    val activeBiz = businessIdProvider().trim()
    val path = req.path
    val method = req.method

    // 0. Encrypted, replay-protected Staff/Waiter LAN envelope endpoint
    if (method == "POST" && path == StaffLanSecurity.SECURE_ENDPOINT) {
      val staffToken = repository.getStaffTokenForBusiness(activeBiz).orEmpty()
      if (staffToken.isBlank()) {
        writeError(socket, 401, QrApiErrorCodes.UNAUTHORIZED, "Staff LAN token is not configured.")
        return
      }
      val opened = StaffLanSecurity.openRequest(
        staffToken = staffToken,
        businessId = activeBiz,
        envelopeJson = req.body,
        replayGuard = replayGuard,
        nowMs = clockMs(),
      )
      if (opened.isFailure) {
        onStaffAuthEvent?.invoke(
          activeBiz,
          "STAFF_ENVELOPE_REJECTED",
          "DENIED",
          "REMOTE_LAN",
          opened.exceptionOrNull()?.message?.take(120) ?: "Invalid encrypted staff envelope",
        )
        writeError(socket, 401, QrApiErrorCodes.UNAUTHORIZED, opened.exceptionOrNull()?.message ?: "Invalid encrypted staff envelope.")
        return
      }
      val dec = opened.getOrThrow()
      val innerMethod = dec.payload.optString("method", "").uppercase(Locale.ROOT)
      val rawInnerPath = dec.payload.optString("path", "")
      val qIdx = rawInnerPath.indexOf('?')
      val innerPath = if (qIdx >= 0) rawInnerPath.substring(0, qIdx) else rawInnerPath
      val innerQuery = if (qIdx >= 0) QrCryptoHelper.parseQueryParams(rawInnerPath.substring(qIdx + 1)) else emptyMap()
      val innerHeaders = HashMap<String, String>()
      dec.payload.optJSONObject("headers")?.let { hObj ->
        val keys = hObj.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          innerHeaders[k.lowercase(Locale.ROOT)] = hObj.optString(k, "")
        }
      }
      val innerBody = dec.payload.optString("body", "")
      val innerReq = ParsedHttpRequest(innerMethod, innerPath, innerQuery, innerHeaders, innerBody)
      var capturedStatus = 500
      var capturedBody = JSONObject()
        .put("error", QrApiErrorCodes.INTERNAL_ERROR)
        .put("message", "Unhandled staff route.")
        .toString()
      val sink = StaffResponseSink { code, json ->
        capturedStatus = code
        capturedBody = json
      }
      val handled = routeStaffRequest(activeBiz, innerReq, sink)
      if (!handled) {
        capturedStatus = 404
        capturedBody = JSONObject()
          .put("error", QrApiErrorCodes.INVALID_REQUEST)
          .put("message", "Staff endpoint not found.")
          .put("contractVersion", QrOrderingContract.QR_CONTRACT_VERSION)
          .toString()
      }
      val sealedResponse = StaffLanSecurity.sealResponse(
        staffToken = staffToken,
        businessId = activeBiz,
        requestNonce = dec.nonce,
        statusCode = capturedStatus,
        contentType = "application/json; charset=utf-8",
        bodyUtf8 = capturedBody,
        timestampMs = clockMs(),
      )
      writeJson(socket, 200, sealedResponse)
      return
    }

    // 1. Public LAN Discovery Beacon
    if (method == "GET" && path == "/api/qr/v1/beacon") {
      val names = businessNameProvider()
      val beacon = runBlocking {
        repository.buildBeacon(activeBiz, boundPort.coerceAtLeast(QrOrderingContract.QR_ORDERING_DEFAULT_PORT), names.first)
      }
      val json = JSONObject().apply {
        put("contractVersion", beacon.contractVersion)
        put("service", beacon.service)
        put("businessId", beacon.businessId)
        put("businessNameEnglish", beacon.businessNameEnglish)
        put("businessNameAmharic", beacon.businessNameAmharic)
        put("port", beacon.port)
        put("serverTimeEpochMs", beacon.serverTimeEpochMs)
        put("nsdServiceType", beacon.nsdServiceType)
        put("hostRole", beacon.hostRole)
      }
      writeJson(socket, 200, json.toString())
      return
    }

    // 2. Customer Browser Menu Page (HTML)
    if (method == "GET" && path == "/menu") {
      val ver = req.query["v"]?.trim().orEmpty()
      if (ver.isNotEmpty() && ver != QrOrderingContract.QR_CONTRACT_VERSION.toString()) {
        writeError(socket, 403, QrApiErrorCodes.INVALID_TABLE_QR, "Unsupported table QR contract version.")
        return
      }
      val biz = req.query["biz"].orEmpty()
      val tid = req.query["tid"].orEmpty()
      val qv = req.query["qv"]?.toIntOrNull() ?: 0
      val sig = req.query["sig"].orEmpty()
      if (biz != activeBiz) {
        writeError(socket, 403, QrApiErrorCodes.INVALID_TABLE_QR, "QR code does not match this restaurant.")
        return
      }
      val verified = runBlocking { repository.verifyTableQr(biz, tid, qv, sig) }
      when (verified) {
        is QrRepoResult.Error -> writeError(socket, verified.httpStatus, verified.code, verified.message)
        is QrRepoResult.Success -> {
          val names = businessNameProvider()
          val cms = repository.loadCachedCmsSnapshot(biz)
          val bizNameEn = cms?.businessNameEnglish?.takeIf { it.isNotBlank() } ?: names.first
          val bizNameAm = cms?.businessNameAmharic?.takeIf { it.isNotBlank() } ?: names.second
          val defaultLang = cms?.defaultLanguage ?: com.example.domain.qr.QrMenuCmsSnapshot.DEFAULT_LANGUAGE_AMHARIC
          val currencySymbol = cms?.currencySymbol?.takeIf { it.isNotBlank() } ?: "ብር"
          val html = QrMenuWebPageBuilder.buildHtml(
            businessName = bizNameEn,
            tableName = verified.value.displayName,
            businessNameAmharic = bizNameAm,
            defaultLanguage = defaultLang,
            currencySymbol = currencySymbol,
          )
          writeBytes(socket, 200, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
      }
      return
    }

    // 3. Public Digital Menu JSON
    if (method == "GET" && path == "/api/qr/v1/menu") {
      val ver = req.query["v"]?.trim().orEmpty()
      if (ver.isNotEmpty() && ver != QrOrderingContract.QR_CONTRACT_VERSION.toString()) {
        writeError(socket, 403, QrApiErrorCodes.INVALID_TABLE_QR, "Unsupported table QR contract version.")
        return
      }
      val biz = req.query["biz"].orEmpty()
      val tid = req.query["tid"].orEmpty()
      val qv = req.query["qv"]?.toIntOrNull() ?: 0
      val sig = req.query["sig"].orEmpty()
      if (biz != activeBiz) {
        writeError(socket, 403, QrApiErrorCodes.INVALID_TABLE_QR, "QR code does not match this restaurant.")
        return
      }
      val names = businessNameProvider()
      val menuRes = runBlocking {
        repository.getPublicMenuBundle(
          businessId = biz,
          tableId = tid,
          qrVersion = qv,
          sig = sig,
          fallbackBusinessNameEnglish = names.first,
          fallbackBusinessNameAmharic = names.second,
        )
      }
      when (menuRes) {
        is QrRepoResult.Error -> writeError(socket, menuRes.httpStatus, menuRes.code, menuRes.message)
        is QrRepoResult.Success -> {
          val bundle = menuRes.value
          val arr = JSONArray()
          bundle.items.forEach { arr.put(encodeMenuItem(it)) }
          val catArr = JSONArray()
          bundle.categories.forEach { c ->
            catArr.put(
              JSONObject().apply {
                put("categoryId", c.categoryId)
                put("nameEnglish", c.nameEnglish)
                put("nameAmharic", c.nameAmharic)
                put("emojiIcon", c.emojiIcon)
                put("displayOrder", c.displayOrder)
              },
            )
          }
          val bannerArr = JSONArray()
          bundle.banners.forEach { b ->
            bannerArr.put(
              JSONObject().apply {
                put("bannerId", b.bannerId)
                put("titleAmharic", b.titleAmharic)
                put("titleEnglish", b.titleEnglish)
                put("subtitleAmharic", b.subtitleAmharic)
                put("subtitleEnglish", b.subtitleEnglish)
                put("ctaLabelAmharic", b.ctaLabelAmharic)
                put("ctaLabelEnglish", b.ctaLabelEnglish)
                put("imageUrl", b.imageUrl ?: JSONObject.NULL)
                put("targetCategoryId", b.targetCategoryId ?: JSONObject.NULL)
                put("targetProductId", b.targetProductId ?: JSONObject.NULL)
                put("displayOrder", b.displayOrder)
              },
            )
          }
          val payload = JSONObject().apply {
            put("contractVersion", QrOrderingContract.QR_CONTRACT_VERSION)
            put("businessId", biz)
            put("businessNameEnglish", bundle.businessNameEnglish)
            put("businessNameAmharic", bundle.businessNameAmharic)
            put("currencyCode", bundle.currencyCode)
            put("currencySymbol", bundle.currencySymbol)
            put("defaultLanguage", bundle.defaultLanguage)
            put("cmsUpdatedAtEpochMs", bundle.cmsUpdatedAtEpochMs)
            put("catalogVersion", bundle.catalogVersion)
            put("imagesVersion", bundle.imagesVersion)
            put("tableId", bundle.table.tableId)
            put("tableName", bundle.table.displayName)
            put("qrVersion", bundle.table.qrVersion)
            put("categories", catArr)
            put("banners", bannerArr)
            put("items", arr)
            bundle.config?.let { cfg ->
              put(
                "config",
                JSONObject().apply {
                  put("restaurantNameEnglish", cfg.restaurantNameEnglish)
                  put("restaurantNameAmharic", cfg.restaurantNameAmharic)
                  put("restaurantSubtitleEnglish", cfg.restaurantSubtitleEnglish)
                  put("restaurantSubtitleAmharic", cfg.restaurantSubtitleAmharic)
                  put("welcomeHeadlineAmharic", cfg.welcomeHeadlineAmharic)
                  put("welcomeHeadlineEnglish", cfg.welcomeHeadlineEnglish)
                  put("welcomeDescriptionAmharic", cfg.welcomeDescriptionAmharic)
                  put("welcomeDescriptionEnglish", cfg.welcomeDescriptionEnglish)
                  put("contactPhone", cfg.contactPhone)
                  put("contactAddress", cfg.contactAddress)
                  put("contactHours", cfg.contactHours)
                  put("contactEmail", cfg.contactEmail)
                  put("contactSocial", cfg.contactSocial)
                  put("logoImageUrl", cfg.logoImageUrl ?: JSONObject.NULL)
                  put("coverImageUrl", cfg.coverImageUrl ?: JSONObject.NULL)
                  put("defaultLanguage", cfg.defaultLanguage)
                  put("secondaryLanguage", cfg.secondaryLanguage)
                  put("showBanners", cfg.showBanners)
                  put("showPrices", cfg.showPrices)
                  put("showIngredients", cfg.showIngredients)
                  put("showAllergens", cfg.showAllergens)
                  put("showPrepTime", cfg.showPrepTime)
                  put("showCalories", cfg.showCalories)
                  put("showFeaturedSection", cfg.showFeaturedSection)
                  put("orderingInstructionsAmharic", cfg.orderingInstructionsAmharic)
                  put("orderingInstructionsEnglish", cfg.orderingInstructionsEnglish)
                  put("currencySymbol", cfg.currencySymbol)
                },
              )
            }
          }
          writeJson(socket, 200, payload.toString())
        }
      }
      return
    }

    // 4. Customer Product Image (Strictly confined to ProductImageStorage + businessId check)
    if (method == "GET" && path.startsWith("/api/qr/v1/menu/image/")) {
      val rawProdId = path.removePrefix("/api/qr/v1/menu/image/")
      val productId = runCatching { URLDecoder.decode(rawProdId, "UTF-8") }.getOrDefault(rawProdId).trim()
      val biz = req.query["biz"].orEmpty().trim()
      if (!com.example.domain.qr.CmsAssetKeys.isSafeIdentifier(productId) || biz.isEmpty()) {
        writeError(socket, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid image request.")
        return
      }
      if (biz != activeBiz) {
        writeError(socket, 403, QrApiErrorCodes.BUSINESS_MISMATCH, "Business mismatch.")
        return
      }
      val storage = productImageStorage
      val localPath = runBlocking { repository.findProductImagePath(biz, productId) }
      val targetFile = if (storage != null && !localPath.isNullOrBlank()) {
        storage.resolveExistingConfinedFile(localPath)
      } else {
        null
      }
      serveConfinedImageFile(socket, req, targetFile)
      return
    }

    // 4b. Customer CMS Brand Asset (logo / cover / banner — strictly separate from food photos)
    if (method == "GET" && path.startsWith("/api/qr/v1/menu/asset/")) {
      val rawKey = path.removePrefix("/api/qr/v1/menu/asset/")
      val assetKey = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey).trim()
      val biz = req.query["biz"].orEmpty().trim()
      if (assetKey.isEmpty() || biz.isEmpty() ||
        !com.example.domain.qr.CmsAssetKeys.isValidBusinessId(biz) ||
        !com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(biz, assetKey)
      ) {
        writeError(socket, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid CMS asset request.")
        return
      }
      if (biz != activeBiz) {
        writeError(socket, 403, QrApiErrorCodes.BUSINESS_MISMATCH, "Business mismatch.")
        return
      }
      val storage = productImageStorage
      val localPath = runBlocking { repository.findCmsAssetPath(biz, assetKey) }
      val targetFile = if (storage != null && !localPath.isNullOrBlank()) {
        storage.resolveExistingConfinedFile(localPath)
      } else {
        null
      }
      serveConfinedImageFile(socket, req, targetFile)
      return
    }

    // 5. Returning-Customer Session Handshake
    if (method == "POST" && path == "/api/qr/v1/session") {
      val json = parseJsonBody(req.body) ?: run {
        writeError(socket, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid JSON payload.")
        return
      }
      val biz = json.optString("businessId", "").trim()
      if (biz != activeBiz) {
        writeError(socket, 403, QrApiErrorCodes.INVALID_TABLE_QR, "QR code does not match this restaurant.")
        return
      }
      val res = runBlocking {
        repository.handshakeCustomerSession(
          QrSessionHandshakeRequest(
            businessId = biz,
            tableId = json.optString("tableId", "").trim(),
            qrVersion = json.optInt("qrVersion", 0),
            sig = json.optString("sig", "").trim(),
            existingSessionToken = json.optString("existingSessionToken", "").takeIf { it.isNotBlank() && it != "null" },
            customerName = json.optString("customerName", ""),
            customerPhone = json.optString("customerPhone", ""),
          ),
        )
      }
      when (res) {
        is QrRepoResult.Error -> writeError(socket, res.httpStatus, res.code, res.message)
        is QrRepoResult.Success -> {
          val s = res.value
          writeJson(
            socket,
            200,
            JSONObject().apply {
              put("contractVersion", QrOrderingContract.QR_CONTRACT_VERSION)
              put("sessionId", s.sessionId)
              put("sessionToken", s.sessionToken)
              put("isReturningCustomer", s.isReturningCustomer)
              put("customerId", s.customerId)
              put("customerName", s.customerName)
              put("customerPhone", s.customerPhone)
              put("previousOrderCount", s.previousOrderCount)
              put("expiresAtMs", s.expiresAtMs)
            }.toString(),
          )
        }
      }
      return
    }

    // 6. Submit Customer Order (Idempotent; strictly ignores client prices/totals/paymentStatus)
    if (method == "POST" && path == "/api/qr/v1/orders") {
      val json = parseJsonBody(req.body) ?: run {
        writeError(socket, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid JSON payload.")
        return
      }
      val biz = json.optString("businessId", "").trim()
      if (biz != activeBiz) {
        writeError(socket, 403, QrApiErrorCodes.INVALID_TABLE_QR, "QR code does not match this restaurant.")
        return
      }
      val itemsArr = json.optJSONArray("items") ?: JSONArray()
      val items = ArrayList<OrderSubmissionItemInput>(itemsArr.length())
      for (i in 0 until itemsArr.length()) {
        val obj = itemsArr.optJSONObject(i) ?: continue
        items.add(
          OrderSubmissionItemInput(
            productId = obj.optString("productId", "").trim(),
            quantity = obj.optInt("quantity", 0),
            weightKg = obj.optDouble("weightKg", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            cookingStyle = obj.optString("cookingStyle", ""),
            specialNotes = obj.optString("specialNotes", ""),
          ),
        )
      }
      val res = runBlocking {
        repository.submitCustomerOrder(
          QrOrderSubmitRequest(
            businessId = biz,
            tableId = json.optString("tableId", "").trim(),
            qrVersion = json.optInt("qrVersion", 0),
            sig = json.optString("sig", "").trim(),
            sessionToken = json.optString("sessionToken", "").trim(),
            idempotencyKey = json.optString("idempotencyKey", "").trim(),
            customerName = json.optString("customerName", ""),
            customerPhone = json.optString("customerPhone", ""),
            notes = json.optString("notes", ""),
            items = items,
          ),
        )
      }
      when (res) {
        is QrRepoResult.Error -> writeError(socket, res.httpStatus, res.code, res.message)
        is QrRepoResult.Success -> writeJson(socket, res.httpStatus, encodeOrder(res.value).toString())
      }
      return
    }

    // 7. Customer Order Status (Session-Scoped; prefer header over URL query param)
    if (method == "GET" && path == "/api/qr/v1/orders/status") {
      val biz = req.query["biz"].orEmpty().trim()
      val orderId = req.query["orderId"].orEmpty().trim()
      val sessionToken = req.header("x-kj-customer-session")?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: req.query["sessionToken"].orEmpty().trim()
      if (biz != activeBiz) {
        writeError(socket, 403, QrApiErrorCodes.BUSINESS_MISMATCH, "Business mismatch.")
        return
      }
      val res = runBlocking { repository.getCustomerOrderStatus(biz, orderId, sessionToken) }
      when (res) {
        is QrRepoResult.Error -> writeError(socket, res.httpStatus, res.code, res.message)
        is QrRepoResult.Success -> writeJson(socket, 200, encodeOrder(res.value).toString())
      }
      return
    }

    // Staff LAN endpoints (/api/qr/v1/staff/*): block plaintext remote Wi-Fi traffic
    if (path.startsWith("/api/qr/v1/staff/")) {
      if (requireEncryptedRemoteStaffLan && !isLoopback) {
        writeError(
          socket,
          426,
          QrApiErrorCodes.FORBIDDEN,
          "Encrypted staff LAN envelope (/api/qr/v1/staff/secure) is required for remote devices.",
        )
        return
      }
      val sink = StaffResponseSink { code, json -> writeJson(socket, code, json) }
      if (routeStaffRequest(activeBiz, req, sink)) {
        return
      }
    }

    // Explicit fail-closed block if any client attempts direct settlement via QR HTTP server
    if (path.contains("/settle") || path.contains("/mark-paid") || path.contains("/payment/approve")) {
      writeError(
        socket,
        403,
        QrApiErrorCodes.FORBIDDEN,
        "Direct payment settlement over QR HTTP is prohibited. Payments must be approved inside the Cashier POS workflow.",
      )
      return
    }

    writeError(socket, 404, QrApiErrorCodes.INVALID_REQUEST, "Endpoint not found.")
  }

  private fun writeSinkError(sink: StaffResponseSink, code: Int, errorCode: String, message: String) {
    val json = JSONObject().apply {
      put("error", errorCode)
      put("message", message)
      put("contractVersion", QrOrderingContract.QR_CONTRACT_VERSION)
    }.toString()
    sink.send(code, json)
  }

  private fun routeStaffRequest(
    activeBiz: String,
    req: ParsedHttpRequest,
    sink: StaffResponseSink,
  ): Boolean {
    val method = req.method
    val path = req.path

    // Explicit fail-closed block if any client attempts direct settlement via QR HTTP server
    if (path.contains("/settle") || path.contains("/mark-paid") || path.contains("/payment/approve")) {
      writeSinkError(
        sink,
        403,
        QrApiErrorCodes.FORBIDDEN,
        "Direct payment settlement over QR HTTP is prohibited. Payments must be approved inside the Cashier POS workflow.",
      )
      return true
    }

    // 8. Remote Waiter / Staff PIN Login (same APK connecting over LAN/hotspot)
    if (method == "POST" && path == "/api/qr/v1/staff/auth/login") {
      val staffHeader = req.header(QrOrderingContract.STAFF_TOKEN_HEADER)
      if (!repository.verifyStaffToken(activeBiz, staffHeader)) {
        onStaffAuthEvent?.invoke(activeBiz, "STAFF_LOGIN", "DENIED", "REMOTE_LAN", "Invalid staff LAN token")
        writeSinkError(sink, 401, QrApiErrorCodes.UNAUTHORIZED, "Missing or invalid X-KJ-Staff-Token.")
        return true
      }
      val json = parseJsonBody(req.body) ?: run {
        writeSinkError(sink, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid JSON payload.")
        return true
      }
      val staffId = json.optString("staffId", "").trim()
      val pin = json.optString("pin", "").toCharArray()
      val deviceId = json.optString("deviceId", "WAITER-DEVICE").trim()
      val res = runBlocking { repository.authenticateLocalStaff(activeBiz, staffId, pin, deviceId) }
      when (res) {
        is QrRepoResult.Error -> {
          onStaffAuthEvent?.invoke(activeBiz, "STAFF_LOGIN", "DENIED", staffId.ifBlank { "UNKNOWN" }, "Login rejected (${res.code})")
          writeSinkError(sink, res.httpStatus, res.code, res.message)
        }
        is QrRepoResult.Success -> {
          val (sess, rawToken) = res.value
          onStaffAuthEvent?.invoke(activeBiz, "STAFF_LOGIN", "ALLOWED", sess.cashierId, "Role=${sess.role} device=$deviceId")
          sink.send(
            200,
            JSONObject().apply {
              put("contractVersion", QrOrderingContract.QR_CONTRACT_VERSION)
              put("sessionId", sess.sessionId)
              put("staffSessionToken", rawToken)
              put("staffId", sess.cashierId)
              put("displayName", sess.displayName)
              put("role", sess.role)
              put("businessId", sess.businessId)
              put("expiresAtMs", sess.expiresAtEpochMs ?: 0L)
            }.toString(),
          )
        }
      }
      return true
    }

    // 9. Staff — List Order Queue (requires BOTH X-KJ-Staff-Token AND individual X-KJ-Staff-Session)
    if (method == "GET" && path == "/api/qr/v1/staff/orders") {
      val auth = authorizeStaffRequest(activeBiz, req) ?: run {
        writeSinkError(sink, 401, QrApiErrorCodes.UNAUTHORIZED, "Missing or invalid staff session credentials.")
        return true
      }
      val statusFilter = req.query["status"].orEmpty()
        .split(',')
        .mapNotNull { QrOrderStatus.fromWireOrNull(it) }
        .toSet()
      val waiterFilter = if (auth.role == StaffRole.WAITER) auth.staffId else null
      val orders = runBlocking {
        repository.listOrdersForStaff(activeBiz, statusFilter, waiterFilter)
      }
      val arr = JSONArray()
      orders.forEach { arr.put(encodeOrder(it)) }
      sink.send(200, arr.toString())
      return true
    }

    // 9b. Staff — List Synchronized Dining Table Identities (never exposes qrTokenSecret)
    if (method == "GET" && path == "/api/qr/v1/staff/tables") {
      authorizeStaffRequest(activeBiz, req) ?: run {
        writeSinkError(sink, 401, QrApiErrorCodes.UNAUTHORIZED, "Missing or invalid staff session credentials.")
        return true
      }
      val tables = runBlocking { repository.listTablesForStaff(activeBiz) }
      val arr = JSONArray()
      tables.forEach { t ->
        arr.put(
          JSONObject().apply {
            put("tableId", t.tableId)
            put("businessId", t.businessId)
            put("displayName", t.displayName)
            put("zoneLabel", t.zoneLabel)
            put("qrVersion", t.qrVersion)
            put("isActive", t.isActive)
            put("assignedWaiterId", t.assignedWaiterId ?: JSONObject.NULL)
            put("updatedAtEpochMs", t.updatedAtEpochMs)
          },
        )
      }
      sink.send(200, arr.toString())
      return true
    }

    // 10. Staff — Advance Order Status (enforces state machine + RBAC)
    if (method == "POST" && path == "/api/qr/v1/staff/orders/status") {
      val auth = authorizeStaffRequest(activeBiz, req) ?: run {
        writeSinkError(sink, 401, QrApiErrorCodes.UNAUTHORIZED, "Missing or invalid staff session credentials.")
        return true
      }
      val json = parseJsonBody(req.body) ?: run {
        writeSinkError(sink, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid JSON payload.")
        return true
      }
      val orderId = json.optString("orderId", "").trim()
      val newStatus = QrOrderStatus.fromWireOrNull(json.optString("newStatus", ""))
        ?: run {
          writeSinkError(sink, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid newStatus value.")
          return true
        }
      val staffName = json.optString("staffName", auth.displayName).ifBlank { auth.displayName }
      val deviceId = json.optString("deviceId", auth.deviceId).ifBlank { auth.deviceId }
      val note = json.optString("note", "")
      val res = runBlocking {
        repository.advanceOrderStatus(
          businessId = activeBiz,
          orderId = orderId,
          newStatus = newStatus,
          actorRole = auth.role,
          actorStaffId = auth.staffId,
          actorName = staffName,
          deviceId = deviceId,
          note = note,
        )
      }
      when (res) {
        is QrRepoResult.Error -> writeSinkError(sink, res.httpStatus, res.code, res.message)
        is QrRepoResult.Success -> sink.send(200, encodeOrder(res.value).toString())
      }
      return true
    }

    // 11. Waiter — Report Collected Payment to Cashier (NEVER marks order PAID!)
    if (method == "POST" && path == "/api/qr/v1/staff/orders/report-payment") {
      val auth = authorizeStaffRequest(activeBiz, req) ?: run {
        writeSinkError(sink, 401, QrApiErrorCodes.UNAUTHORIZED, "Missing or invalid staff session credentials.")
        return true
      }
      val json = parseJsonBody(req.body) ?: run {
        writeSinkError(sink, 400, QrApiErrorCodes.INVALID_REQUEST, "Invalid JSON payload.")
        return true
      }
      val orderId = json.optString("orderId", "").trim()
      val methodLabel = json.optString("paymentMethod", "CASH")
      val amountMinor = json.optLong("amountMinor", 0L)
      val note = json.optString("note", "")
      val res = runBlocking {
        repository.reportCollectedPayment(
          businessId = activeBiz,
          orderId = orderId,
          methodLabel = methodLabel,
          amountMinor = amountMinor,
          note = note,
          staffId = auth.staffId,
          staffName = auth.displayName,
          actorRole = auth.role,
        )
      }
      when (res) {
        is QrRepoResult.Error -> writeSinkError(sink, res.httpStatus, res.code, res.message)
        is QrRepoResult.Success -> sink.send(200, encodeOrder(res.value).toString())
      }
      return true
    }

    return false
  }

  private data class RequestAuth(
    val staffId: String,
    val displayName: String,
    val role: StaffRole,
    val deviceId: String,
  )

  /**
   * Fail-closed staff authentication: BOTH the per-business `X-KJ-Staff-Token` AND a valid,
   * unexpired individual `X-KJ-Staff-Session` are mandatory. Shared tokens can NEVER elevate
   * a caller to `StaffRole.CASHIER`.
   */
  private fun authorizeStaffRequest(activeBiz: String, req: ParsedHttpRequest): RequestAuth? {
    val staffToken = req.header(QrOrderingContract.STAFF_TOKEN_HEADER)
    val sessionToken = req.header(QrOrderingContract.STAFF_SESSION_HEADER)
    if (!repository.verifyStaffToken(activeBiz, staffToken)) {
      onStaffAuthEvent?.invoke(activeBiz, "STAFF_AUTH", "DENIED", "REMOTE_LAN", "Invalid staff LAN token")
      return null
    }
    if (sessionToken.isNullOrBlank()) {
      onStaffAuthEvent?.invoke(activeBiz, "STAFF_AUTH", "DENIED", "REMOTE_LAN", "Missing staff session header")
      return null
    }
    val resolved = runBlocking { repository.resolveStaffSessionToken(activeBiz, sessionToken) }
      ?: run {
        onStaffAuthEvent?.invoke(activeBiz, "STAFF_AUTH", "DENIED", "REMOTE_LAN", "Invalid or expired staff session")
        return null
      }
    return RequestAuth(
      staffId = resolved.staffId,
      displayName = resolved.displayName,
      role = resolved.role,
      deviceId = resolved.deviceId,
    )
  }

  private fun encodeMenuItem(m: PublicMenuItemDto): JSONObject = JSONObject().apply {
    put("productId", m.productId)
    put("nameEnglish", m.nameEnglish)
    put("nameAmharic", m.nameAmharic)
    put("categoryId", m.categoryId)
    put("categoryName", m.categoryName)
    put("sellingPriceEtb", m.sellingPriceEtb)
    put("currencyCode", m.currencyCode)
    put("unitLabelEnglish", m.unitLabelEnglish)
    put("unitLabelAmharic", m.unitLabelAmharic)
    put("isWeightBased", m.isWeightBased)
    put("inStock", m.inStock)
    put("status", m.status)
    put("descriptionEnglish", m.descriptionEnglish)
    put("descriptionAmharic", m.descriptionAmharic)
    put("ingredients", m.ingredients)
    put("allergens", m.allergens)
    put("caloriesKcal", m.caloriesKcal ?: JSONObject.NULL)
    put("proteinGrams", m.proteinGrams ?: JSONObject.NULL)
    put("carbsGrams", m.carbsGrams ?: JSONObject.NULL)
    put("fatGrams", m.fatGrams ?: JSONObject.NULL)
    put("nutritionNotes", m.nutritionNotes)
    put("prepTimeMinutes", m.prepTimeMinutes ?: JSONObject.NULL)
    put("servingSizeLabel", m.servingSizeLabel)
    put("isFeatured", m.isFeatured)
    put("displayOrder", m.displayOrder)
    put("imageUrl", m.imageUrl ?: JSONObject.NULL)
    put("emojiIcon", m.emojiIcon)
    put("badge", m.badge ?: JSONObject.NULL)
    put("rating", m.rating ?: JSONObject.NULL)
    put("categoryNameAmharic", m.categoryNameAmharic)
    put("isPopular", m.isPopular)
    put("prepNotes", m.prepNotes)
    put("currencyOverride", m.currencyOverride)
  }

  private fun serveConfinedImageFile(socket: Socket, req: ParsedHttpRequest, targetFile: File?) {
    if (targetFile == null || !targetFile.isFile) {
      writeError(socket, 404, QrApiErrorCodes.PRODUCT_NOT_FOUND, "Image not found.")
      return
    }
    val ext = targetFile.extension.lowercase(Locale.ROOT)
    val mime = when (ext) {
      "png" -> "image/png"
      "webp" -> "image/webp"
      else -> "image/jpeg"
    }
    val etag = "\"${targetFile.length()}-${targetFile.lastModified()}\""
    val ifNoneMatch = req.header("if-none-match")
    if (!ifNoneMatch.isNullOrBlank() && ifNoneMatch.trim() == etag) {
      writeNotModified(socket, etag, "private, max-age=3600")
      return
    }
    val fileLength = targetFile.length()
    if (fileLength <= 0L || fileLength > MAX_IMAGE_SERVE_BYTES) {
      writeError(socket, 404, QrApiErrorCodes.PRODUCT_NOT_FOUND, "Image unavailable.")
      return
    }
    val headers = "HTTP/1.1 200 OK\r\n" +
      "Content-Type: $mime\r\n" +
      "Content-Length: $fileLength\r\n" +
      "Connection: close\r\n" +
      "X-Content-Type-Options: nosniff\r\n" +
      "ETag: $etag\r\n" +
      "Cache-Control: private, max-age=3600\r\n\r\n"
    val out = socket.getOutputStream()
    out.write(headers.toByteArray(Charsets.US_ASCII))
    FileInputStream(targetFile).use { fis ->
      val buf = ByteArray(STREAM_BUFFER_BYTES)
      while (true) {
        val n = fis.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
      }
    }
    out.flush()
  }

  private fun encodeOrder(o: CustomerOrder): JSONObject = JSONObject().apply {
    put("contractVersion", QrOrderingContract.QR_CONTRACT_VERSION)
    put("orderId", o.orderId)
    put("businessId", o.businessId)
    put("tableId", o.tableId)
    put("tableName", o.tableNameSnapshot)
    put("qrVersion", o.qrVersion)
    put("customerName", o.customerName)
    put("customerPhone", o.customerPhone)
    put("status", o.status.name)
    put("paymentStatus", o.paymentStatus.name)
    put("currencyCode", o.currencyCode)
    put("subtotalMinor", o.subtotalMinor)
    put("taxAmountMinor", o.taxAmountMinor)
    put("taxMode", o.taxMode)
    put("taxRateBasisPoints", o.taxRateBasisPoints)
    put("taxLabel", o.taxLabel)
    put("totalMinor", o.totalMinor)
    put("totalEtb", BigDecimal.valueOf(o.totalMinor, 2))
    put("notes", o.notes)
    put("assignedWaiterId", o.assignedWaiterId ?: JSONObject.NULL)
    put("paymentReportedByWaiter", o.paymentReportedByWaiter)
    put("reportedPaymentMethod", o.reportedPaymentMethod ?: JSONObject.NULL)
    put("reportedAmountMinor", o.reportedAmountMinor ?: JSONObject.NULL)
    put("reportedPaymentNote", o.reportedPaymentNote ?: JSONObject.NULL)
    put("reportedByStaffName", o.reportedByStaffName ?: JSONObject.NULL)
    put("linkedSaleId", o.linkedSaleId ?: JSONObject.NULL)
    put("linkedLocalReference", o.linkedLocalReference ?: JSONObject.NULL)
    put("lastUpdatedByStaffName", o.lastUpdatedByStaffName ?: JSONObject.NULL)
    put("lastUpdatedByDeviceId", o.lastUpdatedByDeviceId ?: JSONObject.NULL)
    put("createdAtEpochMs", o.createdAtEpochMs)
    put("updatedAtEpochMs", o.updatedAtEpochMs)
    val itemsArr = JSONArray()
    o.items.forEach { item ->
      itemsArr.put(
        JSONObject().apply {
          put("itemId", item.itemId)
          put("productId", item.productId)
          put("productName", item.productNameSnapshot)
          put("categoryId", item.categoryIdSnapshot)
          put("isWeightBased", item.isWeightBased)
          put("quantity", item.quantity)
          put("weightKg", item.weightKg)
          put("weightGrams", item.weightGrams ?: JSONObject.NULL)
          put("unitPriceSnapshotMinor", item.unitPriceSnapshotMinor)
          put("lineTotalMinor", item.lineTotalMinor)
          put("cookingStyle", item.cookingStyle)
          put("specialNotes", item.specialNotes)
        },
      )
    }
    put("items", itemsArr)
  }

  private fun parseJsonBody(body: String): JSONObject? =
    if (body.isBlank()) null else runCatching { JSONObject(body) }.getOrNull()

  private fun writeJson(socket: Socket, code: Int, json: String) =
    writeBytes(socket, code, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))

  private fun writeError(socket: Socket, code: Int, errorCode: String, message: String) {
    val json = JSONObject().apply {
      put("error", errorCode)
      put("message", message)
      put("contractVersion", QrOrderingContract.QR_CONTRACT_VERSION)
    }.toString()
    writeJson(socket, code, json)
  }

  private fun writeNotModified(socket: Socket, etag: String, cacheControl: String) {
    val headers = "HTTP/1.1 304 Not Modified\r\n" +
      "Connection: close\r\n" +
      "ETag: $etag\r\n" +
      "Cache-Control: $cacheControl\r\n\r\n"
    val out = socket.getOutputStream()
    out.write(headers.toByteArray(Charsets.US_ASCII))
    out.flush()
  }

  private fun writeBytes(
    socket: Socket,
    statusCode: Int,
    contentType: String,
    body: ByteArray,
    cacheControl: String = "no-store",
    etag: String? = null,
  ) {
    val reason = when (statusCode) {
      200 -> "OK"
      201 -> "Created"
      400 -> "Bad Request"
      401 -> "Unauthorized"
      403 -> "Forbidden"
      404 -> "Not Found"
      409 -> "Conflict"
      426 -> "Upgrade Required"
      429 -> "Too Many Requests"
      else -> "Internal Server Error"
    }
    val etagHeader = if (!etag.isNullOrBlank()) "ETag: $etag\r\n" else ""
    val headers = "HTTP/1.1 $statusCode $reason\r\n" +
      "Content-Type: $contentType\r\n" +
      "Content-Length: ${body.size}\r\n" +
      "Connection: close\r\n" +
      "X-Content-Type-Options: nosniff\r\n" +
      etagHeader +
      "Cache-Control: $cacheControl\r\n\r\n"
    val out = socket.getOutputStream()
    out.write(headers.toByteArray(Charsets.US_ASCII))
    out.write(body)
    out.flush()
  }

  private fun isRateLimited(ip: String): Boolean {
    val now = clockMs()
    val window = rateLimitMap.compute(ip) { _, existing ->
      if (existing == null || now - existing.windowStartMs >= RATE_WINDOW_MS) {
        IpWindow(now, 1)
      } else {
        IpWindow(existing.windowStartMs, existing.count + 1)
      }
    } ?: return false
    if (rateLimitMap.size > 512) {
      rateLimitMap.entries.removeIf { now - it.value.windowStartMs > RATE_WINDOW_MS * 2 }
    }
    return window.count > MAX_REQUESTS_PER_WINDOW
  }

  private data class IpWindow(val windowStartMs: Long, val count: Int)

  private data class ParsedHttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: String,
  ) {
    fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
  }

  private fun readHttpRequest(input: BufferedInputStream): ParsedHttpRequest? {
    val requestLine = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: return null
    val parts = requestLine.trim().split(' ')
    if (parts.size < 2 || parts.size > 3) return null
    if (parts.size == 3 && parts[2] != "HTTP/1.1" && parts[2] != "HTTP/1.0") return null
    val method = parts[0].uppercase(Locale.ROOT)
    val rawTarget = parts[1]
    val qIdx = rawTarget.indexOf('?')
    val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
    val queryStr = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
    val query = QrCryptoHelper.parseQueryParams(queryStr)

    val headers = HashMap<String, String>()
    var headerBytes = 0
    var headerCount = 0
    var contentLengthSeen = false
    var contentLength = 0
    while (true) {
      val line = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: return null
      headerBytes += line.length
      if (headerBytes > MAX_TOTAL_HEADERS_BYTES) return null
      if (line.isEmpty()) break
      headerCount++
      if (headerCount > MAX_HEADERS) return null
      val colon = line.indexOf(':')
      if (colon > 0) {
        val k = line.substring(0, colon).trim().lowercase(Locale.ROOT)
        val v = line.substring(colon + 1).trim()
        if (k == "transfer-encoding") {
          // Reject chunked/transfer-encoded bodies fail-closed (request-smuggling guard).
          return null
        }
        if (k == "content-length") {
          // Reject duplicate or malformed Content-Length headers fail-closed (smuggling guard).
          if (contentLengthSeen) return null
          if (!STRICT_DIGITS_REGEX.matches(v)) return null
          val parsed = v.toIntOrNull() ?: return null
          if (parsed < 0 || parsed > MAX_BODY_BYTES) return null
          contentLength = parsed
          contentLengthSeen = true
        }
        headers[k] = v
      }
    }

    val body = if (contentLength > 0) {
      val buf = ByteArray(contentLength)
      var read = 0
      while (read < contentLength) {
        val n = input.read(buf, read, contentLength - read)
        if (n < 0) return null // Reject truncated body fail-closed
        read += n
      }
      String(buf, 0, read, Charsets.UTF_8)
    } else {
      ""
    }
    return ParsedHttpRequest(method, path, query, headers, body)
  }

  private fun readAsciiLine(input: BufferedInputStream, maxBytes: Int): String? {
    val out = ByteArrayOutputStream(128)
    while (true) {
      val b = input.read()
      if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
      if (b == '\n'.code) break
      if (b != '\r'.code) {
        if (out.size() >= maxBytes) return null // Reject oversized header/request line fail-closed
        out.write(b)
      }
    }
    return out.toString("US-ASCII")
  }

  private companion object {
    const val MAX_WORKER_THREADS = 8
    const val SOCKET_READ_TIMEOUT_MS = 5_000
    const val MAX_HEADERS = 64
    const val MAX_HEADER_LINE_BYTES = 8 * 1024
    const val MAX_TOTAL_HEADERS_BYTES = 16 * 1024
    const val MAX_BODY_BYTES = 256 * 1024
    const val MAX_IMAGE_SERVE_BYTES = 4 * 1024 * 1024
    const val STREAM_BUFFER_BYTES = 16 * 1024
    const val RATE_WINDOW_MS = 10_000L
    const val MAX_REQUESTS_PER_WINDOW = 60
    val STRICT_DIGITS_REGEX = Regex("^[0-9]+$")
  }
}
