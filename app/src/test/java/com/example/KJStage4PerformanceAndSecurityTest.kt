package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupEnvelopeHeader
import com.example.data.backup.BackupExportResult
import com.example.data.backup.BackupVerifyResult
import com.example.data.backup.PortableBackupManager
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.StorageGuard
import com.example.data.local.LocalSyncOutboxEntity
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialCalculationResult
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialLineInput
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.system.measureTimeMillis

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJStage4PerformanceAndSecurityTest {

  @Test
  fun stressBenchmark_10kSales_5kProducts_keysetReportingBackupAndHeap() = runBlocking {
    val context: Context = ApplicationProvider.getApplicationContext()
    val dir = Files.createTempDirectory("kj_stage4_bench").toFile()
    val dbFile = File(dir, "bench.db")
    val biz = "biz_bench"
    val baseMs = 1_735_000_000_000L

    var db: KurtJamboDatabase? = null
    try {
      val openMs = measureTimeMillis {
        val openedDb = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
          .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
          .addMigrations(
            KurtJamboDatabase.MIGRATION_1_2,
            KurtJamboDatabase.MIGRATION_2_3,
            KurtJamboDatabase.MIGRATION_3_4,
            KurtJamboDatabase.MIGRATION_4_5,
            KurtJamboDatabase.MIGRATION_5_6,
            KurtJamboDatabase.MIGRATION_6_7,
          )
          .allowMainThreadQueries()
          .build()
        db = openedDb
        openedDb.openHelper.writableDatabase.version
      }

      val database = requireNotNull(db)
      val rt = Runtime.getRuntime()
      val heapBefore = rt.totalMemory() - rt.freeMemory()

      // Seed 5,000 products in chunked transactions.
      val catalogInsertMs = measureTimeMillis {
        val categories = listOf(LocalProductCategoryEntity("cat_bench", biz, "General", 0, true, baseMs))
        val products = (0 until 5_000).map { i ->
          LocalProductEntity(
            id = "prod_%05d".format(i),
            businessId = biz,
            categoryId = "cat_bench",
            categoryName = "General",
            name = "Bench Item %05d".format(i),
            code = "SKU-$i",
            barcode = "88000%05d".format(i),
            description = null,
            unitPriceMinor = 1_000L + (i % 500),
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
        database.catalogDao().saveCatalogAtomically(categories, products, biz, baseMs)
      }

      // Seed 10,000 sales + items + payments + outbox using single transaction for fast realistic benchmark.
      val salesInsertMs = measureTimeMillis {
        val sqlite = database.openHelper.writableDatabase
        sqlite.beginTransaction()
        try {
          val saleStmt = sqlite.compileStatement(
            "INSERT INTO sales (saleId,idempotencyKey,localReference,businessId,cashierId,cashierDisplayName,sessionSource,createdAtEpochMs,currencyCode,currencyFractionDigits,subtotalMinor,discountAmountMinor,discountLabel,taxableBaseMinor,taxAmountMinor,taxMode,taxRateBasisPoints,taxLabel,grandTotalMinor,roundingMode,saleStatus,syncStatus,isProvisionalReference,receiptCreatedAtEpochMs,ownerReference) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
          )
          val itemStmt = sqlite.compileStatement(
            "INSERT INTO sale_items (saleItemId,saleId,businessId,productId,productNameSnapshot,productCodeSnapshot,categoryNameSnapshot,configurationSummary,encodedSelectedOptions,quantity,unitPriceSnapshotMinor,lineSubtotalMinor,discountAllocationMinor,taxAllocationMinor,finalLineTotalMinor,isTaxable) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
          )
          val payStmt = sqlite.compileStatement(
            "INSERT INTO payments (paymentId,saleId,businessId,method,amountDueMinor,amountReceivedMinor,changeDueMinor,currencyCode,paymentStatus,localPaymentReference,providerReference,createdAtEpochMs) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
          )
          val outStmt = sqlite.compileStatement(
            "INSERT INTO sync_outbox (outboxId,businessId,entityType,entityId,idempotencyKey,operationType,payloadSummary,status,attemptCount,createdAtEpochMs,updatedAtEpochMs,ownerAckTimestampMs,lastRejectionCode,lastRejectionReason) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
          )
          for (i in 0 until 10_000) {
            val sid = "s_%05d".format(i)
            val ts = baseMs + i * 1000L
            saleStmt.clearBindings()
            saleStmt.bindString(1, sid)
            saleStmt.bindString(2, "idem_$sid")
            saleStmt.bindString(3, "KJ-$sid")
            saleStmt.bindString(4, biz)
            saleStmt.bindString(5, "csh_${i % 5}")
            saleStmt.bindString(6, "Cashier ${i % 5}")
            saleStmt.bindString(7, "OWNER_AUTHENTICATED")
            saleStmt.bindLong(8, ts)
            saleStmt.bindString(9, "ETB")
            saleStmt.bindLong(10, 2)
            saleStmt.bindLong(11, 2500L)
            saleStmt.bindLong(12, 0L)
            saleStmt.bindNull(13)
            saleStmt.bindLong(14, 2500L)
            saleStmt.bindLong(15, 0L)
            saleStmt.bindNull(16)
            saleStmt.bindNull(17)
            saleStmt.bindNull(18)
            saleStmt.bindLong(19, 2500L)
            saleStmt.bindString(20, "HALF_UP")
            saleStmt.bindString(21, "ACCEPTED_BY_OWNER")
            saleStmt.bindString(22, "SYNCED")
            saleStmt.bindLong(23, 0L)
            saleStmt.bindLong(24, ts)
            saleStmt.bindString(25, "OWN-$sid")
            saleStmt.executeInsert()

            itemStmt.clearBindings()
            itemStmt.bindString(1, "si_$sid")
            itemStmt.bindString(2, sid)
            itemStmt.bindString(3, biz)
            itemStmt.bindString(4, "prod_%05d".format(i % 5_000))
            itemStmt.bindString(5, "Bench Item")
            itemStmt.bindString(6, "SKU")
            itemStmt.bindString(7, "General")
            itemStmt.bindString(8, "")
            itemStmt.bindString(9, "")
            itemStmt.bindLong(10, 1)
            itemStmt.bindLong(11, 2500L)
            itemStmt.bindLong(12, 2500L)
            itemStmt.bindLong(13, 0L)
            itemStmt.bindLong(14, 0L)
            itemStmt.bindLong(15, 2500L)
            itemStmt.bindLong(16, 1)
            itemStmt.executeInsert()

            payStmt.clearBindings()
            payStmt.bindString(1, "pay_$sid")
            payStmt.bindString(2, sid)
            payStmt.bindString(3, biz)
            payStmt.bindString(4, "CASH")
            payStmt.bindLong(5, 2500L)
            payStmt.bindLong(6, 2500L)
            payStmt.bindLong(7, 0L)
            payStmt.bindString(8, "ETB")
            payStmt.bindString(9, "COMPLETED_LOCAL")
            payStmt.bindString(10, "PR-$sid")
            payStmt.bindNull(11)
            payStmt.bindLong(12, ts)
            payStmt.executeInsert()

            outStmt.clearBindings()
            outStmt.bindString(1, "out_$sid")
            outStmt.bindString(2, biz)
            outStmt.bindString(3, "SALE")
            outStmt.bindString(4, sid)
            outStmt.bindString(5, "idem_$sid")
            outStmt.bindString(6, "CREATE_SALE")
            outStmt.bindString(7, "total=2500")
            outStmt.bindString(8, "SYNCED")
            outStmt.bindLong(9, 1)
            outStmt.bindLong(10, ts)
            outStmt.bindLong(11, ts)
            outStmt.bindLong(12, ts)
            outStmt.bindNull(13)
            outStmt.bindNull(14)
            outStmt.executeInsert()
          }
          sqlite.setTransactionSuccessful()
        } finally {
          sqlite.endTransaction()
        }
      }

      val searchMs = measureTimeMillis {
        val found = database.catalogDao().getProductsKeysetPage(biz, query = "Bench Item 0499", limit = 20)
        assertTrue(found.isNotEmpty())
      }

      val page1Ms = measureTimeMillis {
        val p1 = database.saleDao().getTransactionHistoryKeysetPage(
          businessId = biz,
          escapedQuery = "",
          startEpochMs = null,
          endEpochMsExclusive = null,
          paymentMethod = null,
          includeDebugPreview = false,
          limit = 30,
        )
        assertEquals(30, p1.size)
      }

      val reportMs = measureTimeMillis {
        val cashiers = database.reportingDao().getCashierPerformancePage(
          businessId = biz,
          currencyCode = "ETB",
          startEpochMs = null,
          endEpochMsExclusive = null,
          limit = 20,
          offset = 0,
        )
        assertEquals(5, cashiers.size)
        assertEquals(25_000_000L, cashiers.sumOf { it.grossSalesMinor })
      }

      val summaryMs = measureTimeMillis {
        val summary = database.saleDao().observeTransactionSummary(
          businessId = biz,
          escapedQuery = "",
          startEpochMs = null,
          endEpochMsExclusive = null,
          paymentMethod = null,
          includeDebugPreview = false,
        ).first()
        assertEquals(10_000, summary.transactionCount)
        assertEquals(25_000_000L, summary.totalSalesMinor)
      }

      val out = ByteArrayOutputStream()
      val backupMgr = PortableBackupManager(
        dbFile = dbFile,
        stagingDir = File(dir, "staging"),
        storageGuard = StorageGuard { 500L * 1024L * 1024L },
        kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
        ioDispatcher = Dispatchers.Unconfined,
      )
      val backupExportMs = measureTimeMillis {
        val res = backupMgr.exportBackup(
          outputStream = out,
          passphrase = "BenchPass!123".toCharArray(),
          businessId = biz,
          locationLabel = "Bench",
          isExternalSaf = true,
          writableDatabaseProvider = { database.openHelper.writableDatabase },
        )
        assertTrue(res is BackupExportResult.Success)
      }
      val backupBytes = out.toByteArray()
      val backupVerifyMs = measureTimeMillis {
        val v = backupMgr.verifyBackup(ByteArrayInputStream(backupBytes), "BenchPass!123".toCharArray())
        assertTrue(v is BackupVerifyResult.Valid)
      }

      val heapAfter = rt.totalMemory() - rt.freeMemory()
      val dbSize = dbFile.length()
      val walSize = File(dbFile.path + "-wal").takeIf { it.exists() }?.length() ?: 0L
      println(
        "STAGE4_BENCH: openMs=$openMs catalog5kMs=$catalogInsertMs sales10kMs=$salesInsertMs " +
          "searchMs=$searchMs page1Ms=$page1Ms reportMs=$reportMs summaryMs=$summaryMs " +
          "backupExportMs=$backupExportMs backupVerifyMs=$backupVerifyMs " +
          "dbBytes=$dbSize walBytes=$walSize backupBytes=${backupBytes.size} heapDeltaBytes=${heapAfter - heapBefore}",
      )
    } finally {
      runCatching { db?.close() }
      dir.deleteRecursively()
    }
  }

  @Test
  fun financialEngineRegression_allFiveRoundingModesPreserveExactMinorUnits() {
    data class RoundingCase(
      val unitPriceMinor: Long,
      val quantity: Int,
      val rateBasisPoints: Int,
      val expectedTaxByMode: Map<FinancialRoundingMode, Long>,
    )

    val cases = listOf(
      // 50 * 5% = 2.50 santim (exact .5 tie from even integer 2)
      RoundingCase(
        unitPriceMinor = 50L,
        quantity = 1,
        rateBasisPoints = 500,
        expectedTaxByMode = mapOf(
          FinancialRoundingMode.HALF_UP to 3L,
          FinancialRoundingMode.HALF_EVEN to 2L,
          FinancialRoundingMode.HALF_DOWN to 2L,
          FinancialRoundingMode.DOWN to 2L,
          FinancialRoundingMode.UP to 3L,
        ),
      ),
      // 30 * 5% = 1.50 santim (exact .5 tie from odd integer 1)
      RoundingCase(
        unitPriceMinor = 30L,
        quantity = 1,
        rateBasisPoints = 500,
        expectedTaxByMode = mapOf(
          FinancialRoundingMode.HALF_UP to 2L,
          FinancialRoundingMode.HALF_EVEN to 2L,
          FinancialRoundingMode.HALF_DOWN to 1L,
          FinancialRoundingMode.DOWN to 1L,
          FinancialRoundingMode.UP to 2L,
        ),
      ),
      // 999 * 15% = 149.85 santim (non-tie fractional value)
      RoundingCase(
        unitPriceMinor = 333L,
        quantity = 3,
        rateBasisPoints = 1500,
        expectedTaxByMode = mapOf(
          FinancialRoundingMode.HALF_UP to 150L,
          FinancialRoundingMode.HALF_EVEN to 150L,
          FinancialRoundingMode.HALF_DOWN to 150L,
          FinancialRoundingMode.DOWN to 149L,
          FinancialRoundingMode.UP to 150L,
        ),
      ),
    )

    for (testCase in cases) {
      val expectedSubtotal = testCase.unitPriceMinor * testCase.quantity
      for (mode in FinancialRoundingMode.entries) {
        val expectedTax = requireNotNull(testCase.expectedTaxByMode[mode])
        val result = FinancialEngine.calculateOrder(
          lines = listOf(
            FinancialLineInput(
              lineId = "l1",
              unitPriceMinor = testCase.unitPriceMinor,
              quantity = testCase.quantity,
              currencyCode = "ETB",
              isTaxable = true,
            ),
          ),
          currencyConfig = CurrencyConfig.ETB,
          discount = DiscountSpec.None,
          taxConfiguration = TaxConfiguration.Configured(
            mode = TaxMode.EXCLUSIVE,
            rateBasisPoints = testCase.rateBasisPoints,
            label = "VAT",
            roundingMode = mode,
          ),
          defaultRoundingMode = mode,
        )
        assertTrue("Expected Success for mode=$mode case=$testCase", result is FinancialCalculationResult.Success)
        val ok = (result as FinancialCalculationResult.Success).breakdown
        assertEquals("subtotal mismatch for mode=$mode", expectedSubtotal, ok.subtotalMinor)
        assertEquals("tax mismatch for mode=$mode price=${testCase.unitPriceMinor}", expectedTax, ok.taxAmountMinor)
        assertEquals("grandTotal mismatch for mode=$mode", expectedSubtotal + expectedTax, ok.grandTotalMinor)
      }
    }
  }

  @Test
  fun securityPolicy_manifestAndBackupExclusionsVerified() {
    val manifestFile = File("src/main/AndroidManifest.xml")
    val manifest = manifestFile.readText()
    assertFalse(manifest.contains("READ_EXTERNAL_STORAGE"))
    assertFalse(manifest.contains("WRITE_EXTERNAL_STORAGE"))
    assertFalse(manifest.contains("READ_MEDIA_IMAGES"))
    assertFalse(manifest.contains("READ_MEDIA_VIDEO"))
    assertTrue(manifest.contains("dataExtractionRules"))
    assertTrue(manifest.contains("fullBackupContent"))

    val extractionRules = File("src/main/res/xml/data_extraction_rules.xml").readText()
    assertTrue(extractionRules.contains("kurt_jambo_cashier.db"))
    assertTrue(extractionRules.contains("kj_owner_v2_identity_prefs.xml"))
    assertTrue(extractionRules.contains("backup_staging"))
    assertTrue(extractionRules.contains("local_backups"))
  }
}
