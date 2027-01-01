package com.example

import android.content.ComponentCallbacks2
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.cache.CacheHygieneManager
import com.example.data.cart.RoomCartRepository
import com.example.data.history.RoomTransactionHistoryRepository
import com.example.data.local.CartDao
import com.example.data.local.CatalogRepository
import com.example.data.local.DatabaseMaintenanceManager
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalShiftEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.ReportingDao
import com.example.data.local.RoomCatalogRepository
import com.example.data.local.RoomSalesSummaryRepository
import com.example.data.local.StorageGuard
import com.example.data.payment.RoomSaleRepository
import com.example.data.security.InMemoryFinancialConfigStorage
import com.example.data.security.InMemoryOwnerPairingStorage
import com.example.data.sync.RoomOwnerSyncCoordinator
import com.example.data.sync.v2.InMemoryOwnerV2IdentityStore
import com.example.data.sync.v2.OwnerV2LanClient
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartAddResult
import com.example.domain.cart.CartMutationResult
import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxMode
import com.example.domain.finance.TaxPolicy
import com.example.domain.history.ResolvedDateRange
import com.example.domain.history.TransactionHistoryCursor
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncRunResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.nio.file.Files
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJStage2DatabaseScalabilityTest {

  private lateinit var context: Context
  private lateinit var tempDir: File
  private var db: KurtJamboDatabase? = null

  @Before
  fun setUp() {
    DatabaseRecoveryGate.resetForTesting()
    context = ApplicationProvider.getApplicationContext()
    tempDir = Files.createTempDirectory("kj_stage2_test").toFile()
    db = Room.databaseBuilder(
      context,
      KurtJamboDatabase::class.java,
      File(tempDir, "stage2.db").absolutePath,
    )
      .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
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
  }

  @After
  fun tearDown() {
    DatabaseRecoveryGate.resetForTesting()
    runCatching { db?.close() }
    db = null
    tempDir.deleteRecursively()
  }

  @Test
  fun migration6To7_createsCompositeIndexesAndPreservesData() = runBlocking {
    val dbFile = File(tempDir, "mig_v6_to_v7.db")
    val schemaV6Json = File("schemas/com.example.data.local.KurtJamboDatabase/6.json").readText()
    val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
    val parsed = org.json.JSONObject(schemaV6Json).getJSONObject("database")
    val entities = parsed.getJSONArray("entities")
    for (i in 0 until entities.length()) {
      val e = entities.getJSONObject(i)
      val tableName = e.getString("tableName")
      val sql = e.getString("createSql").replace("\${TABLE_NAME}", tableName)
      raw.execSQL(sql)
      val indices = e.optJSONArray("indices")
      if (indices != null) {
        for (j in 0 until indices.length()) {
          val idxSql = indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName)
          raw.execSQL(idxSql)
        }
      }
    }
    raw.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
    raw.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '${parsed.getString("identityHash")}')")
    raw.execSQL(
      """
      INSERT INTO sales (
        saleId, idempotencyKey, localReference, businessId, cashierId, cashierDisplayName,
        sessionSource, createdAtEpochMs, currencyCode, currencyFractionDigits,
        subtotalMinor, discountAmountMinor, discountLabel, taxableBaseMinor, taxAmountMinor,
        taxMode, taxRateBasisPoints, taxLabel, grandTotalMinor, roundingMode,
        saleStatus, syncStatus, isProvisionalReference, receiptCreatedAtEpochMs, ownerReference
      ) VALUES (
        'sale_v6_keep', 'idem_v6_keep', 'KJ-V6-001', 'biz_a', 'csh_1', 'Dawit',
        'OWNER_AUTHENTICATED', 1735000000000, 'ETB', 2,
        5000, 0, NULL, 5000, 0, NULL, NULL, NULL, 5000, 'HALF_UP',
        'ACCEPTED_BY_OWNER', 'SYNCED', 0, 1735000000000, 'OWN-V6-1'
      )
      """.trimIndent(),
    )
    raw.version = 6
    raw.close()

    val migrated = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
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
      val sqlite = migrated.openHelper.readableDatabase
      assertEquals(8, sqlite.version)
      val indexes = HashSet<String>()
      sqlite.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { c ->
        while (c.moveToNext()) indexes.add(c.getString(0))
      }
      assertTrue(indexes.contains("index_sales_businessId_cashierId_createdAtEpochMs"))
      assertTrue(indexes.contains("index_sales_businessId_currencyCode_createdAtEpochMs"))
      assertTrue(indexes.contains("index_sync_outbox_businessId_entityId"))

      val kept = migrated.saleDao().getSaleById("biz_a", "sale_v6_keep")
      assertNotNull(kept)
      assertEquals(5000L, kept!!.grandTotalMinor)
      assertEquals("OWN-V6-1", kept.ownerReference)
    } finally {
      migrated.close()
    }
  }

  @Test
  fun keysetPagination_historyOutboxShiftsProducts_noDuplicatesOrSkips() = runBlocking {
    val database = requireNotNull(db)
    val biz = "biz_keyset"
    val baseMs = 1_735_000_000_000L

    // Insert 25 sales sharing timestamps in pairs to exercise tie-breaker ordering.
    for (i in 0 until 25) {
      val ts = baseMs + (i / 2) * 1000L
      val saleId = "sale_%03d".format(i)
      insertSampleSale(database, biz, saleId, ts, "ETB", 2, 1000L + i, "CASH", "SYNCED", "ACCEPTED_BY_OWNER", ackTs = ts)
    }

    val historyRepo = RoomTransactionHistoryRepository(database.saleDao(), Dispatchers.Unconfined)
    val collectedIds = ArrayList<String>()
    var cursor: TransactionHistoryCursor? = null
    do {
      val page = historyRepo.getHistoryKeysetPage(
        businessId = biz,
        dateRange = ResolvedDateRange(null, null),
        cursor = cursor,
        limit = 7,
      )
      collectedIds.addAll(page.items.map { it.saleId })
      cursor = page.nextCursor
    } while (cursor != null)
    assertEquals(25, collectedIds.size)
    assertEquals(25, collectedIds.toSet().size)

    // Outbox keyset pagination
    val outboxIds = ArrayList<String>()
    var outTs: Long? = null
    var outId = ""
    while (true) {
      val page = database.saleDao().getOutboxHistoryKeysetPage(
        businessId = biz,
        beforeCreatedAtEpochMs = outTs,
        beforeOutboxId = outId,
        limit = 6,
      )
      if (page.isEmpty()) break
      outboxIds.addAll(page.map { it.outboxId })
      val last = page.last()
      outTs = last.createdAtEpochMs
      outId = last.outboxId
      if (page.size < 6) break
    }
    assertEquals(25, outboxIds.size)
    assertEquals(25, outboxIds.toSet().size)

    // Shift keyset pagination
    for (i in 0 until 10) {
      database.staffShiftDao().insertShift(
        LocalShiftEntity(
          shiftId = "sh_%02d".format(i),
          localReference = "SH-$i",
          businessId = biz,
          cashierId = "csh_1",
          cashierDisplayNameSnapshot = "Cashier 1",
          sessionSource = "OWNER_AUTHENTICATED",
          status = "CLOSED",
          startedAtEpochMs = baseMs + (i / 2) * 1000L,
          endedAtEpochMs = baseMs + (i / 2) * 1000L + 500L,
          updatedAtEpochMs = baseMs + i * 1000L,
        ),
      )
    }
    val shiftPage1 = database.staffShiftDao().getShiftsKeysetPage(biz, false, limit = 4)
    val shiftPage2 = database.staffShiftDao().getShiftsKeysetPage(
      biz,
      false,
      beforeStartedAtEpochMs = shiftPage1.last().startedAtEpochMs,
      beforeShiftId = shiftPage1.last().shiftId,
      limit = 4,
    )
    val shiftPage3 = database.staffShiftDao().getShiftsKeysetPage(
      biz,
      false,
      beforeStartedAtEpochMs = shiftPage2.last().startedAtEpochMs,
      beforeShiftId = shiftPage2.last().shiftId,
      limit = 4,
    )
    val allShiftIds = (shiftPage1 + shiftPage2 + shiftPage3).map { it.shiftId }
    assertEquals(10, allShiftIds.size)
    assertEquals(10, allShiftIds.toSet().size)

    // Product keyset pagination
    database.catalogDao().upsertCategories(
      listOf(LocalProductCategoryEntity("cat_1", biz, "Drinks", 0, true, baseMs)),
    )
    val prods = (0 until 15).map { idx ->
      LocalProductEntity(
        id = "p_%02d".format(idx),
        businessId = biz,
        categoryId = "cat_1",
        categoryName = "Drinks",
        name = "Item %02d".format(idx % 5),
        code = "C$idx",
        barcode = null,
        description = null,
        unitPriceMinor = 1000L,
        currencyCode = "ETB",
        imageResName = null,
        imageLocalPath = null,
        isAvailable = true,
        isActive = true,
        trackStock = false,
        stockQuantity = null,
        isTaxable = true,
        updatedAtEpochMs = baseMs,
      )
    }
    database.catalogDao().upsertProducts(prods)
    val collectedProds = ArrayList<String>()
    var afterName: String? = null
    var afterId = ""
    while (true) {
      val page = database.catalogDao().getProductsKeysetPage(
        businessId = biz,
        afterName = afterName,
        afterId = afterId,
        limit = 4,
      )
      if (page.isEmpty()) break
      collectedProds.addAll(page.map { it.id })
      afterName = page.last().name
      afterId = page.last().id
      if (page.size < 4) break
    }
    assertEquals(15, collectedProds.size)
    assertEquals(15, collectedProds.toSet().size)
  }

  @Test
  fun cartMaxLines200_enforcedOnBothAddProductAndAddConfiguredProduct() = runBlocking {
    val database = requireNotNull(db)
    val repo = RoomCartRepository(
      cartDao = database.cartDao(),
      financialConfigStorage = InMemoryFinancialConfigStorage(),
      ioDispatcher = Dispatchers.Unconfined,
    )
    val biz = "biz_cart"
    repo.bindBusiness(biz)

    for (i in 0 until CartDao.MAX_CART_LINES) {
      val p = CatalogProduct(
        id = "prod_$i",
        businessId = biz,
        categoryId = "cat_1",
        categoryName = "General",
        name = "Product $i",
        unitPriceMinor = 100L,
        currencyCode = "ETB",
        isAvailable = true,
        isActive = true,
      )
      val r = repo.addProduct(p, biz)
      assertTrue("Expected Added at index $i, got $r", r is CartAddResult.Added)
    }

    val extra = CatalogProduct(
      id = "prod_overflow",
      businessId = biz,
      categoryId = "cat_1",
      categoryName = "General",
      name = "Overflow Item",
      unitPriceMinor = 100L,
      currencyCode = "ETB",
      isAvailable = true,
      isActive = true,
    )
    assertTrue(repo.addProduct(extra, biz) is CartAddResult.Unavailable)
    val configuredRes = repo.addConfiguredProduct(extra, biz, quantity = 1)
    assertTrue(configuredRes is CartMutationResult.CartFull)
    assertEquals(CartDao.MAX_CART_LINES, repo.snapshot.value.items.size)

    // Incrementing an EXISTING line at cap MUST still succeed.
    val existing = CatalogProduct(
      id = "prod_0",
      businessId = biz,
      categoryId = "cat_1",
      categoryName = "General",
      name = "Product 0",
      unitPriceMinor = 100L,
      currencyCode = "ETB",
      isAvailable = true,
      isActive = true,
    )
    assertTrue(repo.addProduct(existing, biz) is CartAddResult.Added)
    assertEquals(CartDao.MAX_CART_LINES, repo.snapshot.value.items.size)
  }

  @Test
  fun multiCurrencySummaries_neverSumMixedCurrenciesOrHardcodeEtb() = runBlocking {
    val database = requireNotNull(db)
    val biz = "biz_fx"
    val now = System.currentTimeMillis()
    insertSampleSale(database, biz, "s_usd", now, "USD", 2, 2500L, "CASH", "PENDING", "PENDING_OWNER_SYNC")
    insertSampleSale(database, biz, "s_jpy", now, "JPY", 0, 1200L, "CASH", "PENDING", "PENDING_OWNER_SYNC")

    val summaryRepo = RoomSalesSummaryRepository(
      dao = database.catalogDao(),
      saleDao = database.saleDao(),
      clockMs = { now },
      ioDispatcher = Dispatchers.Unconfined,
    )
    val daily = summaryRepo.observeTodaySummary(biz).first()
    assertTrue(daily.hasMixedCurrencies)
    assertEquals(2, daily.transactionCount)
    assertTrue(daily.totalAmountMinor == 2500L || daily.totalAmountMinor == 1200L)

    val historyRepo = RoomTransactionHistoryRepository(database.saleDao(), Dispatchers.Unconfined)
    val histSummary = historyRepo.observeSummary(biz).first()
    assertTrue(histSummary.hasMixedCurrencies)
    assertEquals(2, histSummary.currencyBuckets.size)
    assertTrue(histSummary.currencyBuckets.any { it.currencyConfig == CurrencyConfig("USD", 2) && it.totalSalesMinor == 2500L })
    assertTrue(histSummary.currencyBuckets.any { it.currencyConfig == CurrencyConfig("JPY", 0) && it.totalSalesMinor == 1200L })
  }

  @Test
  fun maintenanceManager_prunesOnlyOldAckedOutboxAndDefersWhileBusy() = runBlocking {
    val database = requireNotNull(db)
    val biz = "biz_maint"
    val now = 1_750_000_000_000L
    val oldTs = now - 120L * DatabaseMaintenanceManager.MS_PER_DAY
    val tempStale = File(tempDir, "stale.tmp").apply {
      writeText("tmp")
      setLastModified(now - 24L * 60L * 60L * 1000L)
    }

    // 1. Old acked SYNCED sale (eligible for outbox metadata prune when minRetain = 0)
    insertSampleSale(database, biz, "s_old_synced", oldTs, "ETB", 2, 1000L, "CASH", "SYNCED", "ACCEPTED_BY_OWNER", ackTs = oldTs)
    // 2. Old PENDING sale (MUST NEVER be pruned!)
    insertSampleSale(database, biz, "s_old_pending", oldTs, "ETB", 2, 2000L, "CASH", "PENDING", "PENDING_OWNER_SYNC")
    // 3. Old FAILED sale (MUST NEVER be pruned!)
    insertSampleSale(database, biz, "s_old_failed", oldTs, "ETB", 2, 3000L, "CASH", "FAILED", "PENDING_OWNER_SYNC")
    // 4. Old BLOCKED_DEBUG_PREVIEW sale (MUST NEVER be pruned!)
    insertSampleSale(database, biz, "s_old_debug", oldTs, "ETB", 2, 4000L, "CASH", "BLOCKED_DEBUG_PREVIEW", "COMPLETED_LOCAL")

    val mgr = DatabaseMaintenanceManager(
      dbFile = File(tempDir, "stage2.db"),
      writableDatabaseProvider = { database.openHelper.writableDatabase },
      pruneSyncedOutbox = { cutoff, _ ->
        database.saleDao().pruneSyncedOutboxBefore(cutoffEpochMs = cutoff, minRetainCount = 0, businessId = biz)
      },
      tempDirsProvider = { listOf(tempDir) },
      clockMs = { now },
      ioDispatcher = Dispatchers.Unconfined,
    )

    // Verify mutual exclusion: maintenance defers while checkout holds gate!
    val deferred = DatabaseRecoveryGate.runWithCheckoutAccess {
      mgr.runMaintenancePass()
    }
    assertNotNull(deferred)
    assertTrue(deferred!!.wasDeferred)
    assertTrue(tempStale.exists())

    // Run while idle
    val report = mgr.runMaintenancePass(
      allowVacuum = true,
      outboxRetentionDays = 90,
      minRetainSyncedOutboxRows = 100,
    )
    assertFalse(report.wasDeferred)
    assertTrue(report.quickCheckHealthy)
    assertTrue(report.optimizeExecuted)
    assertEquals(1, report.deletedTempFiles)
    assertFalse(tempStale.exists())

    // Confirm unsynced/failed/debug outbox rows remain AND finalized sales remain intact!
    assertNotNull(database.saleDao().getSaleById(biz, "s_old_synced"))
    assertNotNull(database.saleDao().getOutboxEntryForSale(biz, "s_old_pending"))
    assertNotNull(database.saleDao().getOutboxEntryForSale(biz, "s_old_failed"))
    assertNotNull(database.saleDao().getOutboxEntryForSale(biz, "s_old_debug"))
  }

  @Test
  fun cacheHygieneManager_respectsBoundsTrimLevelsAndInvalidation() {
    val now = 1_750_000_000_000L
    val protectedStagingDir = File(tempDir, "cache_hygiene_test").apply { mkdirs() }
    val staleTmp = File(protectedStagingDir, "junk.tmp").apply {
      writeText("stale")
      setLastModified(now - 24L * 60L * 60L * 1000L)
    }
    val rollbackTmp = File(protectedStagingDir, "restore_rollback_1.tmp").apply {
      writeText("keep")
      setLastModified(now - 24L * 60L * 60L * 1000L)
    }
    val stageTmp = File(protectedStagingDir, "restore_stage_1.tmp").apply {
      writeText("keep")
      setLastModified(now - 24L * 60L * 60L * 1000L)
    }
    val preRestoreTmp = File(protectedStagingDir, "pre_restore_1.tmp").apply {
      writeText("keep")
      setLastModified(now - 24L * 60L * 60L * 1000L)
    }
    val exportSnapTmp = File(protectedStagingDir, "export_snapshot_1.db.tmp").apply {
      writeText("keep")
      setLastModified(now - 24L * 60L * 60L * 1000L)
    }
    val gateProtectedTmp = File(protectedStagingDir, "custom_active.tmp").apply {
      writeText("keep")
      setLastModified(now - 24L * 60L * 60L * 1000L)
    }
    DatabaseRecoveryGate.protectFile(gateProtectedTmp)
    try {
      val cache = CacheHygieneManager(
        maxEntries = 4,
        maxBytes = 400L,
        cacheDirsProvider = { listOf(protectedStagingDir) },
        clockMs = { now },
      )
      // Verify LRU eviction order: access "a" so "b" becomes eldest.
      cache.put("a", 100L, CacheHygieneManager.TAG_CATALOG)
      cache.put("b", 100L, CacheHygieneManager.TAG_CATALOG)
      cache.put("c", 100L, CacheHygieneManager.TAG_SUMMARY)
      cache.put("d", 100L, CacheHygieneManager.TAG_GENERAL)
      cache.put("a", 100L, CacheHygieneManager.TAG_CATALOG) // touch "a" -> LRU is now "b"
      cache.put("e", 100L, CacheHygieneManager.TAG_GENERAL)
      assertFalse("Expected LRU entry 'b' to be evicted", cache.contains("b"))
      assertTrue("Expected recently used entry 'a' to remain", cache.contains("a"))
      assertTrue(cache.snapshot().approximateBytes <= 400L)
      assertTrue(cache.snapshot().evictionCount >= 1L)

      // Verify TRIM_MEMORY_UI_HIDDEN (20) trims to 50% (2 entries / 200 bytes), NOT 25%!
      cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
      assertEquals(2, cache.snapshot().entryCount)
      assertEquals(200L, cache.snapshot().approximateBytes)

      // Verify TRIM_MEMORY_RUNNING_CRITICAL (15) trims to 25% (1 entry / 100 bytes).
      cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
      assertEquals(1, cache.snapshot().entryCount)
      assertEquals(100L, cache.snapshot().approximateBytes)

      // Tag invalidation still works cleanly.
      cache.put("cat_1", 50L, CacheHygieneManager.TAG_CATALOG)
      cache.put("sum_1", 50L, CacheHygieneManager.TAG_SUMMARY)
      cache.onProductOrCategoryChanged()
      assertFalse(cache.contains("cat_1"))
      assertTrue(cache.contains("sum_1"))

      // Literal 80 == TRIM_MEMORY_COMPLETE (clears all without deprecated constant warning).
      cache.onTrimMemory(80)
      assertEquals(0, cache.snapshot().entryCount)
      assertEquals(0L, cache.snapshot().approximateBytes)

      // Verify stale cleanup deletes only ordinary temp file and spares every backup/protected file.
      val deleted = cache.cleanupStaleCacheFiles(maxAgeMs = 1_000L)
      assertEquals(1, deleted)
      assertFalse(staleTmp.exists())
      assertTrue(rollbackTmp.exists())
      assertTrue(stageTmp.exists())
      assertTrue(preRestoreTmp.exists())
      assertTrue(exportSnapTmp.exists())
      assertTrue(gateProtectedTmp.exists())
    } finally {
      DatabaseRecoveryGate.unprotectFile(gateProtectedTmp)
    }
  }

  @Test
  fun reportingCashierPerformance_noCorrelatedSubquery_returnsLatestDisplayName() = runBlocking {
    val database = requireNotNull(db)
    val biz = "biz_rep"
    insertSampleSale(database, biz, "s_1", 1000L, "ETB", 2, 1000L, "CASH", "SYNCED", "ACCEPTED_BY_OWNER", cashierName = "Old Name", ackTs = 1000L)
    // Duplicate timestamp tie-breaking: s_b > s_a lexicographically, so s_b's display name must win deterministically.
    insertSampleSale(database, biz, "s_a", 2000L, "ETB", 2, 1500L, "CASH", "SYNCED", "ACCEPTED_BY_OWNER", cashierName = "Tie Older Id", ackTs = 2000L)
    insertSampleSale(database, biz, "s_b", 2000L, "ETB", 2, 2000L, "CASH", "SYNCED", "ACCEPTED_BY_OWNER", cashierName = "Tie Winner Id", ackTs = 2000L)

    val rows = database.reportingDao().getCashierPerformancePage(
      businessId = biz,
      currencyCode = "ETB",
      startEpochMs = null,
      endEpochMsExclusive = null,
      limit = 10,
      offset = 0,
    )
    assertEquals(1, rows.size)
    assertEquals("Tie Winner Id", rows[0].cashierDisplayNameSnapshot)
    assertEquals(4500L, rows[0].grossSalesMinor)
    assertEquals(3, rows[0].transactionCount)

    // Execute EXPLAIN QUERY PLAN against the ACTUAL ReportingDao.CASHIER_PERFORMANCE_QUERY!
    val executableSql = ReportingDao.CASHIER_PERFORMANCE_QUERY
      .replace(":businessId", "'$biz'")
      .replace(":currencyCode", "'ETB'")
      .replace(":startEpochMs", "NULL")
      .replace(":endEpochMsExclusive", "NULL")
      .replace(":limit", "10")
      .replace(":offset", "0")
    val plan = buildString {
      database.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $executableSql").use { c ->
        while (c.moveToNext()) appendLine(c.getString(3))
      }
    }
    assertFalse("Unexpected correlated scalar subquery in actual query plan:\n$plan", plan.contains("CORRELATED SCALAR SUBQUERY", ignoreCase = true))
    assertTrue("Expected index usage in actual query plan:\n$plan", plan.contains("index_sales_businessId_currencyCode_createdAtEpochMs") || plan.contains("sqlite_autoindex_sales_1"))

    // Verify getShiftPerformanceKeysetPage handles duplicate startedAtEpochMs with no skips or duplicates.
    for (i in 0 until 5) {
      database.staffShiftDao().insertShift(
        LocalShiftEntity(
          shiftId = "rsh_%02d".format(i),
          localReference = "RSH-$i",
          businessId = biz,
          cashierId = "csh_1",
          cashierDisplayNameSnapshot = "Tie Winner Id",
          sessionSource = "OWNER_AUTHENTICATED",
          status = "CLOSED",
          startedAtEpochMs = 1000L + (i / 2) * 1000L,
          endedAtEpochMs = 2500L,
          updatedAtEpochMs = 3000L,
        ),
      )
    }
    val collected = ArrayList<String>()
    var beforeTs: Long? = null
    var beforeId = ""
    while (true) {
      val page = database.reportingDao().getShiftPerformanceKeysetPage(
        businessId = biz,
        currencyCode = "ETB",
        startEpochMs = null,
        endEpochMsExclusive = null,
        beforeStartedAtEpochMs = beforeTs,
        beforeShiftId = beforeId,
        limit = 2,
      )
      if (page.isEmpty()) break
      collected.addAll(page.map { it.shiftId })
      beforeTs = page.last().startedAtEpochMs
      beforeId = page.last().shiftId
      if (page.size < 2) break
    }
    assertEquals(5, collected.size)
    assertEquals(5, collected.toSet().size)
  }

  @Test
  fun ownerV2LanClient_streamingChunkedAndMalformedHttpValidation() {
    val client = OwnerV2LanClient(
      identityStore = InMemoryOwnerV2IdentityStore(),
    )

    assertEquals(200, client.parseHttpStatusCode("HTTP/1.1 200 OK"))
    assertEquals(401, client.parseHttpStatusCode("HTTP/1.0 401 Unauthorized"))
    assertNull(client.parseHttpStatusCode("NOT_HTTP 200 OK"))
    assertNull(client.parseHttpStatusCode("HTTP/1.1 999 Weird"))

    val chunked = "5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n".toByteArray(Charsets.UTF_8)
    assertEquals("hello world", client.readChunkedBody(ByteArrayInputStream(chunked), 1024))

    try {
      client.readChunkedBody(ByteArrayInputStream(chunked), 8)
      fail("Expected oversized chunked body rejection")
    } catch (_: IllegalStateException) {
      // expected
    }

    try {
      client.readFixedLengthBody(ByteArrayInputStream("abc".toByteArray()), 10)
      fail("Expected EOFException on truncated fixed-length body")
    } catch (_: EOFException) {
      // expected
    }

    try {
      client.readChunkedBody(ByteArrayInputStream("ZZ\r\nabc\r\n".toByteArray()), 1024)
      fail("Expected malformed chunk size rejection")
    } catch (_: IllegalStateException) {
      // expected
    }
  }

  @Test
  fun catalogFinancialConfigRollback_preventsPartialCommit() = runBlocking {
    val database = requireNotNull(db)
    val biz = "biz_rb"
    val now = 1_750_000_000_000L
    val originalConfig = AuthoritativeFinancialConfig(
      businessId = biz,
      currencyCode = "ETB",
      currencySymbol = "ETB",
      currencyFractionDigits = 2,
      taxPolicy = TaxPolicy.ZERO_TAX,
      financialConfigComplete = true,
      updatedAtEpochMs = now,
    )
    val updatedConfig = AuthoritativeFinancialConfig(
      businessId = biz,
      currencyCode = "ETB",
      currencySymbol = "ETB",
      currencyFractionDigits = 2,
      taxPolicy = TaxPolicy.CONFIGURED,
      taxMode = TaxMode.EXCLUSIVE,
      taxRateBasisPoints = 1500,
      roundingMode = FinancialRoundingMode.HALF_UP,
      financialConfigComplete = true,
      updatedAtEpochMs = now + 1000L,
    )

    val finStore = InMemoryFinancialConfigStorage().apply { save(originalConfig) }
    val pairingStore = InMemoryOwnerPairingStorage(
      OwnerPairingSnapshot(
        pairingRecord = OwnerPairingRecord(
          pairedBusinessId = biz,
          pairedOwnerId = "owner_rb",
          pairedAtEpochMs = now,
          lastVerifiedEpochMs = now,
          verificationStatus = BusinessVerificationStatus.VERIFIED,
        ),
        connectionToken = "tok_rb",
      ),
    )

    val realCatalog = RoomCatalogRepository(database.catalogDao(), Dispatchers.Unconfined)
    var failNextCatalogSave = true
    val flakyCatalogRepo = object : CatalogRepository by realCatalog {
      override suspend fun saveFullCatalogSnapshot(
        businessId: String,
        categories: List<CatalogCategory>,
        products: List<CatalogProduct>,
        updatedAtEpochMs: Long,
      ) {
        if (failNextCatalogSave) {
          failNextCatalogSave = false
          throw IllegalStateException("Simulated Room catalog write failure")
        }
        realCatalog.saveFullCatalogSnapshot(businessId, categories, products, updatedAtEpochMs)
      }
    }

    val payload = CatalogSyncPayload(
      businessId = biz,
      categories = listOf(CatalogCategory("cat_rb", biz, "Drinks", 0, true)),
      products = listOf(
        CatalogProduct(
          id = "p_rb",
          businessId = biz,
          categoryId = "cat_rb",
          categoryName = "Drinks",
          name = "Tea",
          unitPriceMinor = 500L,
          currencyCode = "ETB",
          isAvailable = true,
          isActive = true,
        ),
      ),
      serverTimestampEpochMs = now + 1000L,
      financialConfig = updatedConfig,
    )

    val fakeTransport = object : OwnerSyncTransport {
      override val isConfigured: Boolean = true
      override val unavailableReason: String? = null
      override suspend fun uploadSale(businessId: String, connectionToken: String?, payload: SaleSyncPayload): SaleSyncAck =
        SaleSyncAck.Accepted("OWN-1", now)
      override suspend fun fetchCatalog(businessId: String, connectionToken: String?, sinceEpochMs: Long?): CatalogSyncResult =
        CatalogSyncResult.Updated(payload)
    }

    val cartRepo = RoomCartRepository(
      cartDao = database.cartDao(),
      financialConfigStorage = finStore,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val saleFinalizer = RoomSaleRepository(database.saleDao(), cartRepo, isDebugBuild = false, ioDispatcher = Dispatchers.Unconfined)
    val coordinator = RoomOwnerSyncCoordinator(
      saleDao = database.saleDao(),
      saleFinalizer = saleFinalizer,
      catalogRepository = flakyCatalogRepo,
      pairingStorage = pairingStore,
      syncTransport = fakeTransport,
      ioDispatcher = Dispatchers.Unconfined,
      clockMs = { now + 2000L },
      financialConfigStorage = finStore,
    )

    val session = CashierSession(
      sessionId = "sess_rb",
      cashierId = "csh_rb",
      displayName = "Cashier RB",
      businessId = biz,
      role = "CASHIER",
      source = SessionSource.OWNER_AUTHENTICATED,
      authenticatedAtEpochMs = now,
      expiresAtEpochMs = now + 60_000L,
    )

    // First sync fails during catalog save -> RoomOwnerSyncCoordinator MUST roll back financialConfigStorage!
    val firstRun = coordinator.syncNow(session)
    assertTrue("Expected PartialFailure when catalog write throws, got $firstRun", firstRun is SyncRunResult.PartialFailure)
    assertEquals("Financial config must be rolled back to originalConfig", originalConfig, finStore.load(biz))
    assertTrue(realCatalog.observeProducts(biz).first().isEmpty())

    // Retry succeeds -> both updatedConfig and new catalog commit together!
    val secondRun = coordinator.syncNow(session)
    assertTrue("Expected Completed on retry, got $secondRun", secondRun is SyncRunResult.Completed)
    assertEquals(updatedConfig, finStore.load(biz))
    assertEquals(1, realCatalog.observeProducts(biz).first().size)
  }

  private suspend fun insertSampleSale(
    database: KurtJamboDatabase,
    biz: String,
    saleId: String,
    ts: Long,
    currency: String,
    fractionDigits: Int,
    totalMinor: Long,
    method: String,
    syncStatus: String,
    saleStatus: String,
    cashierName: String = "Cashier 1",
    ackTs: Long? = null,
  ) {
    database.saleDao().insertSale(
      LocalSaleEntity(
        saleId = saleId,
        idempotencyKey = "idem_$saleId",
        localReference = "REF-$saleId",
        businessId = biz,
        cashierId = "csh_1",
        cashierDisplayName = cashierName,
        sessionSource = "OWNER_AUTHENTICATED",
        createdAtEpochMs = ts,
        currencyCode = currency,
        currencyFractionDigits = fractionDigits,
        subtotalMinor = totalMinor,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = totalMinor,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = null,
        taxLabel = null,
        grandTotalMinor = totalMinor,
        roundingMode = "HALF_UP",
        saleStatus = saleStatus,
        syncStatus = syncStatus,
        isProvisionalReference = false,
        receiptCreatedAtEpochMs = ts,
        ownerReference = if (syncStatus == "SYNCED") "OWN-$saleId" else null,
      ),
    )
    database.saleDao().insertSaleItems(
      listOf(
        LocalSaleItemEntity(
          saleItemId = "si_$saleId",
          saleId = saleId,
          businessId = biz,
          productId = "p_1",
          productNameSnapshot = "Coffee",
          productCodeSnapshot = "CF1",
          categoryNameSnapshot = "Drinks",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = 1,
          unitPriceSnapshotMinor = totalMinor,
          lineSubtotalMinor = totalMinor,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 0L,
          finalLineTotalMinor = totalMinor,
          isTaxable = true,
        ),
      ),
    )
    database.saleDao().insertPayment(
      LocalPaymentEntity(
        paymentId = "pay_$saleId",
        saleId = saleId,
        businessId = biz,
        method = method,
        amountDueMinor = totalMinor,
        amountReceivedMinor = totalMinor,
        changeDueMinor = 0L,
        currencyCode = currency,
        paymentStatus = "COMPLETED_LOCAL",
        localPaymentReference = "PAY-$saleId",
        providerReference = null,
        createdAtEpochMs = ts,
      ),
    )
    database.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = UUID.randomUUID().toString(),
        businessId = biz,
        entityType = "SALE",
        entityId = saleId,
        idempotencyKey = "idem_$saleId",
        operationType = "CREATE_SALE",
        payloadSummary = "total=$totalMinor",
        status = syncStatus,
        attemptCount = if (syncStatus == "FAILED") 2 else 1,
        createdAtEpochMs = ts,
        updatedAtEpochMs = ts,
        ownerAckTimestampMs = ackTs,
      ),
    )
  }
}
