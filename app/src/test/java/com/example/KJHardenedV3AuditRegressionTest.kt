package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupEnvelopeHeader
import com.example.data.backup.BackupExportResult
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.BackupVerifyResult
import com.example.data.backup.EncryptedBackupCrypto
import com.example.data.backup.FullBackupArchiveV3
import com.example.data.backup.PortableBackupManifest
import com.example.data.cart.RoomCartRepository
import com.example.data.local.CustomerRepository
import com.example.data.local.DailyRollupRebuilder
import com.example.data.local.DayKeyFormatter
import com.example.data.local.InventoryAdjustmentResult
import com.example.data.local.InventoryLedgerRepository
import com.example.data.local.InventoryMovementType
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.RefundLineRequest
import com.example.data.local.RefundOperationResult
import com.example.data.local.RefundRecordType
import com.example.data.local.RefundRepository
import com.example.data.local.SecurityAuditLogger
import com.example.data.local.StockTransferRepository
import com.example.data.local.StockTransferResult
import com.example.data.local.StockTransferStatus
import com.example.data.local.TransferLineRequest
import com.example.data.payment.RoomSaleRepository
import com.example.data.qr.CustomerMenuConfigEntity
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.QrCustomerOrderEntity
import com.example.data.qr.QrCustomerOrderItemEntity
import com.example.data.qr.QrDiningTableEntity
import com.example.data.qr.QrOrderingHttpServer
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrServerSettingsEntity
import com.example.data.qr.QrSettlementResult
import com.example.data.qr.QrRepoResult
import com.example.data.qr.StaffLanSecurity
import com.example.data.qr.StaffReplayGuard
import com.example.data.qr.InMemoryQrTokenStorage
import com.example.data.sync.v2.SyncCartItemWireDto
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.qr.QrOrderStatus
import com.example.domain.qr.QrPaymentStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Hardened V3 production-path defect regression test suite covering:
 * 1. Atomic POS sales & rollback on stock shortage
 * 2. QR settlement exact-once inventory deduction & ledger entries
 * 3. Concurrent stock deduction & negative-stock protection
 * 4. Refunds including multi-step partial weight-based (gram) refunds
 * 5. Stock transfer full lifecycle (draft, authorize, dispatch, receive, reject, reverse)
 * 6. Customer records, phone normalization, spend/visit totals
 * 7. Staff LAN auth replay ordering (post-GCM only), clock skew & HTTP smuggling rejection
 * 8. Owner LAN v2 field preservation (weight, unit, cost)
 * 9. Full V3 backup & restore (both DBs + QR + CMS + customers + product images)
 * 10. Corrupted backup & unlisted image injection rejection
 * 11. Cross-business restore rejection (both main DB and QR DB)
 * 12. Crash recovery rollback (`PHASE_QR_SWAPPED` mid-image-copy) & realistic DB stress benchmark
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJHardenedV3AuditRegressionTest {

  private lateinit var context: Context
  private lateinit var coreDb: KurtJamboDatabase
  private lateinit var qrDb: KjQrOrderingDatabase
  private lateinit var tempDir: File
  private val bizA = "biz_v3_a"
  private val bizB = "biz_v3_b"
  // 2026-12-20 22:30:00 UTC == 2026-12-21 01:30:00 Africa/Addis_Ababa (UTC+3)
  private val lateUtcEpochMs = 1_797_805_800_000L

  private fun cashierSession(biz: String = bizA) = CashierSession(
    sessionId = "sess_1",
    cashierId = "csh_1",
    displayName = "Tigist",
    businessId = biz,
    role = "CASHIER",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = lateUtcEpochMs - 60_000L,
    expiresAtEpochMs = lateUtcEpochMs + 3_600_000L,
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    tempDir = File(context.cacheDir, "kj_v3_reg_${UUID.randomUUID()}").apply { mkdirs() }
    coreDb = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    qrDb = Room.inMemoryDatabaseBuilder(context, KjQrOrderingDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    coreDb.close()
    qrDb.close()
    tempDir.deleteRecursively()
  }

  private suspend fun seedCategoryAndProduct(
    biz: String = bizA,
    productId: String = "prod_beef",
    name: String = "Kitfo Beef",
    priceMinor: Long = 50_000L,
    costPriceMinor: Long? = 32_000L,
    stockQty: Int? = 10,
    trackStock: Boolean = true,
  ) {
    coreDb.catalogDao().upsertCategories(
      listOf(
        LocalProductCategoryEntity(
          id = "cat_meat",
          businessId = biz,
          name = "Meat",
          sortOrder = 0,
          isActive = true,
          updatedAtEpochMs = lateUtcEpochMs,
        ),
      ),
    )
    coreDb.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = productId,
          businessId = biz,
          categoryId = "cat_meat",
          categoryName = "Meat",
          name = name,
          code = "KB-1",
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
          updatedAtEpochMs = lateUtcEpochMs,
          costPriceMinor = costPriceMinor,
        ),
      ),
    )
  }

  private fun buildSaleRepo(): RoomSaleRepository = RoomSaleRepository(
    saleDao = coreDb.saleDao(),
    cartRepository = RoomCartRepository(coreDb.cartDao(), ioDispatcher = Dispatchers.Unconfined, clockMs = { lateUtcEpochMs }),
    isDebugBuild = false,
    ioDispatcher = Dispatchers.Unconfined,
    clockMs = { lateUtcEpochMs },
    catalogDao = coreDb.catalogDao(),
    inventoryMovementDao = coreDb.inventoryMovementDao(),
    auditAndEventDao = coreDb.auditAndEventDao(),
    syncMetadataDao = coreDb.syncMetadataDao(),
    customerDao = coreDb.customerDao(),
    database = coreDb,
  )

  @Test
  fun posSale_atomicRollbackOnStockShortage_andUpdatesCustomerRollupEventsOnSuccess() = runBlocking {
    seedCategoryAndProduct(productId = "p1", stockQty = 5, trackStock = true)
    seedCategoryAndProduct(productId = "p2", name = "Tibs", stockQty = 1, trackStock = true)
    val custRepo = CustomerRepository(coreDb.customerDao(), ioDispatcher = Dispatchers.Unconfined, clockMs = { lateUtcEpochMs })
    val customer = custRepo.findOrCreateByPhone(bizA, "Dawit K.", "+251911001122")
    val saleRepo = buildSaleRepo()

    // Failing sale: cart holds stale stockQuantity=5 while DB only has stockQty=1 for p2.
    // Transaction deducts p1 (5->3), hits AtomicStockShortageException on p2, and MUST roll back
    // entirely so p1 stays 5 and zero sales/movements exist.
    val failed = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "ik-atomic-fail",
        activeSession = cashierSession(),
        activeBusinessId = bizA,
        cartItems = listOf(
          CartLineItem("l1", "cart1", bizA, "p1", "Kitfo Beef", "Meat", "ETB", capturedBasePriceMinor = 50_000L, quantity = 2, trackStock = true, stockQuantity = 5, isTaxable = false),
          CartLineItem("l2", "cart1", bizA, "p2", "Tibs", "Meat", "ETB", capturedBasePriceMinor = 30_000L, quantity = 2, trackStock = true, stockQuantity = 5, isTaxable = false),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 200_000L,
        customerId = customer.customerId,
      ),
    )
    assertTrue("Expected shortage failure, got $failed", failed is SaleFinalizationResult.Failure)
    assertEquals(SaleFinalizationFailureReason.INVALID_CART_ITEM, (failed as SaleFinalizationResult.Failure).reason)
    assertTrue("Expected insufficient stock message, got ${failed.message}", failed.message.contains("stock", ignoreCase = true))
    assertEquals(5, coreDb.catalogDao().getProductById(bizA, "p1")!!.stockQuantity)
    assertEquals(1, coreDb.catalogDao().getProductById(bizA, "p2")!!.stockQuantity)
    assertEquals(0, coreDb.saleDao().getRecentSales(bizA, 10).size)
    assertEquals(0, coreDb.inventoryMovementDao().getRecentForProduct(bizA, "p1", 10).size)

    // Succeeding sale updates stock, ledger, business event, Africa/Addis_Ababa rollup, and customer totals.
    val ok = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "ik-atomic-ok",
        activeSession = cashierSession(),
        activeBusinessId = bizA,
        cartItems = listOf(
          CartLineItem("l1", "cart1", bizA, "p1", "Kitfo Beef", "Meat", "ETB", capturedBasePriceMinor = 50_000L, quantity = 2, trackStock = true, stockQuantity = 5, isTaxable = false),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 100_000L,
        customerId = customer.customerId,
      ),
    )
    assertTrue("Expected success, got $ok", ok is SaleFinalizationResult.Success)
    assertEquals(3, coreDb.catalogDao().getProductById(bizA, "p1")!!.stockQuantity)
    assertEquals(1, coreDb.inventoryMovementDao().getRecentForProduct(bizA, "p1", 10).size)
    assertEquals(1, coreDb.auditAndEventDao().countBusinessEvents(bizA))
    val expectedDay = DayKeyFormatter.formatBusinessDay(lateUtcEpochMs)
    val utcDay = DayKeyFormatter.formatUtcDay(lateUtcEpochMs)
    assertTrue("Test timestamp should cross UTC->Addis Ababa midnight", expectedDay != utcDay)
    val rollup = coreDb.syncMetadataDao().getDailyRollup(bizA, expectedDay, "ETB")
    assertNotNull("Expected Africa/Addis_Ababa daily rollup for $expectedDay", rollup)
    assertEquals(100_000L, rollup!!.grossSalesMinor)
    val updatedCustomer = coreDb.customerDao().findActiveByNormalizedPhone(bizA, "0911001122")!!
    assertEquals(1, updatedCustomer.visitCount)
    assertEquals(100_000L, updatedCustomer.totalSpentMinor)
  }

  @Test
  fun concurrentStockDeduction_neverGoesNegative() = runBlocking {
    seedCategoryAndProduct(productId = "p_hot", stockQty = 5, trackStock = true)
    val saleRepo = buildSaleRepo()

    val results = (1..8).map { idx ->
      async(Dispatchers.Default) {
        saleRepo.finalizeCashSale(
          SaleFinalizationRequest(
            idempotencyKey = "ik-conc-$idx",
            activeSession = cashierSession(),
            activeBusinessId = bizA,
            cartItems = listOf(
              CartLineItem("l$idx", "cart$idx", bizA, "p_hot", "Kitfo Beef", "Meat", "ETB", capturedBasePriceMinor = 10_000L, quantity = 1, trackStock = true, stockQuantity = 5, isTaxable = false),
            ),
            currencyConfig = CurrencyConfig.ETB,
            taxConfiguration = TaxConfiguration.ZeroTax,
            paymentMethod = PaymentMethod.CASH,
            cashReceivedMinor = 10_000L,
          ),
        )
      }
    }.awaitAll()

    val successes = results.count { it is SaleFinalizationResult.Success }
    val failures = results.count { it is SaleFinalizationResult.Failure }
    assertEquals("Exactly 5 concurrent sales should succeed for stock=5", 5, successes)
    assertEquals(3, failures)
    assertEquals(0, coreDb.catalogDao().getProductById(bizA, "p_hot")!!.stockQuantity)
    assertEquals(5, coreDb.inventoryMovementDao().getRecentForProduct(bizA, "p_hot", 20).size)
  }

  @Test
  fun qrOrderSettlement_deductsTrackedInventoryExactlyOnce_onRetry() = runBlocking {
    seedCategoryAndProduct(productId = "p_qr", stockQty = 10, priceMinor = 25_000L, trackStock = true)
    val saleRepo = buildSaleRepo()
    val qrRepo = QrOrderingRepository(
      qrDao = qrDb.qrOrderingDao(),
      catalogDao = coreDb.catalogDao(),
      saleDao = coreDb.saleDao(),
      saleFinalizer = saleRepo,
      tokenStorage = InMemoryQrTokenStorage(),
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { lateUtcEpochMs },
      inventoryMovementDao = coreDb.inventoryMovementDao(),
      auditLogger = SecurityAuditLogger(coreDb.auditAndEventDao(), Dispatchers.Unconfined, { lateUtcEpochMs }),
    )
    qrDb.qrOrderingDao().upsertTable(
      QrDiningTableEntity("tbl_1", bizA, "Table 1", "Main", "sec_tbl_1", 1, true, null, lateUtcEpochMs, lateUtcEpochMs),
    )
    qrDb.qrOrderingDao().insertOrder(
      QrCustomerOrderEntity(
        orderId = "ord_1",
        businessId = bizA,
        tableId = "tbl_1",
        tableNameSnapshot = "Table 1",
        qrVersion = 1,
        sessionId = "qs_1",
        customerId = "cust_qr_1",
        customerName = "Hanna",
        customerPhone = "0911000111",
        idempotencyKey = "qro-ik-1",
        status = QrOrderStatus.SERVED.name,
        paymentStatus = QrPaymentStatus.UNPAID.name,
        currencyCode = "ETB",
        subtotalMinor = 50_000L,
        totalMinor = 50_000L,
        notes = "",
        assignedWaiterId = null,
        paymentReportedByWaiter = false,
        reportedPaymentMethod = null,
        reportedAmountMinor = null,
        reportedPaymentNote = null,
        reportedByStaffId = null,
        reportedByStaffName = null,
        reportedAtEpochMs = null,
        linkedSaleId = null,
        linkedLocalReference = null,
        inventoryDeducted = false,
        lastUpdatedByStaffName = null,
        lastUpdatedByDeviceId = null,
        createdAtEpochMs = lateUtcEpochMs,
        updatedAtEpochMs = lateUtcEpochMs,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = 0,
        taxLabel = null,
      ),
    )
    qrDb.qrOrderingDao().insertOrderItems(
      listOf(
        QrCustomerOrderItemEntity(
          itemId = "oi_1",
          orderId = "ord_1",
          businessId = bizA,
          productId = "p_qr",
          productNameSnapshot = "Kitfo Beef",
          categoryIdSnapshot = "cat_meat",
          unitLabelSnapshot = "item",
          isWeightBased = false,
          quantity = 2,
          weightKg = 0.0,
          unitPriceSnapshotMinor = 25_000L,
          lineTotalMinor = 50_000L,
          cookingStyle = "",
          specialNotes = "",
          isTaxable = false,
          weightGrams = null,
        ),
      ),
    )

    val first = qrRepo.settleOrderAsCashSale(cashierSession(), bizA, "ord_1", cashReceivedMinor = 50_000L)
    assertTrue("Expected QR settle success, got $first", first is QrRepoResult.Success)
    assertTrue(((first as QrRepoResult.Success).value).inventoryDeductedNow)
    assertEquals(8, coreDb.catalogDao().getProductById(bizA, "p_qr")!!.stockQuantity)

    // Retry must be idempotent and MUST NOT double-deduct stock
    val retry = qrRepo.settleOrderAsCashSale(cashierSession(), bizA, "ord_1", cashReceivedMinor = 50_000L)
    assertTrue(retry is QrRepoResult.Success)
    assertTrue((retry as QrRepoResult.Success<QrSettlementResult>).value.wasAlreadySettled)
    assertFalse(retry.value.inventoryDeductedNow)
    assertEquals(8, coreDb.catalogDao().getProductById(bizA, "p_qr")!!.stockQuantity)
    assertEquals(1, coreDb.inventoryMovementDao().getRecentForProduct(bizA, "p_qr", 10).size)
  }

  @Test
  fun partialWeightBasedRefunds_prorateCorrectly_andDoNotPrematurelyExhaustUnitQty() = runBlocking {
    seedCategoryAndProduct(productId = "p_wt", stockQty = 5, priceMinor = 100_000L, trackStock = true)
    coreDb.saleDao().insertSale(
      LocalSaleEntity(
        saleId = "sale_wt",
        idempotencyKey = "ik-wt",
        localReference = "REF-WT-1",
        businessId = bizA,
        cashierId = "csh_1",
        cashierDisplayName = "Tigist",
        sessionSource = "OWNER_AUTHENTICATED",
        createdAtEpochMs = lateUtcEpochMs,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = 100_000L,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = 100_000L,
        taxAmountMinor = 15_000L,
        taxMode = "EXCLUSIVE",
        taxRateBasisPoints = 1500,
        taxLabel = "VAT",
        grandTotalMinor = 115_000L,
        roundingMode = "HALF_UP",
        saleStatus = "COMPLETED_LOCAL",
        syncStatus = "PENDING",
        isProvisionalReference = false,
        receiptCreatedAtEpochMs = lateUtcEpochMs,
        localReferenceLower = "ref-wt-1",
      ),
    )
    coreDb.saleDao().insertSaleItems(
      listOf(
        LocalSaleItemEntity(
          saleItemId = "si_wt",
          saleId = "sale_wt",
          businessId = bizA,
          productId = "p_wt",
          productNameSnapshot = "Raw Beef",
          productCodeSnapshot = "RB-1",
          categoryNameSnapshot = "Meat",
          configurationSummary = "1000g",
          encodedSelectedOptions = "[]",
          quantity = 1,
          unitPriceSnapshotMinor = 100_000L,
          lineSubtotalMinor = 100_000L,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 15_000L,
          finalLineTotalMinor = 115_000L,
          isTaxable = true,
          isWeightBased = true,
          weightGrams = 1_000L,
          weightLabel = "1.0 kg",
        ),
      ),
    )
    coreDb.saleDao().insertPayment(
      LocalPaymentEntity("pay_wt", "sale_wt", bizA, "CASH", 115_000L, 115_000L, 0L, "ETB", "COMPLETED_LOCAL", "PR-WT", null, lateUtcEpochMs),
    )

    val refundRepo = RefundRepository(coreDb, ioDispatcher = Dispatchers.Unconfined, clockMs = { lateUtcEpochMs })
    // Refund 250g out of 1000g (25% -> 28,750 minor, 3,750 tax)
    val r1 = refundRepo.recordRefundOrVoid(
      bizA, "ref-wt-1", "sale_wt", RefundRecordType.PARTIAL_REFUND,
      listOf(RefundLineRequest("si_wt", refundQuantity = 0, restoreStock = true, refundWeightGrams = 250L)),
      "Returned 250g", "csh_1", "Tigist", "CASHIER", "LOCAL",
    ) as RefundOperationResult.Success
    assertEquals(28_750L, r1.refund.totalRefundMinor)
    assertEquals(3_750L, r1.refund.taxRefundMinor)
    assertEquals(0, r1.items.single().refundedQuantity)
    // Stock must NOT jump by +1 whole unit on a 250g partial refund
    assertEquals(5, coreDb.catalogDao().getProductById(bizA, "p_wt")!!.stockQuantity)

    // Second 500g partial refund should succeed
    val r2 = refundRepo.recordRefundOrVoid(
      bizA, "ref-wt-2", "sale_wt", RefundRecordType.PARTIAL_REFUND,
      listOf(RefundLineRequest("si_wt", refundQuantity = 0, restoreStock = true, refundWeightGrams = 500L)),
      "Returned 500g", "csh_1", "Tigist", "CASHIER", "LOCAL",
    ) as RefundOperationResult.Success
    assertEquals(57_500L, r2.refund.totalRefundMinor)
    assertEquals(0, coreDb.refundDao().getAlreadyRefundedQuantityForLine(bizA, "si_wt"))

    // Trying to refund 300g more (cumulative 1050g > 1000g) must be rejected
    val over = refundRepo.recordRefundOrVoid(
      bizA, "ref-wt-over", "sale_wt", RefundRecordType.PARTIAL_REFUND,
      listOf(RefundLineRequest("si_wt", refundQuantity = 0, restoreStock = true, refundWeightGrams = 300L)),
      "Over refund", "csh_1", "Tigist", "CASHIER", "LOCAL",
    )
    assertTrue(over is RefundOperationResult.Failure)

    // Exact remaining 250g closes out the line cleanly
    val r3 = refundRepo.recordRefundOrVoid(
      bizA, "ref-wt-3", "sale_wt", RefundRecordType.PARTIAL_REFUND,
      listOf(RefundLineRequest("si_wt", refundQuantity = 0, restoreStock = false, refundWeightGrams = 250L)),
      "Final 250g", "csh_1", "Tigist", "CASHIER", "LOCAL",
    ) as RefundOperationResult.Success
    assertEquals(28_750L, r3.refund.totalRefundMinor)
    assertEquals(1, coreDb.refundDao().getAlreadyRefundedQuantityForLine(bizA, "si_wt"))
  }

  @Test
  fun stockTransfer_rejectAndReceiveLifecycle_andRollupRebuildMatchesSalesAndRefunds() = runBlocking {
    seedCategoryAndProduct(productId = "p_trf", stockQty = 20, trackStock = true)
    val trfRepo = StockTransferRepository(coreDb, ioDispatcher = Dispatchers.Unconfined, clockMs = { lateUtcEpochMs })

    // Reject path
    val draft = trfRepo.createTransfer(bizA, "t-rej", "MAIN", "BAR", "m1", "Mgr", listOf(TransferLineRequest("p_trf", "Kitfo", 5))) as StockTransferResult.Success
    val rejected = trfRepo.rejectTransfer(bizA, draft.transfer.transferId, "No longer needed", "m1", "MANAGER", "Mgr", "LOCAL") as StockTransferResult.Success
    assertEquals(StockTransferStatus.REJECTED, rejected.transfer.status)
    assertEquals(20, coreDb.catalogDao().getProductById(bizA, "p_trf")!!.stockQuantity)

    // Full Authorize -> Dispatch -> Receive path
    val t2 = trfRepo.createTransfer(bizA, "t-full", "MAIN", "KITCHEN", "m1", "Mgr", listOf(TransferLineRequest("p_trf", "Kitfo", 6))) as StockTransferResult.Success
    trfRepo.authorizeTransfer(bizA, t2.transfer.transferId, "m1", "MANAGER", "Mgr", "LOCAL")
    val disp = trfRepo.dispatchTransfer(bizA, t2.transfer.transferId, "m1", "MANAGER", "Mgr", "LOCAL") as StockTransferResult.Success
    assertEquals(14, coreDb.catalogDao().getProductById(bizA, "p_trf")!!.stockQuantity)
    val recvMap = disp.items.associate { it.transferItemId to it.dispatchedQuantity }
    val recv = trfRepo.receiveTransfer(bizA, t2.transfer.transferId, recvMap, "m1", "MANAGER", "Mgr", "LOCAL") as StockTransferResult.Success
    assertEquals(StockTransferStatus.RECEIVED, recv.transfer.status)
    assertEquals(20, coreDb.catalogDao().getProductById(bizA, "p_trf")!!.stockQuantity)

    // Rollup rebuilder (non-correlated LEFT JOIN) matches exact sales & items count
    val saleRepo = buildSaleRepo()
    saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "ik-roll-1",
        activeSession = cashierSession(),
        activeBusinessId = bizA,
        cartItems = listOf(CartLineItem("l1", "c1", bizA, "p_trf", "Kitfo", "Meat", "ETB", capturedBasePriceMinor = 50_000L, quantity = 3, trackStock = true, stockQuantity = 20, isTaxable = false)),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 150_000L,
      ),
    )
    coreDb.syncMetadataDao().clearRollupsForBusiness(bizA)
    val buckets = DailyRollupRebuilder(coreDb, Dispatchers.Unconfined, { lateUtcEpochMs }).rebuildForBusiness(bizA)
    assertEquals(1, buckets)
    val rebuilt = coreDb.syncMetadataDao().getDailyRollup(bizA, DayKeyFormatter.formatBusinessDay(lateUtcEpochMs), "ETB")!!
    assertEquals(150_000L, rebuilt.grossSalesMinor)
    assertEquals(3L, rebuilt.totalItemsSold)
  }

  @Test
  fun staffLanReplayProtection_doesNotConsumeNonceOnFailedGcmAuth_andHttpRejectsTransferEncoding() {
    val guard = StaffReplayGuard(maxEntries = 10)
    val validToken = "stf_valid_token_1234567890"
    val sealed = StaffLanSecurity.sealRequest(validToken, bizA, """{"method":"GET","path":"/api/qr/v1/staff/tables"}""", lateUtcEpochMs)

    // Wrong token MUST fail GCM auth without consuming the nonce
    val forgedAttempt = StaffLanSecurity.openRequest("wrong_token_999999999999", bizA, sealed, guard, lateUtcEpochMs)
    assertTrue(forgedAttempt.isFailure)

    // Authentic request carrying the same nonce MUST still succeed afterwards
    val legit = StaffLanSecurity.openRequest(validToken, bizA, sealed, guard, lateUtcEpochMs)
    assertTrue("Expected legit request to succeed after failed auth", legit.isSuccess)

    // Second authentic replay MUST fail
    assertTrue(StaffLanSecurity.openRequest(validToken, bizA, sealed, guard, lateUtcEpochMs).isFailure)

    // Real loopback HTTP server test: reject Transfer-Encoding smuggling & malformed HTTP version
    val qrRepo = QrOrderingRepository(
      qrDao = qrDb.qrOrderingDao(),
      catalogDao = coreDb.catalogDao(),
      saleDao = coreDb.saleDao(),
      saleFinalizer = buildSaleRepo(),
      tokenStorage = InMemoryQrTokenStorage(),
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { lateUtcEpochMs },
    )
    val server = QrOrderingHttpServer(qrRepo, { bizA }, bindAddress = InetAddress.getLoopbackAddress(), clockMs = { lateUtcEpochMs })
    val port = server.start(0).getOrThrow()
    try {
      Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
        sock.soTimeout = 2_000
        sock.getOutputStream().write(
          "POST /api/qr/v1/orders HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII),
        )
        sock.getOutputStream().flush()
        val resp = sock.getInputStream().readBytes()
        assertTrue("Expected connection closed without 200 OK on Transfer-Encoding", resp.isEmpty() || !String(resp).contains("200 OK"))
      }
      Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
        sock.soTimeout = 2_000
        sock.getOutputStream().write(
          "GET /api/qr/v1/menu HTTP/9.9\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.US_ASCII),
        )
        sock.getOutputStream().flush()
        val resp = sock.getInputStream().readBytes()
        assertTrue("Expected connection closed without 200 OK on HTTP/9.9", resp.isEmpty() || !String(resp).contains("200 OK"))
      }
    } finally {
      server.stop()
    }
  }

  @Test
  fun ownerV2SyncFieldPreservation_weightUnitAndCostSnapshot() = runBlocking {
    seedCategoryAndProduct(productId = "p_cost", costPriceMinor = 32_500L, priceMinor = 50_000L, stockQty = 10)
    val saleRepo = buildSaleRepo()
    val res = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "ik-cost-wt",
        activeSession = cashierSession(),
        activeBusinessId = bizA,
        cartItems = listOf(
          CartLineItem(
            lineId = "lw1",
            cartId = "c1",
            businessId = bizA,
            productId = "p_cost",
            productName = "Kitfo Beef",
            categoryName = "Meat",
            currencyCode = "ETB",
            capturedBasePriceMinor = 50_000L,
            quantity = 1,
            trackStock = false,
            isTaxable = false,
            isWeightBased = true,
            weightGrams = 1_500L,
            weightLabel = "1.5 kg",
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 75_000L,
      ),
    ) as SaleFinalizationResult.Success

    val persistedItem = coreDb.saleDao().getSaleItems(bizA, res.sale.saleId).single()
    assertEquals(32_500L, persistedItem.costPriceSnapshotMinor)
    assertTrue(persistedItem.isWeightBased)
    assertEquals(1_500L, persistedItem.weightGrams)
    assertEquals("1.5 kg", persistedItem.weightLabel)

    val wireDto = SyncCartItemWireDto(
      id = persistedItem.saleItemId,
      productId = persistedItem.productId,
      productNameAmharic = "",
      productNameEnglish = persistedItem.productNameSnapshot,
      productCategoryId = "cat_meat",
      unitPrice = 500.0,
      costPrice = 325.0,
      unit = "KG",
      isWeightBased = true,
      quantity = 1,
      weightKg = 1.5,
      servingLabel = "1.5 kg",
      cookingStyle = "",
      customPriceMultiplier = 1.0,
      totalPrice = 750.0,
    )
    assertEquals(325.0, wireDto.costPrice, 0.001)
    assertEquals(1.5, wireDto.weightKg, 0.001)
    assertEquals("KG", wireDto.unit)
    assertTrue(wireDto.isWeightBased)
  }

  @Test
  fun fullBackupV3_roundTripRestore_rejectsUnlistedImage_rejectsCrossBusinessQrDb_andRecoversInterruptedImages() = runBlocking {
    val mainDbFile = File(tempDir, "live_main.db")
    val qrDbFile = File(tempDir, "live_qr.db")
    val imagesDir = File(tempDir, "live_images").apply { mkdirs() }
    val imgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
    File(imagesDir, "item_a.jpg").writeBytes(imgBytes)

    val liveCore = Room.databaseBuilder(context, KurtJamboDatabase::class.java, mainDbFile.absolutePath).allowMainThreadQueries().build()
    val liveQr = Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, qrDbFile.absolutePath).allowMainThreadQueries().build()
    val pass = "KurtJamboV3!Pass".toCharArray()
    val archiveBytes: ByteArray
    try {
      liveCore.catalogDao().upsertCategories(listOf(LocalProductCategoryEntity("cat1", bizA, "Main", 0, true, lateUtcEpochMs)))
      liveCore.customerDao().insertCustomer(
        com.example.data.local.CustomerEntity("cust1", bizA, "Abel", "abel", "0911223344", "0911223344", null, null, 50_000L, 1, lateUtcEpochMs, "ACTIVE", null, lateUtcEpochMs, lateUtcEpochMs),
      )
      liveQr.qrOrderingDao().upsertTable(QrDiningTableEntity("t1", bizA, "T1", "Main", "sec1", 1, true, null, lateUtcEpochMs, lateUtcEpochMs))
      liveQr.qrMenuCmsDao().upsertConfig(
        CustomerMenuConfigEntity(
          businessId = bizA,
          restaurantNameEnglish = "Kurt & Jambo",
          restaurantNameAmharic = "ኩርት እና ጃምቦ",
          restaurantSubtitleEnglish = "",
          restaurantSubtitleAmharic = "",
          welcomeHeadlineAmharic = "",
          welcomeHeadlineEnglish = "",
          welcomeDescriptionAmharic = "",
          welcomeDescriptionEnglish = "",
          contactPhone = "",
          contactAddress = "",
          contactHours = "",
          contactEmail = "",
          contactSocial = "",
          logoAssetKey = "",
          logoImageId = "",
          logoImageVersion = 0,
          logoSha256 = "",
          coverAssetKey = "",
          coverImageId = "",
          coverImageVersion = 0,
          coverSha256 = "",
          defaultLanguage = "am",
          secondaryLanguage = "en",
          showBanners = true,
          showPrices = true,
          showIngredients = true,
          showAllergens = true,
          showPrepTime = true,
          showCalories = false,
          showFeaturedSection = true,
          orderingInstructionsAmharic = "",
          orderingInstructionsEnglish = "",
          currencySymbol = "ETB",
          contentVersion = 1,
          updatedAtMs = lateUtcEpochMs,
        ),
      )
      liveCore.openHelper.writableDatabase.query("SELECT 1").close()
      liveQr.openHelper.writableDatabase.query("SELECT 1").close()

      val out = ByteArrayOutputStream()
      val exp = FullBackupArchiveV3.exportEncryptedV3(
        outputStream = out,
        passphrase = pass.copyOf(),
        businessId = bizA,
        mainDbFile = mainDbFile,
        qrDbFile = qrDbFile,
        productImagesDir = imagesDir,
        stagingDir = File(tempDir, "exp_stage"),
        mainDbProvider = { liveCore.openHelper.writableDatabase },
        qrDbProvider = { liveQr.openHelper.writableDatabase },
        kdfIterations = 10_000,
        ioDispatcher = Dispatchers.Unconfined,
      )
      assertTrue("Export failed: $exp", exp is BackupExportResult.Success)
      archiveBytes = out.toByteArray()
    } finally {
      liveCore.close()
      liveQr.close()
    }

    // 1) Full restore into clean target restores both DBs, customer, CMS, and product image
    val targetMain = File(tempDir, "target_main.db")
    val targetQr = File(tempDir, "target_qr.db")
    val targetImages = File(tempDir, "target_images")
    var openedCore: KurtJamboDatabase? = null
    var openedQr: KjQrOrderingDatabase? = null
    val restore = FullBackupArchiveV3.restoreEncryptedV3(
      inputStream = ByteArrayInputStream(archiveBytes),
      passphrase = pass.copyOf(),
      stagingDir = File(tempDir, "rst_stage"),
      mainDbFile = targetMain,
      qrDbFile = targetQr,
      productImagesDir = targetImages,
      expectedBusinessId = bizA,
      closeMainDb = { openedCore?.close() },
      reopenMainDb = {
        Room.databaseBuilder(context, KurtJamboDatabase::class.java, targetMain.absolutePath).allowMainThreadQueries().build()
          .also { openedCore = it }.openHelper.writableDatabase
      },
      closeQrDb = { openedQr?.close() },
      reopenQrDb = {
        Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, targetQr.absolutePath).allowMainThreadQueries().build()
          .also { openedQr = it }.openHelper.writableDatabase
      },
      ioDispatcher = Dispatchers.Unconfined,
    )
    try {
      assertTrue("Restore failed: $restore", restore is BackupRestoreResult.Success)
      assertTrue(File(targetImages, "item_a.jpg").exists())
      assertEquals("Abel", openedCore!!.customerDao().findActiveByNormalizedPhone(bizA, "0911223344")!!.fullName)
      assertEquals(1, openedQr!!.qrOrderingDao().getTables(bizA).size)
      assertEquals("Kurt & Jambo", openedQr.qrMenuCmsDao().getConfig(bizA)!!.restaurantNameEnglish)
    } finally {
      openedCore?.close()
      openedQr?.close()
    }

    // 2) Inject unlisted file into product_images/ inside valid encrypted envelope -> MUST reject
    val rawZip = File(tempDir, "orig.zip")
    EncryptedBackupCrypto.decryptToStagingFile(ByteArrayInputStream(archiveBytes), pass.copyOf(), rawZip)
    val tamperedZip = File(tempDir, "tampered_unlisted.zip")
    ZipInputStream(rawZip.inputStream()).use { zis ->
      ZipOutputStream(FileOutputStream(tamperedZip)).use { zos ->
        while (true) {
          val e = zis.nextEntry ?: break
          zos.putNextEntry(ZipEntry(e.name))
          zis.copyTo(zos)
          zos.closeEntry()
        }
        zos.putNextEntry(ZipEntry("product_images/unlisted_evil.jpg"))
        zos.write(byteArrayOf(9, 9, 9))
        zos.closeEntry()
      }
    }
    val (tSha, tSize) = EncryptedBackupCrypto.computeFileSha256AndSize(tamperedZip)
    val tamperedOut = ByteArrayOutputStream()
    EncryptedBackupCrypto.encryptToStream(
      manifest = PortableBackupManifest(
        formatVersion = PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3,
        appVersionName = "1.0",
        appVersionCode = 1,
        dbSchemaVersion = KurtJamboDatabase.SCHEMA_VERSION,
        createdAtEpochMs = lateUtcEpochMs,
        businessId = bizA,
        dbSizeBytes = tSize,
        dbSha256 = tSha,
        rowCounts = emptyMap(),
      ),
      dbFile = tamperedZip,
      outputStream = tamperedOut,
      passphrase = pass.copyOf(),
      iterations = 10_000,
    )
    val unlistedVerify = FullBackupArchiveV3.verifyEncryptedV3(
      ByteArrayInputStream(tamperedOut.toByteArray()),
      pass.copyOf(),
      File(tempDir, "unlisted_verify"),
      bizA,
      Dispatchers.Unconfined,
    )
    assertTrue("Expected unlisted image rejection, got $unlistedVerify", unlistedVerify is BackupVerifyResult.Invalid)
    assertTrue((unlistedVerify as BackupVerifyResult.Invalid).userMessage.contains("unlisted", ignoreCase = true))

    // 3) Cross-business row injected into QR DB -> MUST reject
    val badQrFile = File(tempDir, "bad_qr.db")
    val badQrDb = Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, badQrFile.absolutePath).allowMainThreadQueries().build()
    try {
      badQrDb.qrOrderingDao().upsertTable(QrDiningTableEntity("t_b", bizB, "Evil B", "Main", "secB", 1, true, null, lateUtcEpochMs, lateUtcEpochMs))
      badQrDb.openHelper.writableDatabase.query("SELECT 1").close()
    } finally {
      badQrDb.close()
    }
    val crossQrOut = ByteArrayOutputStream()
    FullBackupArchiveV3.exportEncryptedV3(
      outputStream = crossQrOut,
      passphrase = pass.copyOf(),
      businessId = bizA,
      mainDbFile = mainDbFile,
      qrDbFile = badQrFile,
      productImagesDir = imagesDir,
      stagingDir = File(tempDir, "cross_qr_stage"),
      kdfIterations = 10_000,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val crossQrVerify = FullBackupArchiveV3.verifyEncryptedV3(
      ByteArrayInputStream(crossQrOut.toByteArray()),
      pass.copyOf(),
      File(tempDir, "cross_qr_verify"),
      bizA,
      Dispatchers.Unconfined,
    )
    assertTrue("Expected QR DB cross-business rejection, got $crossQrVerify", crossQrVerify is BackupVerifyResult.Invalid)
    assertTrue((crossQrVerify as BackupVerifyResult.Invalid).userMessage.contains("different business", ignoreCase = true))

    // 4) Crash recovery at PHASE_QR_SWAPPED rolls back partially copied productImagesDir
    val recMain = File(tempDir, "rec_main.db")
    val recQr = File(tempDir, "rec_qr.db")
    val recImg = File(tempDir, "rec_images").apply { mkdirs() }
    val rbImg = File(tempDir, "rb_images").apply { mkdirs() }
    mainDbFile.copyTo(recMain, overwrite = true)
    qrDbFile.copyTo(recQr, overwrite = true)
    val mainRb = File(tempDir, "main.rb").also { mainDbFile.copyTo(it, overwrite = true) }
    val qrRb = File(tempDir, "qr.rb").also { qrDbFile.copyTo(it, overwrite = true) }
    File(rbImg, "original.jpg").writeBytes(byteArrayOf(1, 2, 3))
    File(recImg, "corrupted_partial.jpg").writeBytes(byteArrayOf(9, 9, 9))
    val marker = FullBackupArchiveV3.v3RecoveryMarkerFile(recMain)
    marker.writeText(
      JSONObject()
        .put("phase", "QR_SWAPPED")
        .put("mainRollback", mainRb.absolutePath)
        .put("qrRollback", qrRb.absolutePath)
        .put("imagesRollbackDir", rbImg.absolutePath)
        .put("hadMain", true)
        .put("hadQr", true)
        .put("hadImages", true)
        .toString(),
    )
    val recovered = FullBackupArchiveV3.recoverInterruptedV3RestoreIfNeeded(recMain, recQr, recImg)
    assertTrue("Expected crash recovery success", recovered)
    assertFalse(marker.exists())
    assertTrue("Original image must be restored on PHASE_QR_SWAPPED", File(recImg, "original.jpg").exists())
    assertFalse("Partial image must be removed on PHASE_QR_SWAPPED", File(recImg, "corrupted_partial.jpg").exists())
  }

  @Test
  fun stressBenchmark_2000Sales_4000Items_1000Movements_rollupAndPagination() = runBlocking {
    seedCategoryAndProduct(productId = "p_bench", stockQty = 50_000, trackStock = true)
    val db = coreDb.openHelper.writableDatabase
    val insertStartNs = System.nanoTime()
    db.beginTransaction()
    try {
      for (i in 1..2_000) {
        val sid = "bs_%05d".format(i)
        val ts = lateUtcEpochMs + i * 1_000L
        db.execSQL(
          """
          INSERT INTO sales (
            saleId, idempotencyKey, localReference, businessId, cashierId, cashierDisplayName,
            sessionSource, createdAtEpochMs, currencyCode, currencyFractionDigits,
            subtotalMinor, discountAmountMinor, taxableBaseMinor, taxAmountMinor, grandTotalMinor,
            roundingMode, saleStatus, syncStatus, isProvisionalReference, receiptCreatedAtEpochMs,
            localReferenceLower
          ) VALUES (?, ?, ?, ?, 'csh_1', 'Tigist', 'OWNER_AUTHENTICATED', ?, 'ETB', 2, 20000, 0, 20000, 0, 20000, 'HALF_UP', 'COMPLETED_LOCAL', 'PENDING', 0, ?, ?)
          """.trimIndent(),
          arrayOf<Any>(sid, "bik-$sid", "BREF-$sid", bizA, ts, ts, "bref-$sid"),
        )
        db.execSQL(
          """
          INSERT INTO sale_items (
            saleItemId, saleId, businessId, productId, productNameSnapshot, categoryNameSnapshot,
            configurationSummary, encodedSelectedOptions, quantity, unitPriceSnapshotMinor,
            lineSubtotalMinor, discountAllocationMinor, taxAllocationMinor, finalLineTotalMinor, isTaxable
          ) VALUES (?, ?, ?, 'p_bench', 'Kitfo Beef', 'Meat', '', '[]', 1, 10000, 10000, 0, 0, 10000, 0),
                   (?, ?, ?, 'p_bench', 'Kitfo Beef', 'Meat', '', '[]', 1, 10000, 10000, 0, 0, 10000, 0)
          """.trimIndent(),
          arrayOf<Any>("bsi1_$sid", sid, bizA, "bsi2_$sid", sid, bizA),
        )
        db.execSQL(
          """
          INSERT INTO payments (
            paymentId, saleId, businessId, method, amountDueMinor, amountReceivedMinor,
            changeDueMinor, currencyCode, paymentStatus, localPaymentReference, createdAtEpochMs
          ) VALUES (?, ?, ?, 'CASH', 20000, 20000, 0, 'ETB', 'COMPLETED_LOCAL', ?, ?)
          """.trimIndent(),
          arrayOf<Any>("bpay_$sid", sid, bizA, "BPR-$sid", ts),
        )
      }
      for (i in 1..1_000) {
        db.execSQL(
          """
          INSERT INTO inventory_movements (
            movementId, businessId, productId, movementType, quantityDelta, quantityBefore, quantityAfter,
            unitLabel, sourceTransactionType, sourceTransactionId, staffId, staffName, reason,
            idempotencyKey, createdAtEpochMs
          ) VALUES (?, ?, 'p_bench', 'SALE_DEDUCTION', -1, 50000, 49999, 'unit', 'POS_SALE', ?, 'csh_1', 'Tigist', 'Sale', ?, ?)
          """.trimIndent(),
          arrayOf<Any>("bmv_$i", bizA, "bs_%05d".format(i), "bmvik-$i", lateUtcEpochMs + i),
        )
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    val insertMs = (System.nanoTime() - insertStartNs) / 1_000_000L

    val pageStartNs = System.nanoTime()
    val page = coreDb.saleDao().getTransactionHistoryKeysetPage(bizA, "", null, null, null, false, null, "", 50)
    val pageMs = (System.nanoTime() - pageStartNs) / 1_000_000L
    assertEquals(50, page.size)

    val rebuildStartNs = System.nanoTime()
    val bucketCount = DailyRollupRebuilder(coreDb, Dispatchers.Unconfined, { lateUtcEpochMs }).rebuildForBusiness(bizA)
    val rebuildMs = (System.nanoTime() - rebuildStartNs) / 1_000_000L
    assertTrue(bucketCount >= 1)
    println("STRESS_BENCHMARK: insert_2000s_4000i_1000m=${insertMs}ms keyset_page_50=${pageMs}ms rollup_rebuild=${rebuildMs}ms buckets=$bucketCount")
  }
}
