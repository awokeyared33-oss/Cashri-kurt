package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.auth.CashierAuthRepository
import com.example.data.auth.SessionManager
import com.example.data.cart.InMemoryCartRepository
import com.example.data.local.KurtJamboDatabase
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemorySessionStorage
import com.example.data.staff.RoomStaffAndShiftRepository
import com.example.domain.auth.AuthResult
import com.example.domain.auth.CashierSession
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.SessionSource
import com.example.domain.auth.SessionState
import com.example.domain.cart.CartLineItem
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleFinalizationRequest
import com.example.domain.payment.SaleFinalizationResult
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.staff.CashierAccessGuard
import com.example.domain.staff.CashierPermissionPolicy
import com.example.domain.staff.FailClosedPermissionPolicy
import com.example.domain.staff.PermissionCheckResult
import com.example.domain.staff.ProtectedOperation
import com.example.domain.staff.ShiftActionError
import com.example.domain.staff.ShiftActionResult
import com.example.domain.staff.ShiftStatus
import com.example.domain.staff.ShiftTimeFormatter
import com.example.ui.profile.ProfileUiState
import com.example.ui.screens.ProfileScreen
import com.example.ui.theme.KurtJamboCashierTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJBatch8StaffAndShiftOperationsTest {

  @get:Rule
  val composeRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: KurtJamboDatabase
  private lateinit var saleRepo: RoomSaleRepository
  private lateinit var staffShiftRepo: RoomStaffAndShiftRepository
  private var fakeNowMs: Long = 1_766_210_000_000L
  private val refSeq = AtomicInteger(1)

  private val bizA = "biz_alpha"
  private val bizB = "biz_beta"

  private fun session(
    cashierId: String = "csh_01",
    displayName: String = "Hanna",
    businessId: String? = bizA,
    source: SessionSource = SessionSource.OWNER_AUTHENTICATED,
    expiresAtEpochMs: Long? = fakeNowMs + 3_600_000L,
  ) = CashierSession(
    sessionId = "sess_${cashierId}_${businessId ?: "none"}_${fakeNowMs}",
    cashierId = cashierId,
    displayName = displayName,
    businessId = businessId,
    role = "Cashier",
    source = source,
    authenticatedAtEpochMs = fakeNowMs - 5_000L,
    expiresAtEpochMs = expiresAtEpochMs,
  )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, KurtJamboDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    saleRepo = RoomSaleRepository(
      saleDao = db.saleDao(),
      cartRepository = InMemoryCartRepository(),
      isDebugBuild = true,
      clockMs = { fakeNowMs },
      referenceGenerator = { "KJ-LOC-B8-${refSeq.getAndIncrement().toString().padStart(4, '0')}" },
    )
    staffShiftRepo = RoomStaffAndShiftRepository(
      dao = db.staffShiftDao(),
      clockMs = { fakeNowMs },
      referenceGenerator = { "KJ-SHF-B8-${refSeq.getAndIncrement().toString().padStart(4, '0')}" },
    )
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun finalizeSale(
    activeSession: CashierSession,
    businessId: String = activeSession.businessId ?: bizA,
    priceMinor: Long = 10_000L,
  ): SaleFinalizationResult.Success {
    val result = saleRepo.finalizeCashSale(
      SaleFinalizationRequest(
        idempotencyKey = "idem_b8_${refSeq.get()}_${System.nanoTime()}",
        activeSession = activeSession,
        activeBusinessId = businessId,
        cartItems = listOf(
          CartLineItem(
            lineId = "line_${refSeq.get()}",
            cartId = "cart_$businessId",
            businessId = businessId,
            productId = "prod_1",
            productName = "Burger",
            categoryName = "Food",
            currencyCode = "ETB",
            capturedBasePriceMinor = priceMinor,
            quantity = 1,
            isAvailableInCatalog = true,
            isTaxable = true,
          ),
        ),
        currencyConfig = CurrencyConfig.ETB,
        taxConfiguration = TaxConfiguration.Configured(
          rateBasisPoints = 1500,
          mode = TaxMode.EXCLUSIVE,
          label = "VAT",
        ),
        paymentMethod = PaymentMethod.CASH,
        cashReceivedMinor = priceMinor * 2,
      ),
    )
    assertTrue("Sale failed: $result", result is SaleFinalizationResult.Success)
    return result as SaleFinalizationResult.Success
  }

  @Test
  fun staffIdentityPersistence_isolatesBusinessesAndIgnoresDebugPreview() {
    runBlocking {
      val sA = session(cashierId = "csh_1", displayName = "Hanna", businessId = bizA)
      val sB = session(cashierId = "csh_1", displayName = "Dawit", businessId = bizB)
      val dbg = session(cashierId = "dev_1", displayName = "Preview", businessId = bizA, source = SessionSource.DEBUG_PREVIEW)

      staffShiftRepo.recordAuthenticatedStaff(sA)
      staffShiftRepo.recordAuthenticatedStaff(sB)
      staffShiftRepo.recordAuthenticatedStaff(dbg)

      val bizAStaff = staffShiftRepo.observeStaffForBusiness(bizA).first()
      val bizBStaff = staffShiftRepo.observeStaffForBusiness(bizB).first()
      assertEquals(1, bizAStaff.size)
      assertEquals("Hanna", bizAStaff.first().displayName)
      assertEquals(1, bizBStaff.size)
      assertEquals("Dawit", bizBStaff.first().displayName)
      assertFalse(bizAStaff.first().toString().contains("Hanna"))
    }
  }

  @Test
  fun missingStaffIdentityAndBlankBusiness_failClosed() {
    runBlocking {
      val blankCashier = session(cashierId = "  ", businessId = bizA)
      val blankBiz = session(cashierId = "csh_1", businessId = "  ")

      assertTrue(staffShiftRepo.startShift(null) is ShiftActionResult.Failure)
      assertEquals(
        ShiftActionError.INVALID_SESSION,
        (staffShiftRepo.startShift(blankCashier) as ShiftActionResult.Failure).error,
      )
      assertEquals(
        ShiftActionError.MISSING_BUSINESS_ID,
        (staffShiftRepo.startShift(blankBiz) as ShiftActionResult.Failure).error,
      )
      staffShiftRepo.recordAuthenticatedStaff(blankBiz)
      assertTrue(staffShiftRepo.observeStaffForBusiness(bizA).first().isEmpty())
    }
  }

  @Test
  fun cashierSwitching_clearsPreviousSessionEnforcesBusinessAndWipesPin() {
    runBlocking {
      val storage = InMemorySessionStorage()
      val nextCashier = session(cashierId = "csh_2", displayName = "Abel", businessId = bizA)
      val wrongBizCashier = session(cashierId = "csh_3", displayName = "Mina", businessId = bizB)
      var mode = "OK"

      val authRepo = object : CashierAuthRepository {
        override fun currentConnectionState() = LoginConnectionState.CONNECTED
        override suspend fun authenticate(cashierId: String, pin: CharArray): AuthResult =
          when (mode) {
            "OK" -> AuthResult.Success(nextCashier)
            "WRONG_BIZ" -> AuthResult.Success(wrongBizCashier)
            else -> AuthResult.InvalidCredentials
          }
      }

      val mgr = SessionManager(
        authRepository = authRepo,
        sessionStorage = storage,
        isDebugBuild = false,
        clockMs = { fakeNowMs },
      )
      storage.save(session(cashierId = "csh_1", displayName = "Hanna", businessId = bizA))
      mgr.restoreSession()
      assertEquals("csh_1", (mgr.sessionState.value as SessionState.Authenticated).session.cashierId)

      // Failed switch leaves app Unauthenticated (never retains csh_1)
      mode = "FAIL"
      val failPin = charArrayOf('1', '2', '3', '4')
      val failRes = mgr.switchCashier("csh_2", failPin, expectedBusinessId = bizA)
      assertTrue(failRes is AuthResult.InvalidCredentials)
      assertTrue(mgr.sessionState.value is SessionState.Unauthenticated)
      assertNull(storage.load())
      assertTrue(failPin.all { it == '\u0000' })

      // Wrong business rejected
      mode = "WRONG_BIZ"
      val wrongBizRes = mgr.switchCashier("csh_3", charArrayOf('5', '6', '7', '8'), expectedBusinessId = bizA)
      assertTrue(wrongBizRes is AuthResult.AccountUnavailable)
      assertNull(storage.load())

      // Valid switch establishes csh_2
      mode = "OK"
      val okPin = charArrayOf('4', '3', '2', '1')
      val okRes = mgr.switchCashier("csh_2", okPin, expectedBusinessId = bizA)
      assertTrue(okRes is AuthResult.Success)
      assertEquals("csh_2", (mgr.sessionState.value as SessionState.Authenticated).session.cashierId)
      assertTrue(okPin.all { it == '\u0000' })

      // Explicit logout wipes session
      mgr.logout()
      assertTrue(mgr.sessionState.value is SessionState.Unauthenticated)
      assertNull(storage.load())
    }
  }

  @Test
  fun sessionExpiration_blocksShiftActionsAndPermissions() {
    runBlocking {
      val storage = InMemorySessionStorage()
      val expired = session(expiresAtEpochMs = fakeNowMs - 1_000L)
      val authRepo = object : CashierAuthRepository {
        override fun currentConnectionState() = LoginConnectionState.AUTH_NOT_CONFIGURED
        override suspend fun authenticate(cashierId: String, pin: CharArray) = AuthResult.AuthUnavailable
      }
      val mgr = SessionManager(authRepo, storage, clockMs = { fakeNowMs })
      storage.save(expired)
      mgr.restoreSession()
      assertTrue(mgr.sessionState.value is SessionState.Expired)
      assertNull(storage.load())

      val shiftRes = staffShiftRepo.startShift(expired)
      assertEquals(ShiftActionError.EXPIRED_SESSION, (shiftRes as ShiftActionResult.Failure).error)

      val permRes = CashierAccessGuard.evaluate(
        FailClosedPermissionPolicy,
        expired,
        ProtectedOperation.APPLY_DISCOUNT,
        fakeNowMs,
      )
      assertTrue(permRes is PermissionCheckResult.Denied)
    }
  }

  @Test
  fun privilegedOperations_failClosedWhenContractMissingOrPolicyThrows() {
    assertEquals(9, ProtectedOperation.entries.size)
    val valid = session()

    for (op in ProtectedOperation.entries) {
      val res = CashierAccessGuard.evaluate(FailClosedPermissionPolicy, valid, op, fakeNowMs)
      assertTrue("Expected $op denied", res is PermissionCheckResult.Denied)
      assertTrue((res as PermissionCheckResult.Denied).isOwnerContractMissing)
    }

    val throwingPolicy = object : CashierPermissionPolicy {
      override val isOwnerPolicyConfigured = true
      override fun checkPermission(
        session: CashierSession?,
        operation: ProtectedOperation,
        nowEpochMs: Long,
      ): PermissionCheckResult = error("Simulated authorization service crash")
    }
    val failClosed = CashierAccessGuard.evaluate(throwingPolicy, valid, ProtectedOperation.PROCESS_REFUND, fakeNowMs)
    assertTrue(failClosed is PermissionCheckResult.Denied)
  }

  @Test
  fun shiftLifecycle_preventsDuplicateStartCloseAndCrossCashierClose() {
    runBlocking {
      val c1 = session(cashierId = "csh_1", displayName = "Hanna", businessId = bizA)
      val c2 = session(cashierId = "csh_2", displayName = "Abel", businessId = bizA)

      val started = staffShiftRepo.startShift(c1)
      assertTrue(started is ShiftActionResult.Success)
      val shift = (started as ShiftActionResult.Success).shift
      assertEquals(ShiftStatus.OPEN, shift.status)
      assertTrue(shift.localReference.startsWith("KJ-SHF-"))

      // Duplicate start prevented
      val dupStart = staffShiftRepo.startShift(c1)
      assertEquals(ShiftActionError.SHIFT_ALREADY_OPEN, (dupStart as ShiftActionResult.Failure).error)

      // Cross-cashier close prevented
      val crossClose = staffShiftRepo.endShift(c2, shift.shiftId)
      assertEquals(ShiftActionError.BUSINESS_MISMATCH, (crossClose as ShiftActionResult.Failure).error)

      // Valid close
      fakeNowMs += 600_000L
      val closed = staffShiftRepo.endShift(c1, shift.shiftId)
      assertTrue(closed is ShiftActionResult.Success)
      assertEquals(ShiftStatus.CLOSED, (closed as ShiftActionResult.Success).shift.status)
      assertEquals(fakeNowMs, closed.shift.endedAtEpochMs)

      // Duplicate close prevented
      val dupClose = staffShiftRepo.endShift(c1, shift.shiftId)
      assertEquals(ShiftActionError.SHIFT_ALREADY_CLOSED, (dupClose as ShiftActionResult.Failure).error)
    }
  }

  @Test
  fun historicalCashierIdentityAndShiftSnapshot_stayImmutableAfterProfileRename() {
    runBlocking {
      val original = session(cashierId = "csh_1", displayName = "Hanna Original", businessId = bizA)
      staffShiftRepo.recordAuthenticatedStaff(original)
      val shift = (staffShiftRepo.startShift(original) as ShiftActionResult.Success).shift
      val sale = finalizeSale(original).sale

      // Rename staff profile later
      val renamed = original.copy(displayName = "Hanna Renamed")
      staffShiftRepo.recordAuthenticatedStaff(renamed)

      val liveProfile = staffShiftRepo.observeStaffForBusiness(bizA).first().first()
      assertEquals("Hanna Renamed", liveProfile.displayName)

      val reloadedShift = db.staffShiftDao().getShiftById(bizA, shift.shiftId)!!
      val reloadedSale = saleRepo.getFinalizedSale(bizA, sale.saleId)!!
      assertEquals("Hanna Original", reloadedShift.cashierDisplayNameSnapshot)
      assertEquals("Hanna Original", reloadedSale.cashierDisplayName)
    }
  }

  @Test
  fun shiftSummary_computesAuthoritativeTotalsExcludesOtherCashierAndDebugPreview() {
    runBlocking {
      val c1 = session(cashierId = "csh_1", displayName = "Hanna", businessId = bizA)
      val c2 = session(cashierId = "csh_2", displayName = "Abel", businessId = bizA)
      val dbg = session(cashierId = "csh_1", displayName = "Debug", businessId = bizA, source = SessionSource.DEBUG_PREVIEW)

      // Sale BEFORE shift
      finalizeSale(c1, priceMinor = 5_000L)

      fakeNowMs += 10_000L
      val shift = (staffShiftRepo.startShift(c1) as ShiftActionResult.Success).shift

      // Two sales inside shift by c1 (one marked synced)
      val s1 = finalizeSale(c1, priceMinor = 10_000L).sale // grand = 11_500
      fakeNowMs += 5_000L
      val s2 = finalizeSale(c1, priceMinor = 20_000L).sale // grand = 23_000
      db.saleDao().updateSaleSyncState(bizA, s2.saleId, SaleStatus.ACCEPTED_BY_OWNER.name, SyncOutboxStatus.SYNCED.name)

      // Sale by c2 inside same time window (must NOT count for c1)
      finalizeSale(c2, priceMinor = 99_000L)

      // Debug preview sale inside same time window (must NOT count for production shift)
      finalizeSale(dbg, businessId = bizA, priceMinor = 50_000L)

      val summary = staffShiftRepo.observeActiveShiftSummary(c1).first()
      assertNotNull(summary)
      assertEquals(2, summary!!.transactionCount)
      assertEquals(s1.grandTotalMinor + s2.grandTotalMinor, summary.cashSalesMinor)
      assertEquals(s1.grandTotalMinor + s2.grandTotalMinor, summary.totalSalesMinor)
      assertEquals(1, summary.pendingSyncCount)
      assertEquals(1, summary.syncedCount)

      // Verify debug shifts are hidden from production history
      val dbgShift = (staffShiftRepo.startShift(dbg) as ShiftActionResult.Success).shift
      assertTrue(dbgShift.isDebugPreviewShift)
      val prodHistory = staffShiftRepo.observeRecentShiftSummaries(c1).first()
      assertEquals(listOf(shift.shiftId), prodHistory.map { it.shift.shiftId })
    }
  }

  @Test
  fun processDeathAndRestartRecovery_restoresOpenShiftFromDiskAndRespectsTimezone() {
    val dbFile = File(context.cacheDir, "kj_batch8_restart_test_${System.nanoTime()}.db")
    try {
      val db1 = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
        .allowMainThreadQueries()
        .addMigrations(KurtJamboDatabase.MIGRATION_1_2, KurtJamboDatabase.MIGRATION_2_3, KurtJamboDatabase.MIGRATION_3_4, KurtJamboDatabase.MIGRATION_4_5, KurtJamboDatabase.MIGRATION_5_6, KurtJamboDatabase.MIGRATION_6_7, KurtJamboDatabase.MIGRATION_7_8)
        .build()
      val repo1 = RoomStaffAndShiftRepository(db1.staffShiftDao(), clockMs = { fakeNowMs })
      val c1 = session(cashierId = "csh_1", displayName = "Hanna", businessId = bizA)
      val opened = runBlocking { repo1.startShift(c1) as ShiftActionResult.Success }.shift
      db1.close()

      // Simulate restart by reopening database file
      val db2 = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
        .allowMainThreadQueries()
        .addMigrations(KurtJamboDatabase.MIGRATION_1_2, KurtJamboDatabase.MIGRATION_2_3, KurtJamboDatabase.MIGRATION_3_4, KurtJamboDatabase.MIGRATION_4_5, KurtJamboDatabase.MIGRATION_5_6, KurtJamboDatabase.MIGRATION_6_7, KurtJamboDatabase.MIGRATION_7_8)
        .build()
      val repo2 = RoomStaffAndShiftRepository(db2.staffShiftDao(), clockMs = { fakeNowMs + 60_000L })
      val restored = runBlocking { repo2.getActiveShift(c1) }
      assertNotNull(restored)
      assertEquals(opened.shiftId, restored!!.shiftId)
      assertEquals(opened.localReference, restored.localReference)
      assertEquals(ShiftStatus.OPEN, restored.status)
      db2.close()

      // Timezone formatter sanity
      val originalTz = TimeZone.getDefault()
      try {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val utcStr = ShiftTimeFormatter.formatLocalDateTime(fakeNowMs)
        TimeZone.setDefault(TimeZone.getTimeZone("Africa/Addis_Ababa"))
        val eatStr = ShiftTimeFormatter.formatLocalDateTime(fakeNowMs)
        assertTrue(utcStr != eatStr)
      } finally {
        TimeZone.setDefault(originalTz)
      }
    } finally {
      dbFile.delete()
      File("${dbFile.absolutePath}-wal").delete()
      File("${dbFile.absolutePath}-shm").delete()
    }
  }

  @Test
  fun migration3To4_preservesAllExistingV3SalesAndOutboxRecords() {
    val dbFile = File(context.cacheDir, "kj_batch8_mig_test_${System.nanoTime()}.db")
    try {
      // Create a genuine v3 SQLite schema with existing sale + outbox rows
      val factory = FrameworkSQLiteOpenHelperFactory()
      val helper = factory.create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
          .name(dbFile.absolutePath)
          .callback(
            object : SupportSQLiteOpenHelper.Callback(3) {
              override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `product_categories` (`id` TEXT NOT NULL, `businessId` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_categories_businessId_isActive_sortOrder` ON `product_categories` (`businessId`, `isActive`, `sortOrder`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `products` (`id` TEXT NOT NULL, `businessId` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `categoryName` TEXT NOT NULL, `name` TEXT NOT NULL, `code` TEXT, `barcode` TEXT, `description` TEXT, `unitPriceMinor` INTEGER NOT NULL, `currencyCode` TEXT NOT NULL, `imageResName` TEXT, `imageLocalPath` TEXT, `isAvailable` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `trackStock` INTEGER NOT NULL, `stockQuantity` INTEGER, `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_isActive_categoryId` ON `products` (`businessId`, `isActive`, `categoryId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_name` ON `products` (`businessId`, `name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_code` ON `products` (`businessId`, `code`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_businessId_barcode` ON `products` (`businessId`, `barcode`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `local_sale_records` (`saleId` TEXT NOT NULL, `businessId` TEXT NOT NULL, `totalAmountMinor` INTEGER NOT NULL, `currencyCode` TEXT NOT NULL, `completedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`saleId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_sale_records_businessId_completedAtEpochMs` ON `local_sale_records` (`businessId`, `completedAtEpochMs`)")
                KurtJamboDatabase.MIGRATION_1_2.migrate(db)
                KurtJamboDatabase.MIGRATION_2_3.migrate(db)
                db.execSQL(
                  """
                  INSERT INTO sales (
                    saleId, idempotencyKey, localReference, businessId, cashierId, cashierDisplayName,
                    sessionSource, createdAtEpochMs, currencyCode, currencyFractionDigits,
                    subtotalMinor, discountAmountMinor, discountLabel, taxableBaseMinor, taxAmountMinor,
                    taxMode, taxRateBasisPoints, taxLabel, grandTotalMinor, roundingMode,
                    saleStatus, syncStatus, isProvisionalReference, receiptCreatedAtEpochMs
                  ) VALUES (
                    'sale_v3_1', 'idem_v3_1', 'KJ-LOC-V3-0001', 'biz_alpha', 'csh_legacy', 'Legacy Cashier',
                    'OWNER_AUTHENTICATED', 1766200000000, 'ETB', 2,
                    10000, 0, NULL, 10000, 1500,
                    'EXCLUSIVE', 1500, 'VAT', 11500, 'HALF_UP',
                    'PENDING_OWNER_SYNC', 'PENDING', 1, 1766200000000
                  )
                  """.trimIndent(),
                )
                db.execSQL(
                  """
                  INSERT INTO sync_outbox (
                    outboxId, businessId, entityType, entityId, idempotencyKey,
                    operationType, payloadSummary, status, attemptCount, createdAtEpochMs, updatedAtEpochMs
                  ) VALUES (
                    'out_v3_1', 'biz_alpha', 'SALE', 'sale_v3_1', 'idem_v3_1',
                    'CREATE_SALE', 'ref=KJ-LOC-V3-0001', 'PENDING', 0, 1766200000000, 1766200000000
                  )
                  """.trimIndent(),
                )
              }

              override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            },
          )
          .build(),
      )
      helper.writableDatabase.close()
      helper.close()

      // Open with Room v6 (MIGRATION_3_4 -> MIGRATION_4_5 -> MIGRATION_5_6)
      val migratedDb = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
        .allowMainThreadQueries()
        .addMigrations(
          KurtJamboDatabase.MIGRATION_1_2,
          KurtJamboDatabase.MIGRATION_2_3,
          KurtJamboDatabase.MIGRATION_3_4,
          KurtJamboDatabase.MIGRATION_4_5,
          KurtJamboDatabase.MIGRATION_5_6,
          KurtJamboDatabase.MIGRATION_6_7,
          KurtJamboDatabase.MIGRATION_7_8,
        )
        .build()

      runBlocking {
        val preservedSale = migratedDb.saleDao().getSaleById("biz_alpha", "sale_v3_1")
        assertNotNull(preservedSale)
        assertEquals("Legacy Cashier", preservedSale!!.cashierDisplayName)
        assertEquals(11500L, preservedSale.grandTotalMinor)

        val preservedOutbox = migratedDb.saleDao().getOutboxEntryForSale("biz_alpha", "sale_v3_1")
        assertNotNull(preservedOutbox)
        assertEquals("PENDING", preservedOutbox!!.status)

        // New v4 tables work immediately
        val repo = RoomStaffAndShiftRepository(migratedDb.staffShiftDao(), clockMs = { fakeNowMs })
        val shiftRes = repo.startShift(session(cashierId = "csh_legacy", displayName = "Legacy Cashier", businessId = "biz_alpha"))
        assertTrue(shiftRes is ShiftActionResult.Success)
      }
      migratedDb.close()

      // Double-check raw SQLite version matches current SCHEMA_VERSION (v3 -> v4 -> v5 -> v6 -> v7)
      val rawCheck = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
      assertEquals(KurtJamboDatabase.SCHEMA_VERSION, rawCheck.version)
      rawCheck.close()
    } finally {
      dbFile.delete()
      File("${dbFile.absolutePath}-wal").delete()
      File("${dbFile.absolutePath}-shm").delete()
    }
  }

  @Test
  fun profileScreen_rendersCashierBadgeShiftControlsAndPermissionsDialog() {
    var startClicked = false
    var switchClicked = false
    composeRule.setContent {
      KurtJamboCashierTheme {
        ProfileScreen(
          uiState = ProfileUiState(
            activeSession = session(cashierId = "csh_1", displayName = "Hanna", businessId = bizA),
          ),
          onStartShift = { startClicked = true },
          onRequestEndShift = {},
          onDismissEndShiftDialog = {},
          onConfirmEndShift = {},
          onOpenPermissionsDialog = {},
          onDismissPermissionsDialog = {},
          onRequestSwitchCashier = { switchClicked = true },
          onDismissSwitchCashierDialog = {},
          onConfirmSwitchCashier = {},
          onRequestLogout = {},
          onDismissLogoutDialog = {},
          onConfirmLogout = {},
        )
      }
    }

    composeRule.onNodeWithTag("screen_profile").assertIsDisplayed()
    composeRule.onNodeWithText("CASHIER").assertIsDisplayed()
    composeRule.onNodeWithTag("profile_cashier_name").assertIsDisplayed()
    composeRule.onNodeWithTag("profile_start_shift_button").performScrollTo().performClick()
    assertTrue(startClicked)
    composeRule.onNodeWithTag("profile_switch_cashier_button").performScrollTo().performClick()
    assertTrue(switchClicked)
    composeRule.onNodeWithTag("profile_logout_button").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun profileScreen_permissionsDialogListsAllRestrictedOperationsFailClosed() {
    composeRule.setContent {
      KurtJamboCashierTheme {
        ProfileScreen(
          uiState = ProfileUiState(
            activeSession = session(),
            isPermissionsDialogVisible = true,
          ),
          onStartShift = {},
          onRequestEndShift = {},
          onDismissEndShiftDialog = {},
          onConfirmEndShift = {},
          onOpenPermissionsDialog = {},
          onDismissPermissionsDialog = {},
          onRequestSwitchCashier = {},
          onDismissSwitchCashierDialog = {},
          onConfirmSwitchCashier = {},
          onRequestLogout = {},
          onDismissLogoutDialog = {},
          onConfirmLogout = {},
        )
      }
    }

    composeRule.onNodeWithTag("profile_permissions_close_button").assertIsDisplayed()
    composeRule.onNodeWithText("Apply Discounts").assertIsDisplayed()
    composeRule.onNodeWithText("Process Refunds").performScrollTo().assertIsDisplayed()
  }
}
