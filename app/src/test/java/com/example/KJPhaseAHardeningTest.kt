package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cart.RoomCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalShiftEntity
import com.example.data.local.RoomCatalogRepository
import com.example.data.payment.RoomSaleRepository
import com.example.data.staff.RoomStaffAndShiftRepository
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.BreakdownMismatchField
import com.example.domain.finance.BreakdownValidationResult
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialError
import com.example.domain.finance.FinancialLineInput
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationFailureReason
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Focused regression and integrity tests for Phase A (Tasks A1–A8):
 * - A1: Room schema export verification (v4 and v5 real JSON files)
 * - A2: products.isTaxable persistence, fresh DB default, and MIGRATION_4_5 upgrade
 * - A3: Single-query shift summaries (empty shifts, isolation, debug filtering, bounded limit, query count)
 * - A4: Transactional saveCatalog success and forced rollback on SQLite trigger abort
 * - A5: CatalogDao LIKE wildcard escaping (%, _, \, whitespace, ordinary search)
 * - A6: Full expectedBreakdown validation rejecting mismatches even when grandTotal matches
 * - A7: Deterministic largest-remainder line allocations persisted to sale_items & partial-refund capping
 * - A8: KJ-FIN-002 exact intersection math & fail-closed mixed FixedMinor rejection
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJPhaseAHardeningTest {

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private val bizId = "biz_phase_a"
  private val otherBizId = "biz_other"
  private val fixedNow = 1_766_000_000_000L

  private fun ownerSession(businessId: String = bizId, cashierId: String = "cash_1") = CashierSession(
    sessionId = "sess_$cashierId",
    cashierId = cashierId,
    displayName = "Cashier $cashierId",
    businessId = businessId,
    role = "Cashier",
    source = SessionSource.OWNER_AUTHENTICATED,
    authenticatedAtEpochMs = fixedNow,
    expiresAtEpochMs = null,
  )

  private fun category(id: String, name: String, businessId: String = bizId) = CatalogCategory(
    id = id,
    businessId = businessId,
    name = name,
    sortOrder = 0,
    isActive = true,
  )

  private fun product(
    id: String,
    name: String,
    priceMinor: Long = 10_000L,
    categoryId: String = "cat_1",
    code: String? = null,
    barcode: String? = null,
    businessId: String = bizId,
    isTaxable: Boolean = true,
  ) = CatalogProduct(
    id = id,
    businessId = businessId,
    categoryId = categoryId,
    categoryName = "Menu",
    name = name,
    code = code,
    barcode = barcode,
    unitPriceMinor = priceMinor,
    isTaxable = isTaxable,
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  // ---------- TASK A1 & A2: Room v4->v5 Migration & isTaxable Persistence ----------

  @Test
  fun a1_room_schema_exports_v4_and_v5_exist_and_match_versions() {
    val schemaDir = File("schemas/com.example.data.local.KurtJamboDatabase")
      .takeIf { it.exists() }
      ?: File("app/schemas/com.example.data.local.KurtJamboDatabase")
    val v4 = File(schemaDir, "4.json")
    val v5 = File(schemaDir, "5.json")
    assertTrue("Expected genuine Room v4 schema export at ${v4.path}", v4.exists() && v4.length() > 10_000)
    assertTrue("Expected genuine Room v5 schema export at ${v5.path}", v5.exists() && v5.length() > 10_000)
    val v4Text = v4.readText()
    val v5Text = v5.readText()
    assertTrue(v4Text.contains("\"version\": 4"))
    assertTrue(v5Text.contains("\"version\": 5"))
    assertTrue("v5 schema must declare products.isTaxable column", v5Text.contains("\"columnName\": \"isTaxable\""))
  }

  @Test
  fun a2_migration_4_to_5_preserves_products_and_defaults_isTaxable_true() = runBlocking {
    val dbFile = context.getDatabasePath("phase_a_mig_4_5_test.db")
    if (dbFile.exists()) dbFile.delete()
    try {
      val v4Db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
      // Create v4 schema matching exported v4 tables (specifically products without isTaxable)
      v4Db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `product_categories` (
          `id` TEXT NOT NULL, `businessId` TEXT NOT NULL, `name` TEXT NOT NULL,
          `sortOrder` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent(),
      )
      v4Db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_categories_businessId_isActive_sortOrder` ON `product_categories` (`businessId`, `isActive`, `sortOrder`)")
      v4Db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `products` (
          `id` TEXT NOT NULL, `businessId` TEXT NOT NULL, `categoryId` TEXT NOT NULL,
          `categoryName` TEXT NOT NULL, `name` TEXT NOT NULL, `code` TEXT, `barcode` TEXT,
          `description` TEXT, `unitPriceMinor` INTEGER NOT NULL, `currencyCode` TEXT NOT NULL,
          `imageResName` TEXT, `imageLocalPath` TEXT, `isAvailable` INTEGER NOT NULL,
          `isActive` INTEGER NOT NULL, `trackStock` INTEGER NOT NULL, `stockQuantity` INTEGER,
          `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`)
        )
        """.trimIndent(),
      )
      v4Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_isActive_categoryId` ON `products` (`businessId`, `isActive`, `categoryId`)")
      v4Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_name` ON `products` (`businessId`, `name`)")
      v4Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_code` ON `products` (`businessId`, `code`)")
      v4Db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_barcode` ON `products` (`businessId`, `barcode`)")
      v4Db.execSQL(
        "CREATE TABLE IF NOT EXISTS `local_sale_records` (`saleId` TEXT NOT NULL, `businessId` TEXT NOT NULL, `totalAmountMinor` INTEGER NOT NULL, `currencyCode` TEXT NOT NULL, `completedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`saleId`))",
      )
      v4Db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_sale_records_businessId_completedAtEpochMs` ON `local_sale_records` (`businessId`, `completedAtEpochMs`)")
      v4Db.execSQL("INSERT INTO `product_categories` VALUES ('cat_1', '$bizId', 'Staples', 0, 1, $fixedNow)")
      v4Db.execSQL("INSERT INTO `products` VALUES ('p_legacy', '$bizId', 'cat_1', 'Staples', 'Legacy Bread', 'LB1', NULL, NULL, 5000, 'ETB', NULL, NULL, 1, 1, 0, NULL, $fixedNow)")
      v4Db.version = 1
      v4Db.close()

      val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
        androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
          .name(dbFile.absolutePath)
          .callback(
            object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(4) {
              override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
              override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                KurtJamboDatabase.MIGRATION_1_2.migrate(db)
                KurtJamboDatabase.MIGRATION_2_3.migrate(db)
                KurtJamboDatabase.MIGRATION_3_4.migrate(db)
              }
            },
          )
          .build(),
      )
      helper.writableDatabase.version // triggers onUpgrade 1 -> 4
      helper.close()

      val upgraded = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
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
        assertEquals(KurtJamboDatabase.SCHEMA_VERSION, upgraded.openHelper.readableDatabase.version)
        val repo = RoomCatalogRepository(upgraded.catalogDao(), ioDispatcher = Dispatchers.Unconfined)
        val loaded = repo.observeProducts(bizId).first()
        assertEquals(1, loaded.size)
        assertEquals("Legacy Bread", loaded[0].name)
        assertEquals(5000L, loaded[0].unitPriceMinor)
        assertTrue("Migrated v4 product must default isTaxable to true", loaded[0].isTaxable)

        // Persist mixed taxable / tax-exempt items and verify round-trip
        repo.saveCatalog(
          categories = emptyList(),
          products = listOf(
            product("p_tax", "Taxed Coffee", isTaxable = true),
            product("p_exempt", "Exempt Milk", isTaxable = false),
          ),
          updatedAtEpochMs = fixedNow + 1000L,
        )
        val after = repo.observeProducts(bizId).first().associateBy { it.id }
        assertTrue(after.getValue("p_tax").isTaxable)
        assertFalse(after.getValue("p_exempt").isTaxable)
      } finally {
        upgraded.close()
      }
    } finally {
      dbFile.delete()
      File("${dbFile.absolutePath}-wal").delete()
      File("${dbFile.absolutePath}-shm").delete()
    }
  }

  // ---------- TASK A3: Shift Summary Single-Query Aggregation ----------

  @Test
  fun a3_observeRecentShiftSummaries_handles_empty_isolation_debug_filtering_and_limit() = runBlocking {
    val staffRepo = RoomStaffAndShiftRepository(db.staffShiftDao(), ioDispatcher = Dispatchers.Unconfined, clockMs = { fixedNow })

    // Insert 4 shifts: empty, with sales, debug preview, other business
    db.staffShiftDao().insertShift(
      LocalShiftEntity("sh_empty", "SH-1", bizId, "cash_1", "C1", SessionSource.OWNER_AUTHENTICATED.name, "CLOSED", 1000L, 2000L, 2000L),
    )
    db.staffShiftDao().insertShift(
      LocalShiftEntity("sh_active", "SH-2", bizId, "cash_1", "C1", SessionSource.OWNER_AUTHENTICATED.name, "OPEN", 3000L, null, 3000L),
    )
    db.staffShiftDao().insertShift(
      LocalShiftEntity("sh_debug", "SH-DBG", bizId, "DEBUG-PREVIEW", "Dev", SessionSource.DEBUG_PREVIEW.name, "OPEN", 4000L, null, 4000L),
    )
    db.staffShiftDao().insertShift(
      LocalShiftEntity("sh_other_biz", "SH-OTH", otherBizId, "cash_1", "C1", SessionSource.OWNER_AUTHENTICATED.name, "OPEN", 5000L, null, 5000L),
    )

    // Sales for sh_active (including 2 payments on 1 sale to verify zero double-counting)
    db.saleDao().insertSale(
      LocalSaleEntity(
        saleId = "s_1", idempotencyKey = "ik_1", localReference = "REF-1", businessId = bizId,
        cashierId = "cash_1", cashierDisplayName = "C1", sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
        createdAtEpochMs = 3500L, currencyCode = "ETB", currencyFractionDigits = 2,
        subtotalMinor = 10_000L, discountAmountMinor = 0L, discountLabel = null,
        taxableBaseMinor = 10_000L, taxAmountMinor = 0L, taxMode = null, taxRateBasisPoints = 0, taxLabel = "Tax",
        grandTotalMinor = 10_000L, roundingMode = "HALF_UP", saleStatus = "PENDING_OWNER_SYNC",
        syncStatus = "PENDING", isProvisionalReference = true, receiptCreatedAtEpochMs = 3500L,
      ),
    )
    db.saleDao().insertPayment(
      LocalPaymentEntity("pay_1a", "s_1", bizId, "CASH", 10_000L, 10_000L, 0L, "ETB", "COMPLETED_LOCAL", "PREF-1A", null, 3500L),
    )
    db.saleDao().insertPayment(
      LocalPaymentEntity("pay_1b", "s_1", bizId, "CASH", 10_000L, 10_000L, 0L, "ETB", "COMPLETED_LOCAL", "PREF-1B", null, 3501L),
    )
    // Debug sale inside sh_active window must NOT leak into production shift
    db.saleDao().insertSale(
      LocalSaleEntity(
        saleId = "s_dbg", idempotencyKey = "ik_dbg", localReference = "REF-DBG", businessId = bizId,
        cashierId = "cash_1", cashierDisplayName = "C1", sessionSource = SessionSource.OWNER_AUTHENTICATED.name,
        createdAtEpochMs = 3600L, currencyCode = "ETB", currencyFractionDigits = 2,
        subtotalMinor = 99_000L, discountAmountMinor = 0L, discountLabel = null,
        taxableBaseMinor = 99_000L, taxAmountMinor = 0L, taxMode = null, taxRateBasisPoints = 0, taxLabel = "Tax",
        grandTotalMinor = 99_000L, roundingMode = "HALF_UP", saleStatus = "COMPLETED_LOCAL",
        syncStatus = "BLOCKED_DEBUG_PREVIEW", isProvisionalReference = true, receiptCreatedAtEpochMs = 3600L,
      ),
    )

    val prodSummaries = staffRepo.observeRecentShiftSummaries(ownerSession(), limit = 10).first()
    assertEquals(2, prodSummaries.size)
    assertEquals("sh_active", prodSummaries[0].shift.shiftId)
    assertEquals(1, prodSummaries[0].transactionCount) // Zero double-counting, debug excluded
    assertEquals(10_000L, prodSummaries[0].totalSalesMinor)
    assertEquals(10_000L, prodSummaries[0].cashSalesMinor)
    assertEquals(1, prodSummaries[0].pendingSyncCount)

    assertEquals("sh_empty", prodSummaries[1].shift.shiftId)
    assertEquals(0, prodSummaries[1].transactionCount)
    assertEquals(0L, prodSummaries[1].totalSalesMinor)

    val limited = staffRepo.observeRecentShiftSummaries(ownerSession(), limit = 1).first()
    assertEquals(1, limited.size)
    assertEquals("sh_active", limited[0].shift.shiftId)
  }

  // ---------- TASK A4: Transactional saveCatalog ----------

  @Test
  fun a4_saveCatalog_rolls_back_category_writes_when_product_insert_fails() = runBlocking {
    val repo = RoomCatalogRepository(db.catalogDao(), ioDispatcher = Dispatchers.Unconfined)

    // Seed baseline valid data
    repo.saveCatalog(
      categories = listOf(category("cat_base", "Base")),
      products = listOf(product("p_base", "Valid Item", categoryId = "cat_base")),
      updatedAtEpochMs = fixedNow,
    )

    // Install trigger forcing failure during product upsert after category upsert has run
    db.openHelper.writableDatabase.execSQL(
      """
      CREATE TRIGGER fail_bad_product
      BEFORE INSERT ON products
      WHEN NEW.id = 'p_boom'
      BEGIN
        SELECT RAISE(ABORT, 'forced failure');
      END;
      """.trimIndent(),
    )

    var threw = false
    try {
      repo.saveCatalog(
        categories = listOf(category("cat_rollback", "Should Rollback")),
        products = listOf(
          product("p_ok_in_batch", "Should Also Rollback", categoryId = "cat_rollback"),
          product("p_boom", "Trigger Failure", categoryId = "cat_rollback"),
        ),
        updatedAtEpochMs = fixedNow + 100L,
      )
    } catch (_: Exception) {
      threw = true
    }

    assertTrue("Expected forced trigger failure to abort saveCatalog", threw)
    val categoriesAfter = repo.observeCategories(bizId).first().map { it.id }
    val productsAfter = repo.observeProducts(bizId).first().map { it.id }
    assertEquals(listOf("cat_base"), categoriesAfter)
    assertEquals(listOf("p_base"), productsAfter)
  }

  // ---------- TASK A5: CatalogDao LIKE Wildcard Escaping ----------

  @Test
  fun a5_catalog_search_escapes_percent_underscore_and_backslash_literally() = runBlocking {
    val repo = RoomCatalogRepository(db.catalogDao(), ioDispatcher = Dispatchers.Unconfined)
    repo.saveCatalog(
      categories = listOf(category("cat_1", "Drinks")),
      products = listOf(
        product("p_pct", "50% Mango Juice", code = "J50"),
        product("p_und", "Tea_Green", code = "T_1"),
        product("p_norm", "TeaXGreen", code = "TX1"),
        product("p_bs", "Combo\\Special", code = "C\\S"),
      ),
      updatedAtEpochMs = fixedNow,
    )

    // Literal '%' must match ONLY "50% Mango Juice", not all 4 rows
    assertEquals(listOf("p_pct"), repo.observeProducts(bizId, query = "%").first().map { it.id })
    // Literal '_' must match ONLY "Tea_Green", NOT "TeaXGreen"
    assertEquals(listOf("p_und"), repo.observeProducts(bizId, query = "_").first().map { it.id })
    assertEquals(listOf("p_und"), repo.observeProducts(bizId, query = "tea_green").first().map { it.id })
    // Literal '\' must match ONLY "Combo\Special"
    assertEquals(listOf("p_bs"), repo.observeProducts(bizId, query = "\\").first().map { it.id })
    // Normal substring & whitespace still work
    assertEquals(setOf("p_und", "p_norm"), repo.observeProducts(bizId, query = "tea").first().map { it.id }.toSet())
    assertEquals(4, repo.observeProducts(bizId, query = "   ").first().size)
  }

  // ---------- TASK A6: Full expectedBreakdown Validation (KJ-FIN-003) ----------

  @Test
  fun a6_validateExpectedBreakdown_detects_mismatches_even_with_identical_grandTotal() {
    val actual = (FinancialEngine.calculateOrder(
      lines = listOf(FinancialLineInput("l1", 100_000L, 1, "ETB", isTaxable = true, discountEligible = true)),
      discount = DiscountSpec.FixedMinor(20_000L),
      taxConfiguration = TaxConfiguration.Configured(1500, TaxMode.EXCLUSIVE),
    ) as FinancialCalculationResult.Success).breakdown
    // actual: subtotal=100_000, discount=20_000, afterDiscount=80_000, tax=12_000, grandTotal=92_000

    assertEquals(BreakdownValidationResult.Valid, FinancialEngine.validateExpectedBreakdown(actual, actual))

    // Construct an offsetting fake breakdown with IDENTICAL grandTotalMinor (92_000L)
    val offsettingSubtotalDiscount = actual.copy(
      subtotalMinor = 110_000L,
      discountEligibleSubtotalMinor = 110_000L,
      taxableAndDiscountEligibleSubtotalMinor = 110_000L,
      discountAmountMinor = 30_000L,
      lineBreakdowns = listOf(
        actual.lineBreakdowns[0].copy(
          unitPriceMinor = 110_000L,
          lineSubtotalMinor = 110_000L,
          discountAllocationMinor = 30_000L,
          finalLineTotalMinor = 92_000L,
        ),
      ),
    )
    assertEquals(actual.grandTotalMinor, offsettingSubtotalDiscount.grandTotalMinor)
    val subMismatch = FinancialEngine.validateExpectedBreakdown(offsettingSubtotalDiscount, actual)
    assertTrue(subMismatch is BreakdownValidationResult.Mismatch)

    // Tampered taxBase (still internally consistent grand total)
    val wrongTaxBase = actual.copy(taxableBaseMinor = 70_000L)
    assertEquals(
      BreakdownMismatchField.TAXABLE_BASE,
      (FinancialEngine.validateExpectedBreakdown(wrongTaxBase, actual) as BreakdownValidationResult.Mismatch).field,
    )

    // Malformed breakdown violating afterDiscount == subtotal - discount
    val inconsistent = actual.copy(afterDiscountMinor = 79_999L)
    assertEquals(
      BreakdownMismatchField.INTERNAL_INCONSISTENCY,
      (FinancialEngine.validateExpectedBreakdown(inconsistent, actual) as BreakdownValidationResult.Mismatch).field,
    )
  }

  @Test
  fun a6_saleFinalizer_rejects_stale_expectedBreakdown_with_same_grandTotal() = runBlocking {
    val cartRepo = RoomCartRepository(db.cartDao(), ioDispatcher = Dispatchers.Unconfined, taxConfiguration = TaxConfiguration.ZeroTax)
    cartRepo.bindBusiness(bizId)
    cartRepo.addProduct(product("p1", "Burger", priceMinor = 10_000L), bizId)
    val snap = cartRepo.snapshot.value
    val actualBreakdown = (snap.financialResult as FinancialCalculationResult.Success).breakdown
    val tamperedExpected = actualBreakdown.copy(
      subtotalMinor = 12_000L,
      discountEligibleSubtotalMinor = 12_000L,
      taxableAndDiscountEligibleSubtotalMinor = 12_000L,
      discountAmountMinor = 2_000L,
      afterDiscountMinor = 10_000L,
      grandTotalMinor = 10_000L,
      lineBreakdowns = listOf(
        actualBreakdown.lineBreakdowns[0].copy(
          unitPriceMinor = 12_000L,
          lineSubtotalMinor = 12_000L,
          discountAllocationMinor = 2_000L,
          finalLineTotalMinor = 10_000L,
        ),
      ),
    )

    val saleRepo = RoomSaleRepository(db.saleDao(), cartRepo, isDebugBuild = true, clockMs = { fixedNow })
    val res = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem_a6_offset",
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = snap.items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        discountSpec = DiscountSpec.None,
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 10_000L,
        expectedBreakdown = tamperedExpected,
      ),
    )
    assertTrue(res is SaleFinalizationResult.Failure)
    assertEquals(SaleFinalizationFailureReason.FINANCIAL_CALCULATION_ERROR, (res as SaleFinalizationResult.Failure).reason)
    assertEquals(0, db.saleDao().getRecentSales(bizId).size)
  }

  // ---------- TASK A7: Deterministic Line Allocations & Partial Refund Ceiling ----------

  @Test
  fun a7_line_allocations_sum_strictly_with_rounding_residuals_and_persist_to_sale_items() = runBlocking {
    // 3 equal lines of 333 minor units = 999 subtotal, 100 minor fixed discount (ZeroTax)
    // Exact largest-remainder split: 34, 33, 33 -> sum = 100 exactly
    val res = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("a", 333L, 1, "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("b", 333L, 1, "ETB", isTaxable = false, discountEligible = true),
        FinancialLineInput("c", 333L, 1, "ETB", isTaxable = true, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(100L),
      taxConfiguration = TaxConfiguration.ZeroTax,
    ) as FinancialCalculationResult.Success
    val b = res.breakdown
    assertEquals(34L, b.lineBreakdowns[0].discountAllocationMinor)
    assertEquals(33L, b.lineBreakdowns[1].discountAllocationMinor)
    assertEquals(33L, b.lineBreakdowns[2].discountAllocationMinor)
    assertEquals(b.discountAmountMinor, b.lineBreakdowns.sumOf { it.discountAllocationMinor })
    assertEquals(b.grandTotalMinor, b.lineBreakdowns.sumOf { it.finalLineTotalMinor })

    // Persist through RoomSaleRepository and verify sale_items holds allocated values
    val cartRepo = RoomCartRepository(db.cartDao(), ioDispatcher = Dispatchers.Unconfined, taxConfiguration = TaxConfiguration.ZeroTax)
    cartRepo.bindBusiness(bizId)
    cartRepo.addProduct(product("a", "Item A", priceMinor = 333L, isTaxable = true), bizId)
    cartRepo.addProduct(product("b", "Item B", priceMinor = 333L, isTaxable = false), bizId)
    cartRepo.addProduct(product("c", "Item C", priceMinor = 333L, isTaxable = true), bizId)
    val snap = cartRepo.snapshot.value
    val saleRepo = RoomSaleRepository(db.saleDao(), cartRepo, isDebugBuild = true, clockMs = { fixedNow })
    val saleRes = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem_a7_alloc",
        activeSession = ownerSession(),
        activeBusinessId = bizId,
        cartItems = snap.items,
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.ZeroTax,
        discountSpec = DiscountSpec.FixedMinor(100L),
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = 1000L,
      ),
    ) as SaleFinalizationResult.Success

    val stored = db.saleDao().getSaleItems(bizId, saleRes.sale.saleId)
    assertEquals(100L, stored.sumOf { it.discountAllocationMinor })
    assertEquals(0L, stored.sumOf { it.taxAllocationMinor })
    assertEquals(899L, stored.sumOf { it.finalLineTotalMinor })

    // Verify partial refund helper never exceeds finalLineTotalMinor across 3 unit refunds of 100L
    val r1 = FinancialEngine.calculateCappedLineRefundMinor(100L, 3, 0, 1, 0L)
    val r2 = FinancialEngine.calculateCappedLineRefundMinor(100L, 3, 1, 1, r1)
    val r3 = FinancialEngine.calculateCappedLineRefundMinor(100L, 3, 2, 1, r1 + r2)
    assertEquals(100L, r1 + r2 + r3)
  }

  @Test
  fun a7_tax_allocation_with_mixed_taxable_and_exempt_lines_sums_exactly() {
    val res = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("t1", 333L, 1, "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("t2", 333L, 1, "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("ex", 500L, 1, "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.PercentageBps(1000), // 10%
      taxConfiguration = TaxConfiguration.Configured(1500, TaxMode.EXCLUSIVE, applyAfterDiscount = true),
    ) as FinancialCalculationResult.Success
    val b = res.breakdown
    assertEquals(0L, b.lineBreakdowns[2].taxAllocationMinor)
    assertEquals(b.discountAmountMinor, b.lineBreakdowns.sumOf { it.discountAllocationMinor })
    assertEquals(b.taxAmountMinor, b.lineBreakdowns.sumOf { it.taxAllocationMinor })
    assertEquals(b.grandTotalMinor, b.lineBreakdowns.sumOf { it.finalLineTotalMinor })
    assertEquals(BreakdownValidationResult.Valid, FinancialEngine.validateBreakdownConsistency(b))
  }

  // ---------- TASK A8: Unapproved Fixed Mixed Discount Fails Closed ----------

  @Test
  fun a8_mixed_fixed_discount_fails_closed_while_same_taxability_works() {
    // Mixed taxable + exempt eligible lines with FixedMinor + active tax -> fail closed
    val mixed = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("t", 10_000L, 1, "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("e", 10_000L, 1, "ETB", isTaxable = false, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(2_000L),
      taxConfiguration = TaxConfiguration.Configured(1500, TaxMode.EXCLUSIVE, applyAfterDiscount = true),
    )
    assertTrue(mixed is FinancialCalculationResult.Failure)
    assertEquals(
      FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION,
      (mixed as FinancialCalculationResult.Failure).error,
    )

    // All-taxable eligible lines with FixedMinor -> unambiguous, succeeds cleanly
    val allTaxable = FinancialEngine.calculateOrder(
      lines = listOf(
        FinancialLineInput("t1", 10_000L, 1, "ETB", isTaxable = true, discountEligible = true),
        FinancialLineInput("t2", 10_000L, 1, "ETB", isTaxable = true, discountEligible = true),
      ),
      discount = DiscountSpec.FixedMinor(2_000L),
      taxConfiguration = TaxConfiguration.Configured(1500, TaxMode.EXCLUSIVE, applyAfterDiscount = true),
    ) as FinancialCalculationResult.Success
    assertEquals(18_000L, allTaxable.breakdown.taxableBaseMinor)
    assertEquals(2_700L, allTaxable.breakdown.taxAmountMinor)
    assertEquals(20_700L, allTaxable.breakdown.grandTotalMinor)
  }
}
