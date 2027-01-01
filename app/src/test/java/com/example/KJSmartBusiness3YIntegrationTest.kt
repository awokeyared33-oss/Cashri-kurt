package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.InMemoryCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.payment.RoomSaleRepository
import com.example.data.qr.InMemoryQrTokenStorage
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.QrLocalNetworkHelper
import com.example.data.qr.QrOrderingHttpServer
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrRepoResult
import com.example.data.qr.WaiterHostConnectionConfig
import com.example.data.qr.WaiterRemoteClient
import com.example.data.qr.WaiterRemoteResult
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.qr.OrderSubmissionItemInput
import com.example.domain.qr.QrApiErrorCodes
import com.example.domain.qr.QrCryptoHelper
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrOrderSubmitRequest
import com.example.domain.qr.QrOrderingContract
import com.example.domain.qr.QrOrderingOperation
import com.example.domain.qr.QrPaymentStatus
import com.example.domain.qr.QrRoleAccessPolicy
import com.example.domain.qr.QrSessionHandshakeRequest
import com.example.domain.qr.StaffRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Comprehensive verification suite for KJ SMART BUSINESS 3Y Cashier + Waiter integration.
 * Covers all 14 required security, lifecycle, offline, pricing, idempotency, inventory,
 * network reconnection, dynamic IP/QR rotation, Owner LAN v2 compatibility, and migration scenarios.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJSmartBusiness3YIntegrationTest {

  private lateinit var context: Context
  private lateinit var coreDb: KurtJamboDatabase
  private lateinit var qrDb: KjQrOrderingDatabase
  private lateinit var tokenStorage: InMemoryQrTokenStorage
  private lateinit var cartRepo: InMemoryCartRepository
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var qrRepo: QrOrderingRepository
  private lateinit var server: QrOrderingHttpServer
  private lateinit var waiterClient: WaiterRemoteClient

  private val bizA = "biz_kurt_jambo_01"
  private val bizB = "biz_other_restaurant_99"
  private val nowMs = System.currentTimeMillis()

  private val cashierSession = CashierSession(
    sessionId = "sess_cashier_1",
    cashierId = "csh01",
    displayName = "Tigist Cashier",
    businessId = bizA,
    role = "CASHIER",
    source = SessionSource.LOCAL_STAFF_AUTHENTICATED,
    authenticatedAtEpochMs = nowMs,
    expiresAtEpochMs = nowMs + 8 * 60 * 60 * 1000L,
  )

  private val waiterSession = CashierSession(
    sessionId = "sess_waiter_1",
    cashierId = "wtr01",
    displayName = "Dawit Waiter",
    businessId = bizA,
    role = "WAITER",
    source = SessionSource.LOCAL_STAFF_AUTHENTICATED,
    authenticatedAtEpochMs = nowMs,
    expiresAtEpochMs = nowMs + 8 * 60 * 60 * 1000L,
  )

  @Before
  fun setUp() = runBlocking {
    context = ApplicationProvider.getApplicationContext()
    coreDb = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    qrDb = Room.inMemoryDatabaseBuilder(context, KjQrOrderingDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    tokenStorage = InMemoryQrTokenStorage()
    cartRepo = InMemoryCartRepository()
    saleRepo = RoomSaleRepository(
      saleDao = coreDb.saleDao(),
      cartRepository = cartRepo,
      isDebugBuild = false,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { nowMs },
    )
    qrRepo = QrOrderingRepository(
      qrDao = qrDb.qrOrderingDao(),
      catalogDao = coreDb.catalogDao(),
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      tokenStorage = tokenStorage,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { nowMs },
    )
    server = QrOrderingHttpServer(
      repository = qrRepo,
      businessIdProvider = { bizA },
      businessNameProvider = { "Kurt & Jambo" to "ኩርት እና ጃምቦ" },
    )
    waiterClient = WaiterRemoteClient(ioDispatcher = Dispatchers.Unconfined)

    // Seed authoritative catalog inside KurtJamboDatabase
    coreDb.catalogDao().upsertCategories(
      listOf(
        LocalProductCategoryEntity("cat_food", bizA, "Food", 1, true, nowMs),
        LocalProductCategoryEntity("cat_drink", bizA, "Drinks", 2, true, nowMs),
      ),
    )
    coreDb.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = "prod_tibs",
          businessId = bizA,
          categoryId = "cat_food",
          categoryName = "Food",
          name = "Beef Tibs",
          code = "TB01",
          barcode = null,
          description = "Sizzling spiced beef cubes",
          unitPriceMinor = 45_000L, // 450.00 ETB
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = true,
          stockQuantity = 10,
          isTaxable = true,
          updatedAtEpochMs = nowMs,
        ),
        LocalProductEntity(
          id = "prod_coffee",
          businessId = bizA,
          categoryId = "cat_drink",
          categoryName = "Drinks",
          name = "Ethiopian Coffee",
          code = "CF01",
          barcode = null,
          description = "Freshly roasted buna",
          unitPriceMinor = 6_000L, // 60.00 ETB
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          isTaxable = true,
          updatedAtEpochMs = nowMs,
        ),
      ),
    )
  }

  @After
  fun tearDown() {
    if (::server.isInitialized) server.stop()
    if (::qrDb.isInitialized) qrDb.close()
    if (::coreDb.isInitialized) coreDb.close()
  }

  // 1. Cashier vs Waiter role separation (RBAC)
  @Test
  fun test01_cashierVsWaiterRoleSeparation() = runBlocking {
    assertTrue(QrRoleAccessPolicy.canSettlePayments(cashierSession))
    assertFalse(QrRoleAccessPolicy.canSettlePayments(waiterSession))
    assertTrue(waiterSession.isWaiterSession)
    assertFalse(cashierSession.isWaiterSession)
    assertFalse(waiterSession.canSettleSales)
    assertFalse(waiterSession.canAuthorizeOwnerSync)

    val deniedOps = listOf(
      QrOrderingOperation.APPROVE_AND_PROCESS_PAYMENT,
      QrOrderingOperation.COMPLETE_POS_SALE,
      QrOrderingOperation.ISSUE_RECEIPT,
      QrOrderingOperation.MANAGE_TABLES_AND_QR,
      QrOrderingOperation.MANAGE_STAFF_ACCOUNTS,
      QrOrderingOperation.MANAGE_QR_SERVER,
      QrOrderingOperation.ACCESS_FINANCIAL_REPORTS,
      QrOrderingOperation.MODIFY_FINANCIAL_LEDGER,
      QrOrderingOperation.CANCEL_ORDER,
    )
    for (op in deniedOps) {
      assertTrue(
        "Waiter must be denied $op",
        QrRoleAccessPolicy.checkRole(StaffRole.WAITER, op) is com.example.domain.qr.QrAccessResult.Denied,
      )
    }

    val allowedOps = listOf(
      QrOrderingOperation.VIEW_ASSIGNED_ORDERS,
      QrOrderingOperation.ACCEPT_ORDER,
      QrOrderingOperation.UPDATE_PREP_STATUS,
      QrOrderingOperation.MARK_SERVED,
      QrOrderingOperation.REPORT_PAYMENT_TO_CASHIER,
    )
    for (op in allowedOps) {
      assertTrue(
        "Waiter must be allowed $op",
        QrRoleAccessPolicy.checkRole(StaffRole.WAITER, op) is com.example.domain.qr.QrAccessResult.Allowed,
      )
    }

    // Waiter cannot create tables or staff accounts
    val tableAttempt = qrRepo.createDiningTable(waiterSession, bizA, "Illegal Table")
    assertTrue(tableAttempt is QrRepoResult.Error && tableAttempt.httpStatus == 403)
    val staffAttempt = qrRepo.createOrUpdateStaffAccount(waiterSession, bizA, "x01", "Evil", StaffRole.CASHIER, "1234".toCharArray())
    assertTrue(staffAttempt is QrRepoResult.Error && staffAttempt.httpStatus == 403)
  }

  // 2. Unauthorized payment attempts blocked across repo, POS finalizer, and HTTP
  @Test
  fun test02_unauthorizedPaymentAttemptsBlocked() = runBlocking {
    val port = server.start(0).getOrThrow()
    val table = (qrRepo.createDiningTable(cashierSession, bizA, "Table 1") as QrRepoResult.Success).value
    val sig = QrCryptoHelper.computeTableSignature(table.qrTokenSecret, bizA, table.tableId, table.qrVersion)
    val sess = (qrRepo.handshakeCustomerSession(
      QrSessionHandshakeRequest(bizA, table.tableId, table.qrVersion, sig, customerName = "Abebe", customerPhone = "0911000000"),
    ) as QrRepoResult.Success).value
    val order = (qrRepo.submitCustomerOrder(
      QrOrderSubmitRequest(
        businessId = bizA,
        tableId = table.tableId,
        qrVersion = table.qrVersion,
        sig = sig,
        sessionToken = sess.sessionToken,
        idempotencyKey = "idemp-unauth-001",
        items = listOf(OrderSubmissionItemInput("prod_tibs", 1)),
      ),
    ) as QrRepoResult.Success).value

    // Direct call to SaleFinalizerRepository as Waiter must fail closed
    val directSale = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "waiter-direct-sale-1",
        activeSession = waiterSession,
        activeBusinessId = bizA,
        cartItems = listOf(
          CartLineItem(
            lineId = "l1",
            cartId = "c1",
            businessId = bizA,
            productId = "prod_tibs",
            productName = "Beef Tibs",
            categoryName = "Food",
            currencyCode = "ETB",
            imageResName = null,
            selectedOptions = emptyList(),
            capturedBasePriceMinor = 45_000L,
            capturedOptionsDeltaMinor = 0L,
            currentCatalogPriceMinor = 45_000L,
            quantity = 1,
            isAvailableInCatalog = true,
            trackStock = false,
            stockQuantity = null,
            isTaxable = true,
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        roundingMode = FinancialRoundingMode.HALF_UP,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 50_000L,
        clearCartOnSuccess = false,
      ),
    )
    assertTrue(directSale is SaleFinalizationResult.Failure && directSale.reason == SaleFinalizationFailureReason.INVALID_SESSION)

    // Waiter calling settleOrderAsCashSale must fail with 403
    val settleAttempt = qrRepo.settleOrderAsCashSale(waiterSession, bizA, order.orderId, 50_000L)
    assertTrue(settleAttempt is QrRepoResult.Error && settleAttempt.httpStatus == 403)

    // Waiter reporting payment MUST keep paymentStatus UNPAID
    val reportRes = qrRepo.reportCollectedPayment(
      businessId = bizA,
      orderId = order.orderId,
      methodLabel = "CASH",
      amountMinor = order.totalMinor,
      note = "Collected at table",
      staffId = waiterSession.cashierId,
      staffName = waiterSession.displayName,
      actorRole = StaffRole.WAITER,
    )
    assertTrue(reportRes is QrRepoResult.Success)
    val afterReport = (reportRes as QrRepoResult.Success).value
    assertTrue(afterReport.paymentReportedByWaiter)
    assertEquals(QrPaymentStatus.UNPAID, afterReport.paymentStatus)
    assertNotEquals(QrOrderStatus.COMPLETED, afterReport.status)

    // HTTP endpoints: missing/invalid X-KJ-Staff-Token -> 401; /settle & /mark-paid -> 403
    val noTokenRes = rawHttp(port, "GET", "/api/qr/v1/staff/orders", null, emptyMap())
    assertEquals(401, noTokenRes.code)

    val badTokenRes = rawHttp(port, "GET", "/api/qr/v1/staff/orders", null, mapOf(QrOrderingContract.STAFF_TOKEN_HEADER to "wrong-token"))
    assertEquals(401, badTokenRes.code)

    val staffToken = qrRepo.getOrCreateStaffToken(bizA)
    val settleHttp = rawHttp(port, "POST", "/api/qr/v1/staff/orders/settle", """{"orderId":"${order.orderId}"}""", mapOf(QrOrderingContract.STAFF_TOKEN_HEADER to staffToken))
    assertEquals(403, settleHttp.code)

    val markPaidHttp = rawHttp(port, "POST", "/api/qr/v1/staff/orders/mark-paid", """{"orderId":"${order.orderId}"}""", mapOf(QrOrderingContract.STAFF_TOKEN_HEADER to staffToken))
    assertEquals(403, markPaidHttp.code)
  }

  // 3. Customer QR ordering end-to-end with server-authoritative pricing (ignores tampered client prices)
  @Test
  fun test03_customerQrOrderingEndToEndAndServerAuthoritativePricing() = runBlocking {
    val port = server.start(0).getOrThrow()
    val table = (qrRepo.createDiningTable(cashierSession, bizA, "Table 4") as QrRepoResult.Success).value
    val sig = QrCryptoHelper.computeTableSignature(table.qrTokenSecret, bizA, table.tableId, table.qrVersion)

    // Beacon
    val beaconRes = rawHttp(port, "GET", "/api/qr/v1/beacon", null, emptyMap())
    assertEquals(200, beaconRes.code)
    val beaconJson = JSONObject(beaconRes.body)
    assertEquals(bizA, beaconJson.getString("businessId"))
    assertEquals(1, beaconJson.getInt("contractVersion"))

    // Mobile HTML page works in browser without app install
    val htmlRes = rawHttp(port, "GET", "/menu?v=1&biz=$bizA&tid=${table.tableId}&qv=${table.qrVersion}&sig=$sig", null, emptyMap())
    assertEquals(200, htmlRes.code)
    assertTrue(htmlRes.body.contains("<!DOCTYPE html>"))
    assertTrue(htmlRes.body.contains("Table 4"))

    // Public JSON menu
    val menuRes = rawHttp(port, "GET", "/api/qr/v1/menu?v=1&biz=$bizA&tid=${table.tableId}&qv=${table.qrVersion}&sig=$sig", null, emptyMap())
    assertEquals(200, menuRes.code)
    val menuObj = JSONObject(menuRes.body)
    assertEquals(1, menuObj.getInt("contractVersion"))
    val menuArr = menuObj.getJSONArray("items")
    assertEquals(2, menuArr.length())

    // First handshake creates new session
    val hsBody = JSONObject().apply {
      put("businessId", bizA)
      put("tableId", table.tableId)
      put("qrVersion", table.qrVersion)
      put("sig", sig)
      put("customerName", "Sara")
      put("customerPhone", "0911223344")
    }.toString()
    val hs1 = rawHttp(port, "POST", "/api/qr/v1/session", hsBody, emptyMap())
    assertEquals(200, hs1.code)
    val hs1Json = JSONObject(hs1.body)
    val sessionToken = hs1Json.getString("sessionToken")
    assertFalse(hs1Json.getBoolean("isReturningCustomer"))

    // Returning handshake by token recognizes returning customer
    val hs2Body = JSONObject().apply {
      put("businessId", bizA)
      put("tableId", table.tableId)
      put("qrVersion", table.qrVersion)
      put("sig", sig)
      put("existingSessionToken", sessionToken)
    }.toString()
    val hs2 = rawHttp(port, "POST", "/api/qr/v1/session", hs2Body, emptyMap())
    assertEquals(200, hs2.code)
    assertTrue(JSONObject(hs2.body).getBoolean("isReturningCustomer"))

    // Customer tries to tamper prices, totalMinor, status, and paymentStatus
    val maliciousBody = JSONObject().apply {
      put("businessId", bizA)
      put("tableId", table.tableId)
      put("qrVersion", table.qrVersion)
      put("sig", sig)
      put("sessionToken", sessionToken)
      put("idempotencyKey", "order-tamper-001")
      put("totalMinor", 1)
      put("status", "COMPLETED")
      put("paymentStatus", "PAID")
      put("items", JSONArray().apply {
        put(JSONObject().apply {
          put("productId", "prod_tibs")
          put("quantity", 2)
          put("unitPriceMinor", 1)
          put("cookingStyle", "Medium well")
          put("specialNotes", "Extra mitmita")
        })
        put(JSONObject().apply {
          put("productId", "prod_coffee")
          put("quantity", 1)
          put("unitPriceMinor", 0)
        })
      })
    }.toString()
    val submitRes = rawHttp(port, "POST", "/api/qr/v1/orders", maliciousBody, emptyMap())
    assertEquals(201, submitRes.code)
    val orderJson = JSONObject(submitRes.body)
    // Authoritative server total = 2 * 45,000 + 1 * 6,000 = 96,000 minor (960.00 ETB)
    assertEquals(96_000L, orderJson.getLong("totalMinor"))
    assertEquals("PENDING", orderJson.getString("status"))
    assertEquals("UNPAID", orderJson.getString("paymentStatus"))

    val orderId = orderJson.getString("orderId")
    // Status lookup works with owner sessionToken
    val statusOk = rawHttp(port, "GET", "/api/qr/v1/orders/status?biz=$bizA&orderId=$orderId&sessionToken=$sessionToken", null, emptyMap())
    assertEquals(200, statusOk.code)

    // Another customer's session CANNOT view this order
    val otherSess = (qrRepo.handshakeCustomerSession(
      QrSessionHandshakeRequest(bizA, table.tableId, table.qrVersion, sig, customerName = "Other", customerPhone = "0999888777"),
    ) as QrRepoResult.Success).value
    val statusDenied = rawHttp(port, "GET", "/api/qr/v1/orders/status?biz=$bizA&orderId=$orderId&sessionToken=${otherSess.sessionToken}", null, emptyMap())
    assertEquals(401, statusDenied.code)
  }

  // 4. Business identity verification & cross-business isolation
  @Test
  fun test04_businessIdentityVerificationAndIsolation() = runBlocking {
    val port = server.start(0).getOrThrow()
    val tableA = (qrRepo.createDiningTable(cashierSession, bizA, "Table A") as QrRepoResult.Success).value
    val sigA = QrCryptoHelper.computeTableSignature(tableA.qrTokenSecret, bizA, tableA.tableId, tableA.qrVersion)

    // Calling server hosted for bizA with bizB must be rejected 403
    val wrongBizMenu = rawHttp(port, "GET", "/api/qr/v1/menu?v=1&biz=$bizB&tid=${tableA.tableId}&qv=1&sig=$sigA", null, emptyMap())
    assertEquals(403, wrongBizMenu.code)

    // WaiterRemoteClient refuses host whose beacon businessId mismatches expected
    val loginWrongBiz = waiterClient.loginWaiter(
      host = "127.0.0.1",
      port = port,
      expectedBusinessId = bizB,
      staffToken = qrRepo.getOrCreateStaffToken(bizA),
      staffId = "wtr01",
      pin = "1234".toCharArray(),
    )
    assertTrue(loginWrongBiz is WaiterRemoteResult.Failure && loginWrongBiz.code == "BUSINESS_MISMATCH")

    // Cross-business signature reuse fails
    val crossVerify = qrRepo.verifyTableQr(bizB, tableA.tableId, tableA.qrVersion, sigA)
    assertTrue(crossVerify is QrRepoResult.Error && crossVerify.code == QrApiErrorCodes.INVALID_TABLE_QR)
  }

  // 5. Duplicate order submission prevention (idempotencyKey)
  @Test
  fun test05_duplicateOrderSubmissionPrevented() = runBlocking {
    val table = (qrRepo.createDiningTable(cashierSession, bizA, "Table 2") as QrRepoResult.Success).value
    val sig = QrCryptoHelper.computeTableSignature(table.qrTokenSecret, bizA, table.tableId, table.qrVersion)
    val sess = (qrRepo.handshakeCustomerSession(
      QrSessionHandshakeRequest(bizA, table.tableId, table.qrVersion, sig),
    ) as QrRepoResult.Success).value

    val req = QrOrderSubmitRequest(
      businessId = bizA,
      tableId = table.tableId,
      qrVersion = table.qrVersion,
      sig = sig,
      sessionToken = sess.sessionToken,
      idempotencyKey = "dup-order-key-12345",
      items = listOf(OrderSubmissionItemInput("prod_coffee", 3)),
    )
    val first = qrRepo.submitCustomerOrder(req) as QrRepoResult.Success
    val second = qrRepo.submitCustomerOrder(req) as QrRepoResult.Success
    assertEquals(201, first.httpStatus)
    assertEquals(200, second.httpStatus)
    assertEquals(first.value.orderId, second.value.orderId)
    assertEquals(1, qrDb.qrOrderingDao().getOrders(bizA, 50).size)
  }

  // 6. Duplicate payment prevention
  @Test
  fun test06_duplicatePaymentPrevented() = runBlocking {
    val order = createSampleOrder("dup-pay-001", "prod_tibs", 1)
    val first = qrRepo.settleOrderAsCashSale(cashierSession, bizA, order.orderId, 50_000L) as QrRepoResult.Success
    val second = qrRepo.settleOrderAsCashSale(cashierSession, bizA, order.orderId, 50_000L) as QrRepoResult.Success

    assertFalse(first.value.wasAlreadySettled)
    assertTrue(second.value.wasAlreadySettled)
    assertEquals(first.value.saleResult.sale.saleId, second.value.saleResult.sale.saleId)
    assertEquals(1, coreDb.saleDao().getRecentSales(bizA, 50).size)
  }

  // 7. Order lifecycle state machine enforcement
  @Test
  fun test07_orderLifecycleTransitionsEnforced() = runBlocking {
    val order = createSampleOrder("lifecycle-001", "prod_coffee", 1)

    // Invalid jump PENDING -> COMPLETED directly must fail 409
    val badJump = qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.COMPLETED, StaffRole.CASHIER, "csh01", "Cashier", "DEV")
    assertTrue(badJump is QrRepoResult.Error && badJump.httpStatus == 409)

    // Valid Waiter progression PENDING -> RECEIVED_BY_CASHIER -> PREPARING -> SERVED
    assertTrue(qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.RECEIVED_BY_CASHIER, StaffRole.WAITER, "wtr01", "Waiter", "DEV") is QrRepoResult.Success)
    assertTrue(qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.PREPARING, StaffRole.WAITER, "wtr01", "Waiter", "DEV") is QrRepoResult.Success)
    assertTrue(qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.SERVED, StaffRole.WAITER, "wtr01", "Waiter", "DEV") is QrRepoResult.Success)

    // Waiter CANNOT move SERVED -> COMPLETED or CANCELLED
    val waiterComplete = qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.COMPLETED, StaffRole.WAITER, "wtr01", "Waiter", "DEV")
    assertTrue(waiterComplete is QrRepoResult.Error && waiterComplete.httpStatus == 403)
    val waiterCancel = qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.CANCELLED, StaffRole.WAITER, "wtr01", "Waiter", "DEV")
    assertTrue(waiterCancel is QrRepoResult.Error && waiterCancel.httpStatus == 403)

    // Cashier completes SERVED -> COMPLETED (terminal)
    assertTrue(qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.COMPLETED, StaffRole.CASHIER, "csh01", "Cashier", "DEV") is QrRepoResult.Success)
    // Terminal state rejects any further transition
    val afterTerminal = qrRepo.advanceOrderStatus(bizA, order.orderId, QrOrderStatus.CANCELLED, StaffRole.CASHIER, "csh01", "Cashier", "DEV")
    assertTrue(afterTerminal is QrRepoResult.Error && afterTerminal.httpStatus == 409)
  }

  // 8. Inventory updates exact-once (even across duplicate settlement & crash recovery)
  @Test
  fun test08_inventoryUpdatesExactlyOnce() = runBlocking {
    assertEquals(10, coreDb.catalogDao().getProductById(bizA, "prod_tibs")?.stockQuantity)
    val order = createSampleOrder("inv-once-001", "prod_tibs", 3)

    val settle1 = qrRepo.settleOrderAsCashSale(cashierSession, bizA, order.orderId, 150_000L) as QrRepoResult.Success
    assertTrue(settle1.value.inventoryDeductedNow)
    assertEquals(7, coreDb.catalogDao().getProductById(bizA, "prod_tibs")?.stockQuantity)

    val settle2 = qrRepo.settleOrderAsCashSale(cashierSession, bizA, order.orderId, 150_000L) as QrRepoResult.Success
    assertFalse(settle2.value.inventoryDeductedNow)
    assertEquals(7, coreDb.catalogDao().getProductById(bizA, "prod_tibs")?.stockQuantity)

    qrRepo.reconcilePendingSettlements(bizA)
    assertEquals(7, coreDb.catalogDao().getProductById(bizA, "prod_tibs")?.stockQuantity)
  }

  // 9. Complete offline operation (local staff auth + QR ordering + settlement with zero internet/Owner)
  @Test
  fun test09_offlineLocalStaffAuthAndWorkflow() = runBlocking {
    val created = qrRepo.createOrUpdateStaffAccount(cashierSession, bizA, "wtr_offline", "Mekdes", StaffRole.WAITER, "2468".toCharArray())
    assertTrue(created is QrRepoResult.Success)

    val badPin = qrRepo.authenticateLocalStaff(bizA, "wtr_offline", "9999".toCharArray())
    assertTrue(badPin is QrRepoResult.Error && badPin.httpStatus == 401)

    val ok = qrRepo.authenticateLocalStaff(bizA, "wtr_offline", "2468".toCharArray()) as QrRepoResult.Success
    val (session, rawToken) = ok.value
    assertEquals("WAITER", session.role)
    assertEquals(SessionSource.LOCAL_STAFF_AUTHENTICATED, session.source)
    assertNotNull(qrRepo.resolveStaffSessionToken(bizA, rawToken))

    // Deactivation revokes active session immediately
    qrRepo.deactivateStaffAccount(cashierSession, bizA, "wtr_offline")
    assertEquals(null, qrRepo.resolveStaffSessionToken(bizA, rawToken))
  }

  // 10. Network disconnect & reconnect (server stop/restart + WaiterRemoteClient recovery)
  @Test
  fun test10_networkDisconnectAndReconnect() = runBlocking {
    qrRepo.createOrUpdateStaffAccount(cashierSession, bizA, "wtr01", "Dawit", StaffRole.WAITER, "4321".toCharArray())
    val staffToken = qrRepo.getOrCreateStaffToken(bizA)
    val port1 = server.start(0).getOrThrow()

    val login = waiterClient.loginWaiter("127.0.0.1", port1, bizA, staffToken, "wtr01", "4321".toCharArray()) as WaiterRemoteResult.Success
    val cfg = WaiterHostConnectionConfig(
      host = "127.0.0.1",
      port = port1,
      businessId = bizA,
      staffToken = staffToken,
      staffSessionToken = login.value.second,
    )
    assertTrue(waiterClient.listOrders(cfg) is WaiterRemoteResult.Success)

    // Simulate network drop by stopping server
    server.stop()
    assertTrue(waiterClient.listOrders(cfg) is WaiterRemoteResult.Failure)

    // Restart server (possibly on new port / dynamic IP)
    val port2 = server.start(0).getOrThrow()
    val reconnectedCfg = cfg.copy(port = port2)
    assertTrue(waiterClient.listOrders(reconnectedCfg) is WaiterRemoteResult.Success)
  }

  // 11. Dynamic IP changes & QR rotation revoking old stickers
  @Test
  fun test11_dynamicIpIndependenceAndQrRotation() = runBlocking {
    val table = (qrRepo.createDiningTable(cashierSession, bizA, "Table 9") as QrRepoResult.Success).value
    val deepLink = QrCryptoHelper.buildTableDeepLink(table)
    val parsedDeep = QrCryptoHelper.parseTableQrUri(deepLink)
    assertNotNull(parsedDeep)
    assertEquals(bizA, parsedDeep!!.businessId)
    assertEquals(table.tableId, parsedDeep.tableId)
    assertEquals(null, parsedDeep.host) // Host-independent across IP changes!

    val urlOldIp = QrCryptoHelper.buildTableHttpUrl("192.168.43.1", 8091, table)
    val urlNewIp = QrCryptoHelper.buildTableHttpUrl("10.0.0.25", 8091, table)
    val pOld = QrCryptoHelper.parseTableQrUri(urlOldIp)!!
    val pNew = QrCryptoHelper.parseTableQrUri(urlNewIp)!!
    // Signature remains identical across dynamic hotspot/Wi-Fi IP changes!
    assertEquals(pOld.sig, pNew.sig)
    assertTrue(QrLocalNetworkHelper.isPrivateIpv4("192.168.43.1"))
    assertTrue(QrLocalNetworkHelper.isPrivateIpv4("10.0.0.25"))
    assertFalse(QrLocalNetworkHelper.isPrivateIpv4("8.8.8.8"))

    // Rotating table QR secret invalidates old stickers immediately
    val rotated = (qrRepo.rotateTableQrSecret(cashierSession, bizA, table.tableId) as QrRepoResult.Success).value
    assertEquals(table.qrVersion + 1, rotated.qrVersion)
    val oldQrCheck = qrRepo.verifyTableQr(bizA, table.tableId, table.qrVersion, pOld.sig)
    assertTrue(oldQrCheck is QrRepoResult.Error && oldQrCheck.code == QrApiErrorCodes.INVALID_TABLE_QR)
  }

  // 12. Owner LAN v2 sync compatibility (settled QR sale enqueues PENDING sync_outbox row)
  @Test
  fun test12_ownerLanV2SyncOutboxCompatibility() = runBlocking {
    val order = createSampleOrder("sync-compat-001", "prod_tibs", 2)
    val settled = (qrRepo.settleOrderAsCashSale(cashierSession, bizA, order.orderId, 100_000L) as QrRepoResult.Success).value
    val saleId = settled.saleResult.sale.saleId

    val outboxCount = coreDb.saleDao().countPendingOutbox(bizA)
    assertEquals(1, outboxCount)
    val persistedSale = coreDb.saleDao().getSaleById(bizA, saleId)
    assertNotNull(persistedSale)
    assertEquals(SyncOutboxStatus.PENDING.name, persistedSale!!.syncStatus)
    assertEquals("qro-sale:$bizA:${order.orderId}", persistedSale.idempotencyKey)
  }

  // 13. Database migration safety (KurtJamboDatabase v7 untouched, separate kj_qr_ordering.db v2 with CMS tables)
  @Test
  fun test13_databaseMigrationSafety() = runBlocking {
    assertEquals(7, KurtJamboDatabase.SCHEMA_VERSION)
    assertEquals(2, KjQrOrderingDatabase.SCHEMA_VERSION)
    assertEquals("kj_qr_ordering.db", KjQrOrderingDatabase.DATABASE_NAME)
  }

  // 14. Existing POS regression check (regular POS cash sale continues working untouched)
  @Test
  fun test14_existingPosCheckoutUnaffected() = runBlocking {
    val line = CartLineItem(
      lineId = "pos-line-1",
      cartId = "pos-cart-1",
      businessId = bizA,
      productId = "prod_coffee",
      productName = "Ethiopian Coffee",
      categoryName = "Drinks",
      currencyCode = "ETB",
      imageResName = null,
      selectedOptions = emptyList(),
      capturedBasePriceMinor = 6_000L,
      capturedOptionsDeltaMinor = 0L,
      currentCatalogPriceMinor = 6_000L,
      quantity = 2,
      isAvailableInCatalog = true,
      trackStock = false,
      stockQuantity = null,
      isTaxable = true,
    )
    val res = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "pos-regression-001",
        activeSession = cashierSession,
        activeBusinessId = bizA,
        cartItems = listOf(line),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        roundingMode = FinancialRoundingMode.HALF_UP,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 15_000L,
        clearCartOnSuccess = false,
      ),
    )
    assertTrue(res is SaleFinalizationResult.Success)
    val ok = res as SaleFinalizationResult.Success
    assertEquals(12_000L, ok.sale.grandTotalMinor)
    assertEquals(3_000L, ok.sale.payment.changeDueMinor)
  }

  private suspend fun createSampleOrder(idempKey: String, productId: String, qty: Int) =
    run {
      val table = (qrRepo.createDiningTable(cashierSession, bizA, "Table X") as QrRepoResult.Success).value
      val sig = QrCryptoHelper.computeTableSignature(table.qrTokenSecret, bizA, table.tableId, table.qrVersion)
      val sess = (qrRepo.handshakeCustomerSession(
        QrSessionHandshakeRequest(bizA, table.tableId, table.qrVersion, sig, customerName = "Guest"),
      ) as QrRepoResult.Success).value
      (qrRepo.submitCustomerOrder(
        QrOrderSubmitRequest(
          businessId = bizA,
          tableId = table.tableId,
          qrVersion = table.qrVersion,
          sig = sig,
          sessionToken = sess.sessionToken,
          idempotencyKey = idempKey,
          items = listOf(OrderSubmissionItemInput(productId, qty)),
        ),
      ) as QrRepoResult.Success).value
    }

  private data class HttpRes(val code: Int, val body: String)

  private fun rawHttp(port: Int, method: String, path: String, body: String?, headers: Map<String, String>): HttpRes {
    val bytes = body?.toByteArray(Charsets.UTF_8)
    Socket().use { sock ->
      sock.connect(InetSocketAddress("127.0.0.1", port), 3000)
      sock.soTimeout = 5000
      val req = buildString {
        append("$method $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n")
        headers.forEach { (k, v) -> append("$k: $v\r\n") }
        if (bytes != null) {
          append("Content-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n")
        }
        append("\r\n")
      }
      val out = sock.getOutputStream()
      out.write(req.toByteArray(Charsets.US_ASCII))
      if (bytes != null) out.write(bytes)
      out.flush()
      val input = BufferedInputStream(sock.getInputStream())
      val status = readLine(input)!!
      val code = status.split(' ')[1].toInt()
      var len = -1
      while (true) {
        val h = readLine(input) ?: break
        if (h.isEmpty()) break
        if (h.lowercase().startsWith("content-length:")) len = h.substringAfter(':').trim().toInt()
      }
      val baos = ByteArrayOutputStream()
      val buf = ByteArray(4096)
      while (true) {
        val rem = if (len >= 0) len - baos.size() else buf.size
        if (rem <= 0) break
        val n = input.read(buf, 0, minOf(buf.size, rem))
        if (n < 0) break
        baos.write(buf, 0, n)
      }
      return HttpRes(code, baos.toString("UTF-8"))
    }
  }

  private fun readLine(input: BufferedInputStream): String? {
    val out = ByteArrayOutputStream(128)
    while (true) {
      val b = input.read()
      if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
      if (b == '\n'.code) break
      if (b != '\r'.code) out.write(b)
    }
    return out.toString("US-ASCII")
  }
}
