package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupEnvelopeHeader
import com.example.data.backup.BackupExportResult
import com.example.data.backup.BackupHistoryEntry
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.BackupRotationManager
import com.example.data.backup.BackupVerifyResult
import com.example.data.backup.EncryptedBackupCrypto
import com.example.data.backup.PortableBackupManager
import com.example.data.backup.PortableBackupManifest
import com.example.data.diagnostics.SystemHealthDiagnosticsProvider
import com.example.data.diagnostics.SystemHealthSnapshot
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.LocalPaymentEntity
import com.example.data.local.LocalProductCategoryEntity
import com.example.data.local.LocalProductEntity
import com.example.data.local.LocalSaleEntity
import com.example.data.local.LocalSaleItemEntity
import com.example.data.local.LocalSyncOutboxEntity
import com.example.data.local.StorageGuard
import com.example.data.security.InMemoryFinancialConfigStorage
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.TaxMode
import com.example.domain.finance.TaxPolicy
import kotlinx.coroutines.Dispatchers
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
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJStage3BackupRestoreDiagnosticsTest {

  private lateinit var context: Context
  private lateinit var tempDir: File
  private lateinit var dbFile: File
  private lateinit var stagingDir: File
  private var db: KurtJamboDatabase? = null

  @Before
  fun setUp() {
    DatabaseRecoveryGate.resetForTesting()
    context = ApplicationProvider.getApplicationContext()
    tempDir = Files.createTempDirectory("kj_stage3_test").toFile()
    dbFile = File(tempDir, "live.db")
    stagingDir = File(tempDir, "staging")
    db = openDb(dbFile)
  }

  @After
  fun tearDown() {
    DatabaseRecoveryGate.resetForTesting()
    runCatching { db?.close() }
    db = null
    tempDir.deleteRecursively()
  }

  private fun openDb(file: File): KurtJamboDatabase = Room.databaseBuilder(
    context,
    KurtJamboDatabase::class.java,
    file.absolutePath,
  )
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

  private suspend fun seedBusinessData(database: KurtJamboDatabase, biz: String = "biz_shop") {
    database.catalogDao().upsertCategories(
      listOf(LocalProductCategoryEntity("cat_1", biz, "Bakery", 0, true, 1000L)),
    )
    database.catalogDao().upsertProducts(
      listOf(
        LocalProductEntity(
          id = "p_1",
          businessId = biz,
          categoryId = "cat_1",
          categoryName = "Bakery",
          name = "Sourdough",
          code = "SD-1",
          barcode = "123456",
          description = null,
          unitPriceMinor = 8500L,
          currencyCode = "ETB",
          imageResName = null,
          imageLocalPath = null,
          isAvailable = true,
          isActive = true,
          trackStock = false,
          stockQuantity = null,
          isTaxable = true,
          updatedAtEpochMs = 1000L,
        ),
      ),
    )
    database.saleDao().insertSale(
      LocalSaleEntity(
        saleId = "sale_1",
        idempotencyKey = "idem_1",
        localReference = "KJ-0001",
        businessId = biz,
        cashierId = "csh_1",
        cashierDisplayName = "Selam",
        sessionSource = "OWNER_AUTHENTICATED",
        createdAtEpochMs = 1_735_100_000_000L,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = 8500L,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = 8500L,
        taxAmountMinor = 1275L,
        taxMode = "EXCLUSIVE",
        taxRateBasisPoints = 1500,
        taxLabel = "VAT 15%",
        grandTotalMinor = 9775L,
        roundingMode = "HALF_UP",
        saleStatus = "PENDING_OWNER_SYNC",
        syncStatus = "PENDING",
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = 1_735_100_000_000L,
      ),
    )
    database.saleDao().insertSaleItems(
      listOf(
        LocalSaleItemEntity(
          saleItemId = "si_1",
          saleId = "sale_1",
          businessId = biz,
          productId = "p_1",
          productNameSnapshot = "Sourdough",
          productCodeSnapshot = "SD-1",
          categoryNameSnapshot = "Bakery",
          configurationSummary = "",
          encodedSelectedOptions = "",
          quantity = 1,
          unitPriceSnapshotMinor = 8500L,
          lineSubtotalMinor = 8500L,
          discountAllocationMinor = 0L,
          taxAllocationMinor = 1275L,
          finalLineTotalMinor = 9775L,
          isTaxable = true,
        ),
      ),
    )
    database.saleDao().insertPayment(
      LocalPaymentEntity(
        paymentId = "pay_1",
        saleId = "sale_1",
        businessId = biz,
        method = "CASH",
        amountDueMinor = 9775L,
        amountReceivedMinor = 10_000L,
        changeDueMinor = 225L,
        currencyCode = "ETB",
        paymentStatus = "COMPLETED_LOCAL",
        localPaymentReference = "PAY-0001",
        providerReference = null,
        createdAtEpochMs = 1_735_100_000_000L,
      ),
    )
    database.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "out_1",
        businessId = biz,
        entityType = "SALE",
        entityId = "sale_1",
        idempotencyKey = "idem_1",
        operationType = "CREATE_SALE",
        payloadSummary = "total=9775",
        status = "PENDING",
        attemptCount = 0,
        createdAtEpochMs = 1_735_100_000_000L,
        updatedAtEpochMs = 1_735_100_000_000L,
      ),
    )
  }

  @Test
  fun backupExportVerify_rejectsWrongPassphraseTamperingTruncationAndBadFormat() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    val finStore = InMemoryFinancialConfigStorage().apply {
      save(
        AuthoritativeFinancialConfig(
          businessId = "biz_shop",
          currencyCode = "ETB",
          currencySymbol = "ETB",
          currencyFractionDigits = 2,
          taxPolicy = TaxPolicy.CONFIGURED,
          taxMode = TaxMode.EXCLUSIVE,
          taxRateBasisPoints = 1500,
          roundingMode = FinancialRoundingMode.HALF_UP,
          financialConfigComplete = true,
        ),
      )
    }
    val manager = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 500L * 1024L * 1024L },
      financialConfigStorage = finStore,
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )

    val out = ByteArrayOutputStream()
    val exportRes = manager.exportBackup(
      outputStream = out,
      passphrase = "StrongPass!123".toCharArray(),
      businessId = "biz_shop",
      locationLabel = "SAF Export",
      isExternalSaf = true,
      nonSecretSettings = mapOf(
        "receiptFooter" to "Thank you",
        "cashierPin" to "9999",
        "ownerToken" to "SECRET_TOKEN_XYZ",
      ),
      writableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(exportRes is BackupExportResult.Success)
    val encrypted = out.toByteArray()

    // Ensure forbidden secrets were stripped from manifest!
    val okVerify = manager.verifyBackup(ByteArrayInputStream(encrypted), "StrongPass!123".toCharArray())
    assertTrue(okVerify is BackupVerifyResult.Valid)
    val manifest = (okVerify as BackupVerifyResult.Valid).manifest
    assertEquals(PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2, manifest.formatVersion)
    assertEquals("Thank you", manifest.nonSecretSettings["receiptFooter"])
    assertFalse(manifest.nonSecretSettings.containsKey("cashierPin"))
    assertFalse(manifest.nonSecretSettings.containsKey("ownerToken"))
    assertTrue(manifest.requiresOwnerRepairOnNewDevice)

    // Wrong passphrase
    assertTrue(
      manager.verifyBackup(ByteArrayInputStream(encrypted), "WrongPass!999".toCharArray())
        is BackupVerifyResult.Invalid,
    )

    // Header tamper (AAD check)
    val badHeader = encrypted.copyOf()
    badHeader[12] = (badHeader[12].toInt() xor 0xFF).toByte()
    assertTrue(
      manager.verifyBackup(ByteArrayInputStream(badHeader), "StrongPass!123".toCharArray())
        is BackupVerifyResult.Invalid,
    )

    // Ciphertext tamper
    val badPayload = encrypted.copyOf()
    badPayload[badPayload.size - 20] = (badPayload[badPayload.size - 20].toInt() xor 0x01).toByte()
    assertTrue(
      manager.verifyBackup(ByteArrayInputStream(badPayload), "StrongPass!123".toCharArray())
        is BackupVerifyResult.Invalid,
    )

    // Truncated file
    val truncated = encrypted.copyOf(encrypted.size / 2)
    assertTrue(
      manager.verifyBackup(ByteArrayInputStream(truncated), "StrongPass!123".toCharArray())
        is BackupVerifyResult.Invalid,
    )

    // Unsupported version
    val badVersion = encrypted.copyOf()
    badVersion[5] = 99.toByte()
    assertTrue(
      manager.verifyBackup(ByteArrayInputStream(badVersion), "StrongPass!123".toCharArray())
        is BackupVerifyResult.Invalid,
    )

    // Random non-backup bytes
    assertTrue(
      manager.verifyBackup(ByteArrayInputStream("hello world".toByteArray()), "StrongPass!123".toCharArray())
        is BackupVerifyResult.Invalid,
    )

    // Staging dir must be clean after verification!
    val leftover = stagingDir.listFiles()?.filter { it.name.endsWith(".staging") || it.name.endsWith(".tmp") }.orEmpty()
    assertTrue("Expected no leftover staging files: $leftover", leftover.isEmpty())
  }

  @Test
  fun restoreBackup_crossDeviceAndLowStorageAndRollbackOnFailure() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    val finStore = InMemoryFinancialConfigStorage().apply {
      save(
        AuthoritativeFinancialConfig(
          businessId = "biz_shop",
          currencyCode = "ETB",
          currencySymbol = "ETB",
          currencyFractionDigits = 2,
          taxPolicy = TaxPolicy.ZERO_TAX,
          financialConfigComplete = true,
        ),
      )
    }
    val exportMgr = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 500L * 1024L * 1024L },
      financialConfigStorage = finStore,
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val out = ByteArrayOutputStream()
    val exportRes = exportMgr.exportBackup(
      outputStream = out,
      passphrase = "DeviceSwap!456".toCharArray(),
      businessId = "biz_shop",
      locationLabel = "SAF Export",
      isExternalSaf = true,
      writableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(exportRes is BackupExportResult.Success)
    val backupBytes = out.toByteArray()

    // 1. Low storage must abort cleanly without touching live DB
    val lowSpaceMgr = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 1024L },
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val lowRes = lowSpaceMgr.restoreBackup(
      inputStream = ByteArrayInputStream(backupBytes),
      passphrase = "DeviceSwap!456".toCharArray(),
      closeLiveDatabase = {},
      reopenAndVerifyDatabase = { database.openHelper.writableDatabase },
    )
    assertTrue(lowRes is BackupRestoreResult.Failed)
    assertTrue((lowRes as BackupRestoreResult.Failed).originalDatabasePreserved)

    // 2. Rollback on post-swap failure preserves original DB
    val failReopenRes = exportMgr.restoreBackup(
      inputStream = ByteArrayInputStream(backupBytes),
      passphrase = "DeviceSwap!456".toCharArray(),
      closeLiveDatabase = {
        db?.close()
        db = null
      },
      reopenAndVerifyDatabase = {
        throw IllegalStateException("Simulated reopen failure")
      },
    )
    assertTrue(failReopenRes is BackupRestoreResult.Failed)
    assertTrue((failReopenRes as BackupRestoreResult.Failed).originalDatabasePreserved)
    db = openDb(dbFile)
    assertEquals(9775L, db!!.saleDao().getSaleById("biz_shop", "sale_1")!!.grandTotalMinor)

    // 3. Cross-device portable restore into a brand-new empty DB + empty financial store
    val newDeviceDir = Files.createTempDirectory("kj_new_device").toFile()
    val newDbFile = File(newDeviceDir, "new_device.db")
    val newFinStore = InMemoryFinancialConfigStorage()
    var newDb: KurtJamboDatabase? = null
    try {
      val newMgr = PortableBackupManager(
        dbFile = newDbFile,
        stagingDir = File(newDeviceDir, "staging"),
        storageGuard = StorageGuard { 500L * 1024L * 1024L },
        financialConfigStorage = newFinStore,
        kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
        ioDispatcher = Dispatchers.Unconfined,
      )
      val restoreRes = newMgr.restoreBackup(
        inputStream = ByteArrayInputStream(backupBytes),
        passphrase = "DeviceSwap!456".toCharArray(),
        closeLiveDatabase = {
          newDb?.close()
          newDb = null
        },
        reopenAndVerifyDatabase = {
          val reopened = openDb(newDbFile)
          newDb = reopened
          reopened.openHelper.writableDatabase
        },
      )
      assertTrue("Expected restore success, got $restoreRes", restoreRes is BackupRestoreResult.Success)
      val ok = restoreRes as BackupRestoreResult.Success
      assertTrue(ok.requiresOwnerRepair)
      assertEquals(1L, ok.restoredRowCounts["sales"])
      assertEquals(9775L, newDb!!.saleDao().getSaleById("biz_shop", "sale_1")!!.grandTotalMinor)
      assertNotNull(newFinStore.load("biz_shop"))
    } finally {
      runCatching { newDb?.close() }
      newDeviceDir.deleteRecursively()
    }
  }

  @Test
  fun interruptedRestoreMarker_recoversOriginalDatabaseOnRestart() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    database.close()
    db = null

    val rollback = File(tempDir, "rollback.bak")
    dbFile.copyTo(rollback, overwrite = true)
    // Corrupt live DB to simulate process death mid-swap.
    dbFile.writeText("CORRUPTED_PARTIAL_WRITE")
    PortableBackupManager.restoreMarkerFile(dbFile).writeText(rollback.absolutePath)

    val recovered = PortableBackupManager.recoverInterruptedRestoreIfNeeded(dbFile)
    assertTrue(recovered)
    assertFalse(PortableBackupManager.restoreMarkerFile(dbFile).exists())

    db = openDb(dbFile)
    val sale = db!!.saleDao().getSaleById("biz_shop", "sale_1")
    assertNotNull(sale)
    assertEquals(9775L, sale!!.grandTotalMinor)
  }

  @Test
  fun backupRotation_neverDeletesOnlyVerifiedOrExternalSafBackups() {
    val f1 = File(tempDir, "b1.kjbak").apply { writeText("1") }
    val f2 = File(tempDir, "b2.kjbak").apply { writeText("2") }
    val saf = File(tempDir, "saf.kjbak").apply { writeText("saf") }

    val mgr = BackupRotationManager(maxLocalBackupsToKeep = 1)
    mgr.recordBackup(BackupHistoryEntry("1", 100L, 10L, 7, "biz", "Local 1", false, true, f1.absolutePath))
    assertEquals(0, mgr.rotateLocalBackups())
    assertTrue(f1.exists())

    mgr.recordBackup(BackupHistoryEntry("2", 200L, 10L, 7, "biz", "Local 2", false, true, f2.absolutePath))
    mgr.recordBackup(BackupHistoryEntry("saf", 50L, 10L, 7, "biz", "SAF", true, true, saf.absolutePath))
    val deleted = mgr.rotateLocalBackups()
    assertEquals(1, deleted)
    assertFalse(f1.exists())
    assertTrue(f2.exists())
    assertTrue(saf.exists())
  }

  @Test
  fun diagnosticsReport_redactsSecretsAndRunsOffline() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    val provider = SystemHealthDiagnosticsProvider(
      dbFile = dbFile,
      databaseProvider = { database },
      ioDispatcher = Dispatchers.Unconfined,
    )
    val snap = provider.collectSnapshot(
      businessId = "biz_shop",
      ownerPaired = false,
      lastSyncAttemptEpochMs = null,
    )
    val json = snap.toRedactedJsonString()
    assertTrue(snap.dbHealthy)
    assertEquals(7, snap.dbSchemaVersion)
    assertEquals(1, snap.pendingOutboxCount)
    assertTrue(json.contains("\"healthy\": true"))

    val redacted = SystemHealthSnapshot.redactSecrets(
      "pin=4829 token=ABCDEF123456 passphrase='MySecretPassword' key=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
    )
    assertFalse(redacted.contains("4829"))
    assertFalse(redacted.contains("ABCDEF123456"))
    assertFalse(redacted.contains("MySecretPassword"))
  }

  @Test
  fun verifyBackup_rejectsSqliteMissingRequiredTables() = runBlocking {
    val badDbFile = File(tempDir, "missing_tables.db")
    val raw = SQLiteDatabase.openOrCreateDatabase(badDbFile, null)
    raw.execSQL("CREATE TABLE only_one (id INTEGER PRIMARY KEY)")
    raw.version = 7
    raw.close()

    val manager = PortableBackupManager(
      dbFile = badDbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 500L * 1024L * 1024L },
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val out = ByteArrayOutputStream()
    val exportRes = manager.exportBackup(
      outputStream = out,
      passphrase = "ValidPass!123".toCharArray(),
      businessId = "biz",
      locationLabel = "Test",
      isExternalSaf = true,
    )
    assertTrue(exportRes is BackupExportResult.Success)
    val verifyRes = manager.verifyBackup(ByteArrayInputStream(out.toByteArray()), "ValidPass!123".toCharArray())
    assertTrue(verifyRes is BackupVerifyResult.Invalid)
  }

  @Test
  fun legacyV1Backup_remainsReadableAndVerified() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    val passphrase = "LegacyV1Pass!789".toCharArray()
    val (sha256, dbSize) = EncryptedBackupCrypto.computeFileSha256AndSize(dbFile)
    val v1Manifest = PortableBackupManifest(
      formatVersion = PortableBackupManifest.LEGACY_FORMAT_VERSION_V1,
      appVersionName = "1.0",
      appVersionCode = 1,
      dbSchemaVersion = KurtJamboDatabase.SCHEMA_VERSION,
      createdAtEpochMs = 1_735_100_000_000L,
      businessId = "biz_shop",
      dbSizeBytes = dbSize,
      dbSha256 = sha256,
      rowCounts = mapOf("sales" to 1L),
    )
    val manifestBytes = v1Manifest.toJsonString().toByteArray(Charsets.UTF_8)
    val salt = ByteArray(BackupEnvelopeHeader.SALT_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
    val iv = ByteArray(BackupEnvelopeHeader.IV_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
    val header = BackupEnvelopeHeader(
      formatVersion = PortableBackupManifest.LEGACY_FORMAT_VERSION_V1,
      kdfId = BackupEnvelopeHeader.KDF_PBKDF2_HMAC_SHA256,
      iterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      salt = salt,
      iv = iv,
    )
    val headerBytes = EncryptedBackupCrypto.encodeHeader(header)
    val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
      .generateSecret(PBEKeySpec(passphrase, salt, BackupEnvelopeHeader.MIN_ITERATIONS, 256))
      .encoded
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
      init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
      updateAAD(headerBytes)
    }
    val plaintextStream = ByteArrayOutputStream().apply {
      DataOutputStream(this).use { dos ->
        dos.writeInt(manifestBytes.size)
        dos.write(manifestBytes)
        dos.writeLong(dbSize)
        dos.write(dbFile.readBytes())
      }
    }.toByteArray()
    val v1Envelope = ByteArrayOutputStream().apply {
      write(headerBytes)
      write(cipher.doFinal(plaintextStream))
    }.toByteArray()

    val manager = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 500L * 1024L * 1024L },
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val verifyRes = manager.verifyBackup(ByteArrayInputStream(v1Envelope), passphrase)
    assertTrue("Expected legacy v1 backup to remain readable, got $verifyRes", verifyRes is BackupVerifyResult.Valid)
    assertEquals(PortableBackupManifest.LEGACY_FORMAT_VERSION_V1, (verifyRes as BackupVerifyResult.Valid).manifest.formatVersion)
  }

  @Test
  fun v2ChunkedAead_rejectsReorderedDuplicatedTruncatedTrailingAndBadFlag() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    // Add enough rows so the SQLite file spans multiple 64 KiB v2 AEAD chunks.
    for (i in 0 until 80) {
      database.catalogDao().upsertProducts(
        listOf(
          LocalProductEntity(
            id = "p_chunk_$i",
            businessId = "biz_shop",
            categoryId = "cat_1",
            categoryName = "Bakery",
            name = "Item $i " + "X".repeat(900),
            code = "CK-$i",
            barcode = "999$i",
            description = "D".repeat(900),
            unitPriceMinor = 1000L + i,
            currencyCode = "ETB",
            imageResName = null,
            imageLocalPath = null,
            isAvailable = true,
            isActive = true,
            trackStock = false,
            stockQuantity = null,
            isTaxable = true,
            updatedAtEpochMs = 1000L + i,
          ),
        ),
      )
    }

    val manager = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 500L * 1024L * 1024L },
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val out = ByteArrayOutputStream()
    val pass = "ChunkedV2!Pass".toCharArray()
    val exportRes = manager.exportBackup(
      outputStream = out,
      passphrase = pass,
      businessId = "biz_shop",
      locationLabel = "Chunk Test",
      isExternalSaf = true,
      writableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(exportRes is BackupExportResult.Success)
    val fullBytes = out.toByteArray()

    // Parse fixed header + framed chunks: (flag: Byte, cipherBytes: ByteArray).
    val headerLen = BackupEnvelopeHeader.HEADER_LENGTH_BYTES
    val headerBytes = fullBytes.copyOfRange(0, headerLen)
    val frames = ArrayList<Pair<Byte, ByteArray>>()
    DataInputStream(ByteArrayInputStream(fullBytes, headerLen, fullBytes.size - headerLen)).use { dis ->
      while (true) {
        val flag = dis.read()
        if (flag == -1) break
        val len = dis.readInt()
        val body = ByteArray(len)
        dis.readFully(body)
        frames.add(flag.toByte() to body)
      }
    }
    assertTrue("Expected multi-chunk v2 envelope (>= 3 frames incl. sentinel), got ${frames.size}", frames.size >= 3)
    assertEquals(1.toByte(), frames.last().first)

    fun assemble(list: List<Pair<Byte, ByteArray>>, trailer: ByteArray = ByteArray(0)): ByteArray {
      val baos = ByteArrayOutputStream()
      baos.write(headerBytes)
      DataOutputStream(baos).use { dos ->
        for ((flag, body) in list) {
          dos.writeByte(flag.toInt())
          dos.writeInt(body.size)
          dos.write(body)
        }
        dos.write(trailer)
      }
      return baos.toByteArray()
    }

    // 1. Reordered chunks (swap chunk 0 and chunk 1)
    val reordered = frames.toMutableList().apply {
      val tmp = this[0]
      this[0] = this[1]
      this[1] = tmp
    }
    assertTrue(manager.verifyBackup(ByteArrayInputStream(assemble(reordered)), pass) is BackupVerifyResult.Invalid)

    // 2. Duplicated chunk 1
    val duplicated = frames.toMutableList().apply {
      add(1, this[1])
    }
    assertTrue(manager.verifyBackup(ByteArrayInputStream(assemble(duplicated)), pass) is BackupVerifyResult.Invalid)

    // 3. Truncated (drop final sentinel chunk)
    val truncated = frames.dropLast(1)
    assertTrue(manager.verifyBackup(ByteArrayInputStream(assemble(truncated)), pass) is BackupVerifyResult.Invalid)

    // 4. Trailing byte after final sentinel
    val trailing = assemble(frames, byteArrayOf(0x42))
    assertTrue(manager.verifyBackup(ByteArrayInputStream(trailing), pass) is BackupVerifyResult.Invalid)

    // 5. Invalid chunk flag byte
    val badFlag = frames.toMutableList().apply {
      this[0] = 2.toByte() to this[0].second
    }
    assertTrue(manager.verifyBackup(ByteArrayInputStream(assemble(badFlag)), pass) is BackupVerifyResult.Invalid)

    // 6. Tampered chunk 0 tag -> MUST NOT create staging file on disk!
    val badChunk0 = frames.toMutableList().apply {
      val copy = this[0].second.copyOf()
      copy[copy.size - 1] = (copy[copy.size - 1].toInt() xor 0xFF).toByte()
      this[0] = this[0].first to copy
    }
    val staged0 = File(stagingDir, "direct_tamper0.staging")
    val threw0 = try {
      EncryptedBackupCrypto.decryptToStagingFile(ByteArrayInputStream(assemble(badChunk0)), pass, staged0)
      false
    } catch (_: Exception) {
      true
    }
    assertTrue(threw0)
    assertFalse("Staging file must NOT be created when chunk 0 GCM tag fails", staged0.exists())

    // 7. Tampered chunk 1 tag -> MUST fail and delete staging file!
    val badChunk1 = frames.toMutableList().apply {
      val copy = this[1].second.copyOf()
      copy[copy.size - 1] = (copy[copy.size - 1].toInt() xor 0xFF).toByte()
      this[1] = this[1].first to copy
    }
    val staged1 = File(stagingDir, "direct_tamper1.staging")
    val threw1 = try {
      EncryptedBackupCrypto.decryptToStagingFile(ByteArrayInputStream(assemble(badChunk1)), pass, staged1)
      false
    } catch (_: Exception) {
      true
    }
    assertTrue(threw1)
    assertFalse("Staging file must be cleaned up when chunk 1 GCM tag fails", staged1.exists())
  }

  @Test
  fun restoreBackup_uncheckpointedWalRowsPreservedOnPostSwapRollback() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    val manager = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 500L * 1024L * 1024L },
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )
    // Export backup while only sale_1 exists.
    val out = ByteArrayOutputStream()
    val exportRes = manager.exportBackup(
      outputStream = out,
      passphrase = "WalSafe!Pass".toCharArray(),
      businessId = "biz_shop",
      locationLabel = "Pre-WAL",
      isExternalSaf = true,
      writableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(exportRes is BackupExportResult.Success)
    val backupBytes = out.toByteArray()

    // Disable autocheckpoint and insert a committed sale that resides ONLY in the -wal file!
    database.openHelper.writableDatabase.query("PRAGMA wal_autocheckpoint = 0").use { it.moveToFirst() }
    database.saleDao().insertSale(
      LocalSaleEntity(
        saleId = "sale_wal_only",
        idempotencyKey = "idem_wal_only",
        localReference = "KJ-WAL-99",
        businessId = "biz_shop",
        cashierId = "csh_1",
        cashierDisplayName = "Selam",
        sessionSource = "OWNER_AUTHENTICATED",
        createdAtEpochMs = 1_735_200_000_000L,
        currencyCode = "ETB",
        currencyFractionDigits = 2,
        subtotalMinor = 4200L,
        discountAmountMinor = 0L,
        discountLabel = null,
        taxableBaseMinor = 4200L,
        taxAmountMinor = 0L,
        taxMode = null,
        taxRateBasisPoints = null,
        taxLabel = null,
        grandTotalMinor = 4200L,
        roundingMode = "HALF_UP",
        saleStatus = "PENDING_OWNER_SYNC",
        syncStatus = "PENDING",
        isProvisionalReference = true,
        receiptCreatedAtEpochMs = 1_735_200_000_000L,
      ),
    )
    database.saleDao().insertPayment(
      LocalPaymentEntity(
        paymentId = "pay_wal_only",
        saleId = "sale_wal_only",
        businessId = "biz_shop",
        method = "CASH",
        amountDueMinor = 4200L,
        amountReceivedMinor = 4200L,
        changeDueMinor = 0L,
        currencyCode = "ETB",
        paymentStatus = "COMPLETED_LOCAL",
        localPaymentReference = "PAY-WAL-99",
        providerReference = null,
        createdAtEpochMs = 1_735_200_000_000L,
      ),
    )
    database.saleDao().insertOutboxEntry(
      LocalSyncOutboxEntity(
        outboxId = "out_wal_only",
        businessId = "biz_shop",
        entityType = "SALE",
        entityId = "sale_wal_only",
        idempotencyKey = "idem_wal_only",
        operationType = "CREATE_SALE",
        payloadSummary = "total=4200",
        status = "PENDING",
        attemptCount = 0,
        createdAtEpochMs = 1_735_200_000_000L,
        updatedAtEpochMs = 1_735_200_000_000L,
      ),
    )
    val walFile = File(dbFile.path + "-wal")
    assertTrue("Expected uncheckpointed WAL frames before restore", walFile.exists() && walFile.length() > 0L)

    // Pre-swap failure (wrong passphrase) must report liveDatabaseClosed == false.
    val preSwapFail = manager.restoreBackup(
      inputStream = ByteArrayInputStream(backupBytes),
      passphrase = "Wrong!Password".toCharArray(),
      closeLiveDatabase = {
        db?.close()
        db = null
      },
      reopenAndVerifyDatabase = { throw AssertionError("Should not reopen on wrong passphrase") },
      liveWritableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(preSwapFail is BackupRestoreResult.Failed)
    val preFail = preSwapFail as BackupRestoreResult.Failed
    assertTrue(preFail.originalDatabasePreserved)
    assertFalse(preFail.liveDatabaseClosed)
    assertFalse(preFail.recoveryRequired)

    // Post-swap failure MUST checkpoint WAL before rollback capture and preserve sale_wal_only!
    val postSwapFail = manager.restoreBackup(
      inputStream = ByteArrayInputStream(backupBytes),
      passphrase = "WalSafe!Pass".toCharArray(),
      closeLiveDatabase = {
        db?.close()
        db = null
      },
      reopenAndVerifyDatabase = {
        throw IllegalStateException("Simulated reopen crash after swap")
      },
      liveWritableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(postSwapFail is BackupRestoreResult.Failed)
    val fail = postSwapFail as BackupRestoreResult.Failed
    assertTrue("Expected rollback to preserve original DB with WAL rows", fail.originalDatabasePreserved)
    assertTrue("Expected liveDatabaseClosed == true after swap failure", fail.liveDatabaseClosed)
    assertFalse(fail.recoveryRequired)

    db = openDb(dbFile)
    assertEquals(9775L, db!!.saleDao().getSaleById("biz_shop", "sale_1")!!.grandTotalMinor)
    val walSale = db!!.saleDao().getSaleById("biz_shop", "sale_wal_only")
    assertNotNull("Committed uncheckpointed WAL sale MUST survive rollback!", walSale)
    assertEquals(4200L, walSale!!.grandTotalMinor)
    assertNotNull(db!!.saleDao().getOutboxEntryForSale("biz_shop", "sale_wal_only"))
  }

  @Test
  fun restoreBackup_failedRollbackPreservesMarkerRollbackAndSetsRecoveryRequired() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    val manager = PortableBackupManager(
      dbFile = dbFile,
      stagingDir = stagingDir,
      storageGuard = StorageGuard { 500L * 1024L * 1024L },
      kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
      ioDispatcher = Dispatchers.Unconfined,
    )
    val out = ByteArrayOutputStream()
    val exportRes = manager.exportBackup(
      outputStream = out,
      passphrase = "FailRb!Pass123".toCharArray(),
      businessId = "biz_shop",
      locationLabel = "FailRb",
      isExternalSaf = true,
      writableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(exportRes is BackupExportResult.Success)
    val backupBytes = out.toByteArray()

    val res = manager.restoreBackup(
      inputStream = ByteArrayInputStream(backupBytes),
      passphrase = "FailRb!Pass123".toCharArray(),
      closeLiveDatabase = {
        db?.close()
        db = null
      },
      reopenAndVerifyDatabase = {
        // Corrupt every rollback candidate right before throwing so rollback verification fails.
        stagingDir.listFiles()
          ?.filter { it.name.startsWith("restore_rollback_") }
          ?.forEach { it.writeText("CORRUPTED_ROLLBACK") }
        throw IllegalStateException("Simulated unrecoverable reopen failure")
      },
      liveWritableDatabaseProvider = { database.openHelper.writableDatabase },
    )
    assertTrue(res is BackupRestoreResult.Failed)
    val fail = res as BackupRestoreResult.Failed
    assertFalse(fail.originalDatabasePreserved)
    assertTrue(fail.liveDatabaseClosed)
    assertTrue(fail.recoveryRequired)
    assertTrue("Marker MUST remain preserved on failed rollback", PortableBackupManager.restoreMarkerFile(dbFile).exists())
    val rollbackFiles = stagingDir.listFiles()?.filter { it.name.startsWith("restore_rollback_") }.orEmpty()
    assertTrue("Rollback file MUST remain preserved on failed rollback", rollbackFiles.isNotEmpty())
  }

  @Test
  fun interruptedRestoreMarker_jsonChecksumAndTableVerification() = runBlocking {
    val database = requireNotNull(db)
    seedBusinessData(database)
    database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    database.close()
    db = null

    val rollback = File(tempDir, "rollback_verified.bak")
    dbFile.copyTo(rollback, overwrite = true)
    val (goodSha, _) = EncryptedBackupCrypto.computeFileSha256AndSize(rollback)
    val marker = PortableBackupManager.restoreMarkerFile(dbFile)

    // Corrupt live DB to simulate mid-swap crash.
    dbFile.writeText("CORRUPTED_MID_SWAP")

    // 1. Wrong SHA-256 in JSON marker -> MUST fail closed and preserve both marker & rollback!
    val badShaJson = JSONObject()
      .put("rollbackPath", rollback.absolutePath)
      .put("expectedSha256", "0".repeat(64))
      .put("expectedSchemaVersion", KurtJamboDatabase.SCHEMA_VERSION)
      .toString()
    marker.writeText(badShaJson)
    assertFalse(PortableBackupManager.recoverInterruptedRestoreIfNeeded(dbFile))
    assertTrue(marker.exists())
    assertTrue(rollback.exists())
    assertTrue(PortableBackupManager.hasPendingRecoveryMarker(dbFile))

    // 2. Rollback missing required tables -> MUST fail closed and preserve marker & incomplete rollback!
    val incompleteRollback = File(tempDir, "rollback_incomplete.bak")
    SQLiteDatabase.openOrCreateDatabase(incompleteRollback, null).apply {
      execSQL("CREATE TABLE only_one (id INTEGER PRIMARY KEY)")
      version = KurtJamboDatabase.SCHEMA_VERSION
      close()
    }
    val (incompleteSha, _) = EncryptedBackupCrypto.computeFileSha256AndSize(incompleteRollback)
    marker.writeText(
      JSONObject()
        .put("rollbackPath", incompleteRollback.absolutePath)
        .put("expectedSha256", incompleteSha)
        .put("expectedSchemaVersion", KurtJamboDatabase.SCHEMA_VERSION)
        .toString(),
    )
    assertFalse(PortableBackupManager.recoverInterruptedRestoreIfNeeded(dbFile))
    assertTrue(marker.exists())
    assertTrue(incompleteRollback.exists())

    // 3. Valid JSON marker with matching SHA-256 & schema -> recovers DB, verifies, and cleans up!
    marker.writeText(
      JSONObject()
        .put("rollbackPath", rollback.absolutePath)
        .put("expectedSha256", goodSha)
        .put("expectedSchemaVersion", KurtJamboDatabase.SCHEMA_VERSION)
        .toString(),
    )
    assertTrue(PortableBackupManager.recoverInterruptedRestoreIfNeeded(dbFile))
    assertFalse(marker.exists())
    assertFalse(rollback.exists())
    assertFalse(PortableBackupManager.hasPendingRecoveryMarker(dbFile))

    db = openDb(dbFile)
    assertEquals(9775L, db!!.saleDao().getSaleById("biz_shop", "sale_1")!!.grandTotalMinor)
  }
}
