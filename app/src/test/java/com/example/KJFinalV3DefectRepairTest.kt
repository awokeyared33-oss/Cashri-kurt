package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.local.InventoryMovementEntity
import com.example.data.local.InventoryMovementType
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalShiftEntity
import com.example.data.local.ReportingDao
import com.example.data.local.SecurityAuditLogger
import com.example.data.payment.RoomSaleRepository
import com.example.data.qr.InMemoryQrTokenStorage
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.QrCustomerOrderEntity
import com.example.data.qr.QrCustomerOrderItemEntity
import com.example.data.qr.QrDiningTableEntity
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrRepoResult
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrPaymentStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Final V3 Defect Repair regression & benchmark suite verifying:
 * - Task 1: Cross-database QR settlement idempotency, retries, crash recovery, concurrency,
 *   atomic per-line stock+ledger deduction, shortage audit deduplication, and Owner LAN v2 outbox.
 * - Task 2: ReportingDao payment/export query optimization, EXPLAIN QUERY PLAN verification,
 *   exact mathematical equivalence vs legacy correlated subqueries, and realistic timing benchmarks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJFinalV3DefectRepairTest {

  private lateinit var context: Context
  private lateinit var coreDb: KurtJamboDatabase
  private lateinit var qrDb: KjQrOrderingDatabase
  private lateinit var tempDir: File

  private val biz = "biz_final_v3"
  private val baseEpochMs = 1_797_805_800_000L

  private fun cashierSession(businessId: String = biz) = CashierSession(
    sessionId = "sess_final_1",
    cashierId = "csh_1",
    displayName = "Tigist",
    businessId = businessId,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = baseEpochMs,
    expiresAtEpochMs = baseEpochMs + 3_600_000L,
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    tempDir = File(context.cacheDir, "kj_final_v3_${UUID.randomUUID()}").apply { mkdirs() }
    coreDb = Room.databaseBuilder(context, KurtJamboDatabase::class.java, File(tempDir, "core.db").absolutePath)
      .allowMainThreadQueries()
      .build()
    qrDb = Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, File(tempDir, "qr.db").absolutePath)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    coreDb.close()
    qrDb.close()
    tempDir.deleteRecursively()
  }

  private suspend fun seedCatalogItem(
    productId: String = "p_item",
    stockQty: Int = 10,
    priceMinor: Long = 20_000L,
    trackStock: Boolean = true,
  ) {
    coreDb.catalogDao().upsertCategories(
      listOf(
        LocalProductCategoryEntity(
          id = "cat_main",
          businessId = biz,
          name = "Main",
          sortOrder = 0,
          isActive = true,
          updatedAtEpochMs = baseEpochMs,
        ),
      ),
    )
    coreDb.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = productId,
          businessId = biz,
          categoryId = "cat_main",
          categoryName = "Main",
          name = "Special Kitfo",
          code = "SK-1",
          barcode = null,
          description = "Fresh",
          unitPriceMinor = priceMinor,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = trackStock,
          stockQuantity = stockQty,
          isTaxable = false,
          updatedAtEpochMs = baseEpochMs,
          costPriceMinor = priceMinor / 2,
        ),
      ),
    )
  }

  private fun buildSaleRepo(nowMs: Long = baseEpochMs) = RoomSaleRepository(
    saleDao = coreDb.saleDao(),
    cartRepository = RoomCartRepository(coreDb.cartDao(), ioDispatcher = Dispatchers.Unconfined, clockMs = { nowMs }),
    isDebugBuild = false,
    ioDispatcher = Dispatchers.IO,
    clockMs = { nowMs },
    catalogDao = coreDb.catalogDao(),
    inventoryMovementDao = coreDb.inventoryMovementDao(),
    auditAndEventDao = coreDb.auditAndEventDao(),
    syncMetadataDao = coreDb.syncMetadataDao(),
    customerDao = coreDb.customerDao(),
    database = coreDb,
  )

  private fun buildQrRepo(
    saleRepo: RoomSaleRepository = buildSaleRepo(),
    onSaleSettled: (() -> Unit)? = null,
    useDatabase: Boolean = true,
  ) = QrOrderingRepository(
    qrDao = qrDb.qrOrderingDao(),
    catalogDao = coreDb.catalogDao(),
    saleDao = coreDb.saleDao(),
    saleFinalizer = saleRepo,
    tokenStorage = InMemoryQrTokenStorage(),
    ioDispatcher = Dispatchers.IO,
    clockMs = { baseEpochMs },
    onSaleSettled = onSaleSettled,
    inventoryMovementDao = coreDb.inventoryMovementDao(),
    auditLogger = SecurityAuditLogger(coreDb.auditAndEventDao(), Dispatchers.IO, { baseEpochMs }),
    database = if (useDatabase) coreDb else null,
  )

  private suspend fun seedQrOrder(
    orderId: String,
    productId: String = "p_item",
    qty: Int = 2,
    unitPriceMinor: Long = 20_000L,
    status: String = QrOrderStatus.SERVED.name,
    paymentStatus: String = QrPaymentStatus.UNPAID.name,
    linkedSaleId: String? = null,
    inventoryDeducted: Boolean = false,
    createdAtMs: Long = baseEpochMs,
  ) {
    qrDb.qrOrderingDao().upsertTable(
      QrDiningTableEntity("tbl_1", biz, "Table 1", "Main", "sec_tbl_1", 1, true, null, createdAtMs, createdAtMs),
    )
    qrDb.qrOrderingDao().insertOrder(
      QrCustomerOrderEntity(
        orderId = orderId,
        businessId = biz,
        tableId = "tbl_1",
        tableNameSnapshot = "Table 1",
        qrVersion = 1,
        sessionId = "qs_$orderId",
        customerId = "cust_$orderId",
        customerName = "Guest",
        customerPhone = "0911000000",
        idempotencyKey = "ik-$orderId",
        status = status,
        paymentStatus = paymentStatus,
        currencyCode = "ETB",
        subtotalMinor = unitPriceMinor * qty,
        totalMinor = unitPriceMinor * qty,
        notes = "",
        assignedWaiterId = null,
        paymentReportedByWaiter = false,
        reportedPaymentMethod = null,
        reportedAmountMinor = null,
        reportedPaymentNote = null,
        reportedByStaffId = null,
        reportedByStaffName = null,
        reportedAtEpochMs = null,
        linkedSaleId = linkedSaleId,
        linkedLocalReference = if (linkedSaleId != null) "LOC-$orderId" else null,
        inventoryDeducted = inventoryDeducted,
        lastUpdatedByStaffName = null,
        lastUpdatedByDeviceId = null,
        createdAtEpochMs = createdAtMs,
        updatedAtEpochMs = createdAtMs,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = 0,
        taxLabel = null,
      ),
    )
    qrDb.qrOrderingDao().insertOrderItems(
      listOf(
        QrCustomerOrderItemEntity(
          itemId = "it_${orderId}_1",
          orderId = orderId,
          businessId = biz,
          productId = productId,
          productNameSnapshot = "Special Kitfo",
          categoryIdSnapshot = "Main",
          unitLabelSnapshot = "plate",
          isWeightBased = false,
          quantity = qty,
          weightKg = 0.0,
          unitPriceSnapshotMinor = unitPriceMinor,
          lineTotalMinor = unitPriceMinor * qty,
          cookingStyle = "",
          specialNotes = "",
          isTaxable = false,
          weightGrams = null,
        ),
      ),
    )
  }

  private suspend fun commitSaleDirectly(orderId: String, productId: String = "p_item", qty: Int = 2, unitPriceMinor: Long = 20_000L): SaleFinalizationResult.Success {
    val saleRepo = buildSaleRepo()
    val res = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "qro-sale:$biz:$orderId",
        activeSession = cashierSession(),
        activeBusinessId = biz,
        cartItems = listOf(
          CartLineItem(
            lineId = "qro-line-$orderId-0",
            cartId = "qro-cart-$orderId",
            businessId = biz,
            productId = productId,
            productName = "Special Kitfo",
            categoryName = "Main",
            currencyCode = "ETB",
            imageResName = null,
            selectedOptions = emptyList(),
            capturedBasePriceMinor = unitPriceMinor,
            capturedOptionsDeltaMinor = 0L,
            currentCatalogPriceMinor = unitPriceMinor,
            quantity = qty,
            isAvailableInCatalog = true,
            trackStock = true,
            stockQuantity = 10,
            isTaxable = false,
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = unitPriceMinor * qty,
        clearCartOnSuccess = false,
        deductTrackedInventory = false,
        sourceType = "QR_ORDER_SETTLEMENT",
        deviceId = "POS-CRASH",
      ),
    )
    assertTrue("Expected direct sale commit to succeed: $res", res is SaleFinalizationResult.Success)
    return res as SaleFinalizationResult.Success
  }

  private fun countRows(sql: String, args: Array<Any?> = emptyArray()): Int =
    coreDb.openHelper.readableDatabase.query(SimpleSQLiteQuery(sql, args)).use { c ->
      if (c.moveToFirst()) c.getInt(0) else 0
    }

  private fun explainQueryPlan(sql: String, args: Array<Any?>): List<String> {
    val lines = ArrayList<String>()
    coreDb.openHelper.readableDatabase.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql", args)).use { c ->
      val detailIdx = c.getColumnIndex("detail").takeIf { it >= 0 } ?: (c.columnCount - 1)
      while (c.moveToNext()) {
        lines.add(c.getString(detailIdx))
      }
    }
    return lines
  }

  // ==================== TASK 1: CROSS-DATABASE QR SETTLEMENT IDEMPOTENCY ====================

  @Test
  fun qrSettlement_retry_createsNoDuplicateSalePaymentOutboxOrInventoryDeduction() = runBlocking {
    seedCatalogItem(stockQty = 10)
    seedQrOrder(orderId = "ord_retry", qty = 3)
    val syncCallbacks = AtomicInteger(0)
    val repo = buildQrRepo(onSaleSettled = { syncCallbacks.incrementAndGet() })

    val r1 = repo.settleOrderAsCashSale(cashierSession(), biz, "ord_retry", 60_000L)
    val r2 = repo.settleOrderAsCashSale(cashierSession(), biz, "ord_retry", 60_000L)

    assertTrue(r1 is QrRepoResult.Success)
    assertTrue(r2 is QrRepoResult.Success)
    val s1 = (r1 as QrRepoResult.Success).value
    val s2 = (r2 as QrRepoResult.Success).value
    assertFalse(s1.wasAlreadySettled)
    assertTrue(s1.inventoryDeductedNow)
    assertTrue(s2.wasAlreadySettled)
    assertFalse(s2.inventoryDeductedNow)
    assertEquals(s1.saleResult.sale.saleId, s2.saleResult.sale.saleId)
    assertEquals(1, syncCallbacks.get())
    assertEquals(7, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    assertEquals(1, countRows("SELECT COUNT(*) FROM sales WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM payments WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM sync_outbox WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_movements WHERE businessId = ?", arrayOf(biz)))
  }

  @Test
  fun qrSettlement_crashAfterSaleCommit_beforeOrderMarkPaid_recoveredByReconcile() = runBlocking {
    seedCatalogItem(stockQty = 10)
    seedQrOrder(orderId = "ord_crash_1", qty = 2, paymentStatus = QrPaymentStatus.UNPAID.name, inventoryDeducted = false)
    val committed = commitSaleDirectly(orderId = "ord_crash_1", qty = 2)

    // Verify pre-recovery crash state: POS sale exists, QR order still UNPAID & un-deducted
    assertEquals(QrPaymentStatus.UNPAID.name, qrDb.qrOrderingDao().getOrder(biz, "ord_crash_1")!!.paymentStatus)
    assertEquals(10, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)

    val syncCallbacks = AtomicInteger(0)
    val repo = buildQrRepo(onSaleSettled = { syncCallbacks.incrementAndGet() })
    val firstRecovered = repo.reconcilePendingSettlements(biz)
    val secondRecovered = repo.reconcilePendingSettlements(biz)

    assertEquals(1, firstRecovered)
    assertEquals(0, secondRecovered)
    assertEquals(1, syncCallbacks.get())
    val order = qrDb.qrOrderingDao().getOrder(biz, "ord_crash_1")!!
    assertEquals(QrPaymentStatus.PAID.name, order.paymentStatus)
    assertEquals(QrOrderStatus.COMPLETED.name, order.status)
    assertEquals(committed.sale.saleId, order.linkedSaleId)
    assertTrue(order.inventoryDeducted)
    assertEquals(8, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    assertEquals(1, countRows("SELECT COUNT(*) FROM sales WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM payments WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_movements WHERE businessId = ?", arrayOf(biz)))
  }

  @Test
  fun qrSettlement_crashAfterMarkPaid_beforeInventoryClaim_completedByRetryAndReconcile() = runBlocking {
    seedCatalogItem(stockQty = 10)
    // Order A will be recovered via retry of settleOrderAsCashSale
    seedQrOrder(orderId = "ord_paid_retry", qty = 2)
    val saleA = commitSaleDirectly("ord_paid_retry", qty = 2)
    qrDb.qrOrderingDao().markOrderPaidAndCompleted(biz, "ord_paid_retry", saleA.sale.saleId, saleA.sale.localReference, "Tigist", "POS", baseEpochMs)
    assertFalse(qrDb.qrOrderingDao().getOrder(biz, "ord_paid_retry")!!.inventoryDeducted)

    // Order B will be recovered via reconcilePendingSettlements Pass 2
    seedQrOrder(orderId = "ord_paid_rec", qty = 3)
    val saleB = commitSaleDirectly("ord_paid_rec", qty = 3)
    qrDb.qrOrderingDao().markOrderPaidAndCompleted(biz, "ord_paid_rec", saleB.sale.saleId, saleB.sale.localReference, "Tigist", "POS", baseEpochMs)
    assertFalse(qrDb.qrOrderingDao().getOrder(biz, "ord_paid_rec")!!.inventoryDeducted)

    val repo = buildQrRepo()
    val retryRes = repo.settleOrderAsCashSale(cashierSession(), biz, "ord_paid_retry", 40_000L)
    assertTrue(retryRes is QrRepoResult.Success)
    val retryVal = (retryRes as QrRepoResult.Success).value
    assertTrue(retryVal.wasAlreadySettled)
    assertTrue("Retry must complete pending inventory deduction", retryVal.inventoryDeductedNow)
    assertTrue(qrDb.qrOrderingDao().getOrder(biz, "ord_paid_retry")!!.inventoryDeducted)
    assertEquals(8, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)

    val recovered = repo.reconcilePendingSettlements(biz)
    assertEquals(1, recovered)
    assertTrue(qrDb.qrOrderingDao().getOrder(biz, "ord_paid_rec")!!.inventoryDeducted)
    assertEquals(5, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)

    // Second pass is a strict no-op
    assertEquals(0, repo.reconcilePendingSettlements(biz))
    assertEquals(5, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    assertEquals(2, countRows("SELECT COUNT(*) FROM sales WHERE businessId = ?", arrayOf(biz)))
    assertEquals(2, countRows("SELECT COUNT(*) FROM inventory_movements WHERE businessId = ?", arrayOf(biz)))
  }

  @Test
  fun qrSettlement_crashAfterMovementInsert_beforeInventoryClaim_doesNotDoubleDecrement() = runBlocking {
    seedCatalogItem(stockQty = 10)
    seedQrOrder(orderId = "ord_mov_done", qty = 2)
    val sale = commitSaleDirectly("ord_mov_done", qty = 2)
    qrDb.qrOrderingDao().markOrderPaidAndCompleted(biz, "ord_mov_done", sale.sale.saleId, sale.sale.localReference, "Tigist", "POS", baseEpochMs)

    // Simulate crash AFTER stock decrement + ledger insert committed, BEFORE claimInventoryDeduction
    coreDb.catalogDao().decrementStockIfTracked(biz, "p_item", 2, baseEpochMs)
    coreDb.inventoryMovementDao().insertIgnore(
      InventoryMovementEntity(
        movementId = "mov_pre_crash",
        businessId = biz,
        productId = "p_item",
        movementType = InventoryMovementType.QR_ORDER_SETTLEMENT,
        quantityDelta = -2,
        quantityBefore = 10,
        quantityAfter = 8,
        unitLabel = "unit",
        sourceTransactionType = "QR_ORDER",
        sourceTransactionId = "ord_mov_done",
        staffId = "csh_1",
        staffName = "Tigist",
        reason = "Pre-crash deduction",
        idempotencyKey = "qro-inv:$biz:ord_mov_done:it_ord_mov_done_1",
        createdAtEpochMs = baseEpochMs,
      ),
    )

    val repo = buildQrRepo()
    val recovered = repo.reconcilePendingSettlements(biz)
    assertEquals(1, recovered)
    assertTrue(qrDb.qrOrderingDao().getOrder(biz, "ord_mov_done")!!.inventoryDeducted)
    assertEquals("Must NOT double-decrement stock", 8, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_movements WHERE businessId = ?", arrayOf(biz)))
  }

  @Test
  fun qrSettlement_stockShortageAfterSale_deduplicatesShortageAudit_andCompletesAfterRestock() = runBlocking {
    seedCatalogItem(stockQty = 1)
    seedQrOrder(orderId = "ord_short", qty = 3)
    val sale = commitSaleDirectly("ord_short", qty = 3)
    qrDb.qrOrderingDao().markOrderPaidAndCompleted(biz, "ord_short", sale.sale.saleId, sale.sale.localReference, "Tigist", "POS", baseEpochMs)

    val repo = buildQrRepo()
    // Repeated reconcile while stock=1 must keep inventoryDeducted=false and NOT spam audit rows
    assertEquals(0, repo.reconcilePendingSettlements(biz))
    assertEquals(0, repo.reconcilePendingSettlements(biz))
    assertFalse(qrDb.qrOrderingDao().getOrder(biz, "ord_short")!!.inventoryDeducted)
    assertEquals(1, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    val shortageAudits = qrDb.qrOrderingDao().getAuditEvents(biz, "ord_short").count {
      it.note.contains("shortage", ignoreCase = true)
    }
    assertEquals("Duplicate shortage audit events must be suppressed", 1, shortageAudits)

    // Restock to 5 and reconcile -> finishes cleanly with zero duplicate sale/payment
    coreDb.catalogDao().upsertProducts(
      listOf(coreDb.catalogDao().getProductById(biz, "p_item")!!.copy(stockQuantity = 5)),
    )
    assertEquals(1, repo.reconcilePendingSettlements(biz))
    assertTrue(qrDb.qrOrderingDao().getOrder(biz, "ord_short")!!.inventoryDeducted)
    assertEquals(2, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    assertEquals(1, countRows("SELECT COUNT(*) FROM sales WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_movements WHERE businessId = ?", arrayOf(biz)))
  }

  @Test
  fun qrSettlement_finalizeCashSaleFailure_neverMarksOrderPaidOrCompleted() = runBlocking {
    seedCatalogItem(stockQty = 10)
    seedQrOrder(orderId = "ord_fail", qty = 2, unitPriceMinor = 20_000L)
    val repo = buildQrRepo()

    // Insufficient cash tendered (1_000 < 40_000)
    val res = repo.settleOrderAsCashSale(cashierSession(), biz, "ord_fail", 1_000L)
    assertTrue(res is QrRepoResult.Error)
    val order = qrDb.qrOrderingDao().getOrder(biz, "ord_fail")!!
    assertEquals(QrPaymentStatus.UNPAID.name, order.paymentStatus)
    assertEquals(QrOrderStatus.SERVED.name, order.status)
    assertFalse(order.inventoryDeducted)
    assertEquals(10, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    assertEquals(0, countRows("SELECT COUNT(*) FROM sales WHERE businessId = ?", arrayOf(biz)))
  }

  @Test
  fun qrSettlement_concurrentRequestsAcrossTwoRepoInstances_exactOnce() = runBlocking {
    seedCatalogItem(stockQty = 10)
    seedQrOrder(orderId = "ord_conc", qty = 3)
    val sharedSaleRepo = buildSaleRepo()
    val repo1 = buildQrRepo(saleRepo = sharedSaleRepo, useDatabase = true)
    val repo2 = buildQrRepo(saleRepo = sharedSaleRepo, useDatabase = true)

    val results = (0 until 8).map { i ->
      async(Dispatchers.IO) {
        val target = if (i % 2 == 0) repo1 else repo2
        if (i == 7) {
          target.reconcilePendingSettlements(biz)
          null
        } else {
          target.settleOrderAsCashSale(cashierSession(), biz, "ord_conc", 60_000L)
        }
      }
    }.awaitAll().filterNotNull()

    assertTrue("All settlement calls must succeed idempotently", results.all { it is QrRepoResult.Success })
    val saleIds = results.map { (it as QrRepoResult.Success).value.saleResult.sale.saleId }.toSet()
    assertEquals("All callers must link to the exact same saleId", 1, saleIds.size)
    assertEquals(7, coreDb.catalogDao().getProductById(biz, "p_item")!!.stockQuantity)
    assertEquals(1, countRows("SELECT COUNT(*) FROM sales WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM payments WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM sync_outbox WHERE businessId = ?", arrayOf(biz)))
    assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_movements WHERE businessId = ?", arrayOf(biz)))
    val order = qrDb.qrOrderingDao().getOrder(biz, "ord_conc")!!
    assertEquals(QrPaymentStatus.PAID.name, order.paymentStatus)
    assertEquals(QrOrderStatus.COMPLETED.name, order.status)
    assertTrue(order.inventoryDeducted)
  }

  @Test
  fun qrSettlement_cancelledOrderRejected_andOutboxHasDeterministicIdempotencyKey() = runBlocking {
    seedCatalogItem(stockQty = 10)
    seedQrOrder(orderId = "ord_cancel", qty = 1, status = QrOrderStatus.CANCELLED.name)
    seedQrOrder(orderId = "ord_ok_outbox", qty = 1)
    val repo = buildQrRepo()

    val cancelRes = repo.settleOrderAsCashSale(cashierSession(), biz, "ord_cancel", 20_000L)
    assertTrue(cancelRes is QrRepoResult.Error)
    assertEquals(0, countRows("SELECT COUNT(*) FROM sales WHERE businessId = ?", arrayOf(biz)))

    val okRes = repo.settleOrderAsCashSale(cashierSession(), biz, "ord_ok_outbox", 20_000L)
    assertTrue(okRes is QrRepoResult.Success)
    val outboxCount = countRows(
      "SELECT COUNT(*) FROM sync_outbox WHERE businessId = ? AND entityId = ?",
      arrayOf(biz, (okRes as QrRepoResult.Success).value.saleResult.sale.saleId),
    )
    assertEquals(1, outboxCount)
  }

  // ==================== TASK 2: REPORTINGDAO PAYMENT QUERY PERFORMANCE ====================

  private suspend fun seedReportingFixture(saleCount: Int, shiftCount: Int) {
    val sales = ArrayList<LocalSaleEntity>(saleCount)
    val items = ArrayList<LocalSaleItemEntity>(saleCount * 2)
    val payments = ArrayList<LocalPaymentEntity>(saleCount + saleCount / 3)
    val shifts = ArrayList<LocalShiftEntity>(shiftCount)
    val windowStart = baseEpochMs

    for (shIdx in 0 until shiftCount) {
      val sStart = windowStart + shIdx * 100_000L
      val sEnd = sStart + 99_999L
      shifts.add(
        LocalShiftEntity(
          shiftId = "sh_$shIdx",
          localReference = "SHF-$shIdx",
          businessId = biz,
          cashierId = if (shIdx % 2 == 0) "csh_1" else "csh_2",
          cashierDisplayNameSnapshot = if (shIdx % 2 == 0) "Tigist" else "Dawit",
          sessionSource = "OWNER_AUTHENTICATED",
          status = "CLOSED",
          startedAtEpochMs = sStart,
          endedAtEpochMs = sEnd,
          updatedAtEpochMs = sEnd,
        ),
      )
    }

    for (i in 0 until saleCount) {
      val ts = windowStart + (i % (shiftCount * 100)) * 1_000L
      val cashierId = if ((i / 100) % 2 == 0) "csh_1" else "csh_2"
      val currency = if (i % 25 == 0) "USD" else "ETB"
      val grandTotal = 10_000L + (i % 7) * 500L
      val saleId = "sale_rpt_$i"
      val saleStatus = when (i % 10) {
        0 -> "ACCEPTED_BY_OWNER"
        1 -> "REJECTED_BY_OWNER"
        else -> "COMPLETED_LOCAL"
      }
      val syncStatus = when (i % 10) {
        0 -> "SYNCED"
        2 -> "PENDING"
        else -> "FAILED"
      }
      sales.add(
        LocalSaleEntity(
          saleId = saleId,
          idempotencyKey = "ik-rpt-$i",
          localReference = "LOC-RPT-$i",
          businessId = biz,
          cashierId = cashierId,
          cashierDisplayName = if (cashierId == "csh_1") "Tigist" else "Dawit",
          sessionSource = if (i == saleCount - 1) "DEBUG_LOCAL_PREVIEW" else "OWNER_AUTHENTICATED",
          createdAtEpochMs = ts,
          currencyCode = currency,
          currencyFractionDigits = 2,
          subtotalMinor = grandTotal,
          discountAmountMinor = 0L,
          discountLabel = null,
          taxableBaseMinor = grandTotal,
          taxAmountMinor = 0L,
          taxMode = null,
          taxRateBasisPoints = null,
          taxLabel = null,
          grandTotalMinor = grandTotal,
          roundingMode = "HALF_UP",
          saleStatus = saleStatus,
          syncStatus = if (i == saleCount - 2) "BLOCKED_DEBUG_PREVIEW" else syncStatus,
          isProvisionalReference = true,
          receiptCreatedAtEpochMs = ts,
          localReferenceLower = "loc-rpt-$i",
        ),
      )

      // 2 line items per sale (except sale 5 which has 0 items to test COALESCE edge case)
      if (i != 5) {
        items.add(
          LocalSaleItemEntity(
            saleItemId = "si_${i}_a",
            saleId = saleId,
            businessId = biz,
            productId = "p_${i % 10}",
            productNameSnapshot = "Item ${i % 10}",
            productCodeSnapshot = "C${i % 10}",
            categoryNameSnapshot = "Cat",
            configurationSummary = "",
            encodedSelectedOptions = "[]",
            quantity = (i % 3) + 1,
            unitPriceSnapshotMinor = 4_000L,
            lineSubtotalMinor = 4_000L * ((i % 3) + 1),
            discountAllocationMinor = 0L,
            taxAllocationMinor = 0L,
            finalLineTotalMinor = 4_000L * ((i % 3) + 1),
            isTaxable = false,
          ),
        )
        items.add(
          LocalSaleItemEntity(
            saleItemId = "si_${i}_b",
            saleId = saleId,
            businessId = biz,
            productId = "p_${(i + 1) % 10}",
            productNameSnapshot = "Item ${(i + 1) % 10}",
            productCodeSnapshot = "C${(i + 1) % 10}",
            categoryNameSnapshot = "Cat",
            configurationSummary = "",
            encodedSelectedOptions = "[]",
            quantity = 1,
            unitPriceSnapshotMinor = 2_000L,
            lineSubtotalMinor = 2_000L,
            discountAllocationMinor = 0L,
            taxAllocationMinor = 0L,
            finalLineTotalMinor = 2_000L,
            isTaxable = false,
          ),
        )
      }

      // Payment edge cases:
      // i == 3: zero payments; i % 3 == 0: split CASH + BANK_TRANSFER; i % 5 == 0: non-cash only;
      // i % 7 == 0: FAILED cash payment (must be ignored in cashSalesMinor)
      when {
        i == 3 -> Unit
        i % 3 == 0 -> {
          val cashPart = grandTotal / 2
          val bankPart = grandTotal - cashPart
          payments.add(LocalPaymentEntity("pay_${i}_c", saleId, biz, "CASH", cashPart, cashPart, 0L, currency, "COMPLETED_LOCAL", "PAY-${i}A", null, ts))
          payments.add(LocalPaymentEntity("pay_${i}_b", saleId, biz, "BANK_TRANSFER", bankPart, bankPart, 0L, currency, "COMPLETED_LOCAL", "PAY-${i}B", null, ts))
        }
        i % 5 == 0 -> {
          payments.add(LocalPaymentEntity("pay_${i}_t", saleId, biz, "TELEBIRR", grandTotal, grandTotal, 0L, currency, "COMPLETED_LOCAL", "PAY-${i}T", null, ts))
        }
        i % 7 == 0 -> {
          payments.add(LocalPaymentEntity("pay_${i}_f", saleId, biz, "CASH", grandTotal, 0L, 0L, currency, "FAILED", "PAY-${i}F", null, ts))
        }
        else -> {
          payments.add(LocalPaymentEntity("pay_${i}_c", saleId, biz, "CASH", grandTotal + 500L, grandTotal + 500L, 0L, currency, "COMPLETED_LOCAL", "PAY-${i}C", null, ts))
        }
      }
    }

    val db = coreDb.openHelper.writableDatabase
    db.beginTransaction()
    try {
      shifts.forEach { coreDb.staffShiftDao().insertShift(it) }
      sales.forEach { s ->
        db.execSQL(
          """
          INSERT INTO sales (
            saleId, idempotencyKey, localReference, businessId, cashierId, cashierDisplayName,
            sessionSource, createdAtEpochMs, currencyCode, currencyFractionDigits,
            subtotalMinor, discountAmountMinor, discountLabel, taxableBaseMinor, taxAmountMinor,
            taxMode, taxRateBasisPoints, taxLabel, grandTotalMinor, roundingMode,
            saleStatus, syncStatus, isProvisionalReference, receiptCreatedAtEpochMs, localReferenceLower
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          """.trimIndent(),
          arrayOf<Any?>(
            s.saleId, s.idempotencyKey, s.localReference, s.businessId, s.cashierId, s.cashierDisplayName,
            s.sessionSource, s.createdAtEpochMs, s.currencyCode, s.currencyFractionDigits,
            s.subtotalMinor, s.discountAmountMinor, s.discountLabel, s.taxableBaseMinor, s.taxAmountMinor,
            s.taxMode, s.taxRateBasisPoints, s.taxLabel, s.grandTotalMinor, s.roundingMode,
            s.saleStatus, s.syncStatus, 1, s.receiptCreatedAtEpochMs, s.localReferenceLower,
          ),
        )
      }
      items.forEach { it ->
        db.execSQL(
          """
          INSERT INTO sale_items (
            saleItemId, saleId, businessId, productId, productNameSnapshot, productCodeSnapshot,
            categoryNameSnapshot, configurationSummary, encodedSelectedOptions, quantity,
            unitPriceSnapshotMinor, lineSubtotalMinor, discountAllocationMinor, taxAllocationMinor,
            finalLineTotalMinor, isTaxable, isWeightBased
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
          """.trimIndent(),
          arrayOf<Any?>(
            it.saleItemId, it.saleId, it.businessId, it.productId, it.productNameSnapshot, it.productCodeSnapshot,
            it.categoryNameSnapshot, it.configurationSummary, it.encodedSelectedOptions, it.quantity,
            it.unitPriceSnapshotMinor, it.lineSubtotalMinor, it.discountAllocationMinor, it.taxAllocationMinor,
            it.finalLineTotalMinor, 0,
          ),
        )
      }
      payments.forEach { p ->
        db.execSQL(
          """
          INSERT INTO payments (
            paymentId, saleId, businessId, method, amountDueMinor, amountReceivedMinor,
            changeDueMinor, currencyCode, paymentStatus, localPaymentReference, providerReference, createdAtEpochMs
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          """.trimIndent(),
          arrayOf<Any?>(
            p.paymentId, p.saleId, p.businessId, p.method, p.amountDueMinor, p.amountReceivedMinor,
            p.changeDueMinor, p.currencyCode, p.paymentStatus, p.localPaymentReference, p.providerReference, p.createdAtEpochMs,
          ),
        )
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  private fun executeRows(sql: String, args: Array<Any?>): List<List<String?>> {
    val rows = ArrayList<List<String?>>()
    coreDb.openHelper.readableDatabase.query(SimpleSQLiteQuery(sql, args)).use { c ->
      while (c.moveToNext()) {
        rows.add((0 until c.columnCount).map { idx -> if (c.isNull(idx)) null else c.getString(idx) })
      }
    }
    return rows
  }

  @Test
  fun reportingDao_optimizedQueries_matchLegacyCorrelatedResults_andShiftWindowEdgeCase() = runBlocking {
    seedReportingFixture(saleCount = 240, shiftCount = 6)

    // Add a shift starting INSIDE the reporting window whose sale occurs AFTER endEpochMsExclusive
    val startMs = baseEpochMs
    val endExclusive = baseEpochMs + 250_000L
    val edgeShiftStart = endExclusive - 10_000L
    val edgeShiftEnd = endExclusive + 50_000L
    coreDb.staffShiftDao().insertShift(
      LocalShiftEntity("sh_edge", "SHF-EDGE", biz, "csh_1", "Tigist", "OWNER_AUTHENTICATED", "CLOSED", edgeShiftStart, edgeShiftEnd, edgeShiftEnd),
    )
    coreDb.openHelper.writableDatabase.execSQL(
      """
      INSERT INTO sales (
        saleId, idempotencyKey, localReference, businessId, cashierId, cashierDisplayName,
        sessionSource, createdAtEpochMs, currencyCode, currencyFractionDigits,
        subtotalMinor, discountAmountMinor, discountLabel, taxableBaseMinor, taxAmountMinor,
        taxMode, taxRateBasisPoints, taxLabel, grandTotalMinor, roundingMode,
        saleStatus, syncStatus, isProvisionalReference, receiptCreatedAtEpochMs, localReferenceLower
      ) VALUES ('sale_edge_after', 'ik-edge', 'LOC-EDGE', ?, 'csh_1', 'Tigist',
        'OWNER_AUTHENTICATED', ?, 'ETB', 2,
        15000, 0, NULL, 15000, 0, NULL, NULL, NULL, 15000, 'HALF_UP',
        'COMPLETED_LOCAL', 'PENDING', 1, ?, 'loc-edge')
      """.trimIndent(),
      arrayOf<Any?>(biz, endExclusive + 5_000L, endExclusive + 5_000L),
    )
    coreDb.openHelper.writableDatabase.execSQL(
      """
      INSERT INTO payments (
        paymentId, saleId, businessId, method, amountDueMinor, amountReceivedMinor,
        changeDueMinor, currencyCode, paymentStatus, localPaymentReference, providerReference, createdAtEpochMs
      ) VALUES ('pay_edge_after', 'sale_edge_after', ?, 'CASH', 15000, 15000, 0, 'ETB', 'COMPLETED_LOCAL', 'PAY-EDGE', NULL, ?)
      """.trimIndent(),
      arrayOf<Any?>(biz, endExclusive + 5_000L),
    )

    val dao = coreDb.reportingDao()

    // Verify period summary equivalence (ETB & USD)
    for (curr in listOf("ETB", "USD")) {
      val legacy = executeRows(
        bindNamedParams(LEGACY_PERIOD_SUMMARY_NAMED, mapOf("businessId" to biz, "currencyCode" to curr, "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive)),
        emptyArray(),
      )
      val opt = dao.getPeriodSummary(biz, curr, startMs, endExclusive)
      assertEquals(legacy[0][0]!!.toInt(), opt.transactionCount)
      assertEquals(legacy[0][1]!!.toLong(), opt.grossSalesMinor)
      assertEquals(legacy[0][2]!!.toLong(), opt.cashSalesMinor)
      assertEquals(legacy[0][3]!!.toInt(), opt.pendingSyncCount)
      assertEquals(legacy[0][4]!!.toInt(), opt.syncedCount)
      assertEquals(legacy[0][5]!!.toInt(), opt.rejectedSyncCount)
    }

    // Verify trend source rows equivalence
    val legacyTrend = executeRows(
      bindNamedParams(LEGACY_TREND_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 100)),
      emptyArray(),
    )
    val optTrend = dao.getTrendSourceRows(biz, "ETB", startMs, endExclusive, 100)
    assertEquals(legacyTrend.size, optTrend.size)
    legacyTrend.zip(optTrend).forEach { (l, o) ->
      assertEquals(l[0]!!.toLong(), o.createdAtEpochMs)
      assertEquals(l[1]!!.toLong(), o.grandTotalMinor)
      assertEquals(l[2]!!.toLong(), o.cashSalesMinor)
    }

    // Verify shift performance OFFSET page equivalence (including sh_edge spanning past endExclusive!)
    val legacyShift = executeRows(
      bindNamedParams(LEGACY_SHIFT_OFFSET_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 10, "offset" to 0)),
      emptyArray(),
    )
    val optShift = dao.getShiftPerformancePage(biz, "ETB", startMs, endExclusive, 10, 0)
    assertEquals(legacyShift.size, optShift.size)
    legacyShift.zip(optShift).forEach { (l, o) ->
      assertEquals(l[0], o.shiftId)
      assertEquals(l[7]!!.toInt(), o.transactionCount)
      assertEquals(l[8]!!.toLong(), o.grossSalesMinor)
      assertEquals("cashSalesMinor mismatch for shift ${o.shiftId}", l[9]!!.toLong(), o.cashSalesMinor)
    }
    val edgeRow = optShift.first { it.shiftId == "sh_edge" }
    assertTrue("Edge shift cashSalesMinor must include sale after endExclusive", edgeRow.cashSalesMinor >= 15_000L)

    // Verify shift performance KEYSET pagination equivalence
    val page1 = dao.getShiftPerformanceKeysetPage(biz, "ETB", startMs, endExclusive, null, "", 3)
    val last1 = page1.last()
    val page2 = dao.getShiftPerformanceKeysetPage(biz, "ETB", startMs, endExclusive, last1.startedAtEpochMs, last1.shiftId, 10)
    val combined = page1 + page2
    assertEquals(optShift.map { it.shiftId }, combined.map { it.shiftId })
    assertEquals(optShift.map { it.cashSalesMinor }, combined.map { it.cashSalesMinor })

    // Verify export query equivalence (zero payment, split MIXED, zero items, paymentReference)
    val legacyExport = executeRows(
      bindNamedParams(LEGACY_EXPORT_NAMED, mapOf("businessId" to biz, "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 300)),
      emptyArray(),
    )
    val optExport = dao.getTransactionsForExport(biz, startMs, endExclusive, 300)
    assertEquals(legacyExport.size, optExport.size)
    legacyExport.zip(optExport).forEach { (l, o) ->
      assertEquals(l[0], o.localReference)
      assertEquals(l[1], o.paymentReference)
      assertEquals(l[5], o.paymentMethod)
      assertEquals(l[6]!!.toInt(), o.itemCount)
      assertEquals(l[9]!!.toLong(), o.grandTotalMinor)
    }
    val noPayRow = optExport.first { it.localReference == "LOC-RPT-3" }
    assertEquals(null, noPayRow.paymentMethod)
    assertEquals(null, noPayRow.paymentReference)
    val mixedRow = optExport.first { it.localReference == "LOC-RPT-6" }
    assertEquals("MIXED", mixedRow.paymentMethod)
    val zeroItemRow = optExport.first { it.localReference == "LOC-RPT-5" }
    assertEquals(0, zeroItemRow.itemCount)
  }

  @Test
  fun reportingDao_explainQueryPlan_hasZeroCorrelatedSubqueries() = runBlocking {
    val startMs = baseEpochMs
    val endExclusive = baseEpochMs + 10_000_000L

    val optimizedPlans = linkedMapOf(
      "PERIOD_SUMMARY_QUERY" to explainQueryPlan(
        bindNamedParams(ReportingDao.PERIOD_SUMMARY_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive)),
        emptyArray(),
      ),
      "TREND_SOURCE_ROWS_QUERY" to explainQueryPlan(
        bindNamedParams(ReportingDao.TREND_SOURCE_ROWS_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 500)),
        emptyArray(),
      ),
      "CASHIER_PERFORMANCE_QUERY" to explainQueryPlan(
        bindNamedParams(ReportingDao.CASHIER_PERFORMANCE_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 50, "offset" to 0)),
        emptyArray(),
      ),
      "SHIFT_PERFORMANCE_PAGE_QUERY" to explainQueryPlan(
        bindNamedParams(ReportingDao.SHIFT_PERFORMANCE_PAGE_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 50, "offset" to 0)),
        emptyArray(),
      ),
      "SHIFT_PERFORMANCE_KEYSET_QUERY" to explainQueryPlan(
        bindNamedParams(ReportingDao.SHIFT_PERFORMANCE_KEYSET_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "beforeStartedAtEpochMs" to null, "beforeShiftId" to "", "limit" to 50)),
        emptyArray(),
      ),
      "TRANSACTIONS_FOR_EXPORT_QUERY" to explainQueryPlan(
        bindNamedParams(ReportingDao.TRANSACTIONS_FOR_EXPORT_QUERY, mapOf("businessId" to biz, "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 500)),
        emptyArray(),
      ),
    )

    val legacyPlans = linkedMapOf(
      "LEGACY_PERIOD_SUMMARY" to explainQueryPlan(
        bindNamedParams(LEGACY_PERIOD_SUMMARY_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive)),
        emptyArray(),
      ),
      "LEGACY_TREND" to explainQueryPlan(
        bindNamedParams(LEGACY_TREND_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 500)),
        emptyArray(),
      ),
      "LEGACY_SHIFT_OFFSET" to explainQueryPlan(
        bindNamedParams(LEGACY_SHIFT_OFFSET_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 50, "offset" to 0)),
        emptyArray(),
      ),
      "LEGACY_EXPORT" to explainQueryPlan(
        bindNamedParams(LEGACY_EXPORT_NAMED, mapOf("businessId" to biz, "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 500)),
        emptyArray(),
      ),
    )

    legacyPlans.forEach { (name, plan) ->
      println("EQP_$name: ${plan.joinToString(" | ")}")
    }
    optimizedPlans.forEach { (name, plan) ->
      println("EQP_OPT_$name: ${plan.joinToString(" | ")}")
      val correlatedLines = plan.filter { it.contains("CORRELATED", ignoreCase = true) }
      assertTrue("$name still contains CORRELATED subquery: $correlatedLines", correlatedLines.isEmpty())
    }
  }

  @Test
  fun reportingDao_benchmarkBeforeVsAfter_onRealisticDataset() = runBlocking {
    seedReportingFixture(saleCount = 3_000, shiftCount = 120)
    val startMs = baseEpochMs
    val endExclusive = baseEpochMs + 20_000_000L

    fun timeMedianMs(runs: Int = 5, block: () -> Int): Pair<Long, Int> {
      block() // warmup
      var lastCount = 0
      val samples = (0 until runs).map {
        val t0 = System.nanoTime()
        lastCount = block()
        (System.nanoTime() - t0) / 1_000_000L
      }.sorted()
      return samples[samples.size / 2] to lastCount
    }

    val dao = coreDb.reportingDao()
    val checks = listOf(
      Triple(
        "getPeriodSummary",
        bindNamedParams(LEGACY_PERIOD_SUMMARY_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive)),
        bindNamedParams(ReportingDao.PERIOD_SUMMARY_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive)),
      ),
      Triple(
        "getTrendSourceRows(1000)",
        bindNamedParams(LEGACY_TREND_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 1000)),
        bindNamedParams(ReportingDao.TREND_SOURCE_ROWS_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 1000)),
      ),
      Triple(
        "getShiftPerformancePage(50)",
        bindNamedParams(LEGACY_SHIFT_OFFSET_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 50, "offset" to 20)),
        bindNamedParams(ReportingDao.SHIFT_PERFORMANCE_PAGE_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 50, "offset" to 20)),
      ),
      Triple(
        "getShiftPerformanceKeysetPage(50)",
        bindNamedParams(LEGACY_SHIFT_KEYSET_NAMED, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "beforeStartedAtEpochMs" to null, "beforeShiftId" to "", "limit" to 50)),
        bindNamedParams(ReportingDao.SHIFT_PERFORMANCE_KEYSET_QUERY, mapOf("businessId" to biz, "currencyCode" to "ETB", "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "beforeStartedAtEpochMs" to null, "beforeShiftId" to "", "limit" to 50)),
      ),
      Triple(
        "getTransactionsForExport(1000)",
        bindNamedParams(LEGACY_EXPORT_NAMED, mapOf("businessId" to biz, "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 1000)),
        bindNamedParams(ReportingDao.TRANSACTIONS_FOR_EXPORT_QUERY, mapOf("businessId" to biz, "startEpochMs" to startMs, "endEpochMsExclusive" to endExclusive, "limit" to 1000)),
      ),
    )

    for ((label, beforeSql, afterSql) in checks) {
      val (beforeMs, beforeRows) = timeMedianMs { executeRows(beforeSql, emptyArray()).size }
      val (afterMs, afterRows) = timeMedianMs { executeRows(afterSql, emptyArray()).size }
      assertEquals("Row count mismatch for $label", beforeRows, afterRows)
      println("BENCH_REPORTING $label rows=$afterRows before_ms=$beforeMs after_ms=$afterMs")
    }

    // Smoke-check Room DAO methods directly against the 3,000-sale dataset
    val summary = dao.getPeriodSummary(biz, "ETB", startMs, endExclusive)
    assertTrue(summary.transactionCount > 2_500)
    assertTrue(summary.cashSalesMinor > 0L)
    assertEquals(1000, dao.getTrendSourceRows(biz, "ETB", startMs, endExclusive, 1000).size)
    assertEquals(50, dao.getShiftPerformancePage(biz, "ETB", startMs, endExclusive, 50, 20).size)
    assertEquals(50, dao.getShiftPerformanceKeysetPage(biz, "ETB", startMs, endExclusive, null, "", 50).size)
    assertEquals(1000, dao.getTransactionsForExport(biz, startMs, endExclusive, 1000).size)
  }

  private fun bindNamedParams(sql: String, params: Map<String, Any?>): String {
    var out = sql
    params.entries.sortedByDescending { it.key.length }.forEach { (k, v) ->
      val literal = when (v) {
        null -> "NULL"
        is String -> "'${v.replace("'", "''")}'"
        is Number -> v.toString()
        else -> "'$v'"
      }
      out = out.replace(":$k", literal)
    }
    return out
  }

  companion object {
    private const val LEGACY_PERIOD_SUMMARY_NAMED = """
      SELECT
        COUNT(*) AS transactionCount,
        COALESCE(SUM(s.grandTotalMinor), 0) AS grossSalesMinor,
        COALESCE(SUM(MIN(COALESCE(
          (SELECT SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END)
           FROM payments pc WHERE pc.businessId = s.businessId AND pc.saleId = s.saleId),
          0
        ), MAX(COALESCE(s.grandTotalMinor, 0), 0))), 0) AS cashSalesMinor,
        COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0) AS pendingSyncCount,
        COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0) AS syncedCount,
        COALESCE(SUM(CASE WHEN s.saleStatus = 'REJECTED_BY_OWNER' THEN 1 ELSE 0 END), 0) AS rejectedSyncCount
      FROM sales s
      WHERE s.businessId = :businessId
        AND s.currencyCode = :currencyCode
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
        AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
    """

    private const val LEGACY_TREND_NAMED = """
      SELECT
        s.createdAtEpochMs, s.grandTotalMinor,
        MIN(COALESCE(
          (SELECT SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END)
           FROM payments pc WHERE pc.businessId = s.businessId AND pc.saleId = s.saleId),
          0
        ), MAX(COALESCE(s.grandTotalMinor, 0), 0))
      FROM sales s
      WHERE s.businessId = :businessId
        AND s.currencyCode = :currencyCode
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
        AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      ORDER BY s.createdAtEpochMs ASC, s.saleId ASC
      LIMIT :limit
    """

    private const val LEGACY_SHIFT_OFFSET_NAMED = """
      SELECT
        sh.shiftId, sh.localReference, sh.cashierId, sh.cashierDisplayNameSnapshot,
        sh.status, sh.startedAtEpochMs, sh.endedAtEpochMs,
        COUNT(s.saleId), COALESCE(SUM(s.grandTotalMinor), 0),
        COALESCE(SUM(CASE WHEN s.saleId IS NULL THEN 0 ELSE MIN(COALESCE(
          (SELECT SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END)
           FROM payments pc WHERE pc.businessId = s.businessId AND pc.saleId = s.saleId),
          0
        ), MAX(COALESCE(s.grandTotalMinor, 0), 0)) END), 0),
        COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0)
      FROM (
        SELECT * FROM cashier_shifts
        WHERE businessId = :businessId
          AND sessionSource = 'OWNER_AUTHENTICATED'
          AND (:startEpochMs IS NULL OR startedAtEpochMs >= :startEpochMs)
          AND (:endEpochMsExclusive IS NULL OR startedAtEpochMs < :endEpochMsExclusive)
        ORDER BY startedAtEpochMs DESC, shiftId DESC
        LIMIT :limit OFFSET :offset
      ) sh
      LEFT JOIN sales s
        ON s.businessId = sh.businessId
        AND s.cashierId = sh.cashierId
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.currencyCode = :currencyCode
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND s.createdAtEpochMs >= sh.startedAtEpochMs
        AND (sh.endedAtEpochMs IS NULL OR s.createdAtEpochMs <= sh.endedAtEpochMs)
      GROUP BY sh.shiftId
      ORDER BY sh.startedAtEpochMs DESC, sh.shiftId DESC
    """

    private const val LEGACY_SHIFT_KEYSET_NAMED = """
      SELECT
        sh.shiftId, sh.localReference, sh.cashierId, sh.cashierDisplayNameSnapshot,
        sh.status, sh.startedAtEpochMs, sh.endedAtEpochMs,
        COUNT(s.saleId), COALESCE(SUM(s.grandTotalMinor), 0),
        COALESCE(SUM(CASE WHEN s.saleId IS NULL THEN 0 ELSE MIN(COALESCE(
          (SELECT SUM(CASE WHEN pc.method = 'CASH' AND pc.paymentStatus = 'COMPLETED_LOCAL' THEN MAX(pc.amountDueMinor, 0) ELSE 0 END)
           FROM payments pc WHERE pc.businessId = s.businessId AND pc.saleId = s.saleId),
          0
        ), MAX(COALESCE(s.grandTotalMinor, 0), 0)) END), 0),
        COALESCE(SUM(CASE WHEN s.syncStatus IN ('PENDING', 'IN_PROGRESS', 'FAILED') THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN s.saleStatus = 'ACCEPTED_BY_OWNER' AND s.syncStatus = 'SYNCED' THEN 1 ELSE 0 END), 0)
      FROM (
        SELECT * FROM cashier_shifts
        WHERE businessId = :businessId
          AND sessionSource = 'OWNER_AUTHENTICATED'
          AND (:startEpochMs IS NULL OR startedAtEpochMs >= :startEpochMs)
          AND (:endEpochMsExclusive IS NULL OR startedAtEpochMs < :endEpochMsExclusive)
          AND (:beforeStartedAtEpochMs IS NULL OR startedAtEpochMs < :beforeStartedAtEpochMs OR (startedAtEpochMs = :beforeStartedAtEpochMs AND shiftId < :beforeShiftId))
        ORDER BY startedAtEpochMs DESC, shiftId DESC
        LIMIT :limit
      ) sh
      LEFT JOIN sales s
        ON s.businessId = sh.businessId
        AND s.cashierId = sh.cashierId
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.currencyCode = :currencyCode
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND s.createdAtEpochMs >= sh.startedAtEpochMs
        AND (sh.endedAtEpochMs IS NULL OR s.createdAtEpochMs <= sh.endedAtEpochMs)
      GROUP BY sh.shiftId
      ORDER BY sh.startedAtEpochMs DESC, sh.shiftId DESC
    """

    private const val LEGACY_EXPORT_NAMED = """
      SELECT
        s.localReference,
        (SELECT MIN(pr.localPaymentReference) FROM payments pr WHERE pr.businessId = s.businessId AND pr.saleId = s.saleId),
        s.createdAtEpochMs, s.cashierId, s.cashierDisplayName,
        (SELECT CASE WHEN COUNT(DISTINCT pf.method) = 1 THEN MIN(pf.method) WHEN COUNT(DISTINCT pf.method) > 1 THEN 'MIXED' ELSE NULL END FROM payments pf WHERE pf.businessId = s.businessId AND pf.saleId = s.saleId),
        COALESCE((SELECT SUM(si.quantity) FROM sale_items si WHERE si.businessId = s.businessId AND si.saleId = s.saleId), 0),
        s.subtotalMinor, s.discountAmountMinor, s.grandTotalMinor,
        s.currencyCode, s.currencyFractionDigits, s.saleStatus, s.syncStatus
      FROM sales s
      WHERE s.businessId = :businessId
        AND s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')
        AND s.sessionSource = 'OWNER_AUTHENTICATED'
        AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'
        AND (:startEpochMs IS NULL OR s.createdAtEpochMs >= :startEpochMs)
        AND (:endEpochMsExclusive IS NULL OR s.createdAtEpochMs < :endEpochMsExclusive)
      ORDER BY s.createdAtEpochMs DESC, s.saleId DESC
      LIMIT :limit
    """
  }
}
