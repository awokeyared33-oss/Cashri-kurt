package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupExportResult
import com.example.data.backup.BackupVerifyResult
import com.example.data.backup.FullBackupArchiveV3
import com.example.data.diagnostics.DataReconciliationService
import com.example.data.local.AuditRedactor
import com.example.data.local.BusinessEventRecorder
import com.example.data.local.CustomerRepository
import com.example.data.local.InventoryAdjustmentResult
import com.example.data.local.InventoryLedgerRepository
import com.example.data.local.InventoryMovementType
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.PhoneNormalizer
import com.example.data.local.RefundLineRequest
import com.example.data.local.RefundOperationResult
import com.example.data.local.RefundRecordType
import com.example.data.local.RefundRepository
import com.example.data.local.ReportingDao
import com.example.data.local.SecurityAuditLogger
import com.example.data.local.StockTransferRepository
import com.example.data.local.StockTransferResult
import com.example.data.local.TransferLineRequest
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.qr.StaffLanSecurity
import com.example.data.qr.StaffReplayGuard
import com.example.data.sync.v2.CatalogVersionSnapshot
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.OwnerV2ConnectionConfig
import com.example.data.sync.v2.RoomBackedOwnerV2IdentityStore
import com.example.data.sync.v2.RoomOwnerV2CatalogVersionStore
import com.example.data.sync.v2.SharedPreferencesOwnerV2CatalogVersionStore
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialLineInput
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KJ3YearHardeningVerificationTest {

  private lateinit var context: Context
  private lateinit var coreDb: KurtJamboDatabase
  private lateinit var qrDb: KjQrOrderingDatabase
  private lateinit var tempDir: File
  private val bizA = "biz_hard_a"
  private val bizB = "biz_hard_b"
  private val nowMs = 1_765_000_000_000L

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    tempDir = File(context.cacheDir, "kj_hard_${UUID.randomUUID()}").apply { mkdirs() }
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

  private suspend fun seedProduct(
    biz: String = bizA,
    productId: String = "prod_1",
    stockQty: Int = 20,
    priceMinor: Long = 50_000L,
    trackStock: Boolean = true,
  ) {
    coreDb.catalogDao().upsertCategories(
      listOf(
        LocalProductCategoryEntity(
          id = "cat_1",
          businessId = biz,
          name = "Main",
          sortOrder = 0,
          isActive = true,
          updatedAtEpochMs = nowMs,
        ),
      ),
    )
    coreDb.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = productId,
          businessId = biz,
          categoryId = "cat_1",
          categoryName = "Main",
          name = "Raw Beef",
          code = "BF-1",
          barcode = null,
          description = "Fresh cut",
          unitPriceMinor = priceMinor,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = trackStock,
          stockQuantity = stockQty,
          isTaxable = true,
          updatedAtEpochMs = nowMs,
        ),
      ),
    )
  }

  private suspend fun seedSale(
    biz: String = bizA,
    saleId: String = "sale_1",
    productId: String = "prod_1",
    qty: Int = 2,
    unitPriceMinor: Long = 50_000L,
    paymentAmountMinor: Long? = null,
  ) {
    val subtotal = unitPriceMinor * qty
    val payAmt = paymentAmountMinor ?: subtotal
    coreDb.saleDao().insertSale(
      LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "ik-$saleId",
        localReference = "REF-$saleId",
        businessId = biz,
        cashierId = "csh_1",
        cashierDisplayName = "Abebe",
        sessionSource = "OWNER_AUTHENTICATED",
        createdAtEpochMs = nowMs,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = subtotal,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = subtotal,
        taxAmountMinor = 0L,
        taxMode = "NONE",
        taxRateBasisPoints = 0,
        taxLabel = "",
        grandTotalMinor = subtotal,
        roundingMode = "HALF_UP",
        saleStatus = "COMPLETED_LOCAL",
        syncStatus = "PENDING",
        isProvisionalReference = false,
        receiptCreatedAtEpochMs = nowMs,
        localReferenceLower = "ref-$saleId",
      ),
    )
    coreDb.saleDao().insertSaleItems(
      listOf(
        LocalSaleItemEntity(
          saleItemId = "si_$saleId",
          saleId = saleId,
          businessId = biz,
          productId = productId,
          productNameSnapshot = "Raw Beef",
          productCodeSnapshot = "BF-1",
          categoryNameSnapshot = "Main",
          configurationSummary = "",
          encodedSelectedOptions = "[]",
          quantity = qty,
          unitPriceSnapshotMinor = unitPriceMinor,
          lineSubtotalMinor = subtotal,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 0L,
          finalLineTotalMinor = subtotal,
          isTaxable = true,
        ),
      ),
    )
    coreDb.saleDao().insertPayment(
      LocalPaymentEntity(
        paymentId = "pay_$saleId",
        saleId = saleId,
        businessId = biz,
        method = "CASH",
        amountDueMinor = payAmt,
        amountReceivedMinor = payAmt,
        changeDueMinor = 0L,
        currencyCode = "ETB",
        paymentStatus = "COMPLETED_LOCAL",
        localPaymentReference = "PR-$saleId",
        providerReference = null,
        createdAtEpochMs = nowMs,
      ),
    )
  }

  @Test
  fun weightBasedPricing_exactMinorUnitArithmetic() {
    // 2.5 kg * 500.00 ETB/kg (50_000 minor) = 1,250.00 ETB (125_000 minor)
    val sub = FinancialEngine.calculateWeightedLineSubtotal(
      unitPriceMinorPerKg = 50_000L,
      quantity = 1,
      weightGrams = 2_500L,
      roundingMode = FinancialRoundingMode.HALF_UP,
    ).getOrThrow()
    assertEquals(125_000L, sub)

    val line = FinancialLineInput(
      lineId = "w1",
      unitPriceMinor = 50_000L,
      quantity = 1,
      currencyCode = "ETB",
      isTaxable = false,
      isWeightBased = true,
      weightGrams = 2_500L,
    )
    val calc = FinancialEngine.calculateOrder(
      lines = listOf(line),
      currencyConfig = CurrencyConfig.ETB,
      discount = DiscountSpec.None,
      taxConfiguration = TaxConfiguration.ZeroTax,
    )
    assertTrue(calc is FinancialCalculationResult.Success)
    assertEquals(125_000L, (calc as FinancialCalculationResult.Success).breakdown.grandTotalMinor)
  }

  @Test
  fun phoneNormalization_customerDeduplication_mergeAndBusinessIsolation() = runBlocking {
    assertEquals("0911223344", PhoneNormalizer.normalize("+251 911-223-344"))
    assertEquals("0911223344", PhoneNormalizer.normalize("251911223344"))
    assertEquals("0911223344", PhoneNormalizer.normalize("911223344"))
    assertEquals("0711223344", PhoneNormalizer.normalize("0711223344"))

    val audit = SecurityAuditLogger(coreDb.auditAndEventDao(), Dispatchers.Unconfined, { nowMs })
    val repo = CustomerRepository(coreDb.customerDao(), audit, Dispatchers.Unconfined, { nowMs })

    val c1 = repo.findOrCreateByPhone(bizA, "Selam T.", "+251911223344")
    val c1Dup = repo.findOrCreateByPhone(bizA, "Selam Tesfaye", "0911223344")
    assertEquals(c1.customerId, c1Dup.customerId)

    // Cross-business isolation: same phone in bizB creates a distinct record
    val cBizB = repo.findOrCreateByPhone(bizB, "Selam B", "0911223344")
    assertTrue(c1.customerId != cBizB.customerId)

    val c2 = repo.findOrCreateByPhone(bizA, "Selam Secondary", "0922334455")
    val merged = repo.mergeDuplicates(bizA, c2.customerId, c1.customerId, "st_1", "MANAGER", "Mgr", "DEV-1")
    assertTrue(merged)
    val remaining = repo.searchActive(bizA, "selam")
    assertEquals(1, remaining.size)
    assertEquals(c1.customerId, remaining.first().customerId)
  }

  @Test
  fun auditRedaction_andBusinessEventIdempotency() = runBlocking {
    val scrubbed = AuditRedactor.redact("login failed pin=1234 token=secret_abc_999 authorization: BearerXYZ ok=true")
    assertFalse(scrubbed.contains("1234"))
    assertFalse(scrubbed.contains("secret_abc_999"))
    assertFalse(scrubbed.contains("BearerXYZ"))
    assertTrue(scrubbed.contains("pin=[REDACTED]"))

    val recorder = BusinessEventRecorder(coreDb.auditAndEventDao(), Dispatchers.Unconfined, { nowMs })
    assertTrue(recorder.recordEvent(bizA, "DEV-1", "SALE_FINALIZED", "s1", "evt-ik-1", "{}"))
    assertFalse(recorder.recordEvent(bizA, "DEV-1", "SALE_FINALIZED", "s1", "evt-ik-1", "{}"))
    assertEquals(1, coreDb.auditAndEventDao().countBusinessEvents(bizA))
  }

  @Test
  fun refundAndVoid_immutability_idempotency_rbac_andStockRestore() = runBlocking {
    seedProduct(stockQty = 10)
    seedSale(saleId = "sale_ref_1", qty = 3, unitPriceMinor = 50_000L)
    val audit = SecurityAuditLogger(coreDb.auditAndEventDao(), Dispatchers.Unconfined, { nowMs })
    val events = BusinessEventRecorder(coreDb.auditAndEventDao(), Dispatchers.Unconfined, { nowMs })
    val refundRepo = RefundRepository(coreDb, auditLogger = audit, eventRecorder = events, ioDispatcher = Dispatchers.Unconfined, clockMs = { nowMs })

    // Unauthorized role rejected & audited
    val denied = refundRepo.recordRefundOrVoid(
      businessId = bizA,
      idempotencyKey = "rf-deny",
      originalSaleId = "sale_ref_1",
      recordType = RefundRecordType.PARTIAL_REFUND,
      lines = listOf(RefundLineRequest("si_sale_ref_1", 1, restoreStock = true)),
      reason = "Mistake",
      authorizedByStaffId = "w1",
      authorizedByStaffName = "Waiter",
      authorizedByRole = "WAITER",
      deviceId = "DEV-1",
    )
    assertTrue(denied is RefundOperationResult.Failure)
    assertEquals(1, coreDb.auditAndEventDao().getRecentDeniedAuditLogs(bizA).size)

    // Valid partial refund of 1 unit restores stock from 10 -> 11
    val ok = refundRepo.recordRefundOrVoid(
      businessId = bizA,
      idempotencyKey = "rf-ok-1",
      originalSaleId = "sale_ref_1",
      recordType = RefundRecordType.PARTIAL_REFUND,
      lines = listOf(RefundLineRequest("si_sale_ref_1", 1, restoreStock = true)),
      reason = "Customer changed mind",
      authorizedByStaffId = "c1",
      authorizedByStaffName = "Abebe",
      authorizedByRole = "CASHIER",
      deviceId = "DEV-1",
    )
    assertTrue(ok is RefundOperationResult.Success)
    assertEquals(50_000L, (ok as RefundOperationResult.Success).refund.totalRefundMinor)
    assertEquals(11, coreDb.catalogDao().getProductById(bizA, "prod_1")!!.stockQuantity)

    // Duplicate idempotency returns same refund without double-restoring stock
    val dup = refundRepo.recordRefundOrVoid(
      businessId = bizA,
      idempotencyKey = "rf-ok-1",
      originalSaleId = "sale_ref_1",
      recordType = RefundRecordType.PARTIAL_REFUND,
      lines = listOf(RefundLineRequest("si_sale_ref_1", 1, restoreStock = true)),
      reason = "Retry",
      authorizedByStaffId = "c1",
      authorizedByStaffName = "Abebe",
      authorizedByRole = "CASHIER",
      deviceId = "DEV-1",
    )
    assertTrue(dup is RefundOperationResult.Success && dup.wasDuplicate)
    assertEquals(11, coreDb.catalogDao().getProductById(bizA, "prod_1")!!.stockQuantity)

    // Over-refund beyond remaining 2 units blocked
    val over = refundRepo.recordRefundOrVoid(
      businessId = bizA,
      idempotencyKey = "rf-over",
      originalSaleId = "sale_ref_1",
      recordType = RefundRecordType.PARTIAL_REFUND,
      lines = listOf(RefundLineRequest("si_sale_ref_1", 3, restoreStock = true)),
      reason = "Too much",
      authorizedByStaffId = "c1",
      authorizedByStaffName = "Abebe",
      authorizedByRole = "CASHIER",
      deviceId = "DEV-1",
    )
    assertTrue(over is RefundOperationResult.Failure)

    // Original sale remains completely immutable
    val original = coreDb.saleDao().getSaleById(bizA, "sale_ref_1")!!
    assertEquals(150_000L, original.grandTotalMinor)
    assertEquals(3, coreDb.saleDao().getSaleItems(bizA, "sale_ref_1").first().quantity)
  }

  @Test
  fun stockTransferLifecycle_andNegativeStockGuard() = runBlocking {
    seedProduct(stockQty = 5)
    val ledger = InventoryLedgerRepository(coreDb, ioDispatcher = Dispatchers.Unconfined, clockMs = { nowMs })
    val neg = ledger.recordStockAdjustment(
      businessId = bizA,
      productId = "prod_1",
      movementType = InventoryMovementType.ADJUSTMENT,
      quantityDelta = -10,
      sourceTransactionType = "MANUAL",
      sourceTransactionId = "adj-neg",
      staffId = "m1",
      staffName = "Mgr",
      reason = "Test",
      idempotencyKey = "adj-neg-ik",
      allowNegative = false,
    )
    assertTrue(neg is InventoryAdjustmentResult.Rejected)
    assertEquals(5, coreDb.catalogDao().getProductById(bizA, "prod_1")!!.stockQuantity)

    val trfRepo = StockTransferRepository(coreDb, ioDispatcher = Dispatchers.Unconfined, clockMs = { nowMs })
    val created = trfRepo.createTransfer(
      businessId = bizA,
      idempotencyKey = "trf-ik-1",
      sourceLocationId = "KITCHEN",
      destinationLocationId = "BAR",
      requestedByStaffId = "m1",
      requestedByStaffName = "Mgr",
      lines = listOf(TransferLineRequest("prod_1", "Raw Beef", 3)),
    ) as StockTransferResult.Success
    val id = created.transfer.transferId

    val dupCreate = trfRepo.createTransfer(
      businessId = bizA,
      idempotencyKey = "trf-ik-1",
      sourceLocationId = "KITCHEN",
      destinationLocationId = "BAR",
      requestedByStaffId = "m1",
      requestedByStaffName = "Mgr",
      lines = listOf(TransferLineRequest("prod_1", "Raw Beef", 3)),
    ) as StockTransferResult.Success
    assertTrue(dupCreate.wasDuplicate)

    val auth = trfRepo.authorizeTransfer(
      businessId = bizA,
      transferId = id,
      actorStaffId = "m2",
      actorRole = "OWNER",
      actorName = "Owner",
      deviceId = "DEV-1",
    )
    assertTrue(auth is StockTransferResult.Success)
    val disp = trfRepo.dispatchTransfer(
      businessId = bizA,
      transferId = id,
      actorStaffId = "m2",
      actorRole = "OWNER",
      actorName = "Owner",
      deviceId = "DEV-1",
    )
    assertTrue(disp is StockTransferResult.Success)
    assertEquals(2, coreDb.catalogDao().getProductById(bizA, "prod_1")!!.stockQuantity)

    val rev = trfRepo.reverseDispatchedTransfer(
      businessId = bizA,
      transferId = id,
      reason = "Cancelled shipment",
      actorStaffId = "m2",
      actorRole = "OWNER",
      actorName = "Owner",
      deviceId = "DEV-1",
    )
    assertTrue(rev is StockTransferResult.Success)
    assertEquals(5, coreDb.catalogDao().getProductById(bizA, "prod_1")!!.stockQuantity)
  }

  @Test
  fun staffLanSecurity_encryptsAuthenticates_andBlocksReplayAndTampering() {
    val guard = StaffReplayGuard()
    val token = "stf_secret_token_987654321"
    val sealed = StaffLanSecurity.sealRequest(
      staffToken = token,
      businessId = bizA,
      innerPayloadJson = """{"method":"GET","path":"/api/qr/v1/staff/tables"}""",
      timestampMs = nowMs,
    )
    assertFalse(sealed.contains("tables"))

    val ok = StaffLanSecurity.openRequest(token, bizA, sealed, guard, nowMs)
    assertTrue(ok.isSuccess)
    val req = ok.getOrThrow()

    // Nonce replay must be rejected
    val replay = StaffLanSecurity.openRequest(token, bizA, sealed, guard, nowMs)
    assertTrue(replay.isFailure)

    // Clock skew beyond window rejected
    val stale = StaffLanSecurity.openRequest(token, bizA, sealed, StaffReplayGuard(), nowMs + StaffLanSecurity.MAX_CLOCK_SKEW_MS + 1_000L)
    assertTrue(stale.isFailure)

    // Response envelope round-trip bound to request nonce
    val resEnvelope = StaffLanSecurity.sealResponse(token, bizA, req.nonce, 200, "application/json", """{"ok":true}""", nowMs)
    val resOpened = StaffLanSecurity.openResponse(token, bizA, req.nonce, resEnvelope)
    assertTrue(resOpened.isSuccess)
    assertEquals(200, resOpened.getOrThrow().statusCode)
    val wrongNonce = StaffLanSecurity.openResponse(token, bizA, "different_nonce_123456", resEnvelope)
    assertTrue(wrongNonce.isFailure)
  }

  @Test
  fun exportedSchemasAndV3EncryptedBackupRoundTrip_andCrossBusinessGuard() = runBlocking {
    val coreSchema8 = File("schemas/com.example.data.local.KurtJamboDatabase/8.json")
    val qrSchema3 = File("schemas/com.example.data.qr.KjQrOrderingDatabase/3.json")
    assertTrue("Missing KurtJamboDatabase v8 schema", coreSchema8.exists())
    assertTrue("Missing KjQrOrderingDatabase v3 schema", qrSchema3.exists())
    assertTrue(coreSchema8.readText().contains("\"version\": 8"))
    assertTrue(qrSchema3.readText().contains("\"version\": 3"))

    val mainDbFile = File(tempDir, "main_v3.db")
    val qrDbFile = File(tempDir, "qr_v3.db")
    val imagesDir = File(tempDir, "images").apply { mkdirs() }
    val sampleImg = File(imagesDir, "prod_1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6)) }

    val fileCore = Room.databaseBuilder(context, KurtJamboDatabase::class.java, mainDbFile.absolutePath)
      .allowMainThreadQueries()
      .build()
    val fileQr = Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, qrDbFile.absolutePath)
      .allowMainThreadQueries()
      .build()
    try {
      fileCore.catalogDao().upsertCategories(listOf(LocalProductCategoryEntity("c1", bizA, "Cat", 0, true, nowMs)))
      fileCore.openHelper.writableDatabase.query("SELECT 1").close()
      fileQr.openHelper.writableDatabase.query("SELECT 1").close()

      val out = ByteArrayOutputStream()
      val pass = "StrongBackupPass!2027".toCharArray()
      val exp = FullBackupArchiveV3.exportEncryptedV3(
        outputStream = out,
        passphrase = pass.copyOf(),
        businessId = bizA,
        mainDbFile = mainDbFile,
        qrDbFile = qrDbFile,
        productImagesDir = imagesDir,
        stagingDir = File(tempDir, "staging"),
        mainDbProvider = { fileCore.openHelper.writableDatabase },
        qrDbProvider = { fileQr.openHelper.writableDatabase },
        kdfIterations = 10_000,
        ioDispatcher = Dispatchers.Unconfined,
      )
      assertTrue("Expected v3 export success, got $exp", exp is BackupExportResult.Success)
      val archiveBytes = out.toByteArray()

      val valid = FullBackupArchiveV3.verifyEncryptedV3(
        inputStream = ByteArrayInputStream(archiveBytes),
        passphrase = pass.copyOf(),
        stagingDir = File(tempDir, "verify_ok"),
        expectedBusinessId = bizA,
        ioDispatcher = Dispatchers.Unconfined,
      )
      assertTrue("Expected v3 verify valid, got $valid", valid is BackupVerifyResult.Valid)

      val crossBiz = FullBackupArchiveV3.verifyEncryptedV3(
        inputStream = ByteArrayInputStream(archiveBytes),
        passphrase = pass.copyOf(),
        stagingDir = File(tempDir, "verify_bad_biz"),
        expectedBusinessId = bizB,
        ioDispatcher = Dispatchers.Unconfined,
      )
      assertTrue(crossBiz is BackupVerifyResult.Invalid)
      assertTrue(sampleImg.exists())
    } finally {
      fileCore.close()
      fileQr.close()
    }
  }

  @Test
  fun dataReconciliationService_cleanAndDetectsSyntheticMismatch() = runBlocking {
    seedProduct(stockQty = 5)
    seedSale(saleId = "sale_clean", qty = 1, unitPriceMinor = 10_000L, paymentAmountMinor = 10_000L)

    val recon = DataReconciliationService(
      dbProvider = { coreDb },
      qrDbProvider = { qrDb },
      clockMs = { nowMs },
      ioDispatcher = Dispatchers.Unconfined,
    )
    val cleanReport = recon.runCheck(bizA)
    assertTrue("Expected clean report, got ${cleanReport.findings}", cleanReport.isHealthy)

    // Inject synthetic payment mismatch and negative stock
    seedSale(saleId = "sale_bad", qty = 1, unitPriceMinor = 20_000L, paymentAmountMinor = 15_000L)
    coreDb.openHelper.writableDatabase.execSQL("UPDATE products SET stockQuantity = -3 WHERE businessId = ? AND id = ?", arrayOf(bizA, "prod_1"))

    val badReport = recon.runCheck(bizA)
    assertFalse(badReport.isHealthy)
    assertTrue(badReport.findings.any { it.code == "SALE_PAYMENT_TOTAL_MISMATCH" })
    assertTrue(badReport.findings.any { it.code == "NEGATIVE_TRACKED_STOCK" })
  }

  @Test
  fun roomBackedSyncMetadataStores_migrateAndPersist() = runBlocking {
    val legacyCatalogStore = SharedPreferencesOwnerV2CatalogVersionStore(context)
    legacyCatalogStore.save(bizA, CatalogVersionSnapshot(categoriesVersion = 3, productsVersion = 9, updatedAtEpochMs = nowMs))
    legacyCatalogStore.saveImageUpdatedAtMs(bizA, "prod_img_1", 123456L)

    val roomCatalogStore = RoomOwnerV2CatalogVersionStore(context, coreDb.syncMetadataDao())
    assertEquals(123456L, roomCatalogStore.getImageUpdatedAtMs(bizA, "prod_img_1"))
    roomCatalogStore.saveImageUpdatedAtMs(bizA, "prod_img_2", 789012L)
    assertEquals(789012L, roomCatalogStore.getImageUpdatedAtMs(bizA, "prod_img_2"))

    val baseId = InMemoryOwnerV2IdentityStore(
      OwnerV2ConnectionConfig(
        deviceId = "dev_1",
        businessId = bizA,
        pendingSaleSequences = mapOf("tx_legacy_1" to 42L),
      ),
    )
    val roomIdStore = RoomBackedOwnerV2IdentityStore(baseId, coreDb.syncMetadataDao())
    val reserved = roomIdStore.reserveSequenceForSales(listOf("tx_legacy_1", "tx_new_2"))
    assertEquals(42L, reserved["tx_legacy_1"])
    assertTrue((reserved["tx_new_2"] ?: 0L) >= 1L)
    roomIdStore.releaseSequenceForSales(listOf("tx_new_2"))
  }

  @Test
  fun boundedStress1000Sales_andExplainQueryPlanNoFullPaymentsScan() = runBlocking {
    seedProduct(stockQty = 5_000)
    val db = coreDb.openHelper.writableDatabase
    db.beginTransaction()
    try {
      for (i in 1..1_000) {
        val sid = "s_%05d".format(i)
        db.execSQL(
          """
          INSERT INTO sales (
            saleId, idempotencyKey, localReference, businessId, cashierId, cashierDisplayName,
            sessionSource, createdAtEpochMs, currencyCode, currencyFractionDigits,
            subtotalMinor, discountAmountMinor, taxableBaseMinor, taxAmountMinor, grandTotalMinor,
            roundingMode, saleStatus, syncStatus, isProvisionalReference, receiptCreatedAtEpochMs,
            localReferenceLower
          ) VALUES (?, ?, ?, ?, 'csh_1', 'Abebe', 'OWNER_AUTHENTICATED', ?, 'ETB', 2, 10000, 0, 10000, 0, 10000, 'HALF_UP', 'COMPLETED_LOCAL', 'PENDING', 0, ?, ?)
          """.trimIndent(),
          arrayOf<Any>(sid, "ik-$sid", "REF-$sid", bizA, nowMs + i, nowMs + i, "ref-$sid"),
        )
        db.execSQL(
          """
          INSERT INTO payments (
            paymentId, saleId, businessId, method, amountDueMinor, amountReceivedMinor,
            changeDueMinor, currencyCode, paymentStatus, localPaymentReference, createdAtEpochMs
          ) VALUES (?, ?, ?, 'CASH', 10000, 10000, 0, 'ETB', 'COMPLETED_LOCAL', ?, ?)
          """.trimIndent(),
          arrayOf<Any>("p_$sid", sid, bizA, "PR-$sid", nowMs + i),
        )
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }

    val startNs = System.nanoTime()
    val page = coreDb.saleDao().getTransactionHistoryKeysetPage(
      businessId = bizA,
      escapedQuery = "",
      startEpochMs = null,
      endEpochMsExclusive = null,
      paymentMethod = null,
      includeDebugPreview = false,
      beforeCreatedAtEpochMs = null,
      beforeSaleId = "",
      limit = 50,
    )
    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
    assertEquals(50, page.size)
    assertTrue("Expected fast bounded page query, took ${elapsedMs}ms", elapsedMs < 5_000L)

    val sql = ReportingDao.CASHIER_PERFORMANCE_QUERY
      .replace(":businessId", "'$bizA'")
      .replace(":currencyCode", "'ETB'")
      .replace(":startEpochMs", "NULL")
      .replace(":endEpochMsExclusive", "NULL")
      .replace(":limit", "10")
      .replace(":offset", "0")
    val plan = buildString {
      db.query("EXPLAIN QUERY PLAN $sql").use { c ->
        while (c.moveToNext()) appendLine(c.getString(3))
      }
    }
    assertFalse("Unexpected correlated scalar subquery:\n$plan", plan.contains("CORRELATED SCALAR SUBQUERY", ignoreCase = true))
  }

  @Test
  fun migration7To8_andQr2To3_preserveAllRowsSafely() = runBlocking {
    val dbFile = File(tempDir, "mig7_8.db")
    val v7 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
    try {
      val v7Json = File("schemas/com.example.data.local.KurtJamboDatabase/7.json").readText()
      val root = org.json.JSONObject(v7Json)
      val entities = root.getJSONObject("database").getJSONArray("entities")
      for (i in 0 until entities.length()) {
        val e = entities.getJSONObject(i)
        val table = e.getString("tableName")
        v7.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
        val indices = e.optJSONArray("indices")
        if (indices != null) {
          for (j in 0 until indices.length()) {
            v7.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
          }
        }
      }
      v7.execSQL("INSERT INTO product_categories (id, businessId, name, sortOrder, isActive, updatedAtEpochMs) VALUES ('c_old', '$bizA', 'Legacy', 0, 1, $nowMs)")
      v7.version = 7
    } finally {
      v7.close()
    }

    val upgraded = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
      .addMigrations(KurtJamboDatabase.MIGRATION_7_8)
      .allowMainThreadQueries()
      .build()
    try {
      val cats = upgraded.catalogDao().observeCategories(bizA).first()
      assertEquals(1, cats.size)
      assertEquals("Legacy", cats.first().name)
      assertNotNull(upgraded.customerDao())
      assertNotNull(upgraded.refundDao())
      assertNotNull(upgraded.stockTransferDao())
    } finally {
      upgraded.close()
    }

    val qrFile = File(tempDir, "qrmig2_3.db")
    val qv2 = SQLiteDatabase.openOrCreateDatabase(qrFile, null)
    try {
      val qv2Json = File("schemas/com.example.data.qr.KjQrOrderingDatabase/2.json").readText()
      val root = org.json.JSONObject(qv2Json)
      val entities = root.getJSONObject("database").getJSONArray("entities")
      for (i in 0 until entities.length()) {
        val e = entities.getJSONObject(i)
        val table = e.getString("tableName")
        qv2.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
        val indices = e.optJSONArray("indices")
        if (indices != null) {
          for (j in 0 until indices.length()) {
            qv2.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
          }
        }
      }
      qv2.execSQL(
        "INSERT INTO qr_dining_tables (tableId, businessId, displayName, zoneLabel, qrTokenSecret, qrVersion, isActive, assignedWaiterId, createdAtEpochMs, updatedAtEpochMs) VALUES ('t_old', '$bizA', 'Table 1', 'Main', 'sec1', 1, 1, NULL, $nowMs, $nowMs)",
      )
      qv2.version = 2
    } finally {
      qv2.close()
    }

    val qrUpgraded = Room.databaseBuilder(context, KjQrOrderingDatabase::class.java, qrFile.absolutePath)
      .addMigrations(KjQrOrderingDatabase.MIGRATION_2_3)
      .allowMainThreadQueries()
      .build()
    try {
      val tables = qrUpgraded.qrOrderingDao().getTables(bizA)
      assertEquals(1, tables.size)
      assertEquals("Table 1", tables.first().displayName)
    } finally {
      qrUpgraded.close()
    }
  }
}
