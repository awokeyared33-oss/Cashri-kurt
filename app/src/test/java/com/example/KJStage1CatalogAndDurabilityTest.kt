package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CatalogDao
import com.example.data.local.DatabaseDurabilityHelper
import com.example.data.local.DatabaseMigrationGuard
import com.example.data.local.IntegrityCheckResult
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.MigrationPrepResult
import com.example.data.local.ProtectedMigrationOutcome
import com.example.data.local.SqlitePragmaSnapshot
import com.example.data.local.StorageGuard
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
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJStage1CatalogAndDurabilityTest {

  private lateinit var context: Context
  private lateinit var tempDir: File
  private var db: KurtJamboDatabase? = null
  private var observedPragmas: SqlitePragmaSnapshot? = null

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    tempDir = Files.createTempDirectory("kj_stage1_db_test").toFile()
    observedPragmas = null
    db = Room.databaseBuilder(
      context,
      KurtJamboDatabase::class.java,
      File(tempDir, "stage1_test.db").absolutePath,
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
      .addCallback(
        KurtJamboDatabase.createDurabilityCallback(
          onPragmaSnapshot = { observedPragmas = it },
        ),
      )
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    runCatching { db?.close() }
    db = null
    tempDir.deleteRecursively()
  }

  // --- Item 1: Catalog sync SQLite parameter limit safety (0, 1, 997, 998, 1500, 5000) ---

  @Test
  fun catalogSync_reconcilesBoundaryCountsWithoutParameterLimitCrash() = runBlocking {
    val dao = requireNotNull(db).catalogDao()
    val bizA = "biz_alpha"
    val bizB = "biz_beta"
    val now = 1_735_000_000_000L

    // Seed isolated records in business B that must NEVER be touched by business A reconciliations.
    dao.saveCatalogAtomically(
      categories = listOf(makeCategory("cat_b_1", bizB, 0, now)),
      products = listOf(makeProduct("prod_b_1", bizB, "cat_b_1", now)),
      reconcileBusinessId = bizB,
      updatedAtEpochMs = now,
    )

    val counts = listOf(0, 1, 997, 998, 1_500, 5_000)
    for ((step, count) in counts.withIndex()) {
      val ts = now + step * 1000L
      val cats = (0 until count).map { idx -> makeCategory("cat_a_${step}_$idx", bizA, idx, ts) }
      val prods = (0 until count).map { idx ->
        makeProduct("prod_a_${step}_$idx", bizA, "cat_a_${step}_$idx", ts)
      }
      dao.saveCatalogAtomically(
        categories = cats,
        products = prods,
        reconcileBusinessId = bizA,
        updatedAtEpochMs = ts,
      )

      assertEquals("active products for count=$count", count, dao.getActiveProductIds(bizA).size)
      assertEquals("active categories for count=$count", count, dao.getActiveCategoryIds(bizA).size)
      // Multi-business isolation check on every boundary
      assertEquals(1, dao.getActiveProductIds(bizB).size)
      assertEquals(1, dao.getActiveCategoryIds(bizB).size)
    }

    // Reconcile down from 5,000 items to 2 kept items — missing 4,998 must be deactivated, not deleted.
    val keepCats = listOf(
      makeCategory("cat_a_5_0", bizA, 0, now + 90_000L),
      makeCategory("cat_a_5_4999", bizA, 1, now + 90_000L),
    )
    val keepProds = listOf(
      makeProduct("prod_a_5_0", bizA, "cat_a_5_0", now + 90_000L),
      makeProduct("prod_a_5_4999", bizA, "cat_a_5_4999", now + 90_000L),
    )
    dao.saveCatalogAtomically(
      categories = keepCats,
      products = keepProds,
      reconcileBusinessId = bizA,
      updatedAtEpochMs = now + 90_000L,
    )
    assertEquals(setOf("cat_a_5_0", "cat_a_5_4999"), dao.getActiveCategoryIds(bizA).toSet())
    assertEquals(setOf("prod_a_5_0", "prod_a_5_4999"), dao.getActiveProductIds(bizA).toSet())

    // Confirm rows were soft-deactivated (preserved for historical references) rather than deleted.
    val rawDb = requireNotNull(db).openHelper.readableDatabase
    val inactiveCount = rawDb.query(
      "SELECT COUNT(*) FROM products WHERE businessId = ? AND isActive = 0",
      arrayOf(bizA),
    ).use { cursor ->
      cursor.moveToFirst()
      cursor.getInt(0)
    }
    assertTrue("Expected deactivated product rows to remain preserved", inactiveCount >= 4_998)

    // Empty catalog reconciliation deactivates all items in bizA while preserving bizB.
    dao.saveCatalogAtomically(
      categories = emptyList(),
      products = emptyList(),
      reconcileBusinessId = bizA,
      updatedAtEpochMs = now + 100_000L,
    )
    assertEquals(0, dao.observeTotalProductCount(bizA).first())
    assertEquals(0, dao.getActiveCategoryIds(bizA).size)
    assertEquals(1, dao.getActiveProductIds(bizB).size)
    assertEquals(1, dao.getActiveCategoryIds(bizB).size)
  }

  @Test
  fun catalogSync_directDeactivateNotIn_handles1500And5000AndMultiBusinessIsolation() = runBlocking {
    val dao = requireNotNull(db).catalogDao()
    val bizA = "biz_direct_a"
    val bizB = "biz_direct_b"
    val ts = 1_735_001_000_000L

    val catA = makeCategory("cat_a", bizA, 0, ts)
    val catB = makeCategory("cat_b", bizB, 0, ts)
    dao.upsertCategories(listOf(catA, catB))
    val productsA = (0 until 1_500).map { makeProduct("pa_$it", bizA, "cat_a", ts) }
    val productsB = (0 until 10).map { makeProduct("pb_$it", bizB, "cat_b", ts) }
    for (chunk in (productsA + productsB).chunked(CatalogDao.UPSERT_BATCH_SIZE)) {
      dao.upsertProducts(chunk)
    }

    // Keep only 1000 IDs (exceeds SQLite 999 bind limit if passed to NOT IN directly)
    val keepIds = (0 until 1_000).map { "pa_$it" }
    dao.deactivateProductsNotIn(bizA, keepIds, ts + 100L)
    assertEquals(1_000, dao.getActiveProductIds(bizA).size)
    assertEquals(10, dao.getActiveProductIds(bizB).size)

    // Now test 5,000 products and deactivate 4,999 in chunked batches
    val bigCats = (0 until 1_200).map { makeCategory("bc_$it", bizA, it, ts + 200L) }
    val bigProds = (0 until 5_000).map { makeProduct("bp_$it", bizA, "bc_${it % 1_200}", ts + 200L) }
    dao.saveCatalogAtomically(bigCats, bigProds, reconcileBusinessId = bizA, updatedAtEpochMs = ts + 200L)
    assertEquals(1_200, dao.getActiveCategoryIds(bizA).size)
    assertEquals(5_000, dao.getActiveProductIds(bizA).size)

    dao.deactivateCategoriesNotIn(bizA, listOf("bc_0"), ts + 300L)
    dao.deactivateProductsNotIn(bizA, listOf("bp_0"), ts + 300L)
    assertEquals(listOf("bc_0"), dao.getActiveCategoryIds(bizA))
    assertEquals(listOf("bp_0"), dao.getActiveProductIds(bizA))
    assertEquals(1, dao.getActiveCategoryIds(bizB).size)
    assertEquals(10, dao.getActiveProductIds(bizB).size)
  }

  @Test
  fun catalogSync_failedTransactionRollsBackAndRetrySucceeds() = runBlocking {
    val dao = requireNotNull(db).catalogDao()
    val database = requireNotNull(db)
    val biz = "biz_retry"
    val ts = 1_735_002_000_000L

    dao.saveCatalogAtomically(
      categories = listOf(makeCategory("cat_orig", biz, 0, ts)),
      products = listOf(makeProduct("prod_orig", biz, "cat_orig", ts)),
      reconcileBusinessId = biz,
      updatedAtEpochMs = ts,
    )

    var failed = false
    try {
      database.runInTransaction {
        runBlocking {
          dao.upsertProducts((0 until 600).map { makeProduct("prod_new_$it", biz, "cat_orig", ts + 10L) })
          throw IllegalStateException("Simulated mid-sync interruption")
        }
      }
    } catch (_: IllegalStateException) {
      failed = true
    }
    assertTrue(failed)
    assertEquals(listOf("prod_orig"), dao.getActiveProductIds(biz))

    // Clean retry succeeds completely
    val retryCats = listOf(makeCategory("cat_orig", biz, 0, ts + 20L))
    val retryProds = (0 until 1_200).map { makeProduct("prod_retry_$it", biz, "cat_orig", ts + 20L) }
    dao.saveCatalogAtomically(retryCats, retryProds, reconcileBusinessId = biz, updatedAtEpochMs = ts + 20L)
    assertEquals(1_200, dao.getActiveProductIds(biz).size)
  }

  // --- Item 2: SQLite durability PRAGMA configuration & integrity checks ---

  @Test
  fun sqliteDurability_appliesWalFullSynchronousAndForeignKeysOnOpen() {
    val liveDb = requireNotNull(db).openHelper.writableDatabase
    val snap = observedPragmas ?: DatabaseDurabilityHelper.readPragmaSnapshot(liveDb)
    assertNotNull(snap)
    assertTrue("Expected WAL journal mode, got ${snap.journalMode}", snap.isWalEnabled)
    assertTrue(
      "Expected synchronous >= FULL (2), got ${snap.synchronous}",
      snap.isSynchronousFull,
    )
    assertTrue("Expected foreign_keys = ON", snap.foreignKeysEnabled)
    assertEquals(KurtJamboDatabase.SCHEMA_VERSION, snap.userVersion)

    val quick = DatabaseDurabilityHelper.runQuickCheck(liveDb)
    val full = DatabaseDurabilityHelper.runIntegrityCheck(liveDb)
    assertEquals(IntegrityCheckResult.Healthy, quick)
    assertEquals(IntegrityCheckResult.Healthy, full)
  }

  @Test
  fun sqliteDurability_skipsPragmaMutationInsideActiveTransaction() {
    val liveDb = requireNotNull(db).openHelper.writableDatabase
    liveDb.beginTransaction()
    try {
      assertTrue(liveDb.inTransaction())
      // Must be a clean no-op inside an active transaction (no exception thrown).
      DatabaseDurabilityHelper.applyDurabilityPragmas(liveDb)
      assertTrue(liveDb.inTransaction())
    } finally {
      liveDb.endTransaction()
    }
  }

  // --- Item 3: Safe migration snapshot, WAL checkpoint, rollback, interrupted recovery ---

  @Test
  fun migrationGuard_v5ToV6_checkpointsWalCreatesVerifiedSnapshotAndCleansAfterSuccess() {
    val dbFile = File(tempDir, "upgrade_v5.db")
    createSyntheticV5DatabaseWithWal(dbFile, saleId = "sale_v5_keep_1", amountMinor = 12_500L)

    val guard = DatabaseMigrationGuard(
      storageGuard = StorageGuard(availableBytesProvider = { 500L * 1024L * 1024L }),
      clockMs = { 1_735_003_000_000L },
    )
    val prep = guard.prepareBeforeMigration(dbFile, targetVersion = 6)
    assertTrue("Expected SnapshotReady, got $prep", prep is MigrationPrepResult.SnapshotReady)
    val snapshotInfo = (prep as MigrationPrepResult.SnapshotReady).info
    val snapshotFile = File(snapshotInfo.snapshotFilePath)
    val markerFile = guard.markerFileFor(dbFile)
    assertTrue(snapshotFile.exists())
    assertTrue(markerFile.exists())
    assertEquals(5, snapshotInfo.fromVersion)
    assertEquals(6, snapshotInfo.toVersion)
    assertEquals(IntegrityCheckResult.Healthy, guard.verifySqliteFileIntegrity(snapshotFile))
    assertEquals(snapshotInfo.sha256Hex, guard.computeSha256Hex(snapshotFile))

    // Verify WAL frame was checkpointed into the snapshot itself.
    assertTrue(readSaleIds(snapshotFile).contains("sale_v5_keep_1"))

    // Execute MIGRATION_5_6 cleanly & verify post-migration integrity before cleanup.
    val migrated = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
    val postCheck = try {
      val helper = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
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
      migrated.close()
      try {
        val live = helper.openHelper.writableDatabase
        DatabaseDurabilityHelper.runQuickCheck(live)
      } finally {
        helper.close()
      }
    } finally {
      if (migrated.isOpen) migrated.close()
    }
    assertEquals(IntegrityCheckResult.Healthy, postCheck)
    guard.markMigrationVerified(dbFile, snapshotInfo)
    assertFalse("Marker must be deleted after verification", markerFile.exists())
    assertFalse("Temporary snapshot must be deleted after verification", snapshotFile.exists())
    assertTrue(readSaleIds(dbFile).contains("sale_v5_keep_1"))
  }

  @Test
  fun migrationGuard_failingMigration_rollsBackAndPreservesOriginalRows() {
    val dbFile = File(tempDir, "rollback_v5.db")
    createSyntheticV5DatabaseWithWal(dbFile, saleId = "sale_v5_preserved", amountMinor = 99_900L)

    val guard = DatabaseMigrationGuard(
      storageGuard = StorageGuard(availableBytesProvider = { 500L * 1024L * 1024L }),
      clockMs = { 1_735_004_000_000L },
    )
    var closedBeforeRollback = false
    val outcome = guard.executeProtectedMigration(
      dbFile = dbFile,
      targetVersion = 6,
      openAndMigrate = {
        // Simulate partial destructive mutation before crashing mid-migration
        val d = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        d.execSQL("DELETE FROM sales")
        d.close()
        throw IllegalStateException("Simulated SQLite error mid-migration")
      },
      closeOpenConnections = {
        closedBeforeRollback = true
      },
    )

    assertTrue("Expected RolledBack, got $outcome", outcome is ProtectedMigrationOutcome.RolledBack)
    assertTrue("Connections must be closed before rollback", closedBeforeRollback)
    assertFalse(guard.markerFileFor(dbFile).exists())
    assertEquals(listOf("sale_v5_preserved"), readSaleIds(dbFile))
    assertEquals(IntegrityCheckResult.Healthy, guard.verifySqliteFileIntegrity(dbFile))
  }

  @Test
  fun migrationGuard_interruptedMigrationMarker_recoversSnapshotOnRestart() {
    val dbFile = File(tempDir, "interrupted_v5.db")
    createSyntheticV5DatabaseWithWal(dbFile, saleId = "sale_before_crash", amountMinor = 45_000L)

    val guard = DatabaseMigrationGuard(
      storageGuard = StorageGuard(availableBytesProvider = { 500L * 1024L * 1024L }),
      clockMs = { 1_735_005_000_000L },
    )
    val prep = guard.prepareBeforeMigration(dbFile, targetVersion = 6)
    assertTrue(prep is MigrationPrepResult.SnapshotReady)

    // Corrupt live DB to simulate process crash during migration while marker remains on disk.
    dbFile.writeText("CORRUPTED_BYTES_MID_MIGRATION")

    val restartPrep = guard.prepareBeforeMigration(dbFile, targetVersion = 6)
    assertTrue(
      "Expected RecoveredInterruptedMigration, got $restartPrep",
      restartPrep is MigrationPrepResult.RecoveredInterruptedMigration,
    )
    assertEquals(listOf("sale_before_crash"), readSaleIds(dbFile))
    assertEquals(IntegrityCheckResult.Healthy, guard.verifySqliteFileIntegrity(dbFile))
    assertFalse(guard.markerFileFor(dbFile).exists())
  }

  @Test
  fun migrationGuard_lowStorage_blocksSnapshotWithoutTouchingLiveDb() {
    val dbFile = File(tempDir, "low_storage_v5.db")
    createSyntheticV5DatabaseWithWal(dbFile, saleId = "sale_intact_low_space", amountMinor = 15_000L)

    val guard = DatabaseMigrationGuard(
      storageGuard = StorageGuard(availableBytesProvider = { 1024L }), // 1 KB free
      clockMs = { 1_735_006_000_000L },
    )
    val prep = guard.prepareBeforeMigration(dbFile, targetVersion = 6)
    assertTrue("Expected InsufficientStorage, got $prep", prep is MigrationPrepResult.InsufficientStorage)
    assertFalse(guard.markerFileFor(dbFile).exists())
    assertEquals(listOf("sale_intact_low_space"), readSaleIds(dbFile))
  }

  @Test
  fun integrityCheck_detectsCorruptedSqliteFile() {
    val badFile = File(tempDir, "corrupted.db").apply {
      writeBytes(ByteArray(256) { 0x5A.toByte() })
    }
    val guard = DatabaseMigrationGuard()
    val res = guard.verifySqliteFileIntegrity(badFile)
    assertTrue("Expected Corrupted result, got $res", res is IntegrityCheckResult.Corrupted)
  }

  private fun createSyntheticV5DatabaseWithWal(
    dbFile: File,
    saleId: String,
    amountMinor: Long,
  ) {
    val schemaCandidates = listOf(
      File("schemas/com.example.data.local.KurtJamboDatabase/5.json"),
      File("app/schemas/com.example.data.local.KurtJamboDatabase/5.json"),
    )
    val schemaFile = schemaCandidates.firstOrNull { it.exists() }
      ?: error("Exported Room v5 schema 5.json not found in ${schemaCandidates.map { it.path }}")
    val root = org.json.JSONObject(schemaFile.readText(Charsets.UTF_8))
    val dbObj = root.getJSONObject("database")
    val entities = dbObj.getJSONArray("entities")
    val setupQueries = dbObj.getJSONArray("setupQueries")

    val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
    try {
      sqlite.rawQuery("PRAGMA journal_mode = WAL", null).use { it.moveToFirst() }
      for (i in 0 until entities.length()) {
        val entity = entities.getJSONObject(i)
        val tableName = entity.getString("tableName")
        val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
        sqlite.execSQL(createSql)
        val indices = entity.getJSONArray("indices")
        for (j in 0 until indices.length()) {
          val idxSql = indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName)
          sqlite.execSQL(idxSql)
        }
      }
      for (i in 0 until setupQueries.length()) {
        sqlite.execSQL(setupQueries.getString(i))
      }
      sqlite.execSQL(
        """
        INSERT INTO `sales` VALUES (
          '$saleId', 'idem_$saleId', 'REF-$saleId', 'biz_a', 'cash_1', 'Cashier One',
          'OWNER_LOCAL', 1735000000000, 'ETB', 2, $amountMinor, 0, NULL, $amountMinor, 0,
          'ZERO', 0, NULL, $amountMinor, 'HALF_UP', 'PENDING_OWNER_SYNC', 'PENDING', 0, 1735000000000
        )
        """.trimIndent(),
      )
      sqlite.version = 5
    } finally {
      sqlite.close()
    }
  }

  private fun readSaleIds(dbFile: File): List<String> {
    val sqlite = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
    return try {
      sqlite.rawQuery("SELECT saleId FROM sales ORDER BY saleId ASC", null).use { cursor ->
        val out = ArrayList<String>()
        while (cursor.moveToNext()) {
          out.add(cursor.getString(0))
        }
        out
      }
    } finally {
      sqlite.close()
    }
  }

  private fun makeCategory(
    id: String,
    businessId: String,
    sortOrder: Int,
    ts: Long,
  ) = LocalProductCategoryEntity(
    id = id,
    businessId = businessId,
    name = "Category $id",
    sortOrder = sortOrder,
    isActive = true,
    updatedAtEpochMs = ts,
  )

  private fun makeProduct(
    id: String,
    businessId: String,
    categoryId: String,
    ts: Long,
  ) = LocalProductEntity(
    id = id,
    businessId = businessId,
    categoryId = categoryId,
    categoryName = "Category $categoryId",
    name = "Product $id",
    code = "SKU-$id",
    barcode = null,
    description = null,
    unitPriceMinor = 10_000L,
    currencyCode = "ETB",
    imageResName = null,
    imageLocalPath = null,
    isAvailable = true,
    isActive = true,
    trackStock = false,
    stockQuantity = null,
    isTaxable = true,
    updatedAtEpochMs = ts,
  )
}
