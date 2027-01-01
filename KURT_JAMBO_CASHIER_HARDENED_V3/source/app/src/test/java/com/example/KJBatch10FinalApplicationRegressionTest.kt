package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.example.data.auth.FailClosedOwnerAuthRepository
import com.example.data.auth.SessionManager
import com.example.data.cart.RoomCartRepository
import com.example.data.history.RoomTransactionHistoryRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.payment.RoomSaleRepository
import com.example.data.reporting.RoomReportingRepository
import com.example.data.security.InMemorySessionStorage
import com.example.data.security.OwnerPairingStorage
import com.example.data.security.KeystoreOwnerPairingStorage
import com.example.data.security.KeystoreSessionStorage
import com.example.data.security.PinHashVerifier
import com.example.data.staff.RoomStaffAndShiftRepository
import com.example.domain.auth.AuthResult
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.auth.SessionState
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialLineInput
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.reporting.ReportDateBoundary
import com.example.domain.reporting.ReportDateFilter
import com.example.domain.reporting.ReportDatePreset
import com.example.domain.reporting.ReportExportFormat
import com.example.domain.reporting.ReportExportFormatter
import com.example.domain.reporting.ReportExportHeader
import com.example.domain.reporting.ProductPerformanceSort
import com.example.domain.staff.CashierAccessGuard
import com.example.domain.staff.CashierPermissionPolicy
import com.example.domain.staff.FailClosedPermissionPolicy
import com.example.domain.staff.PermissionCheckResult
import com.example.domain.staff.ProtectedOperation
import com.example.domain.staff.ShiftActionResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * Batch 10 final cross-batch regression test suite verifying:
 * - Authentic SQLite v1 -> v2 -> v3 -> v4 non-destructive migrations
 * - End-to-end sale -> history -> receipt -> outbox -> shift summary -> report -> CSV export
 * - KJ-STF-002 shift sessionSource isolation (owner vs debug preview sharing businessId/cashierId)
 * - KJ-SEC-002 backup rule exclusions & KJ-SEC-003 session/PIN hardening
 * - Fail-closed auth, permissions, release-mode debug session blocking, and idempotency
 * - FinancialEngine rounding modes and tax/discount invariants
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJBatch10FinalApplicationRegressionTest {

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private val utc: TimeZone = TimeZone.getTimeZone("UTC")
  private val bizA = "biz_prod_a"
  private val fixedNow = 1_765_800_000_000L // Deterministic UTC timestamp

  private fun ownerSession(
    sessionId: String = "sess_1",
    cashierId: String = "cash_1",
    displayName: String = "Selam Tesfaye",
    businessId: String = bizA,
    expiresAt: Long? = null,
  ) = CashierSession(
    sessionId = sessionId,
    cashierId = cashierId,
    displayName = displayName,
    businessId = businessId,
    role = "Cashier",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow,
    expiresAtEpochMs = expiresAt,
  )

  private fun debugSession(
    cashierId: String = "cash_1",
    businessId: String = bizA,
  ) = CashierSession(
    sessionId = "dbg_sess_1",
    cashierId = cashierId,
    displayName = "Debug Cashier",
    businessId = businessId,
    role = "Debug Access Only",
    source = SessionSource.DEBUG_PREVIEW,
    authenticatedAtEpochMs = fixedNow,
    expiresAtEpochMs = null,
  )

  @Before
  fun setup() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun full_sqlite_migration_v1_through_v4_preserves_all_records() = runBlocking {
    val dbFile = File(context.cacheDir, "kj_batch10_migration_test.db")
    if (dbFile.exists()) dbFile.delete()

    try {
      // 1. Create authentic v1 schema and seed catalog + summary rows
      val v1Db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
      v1Db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `product_categories` (
          `id` TEXT NOT NULL,
          `businessId` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `sortOrder` INTEGER NOT NULL,
          `isActive` INTEGER NOT NULL,
          `updatedAtEpochMs` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent(),
      )
      v1Db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_categories_businessId_isActive_sortOrder` ON `product_categories` (`businessId`, `isActive`, `sortOrder`)")
      v1Db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `products` (
          `id` TEXT NOT NULL,
          `businessId` TEXT NOT NULL,
          `categoryId` TEXT NOT NULL,
          `categoryName` TEXT NOT NULL,
          `name` TEXT NOT NULL,
          `code` TEXT,
          `barcode` TEXT,
          `description` TEXT,
          `unitPriceMinor` INTEGER NOT NULL,
          `currencyCode` TEXT NOT NULL,
          `imageResName` TEXT,
          `imageLocalPath` TEXT,
          `isAvailable` INTEGER NOT NULL,
          `isActive` INTEGER NOT NULL,
          `trackStock` INTEGER NOT NULL,
          `stockQuantity` INTEGER,
          `updatedAtEpochMs` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent(),
      )
      v1Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_isActive_categoryId` ON `products` (`businessId`, `isActive`, `categoryId`)")
      v1Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_name` ON `products` (`businessId`, `name`)")
      v1Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_code` ON `products` (`businessId`, `code`)")
      v1Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_barcode` ON `products` (`businessId`, `barcode`)")
      v1Db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `local_sale_records` (
          `saleId` TEXT NOT NULL,
          `businessId` TEXT NOT NULL,
          `totalAmountMinor` INTEGER NOT NULL,
          `currencyCode` TEXT NOT NULL,
          `completedAtEpochMs` INTEGER NOT NULL,
          PRIMARY KEY(`saleId`)
        )
        """.trimIndent(),
      )
      v1Db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_sale_records_businessId_completedAtEpochMs` ON `local_sale_records` (`businessId`, `completedAtEpochMs`)")
      v1Db.execSQL(
        "INSERT INTO `product_categories` VALUES ('cat_1', '$bizA', 'Burgers', 0, 1, $fixedNow)",
      )
      v1Db.execSQL(
        "INSERT INTO `products` VALUES ('prod_1', '$bizA', 'cat_1', 'Burgers', 'Classic Burger', 'B1', NULL, NULL, 25000, 'ETB', NULL, NULL, 1, 1, 0, NULL, $fixedNow)",
      )
      v1Db.execSQL(
        "INSERT INTO `local_sale_records` VALUES ('legacy_1', '$bizA', 25000, 'ETB', $fixedNow)",
      )
      v1Db.version = 1
      v1Db.close()

      // 2. Open with Room v6 applying MIGRATION_1_2 -> ... -> MIGRATION_5_6
      val migratedDb = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
        .addMigrations(
          KurtJamboDatabase.MIGRATION_1_2,
          KurtJamboDatabase.MIGRATION_2_3,
          KurtJamboDatabase.MIGRATION_3_4,
          KurtJamboDatabase.MIGRATION_4_5,
          KurtJamboDatabase.MIGRATION_5_6,
          KurtJamboDatabase.MIGRATION_6_7,
          KurtJamboDatabase.MIGRATION_7_8,
        )
        .allowMainThreadQueries()
        .build()

      try {
        assertEquals(KurtJamboDatabase.SCHEMA_VERSION, migratedDb.openHelper.readableDatabase.version)
        val cats = migratedDb.catalogDao().observeCategories(bizA).first()
        val products = migratedDb.catalogDao().observeProducts(bizA, null, "", false).first()
        assertEquals(1, cats.size)
        assertEquals("Burgers", cats.first().name)
        assertEquals(1, products.size)
        assertEquals("Classic Burger", products.first().name)
        assertEquals(25_000L, products.first().unitPriceMinor)
        assertTrue(products.first().isTaxable)

        // Verify v2/v3/v4 tables are fully functional post-migration
        val cartCount = migratedDb.cartDao().getItemsForBusiness(bizA).size
        assertEquals(0, cartCount)
        assertEquals(0, migratedDb.saleDao().countPendingOutbox(bizA))
        assertEquals(0, migratedDb.reportingDao().getPeriodSummary(bizA, "ETB", null, null).transactionCount)
      } finally {
        migratedDb.close()
      }
    } finally {
      if (dbFile.exists()) dbFile.delete()
      File("${dbFile.absolutePath}-shm").delete()
      File("${dbFile.absolutePath}-wal").delete()
    }
  }

  @Test
  fun end_to_end_sale_history_receipt_shift_report_export_and_idempotency() = runBlocking {
    val cartRepo = RoomCartRepository(db.cartDao())
    val saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = cartRepo,
      isDebugBuild = true,
      clockMs = { fixedNow },
    )
    val historyRepo = RoomTransactionHistoryRepository(db.saleDao())
    val staffRepo = RoomStaffAndShiftRepository(db.staffShiftDao(), clockMs = { fixedNow })
    val reportRepo = RoomReportingRepository(db.reportingDao())
    val session = ownerSession()

    // Seed catalog and start shift
    db.catalogDao().upsertCategories(
      listOf(LocalProductCategoryEntity("c1", bizA, "Grill", 0, true, fixedNow)),
    )
    db.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = "p1", businessId = bizA, categoryId = "c1", categoryName = "Grill",
          name = "Kitfo Special / ክትፎ", code = "K1", barcode = null, description = null,
          unitPriceMinor = 45_000L, currencyCode = "ETB", imageResName = null, imageLocalPath = null,
          isAvailable = true, isActive = true, trackStock = false, stockQuantity = null,
          updatedAtEpochMs = fixedNow,
        ),
      ),
    )
    val shiftStart = staffRepo.startShift(session)
    assertTrue(shiftStart is ShiftActionResult.Success)
    val shiftId = (shiftStart as ShiftActionResult.Success).shift.shiftId

    val cartLine = CartLineItem(
      lineId = "line_1",
      cartId = "cart_$bizA",
      businessId = bizA,
      productId = "p1",
      productName = "Kitfo Special / ክትፎ",
      categoryName = "Grill",
      currencyCode = "ETB",
      capturedBasePriceMinor = 45_000L,
      quantity = 2,
    )
    val req = SaleFinalizationRequest(
      idempotencyKey = "idem_b10_001",
      activeSession = session,
      activeBusinessId = bizA,
      cartItems = listOf(cartLine),
      currencyConfig = CurrencyConfig.ETB,
      taxConfiguration = TaxConfiguration.ZeroTax,
      paymentMethod = PaymentMethod.CASH,
      cashReceivedMinor = 100_000L,
    )

    val first = saleRepo.finalizeCashSale(req)
    assertTrue(first is SaleFinalizationResult.Success)
    val sale = (first as SaleFinalizationResult.Success).sale
    assertFalse(first.wasDuplicate)
    assertEquals(90_000L, sale.grandTotalMinor)
    assertEquals(10_000L, sale.payment.changeDueMinor)
    assertEquals(SaleStatus.PENDING_OWNER_SYNC, sale.saleStatus)
    assertEquals(SyncOutboxStatus.PENDING, sale.syncStatus)

    // Duplicate submission with identical idempotency key returns duplicate cleanly without double write
    val dup = saleRepo.finalizeCashSale(req)
    assertTrue(dup is SaleFinalizationResult.Success)
    assertTrue((dup as SaleFinalizationResult.Success).wasDuplicate)
    assertEquals(1, db.saleDao().countPendingOutbox(bizA))

    // Mutate catalog price/delete product after sale to prove historical snapshot immutability
    db.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = "p1", businessId = bizA, categoryId = "c1", categoryName = "Grill",
          name = "Renamed Item", code = "K1", barcode = null, description = null,
          unitPriceMinor = 99_999L, currencyCode = "ETB", imageResName = null, imageLocalPath = null,
          isAvailable = false, isActive = false, trackStock = false, stockQuantity = null,
          updatedAtEpochMs = fixedNow + 1000L,
        ),
      ),
    )

    // Verify receipt & history
    val receipt = saleRepo.getReceiptForSale(bizA, sale.saleId)
    assertNotNull(receipt)
    assertEquals("Kitfo Special / ክትፎ", receipt!!.items.first().productName)
    assertEquals(90_000L, receipt.grandTotalMinor)

    val details = historyRepo.getTransactionDetail(bizA, sale.saleId, includeDebugPreview = false)
    assertNotNull(details)
    assertEquals(1, details!!.sale.items.size)

    // Verify shift summary
    val activeShiftSummary = staffRepo.observeActiveShiftSummary(session).first()
    assertNotNull(activeShiftSummary)
    assertEquals(1, activeShiftSummary!!.transactionCount)
    assertEquals(90_000L, activeShiftSummary.totalSalesMinor)

    // Verify end shift
    val shiftEnd = staffRepo.endShift(session, shiftId)
    assertTrue(shiftEnd is ShiftActionResult.Success)

    // Verify reporting & CSV export preserve historical snapshot + Unicode + zero credentials
    val range = ReportDateBoundary.resolve(ReportDateFilter(ReportDatePreset.ALL_HISTORY), fixedNow, utc)
    val summary = reportRepo.getPeriodSummary(bizA, range)
    assertEquals(1, summary.transactionCount)
    assertEquals(90_000L, summary.grossSalesMinor)
    assertEquals(90_000L, summary.cashSalesMinor)

    val products = reportRepo.getProductPerformance(bizA, range, ProductPerformanceSort.BEST_SELLING, 10, 0)
    assertEquals(1, products.items.size)
    assertEquals("Kitfo Special / ክትፎ", products.items.first().productNameSnapshot)
    assertEquals(90_000L, products.items.first().grossSalesMinor)

    val csv = ReportExportFormatter.formatProductsCsv(
      header = ReportExportHeader(
        businessDisplayName = "Kurt & Jambo",
        businessId = bizA,
        periodLabel = "All History",
        generatedAtEpochMs = fixedNow,
      ),
      products = products.items,
    )
    assertTrue(csv.contains("Kitfo Special / ክትፎ"))
    assertFalse(csv.contains("Renamed Item"))
    assertFalse(csv.contains("sess_1"))
    val bomBytes = ReportExportFormatter.toUtf8Bytes(csv, includeBomForSpreadsheet = true)
    assertEquals(0xEF.toByte(), bomBytes[0])
    assertEquals(0xBB.toByte(), bomBytes[1])
    assertEquals(0xBF.toByte(), bomBytes[2])
  }

  @Test
  fun kj_stf_002_shift_summaries_strictly_isolate_owner_and_debug_preview_sessions() = runBlocking {
    val cartRepo = RoomCartRepository(db.cartDao())
    val saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = cartRepo,
      isDebugBuild = true,
      clockMs = { fixedNow },
    )
    val staffRepo = RoomStaffAndShiftRepository(db.staffShiftDao(), clockMs = { fixedNow })

    val sharedCashierId = "cash_shared"
    val owner = ownerSession(cashierId = sharedCashierId, businessId = bizA)
    val debug = debugSession(cashierId = sharedCashierId, businessId = bizA)

    assertTrue(staffRepo.startShift(owner) is ShiftActionResult.Success)
    assertTrue(staffRepo.startShift(debug) is ShiftActionResult.Success)

    val line = CartLineItem(
      lineId = "l1", cartId = "c1", businessId = bizA, productId = "p1",
      productName = "Burger", categoryName = "Food", currencyCode = "ETB",
      capturedBasePriceMinor = 10_000L, quantity = 1,
    )
    assertTrue(
      saleRepo.finalizeCashSale(
        SaleFinalizationRequest("idem_owner", owner, bizA, listOf(line), CurrencyConfig.ETB, TaxConfiguration.ZeroTax, paymentMethod = PaymentMethod.CASH, cashReceivedMinor = 10_000L),
      ) is SaleFinalizationResult.Success,
    )
    assertTrue(
      saleRepo.finalizeCashSale(
        SaleFinalizationRequest("idem_debug", debug, bizA, listOf(line.copy(capturedBasePriceMinor = 50_000L)), CurrencyConfig.ETB, TaxConfiguration.ZeroTax, paymentMethod = PaymentMethod.CASH, cashReceivedMinor = 50_000L),
      ) is SaleFinalizationResult.Success,
    )

    val ownerSummary = staffRepo.observeActiveShiftSummary(owner).first()!!
    val debugSummary = staffRepo.observeActiveShiftSummary(debug).first()!!

    assertEquals(1, ownerSummary.transactionCount)
    assertEquals(10_000L, ownerSummary.totalSalesMinor)
    assertEquals(1, debugSummary.transactionCount)
    assertEquals(50_000L, debugSummary.totalSalesMinor)
  }

  @Test
  fun release_mode_blocks_debug_preview_sales_sessions_and_auth_fails_closed() = runBlocking {
    val authRepo = FailClosedOwnerAuthRepository()
    val pin = "1234".toCharArray()
    val authResult = authRepo.authenticate("cash_1", pin)
    assertEquals(AuthResult.AuthUnavailable, authResult)
    assertTrue(pin.all { it == '\u0000' })

    val releaseSessionManager = SessionManager(
      authRepository = authRepo,
      sessionStorage = InMemorySessionStorage(),
      isDebugBuild = false,
      clockMs = { fixedNow },
    )
    assertFalse(releaseSessionManager.startDebugPreviewSession())
    assertTrue(releaseSessionManager.sessionState.value is SessionState.Loading)

    val releaseSaleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = RoomCartRepository(db.cartDao()),
      isDebugBuild = false,
      clockMs = { fixedNow },
    )
    val line = CartLineItem(
      lineId = "l1", cartId = "c1", businessId = bizA, productId = "p1",
      productName = "Burger", categoryName = "Food", currencyCode = "ETB",
      capturedBasePriceMinor = 10_000L, quantity = 1,
    )
    val result = releaseSaleRepo.finalizeCashSale(
      SaleFinalizationRequest("idem_dbg_rel", debugSession(), bizA, listOf(line), CurrencyConfig.ETB, TaxConfiguration.ZeroTax, paymentMethod = PaymentMethod.CASH, cashReceivedMinor = 10_000L),
    )
    assertTrue(result is SaleFinalizationResult.Failure)
    assertEquals(SaleFinalizationFailureReason.INVALID_SESSION, (result as SaleFinalizationResult.Failure).reason)
  }

  @Test
  fun kj_sec_002_backup_rules_exclude_both_session_and_owner_pairing_prefs() {
    // Verify XML resources exist and reference both protected prefs files
    val backupRulesFile = File("src/main/res/xml/backup_rules.xml")
    val extractionRulesFile = File("src/main/res/xml/data_extraction_rules.xml")
    // Under Gradle test cwd, module root is app/
    val backupText = if (backupRulesFile.exists()) backupRulesFile.readText() else File("app/src/main/res/xml/backup_rules.xml").readText()
    val extractionText = if (extractionRulesFile.exists()) extractionRulesFile.readText() else File("app/src/main/res/xml/data_extraction_rules.xml").readText()

    assertTrue(backupText.contains("${KeystoreSessionStorage.PREFS_NAME}.xml"))
    assertTrue(backupText.contains("${KeystoreOwnerPairingStorage.PREFS_NAME}.xml"))
    assertTrue(extractionText.contains("${KeystoreSessionStorage.PREFS_NAME}.xml"))
    assertTrue(extractionText.contains("${KeystoreOwnerPairingStorage.PREFS_NAME}.xml"))
  }

  @Test
  fun pin_verifier_and_fail_closed_permissions_and_switch_cleanup() = runBlocking {
    // PinHashVerifier buffers wiped & constant-time check
    val createBuf = "4829".toCharArray()
    val hashed = PinHashVerifier.hashPin(createBuf)
    assertTrue(createBuf.all { it == '\u0000' })
    assertEquals("HashedPin(redacted)", hashed.toString())

    val rightBuf = "4829".toCharArray()
    assertTrue(PinHashVerifier.verifyPin(rightBuf, hashed))
    assertTrue(rightBuf.all { it == '\u0000' })

    val wrongBuf = "9999".toCharArray()
    assertFalse(PinHashVerifier.verifyPin(wrongBuf, hashed))
    assertTrue(wrongBuf.all { it == '\u0000' })

    // All 9 protected operations denied under FailClosedPermissionPolicy & throwing policy
    val session = ownerSession()
    val throwingPolicy = object : CashierPermissionPolicy {
      override val isOwnerPolicyConfigured: Boolean = true
      override fun checkPermission(session: CashierSession?, operation: ProtectedOperation, nowEpochMs: Long): PermissionCheckResult {
        throw IllegalStateException("Simulated policy crash")
      }
    }
    ProtectedOperation.entries.forEach { op ->
      assertTrue(FailClosedPermissionPolicy.checkPermission(session, op, fixedNow) is PermissionCheckResult.Denied)
      assertTrue(CashierAccessGuard.evaluate(throwingPolicy, session, op, fixedNow) is PermissionCheckResult.Denied)
    }

    // Cashier switch clears previous session even on failed authentication
    val storage = InMemorySessionStorage()
    storage.save(session)
    val mgr = SessionManager(FailClosedOwnerAuthRepository(), storage, isDebugBuild = false, clockMs = { fixedNow })
    mgr.restoreSession()
    assertTrue(mgr.sessionState.value is SessionState.Authenticated)
    val switchBuf = "1234".toCharArray()
    val switchRes = mgr.switchCashier("cash_2", switchBuf, expectedBusinessId = bizA)
    assertEquals(AuthResult.AuthUnavailable, switchRes)
    assertNull(storage.load())
    assertEquals(SessionState.Unauthenticated, mgr.sessionState.value)
    assertTrue(switchBuf.all { it == '\u0000' })
  }

  @Test
  fun financial_engine_all_five_rounding_modes_and_tax_modes_remain_exact() {
    assertEquals(53L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.HALF_UP))
    assertEquals(52L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.HALF_DOWN))
    assertEquals(52L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.HALF_EVEN))
    assertEquals(54L, FinancialEngine.multiplyDivideRounded(107L, 5000L, 10_000L, FinancialRoundingMode.HALF_EVEN))
    assertEquals(52L, FinancialEngine.multiplyDivideRounded(105L, 5000L, 10_000L, FinancialRoundingMode.DOWN))
    assertEquals(51L, FinancialEngine.multiplyDivideRounded(101L, 5000L, 10_000L, FinancialRoundingMode.UP))

    val unconfigured = FinancialEngine.calculateOrder(
      lines = listOf(FinancialLineInput("a", 10_000L, 1, "ETB")),
      taxConfiguration = TaxConfiguration.Unconfigured,
    ) as FinancialCalculationResult.Success
    assertNull(unconfigured.breakdown.taxAmountMinor)
    assertFalse(unconfigured.breakdown.isConfigurationComplete)

    val inclusive = FinancialEngine.calculateOrder(
      lines = listOf(FinancialLineInput("a", 115_000L, 1, "ETB")),
      discount = DiscountSpec.None,
      taxConfiguration = TaxConfiguration.Configured(1500, TaxMode.INCLUSIVE),
    ) as FinancialCalculationResult.Success
    assertEquals(15_000L, inclusive.breakdown.taxAmountMinor)
    assertEquals(115_000L, inclusive.breakdown.grandTotalMinor)
  }
}
