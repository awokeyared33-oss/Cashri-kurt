package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupEnvelopeHeader
import com.example.data.backup.BackupExportResult
import com.example.data.backup.EncryptedBackupCrypto
import com.example.data.backup.PortableBackupManager
import com.example.data.local.DatabaseMaintenanceManager
import com.example.data.local.DatabaseMigrationGuard
import com.example.data.local.DatabaseRecoveryGate
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.StorageGuard
import kotlinx.coroutines.Dispatchers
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
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KJRemediationConcurrencyTest {

  private lateinit var context: Context
  private lateinit var tempDir: File

  @Before
  fun setUp() {
    DatabaseRecoveryGate.resetForTesting()
    context = ApplicationProvider.getApplicationContext()
    tempDir = Files.createTempDirectory("kj_remediation_conc").toFile()
  }

  @After
  fun tearDown() {
    DatabaseRecoveryGate.resetForTesting()
    tempDir.deleteRecursively()
  }

  @Test
  fun recoveryGate_drainsActiveWritersAndBlocksNewWritersDuringRestore() {
    val writerEntered = CountDownLatch(1)
    val releaseWriter = CountDownLatch(1)
    val restoreEntered = CountDownLatch(1)
    val releaseRestore = CountDownLatch(1)
    val writerFinishedBeforeRestore = AtomicBoolean(false)
    val writerFinishedAt = java.util.concurrent.atomic.AtomicLong(0L)
    val restoreEnteredAt = java.util.concurrent.atomic.AtomicLong(0L)
    val rejectedDuringRestore = AtomicBoolean(false)

    val executor = Executors.newFixedThreadPool(3)
    try {
      // Thread 1: long-running write access
      val f1 = executor.submit {
        runBlocking {
          DatabaseRecoveryGate.runWithWriteAccess {
            writerEntered.countDown()
            releaseWriter.await(5, TimeUnit.SECONDS)
            writerFinishedAt.set(System.nanoTime())
            writerFinishedBeforeRestore.set(true)
          }
        }
      }

      assertTrue(writerEntered.await(5, TimeUnit.SECONDS))

      // Thread 2: exclusive restore must WAIT until Thread 1 finishes
      val f2 = executor.submit {
        runBlocking {
          DatabaseRecoveryGate.runExclusiveRestore(drainTimeoutMs = 5_000L) {
            restoreEnteredAt.set(System.nanoTime())
            assertTrue("Restore must wait for active writer to drain!", writerFinishedBeforeRestore.get())
            restoreEntered.countDown()
            releaseRestore.await(5, TimeUnit.SECONDS)
          }
        }
      }

      // Give restore a moment to set restorePending = true
      Thread.sleep(80L)
      assertTrue(DatabaseRecoveryGate.isExclusiveRecoveryActive())

      // New writer arriving while restorePending is true MUST be blocked immediately.
      runBlocking {
        val res = DatabaseRecoveryGate.runWithWriteAccess { "should_not_run" }
        assertNull(res)
        val checkoutRes = DatabaseRecoveryGate.runWithCheckoutAccess { "should_not_run" }
        assertNull(checkoutRes)
        val syncRes = DatabaseRecoveryGate.runWithSyncAccess { "should_not_run" }
        assertNull(syncRes)
        val maintRes = DatabaseRecoveryGate.tryRunMaintenance { "should_not_run" }
        assertNull(maintRes)
        rejectedDuringRestore.set(true)
      }
      assertTrue(rejectedDuringRestore.get())

      // Release original writer -> restore may now enter.
      releaseWriter.countDown()
      assertTrue(restoreEntered.await(5, TimeUnit.SECONDS))
      assertTrue(restoreEnteredAt.get() >= writerFinishedAt.get())

      // Still blocked while activeRestore is true
      runBlocking {
        assertNull(DatabaseRecoveryGate.runWithWriteAccess { "still_blocked" })
      }

      releaseRestore.countDown()
      f1.get(5, TimeUnit.SECONDS)
      f2.get(5, TimeUnit.SECONDS)

      // Once released, writers work normally again.
      runBlocking {
        assertEquals("ok", DatabaseRecoveryGate.runWithWriteAccess { "ok" })
      }
    } finally {
      executor.shutdownNow()
    }
  }

  @Test
  fun recoveryGate_nestedSharedOperationsNeverDeadlock() = runBlocking {
    val nestedSync = DatabaseRecoveryGate.runWithSyncAccess {
      DatabaseRecoveryGate.runWithWriteAccess {
        "sync_catalog_ok"
      }
    }
    assertEquals("sync_catalog_ok", nestedSync)

    val nestedCheckout = DatabaseRecoveryGate.runWithCheckoutAccess {
      DatabaseRecoveryGate.runWithWriteAccess {
        DatabaseRecoveryGate.runWithExportSnapshotAccess {
          "checkout_cart_snapshot_ok"
        }
      }
    }
    assertEquals("checkout_cart_snapshot_ok", nestedCheckout)
    assertEquals(0, DatabaseRecoveryGate.activeSharedCount())
  }

  @Test
  fun exportBackup_releasesRecoveryGateBeforeEncryptionStreaming() = runBlocking {
    val dbFile = File(tempDir, "export_nonblocking.db")
    val stagingDir = File(tempDir, "staging")
    val db = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
      .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
      .allowMainThreadQueries()
      .build()
    try {
      db.openHelper.writableDatabase.version
      val writerSucceededDuringEncryption = AtomicBoolean(false)
      val writeCallsObserved = AtomicInteger(0)
      val slowOut = object : OutputStream() {
        override fun write(b: Int) {
          onWrite()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
          onWrite()
        }

        private fun onWrite() {
          if (writeCallsObserved.incrementAndGet() == 2) {
            runBlocking {
              val res = DatabaseRecoveryGate.runWithWriteAccess { "allowed_during_encrypt" }
              val maint = DatabaseRecoveryGate.tryRunMaintenance { "maint_allowed_during_encrypt" }
              if (res == "allowed_during_encrypt" && maint == "maint_allowed_during_encrypt") {
                writerSucceededDuringEncryption.set(true)
              }
            }
          }
        }
      }

      val mgr = PortableBackupManager(
        dbFile = dbFile,
        stagingDir = stagingDir,
        storageGuard = StorageGuard { 500L * 1024L * 1024L },
        kdfIterations = BackupEnvelopeHeader.MIN_ITERATIONS,
        ioDispatcher = Dispatchers.Unconfined,
      )
      val res = mgr.exportBackup(
        outputStream = slowOut,
        passphrase = "NonBlocking!123".toCharArray(),
        businessId = "biz",
        locationLabel = "Test",
        isExternalSaf = true,
        writableDatabaseProvider = { db.openHelper.writableDatabase },
      )
      assertTrue(res is BackupExportResult.Success)
      assertTrue(
        "Export MUST release DatabaseRecoveryGate before streaming encryption!",
        writerSucceededDuringEncryption.get(),
      )
      assertEquals(0, DatabaseRecoveryGate.activeSharedCount())
    } finally {
      db.close()
    }
  }

  @Test
  fun cleanupProtection_sparesActiveStagingAndBackupFiles() = runBlocking {
    val dir = File(tempDir, "cleanup_guard").apply { mkdirs() }
    val oldMs = System.currentTimeMillis() - 48L * 60L * 60L * 1000L

    val protectedStaging = File(dir, "verify_active.staging").apply {
      writeText("in_use")
      setLastModified(oldMs)
    }
    val orphanStaging = File(dir, "verify_orphan.staging").apply {
      writeText("orphan")
      setLastModified(oldMs)
    }
    val rollbackBak = File(dir, "restore_rollback_1.bak").apply {
      writeText("rollback")
      setLastModified(oldMs)
    }
    val exportTmp = File(dir, "export_snapshot_1.db.tmp").apply {
      writeText("snap")
      setLastModified(oldMs)
    }
    val staleTmp = File(dir, "scratch.tmp").apply {
      writeText("junk")
      setLastModified(oldMs)
    }

    DatabaseRecoveryGate.protectFile(protectedStaging)
    try {
      // EncryptedBackupCrypto startup cleanup must delete ONLY orphanStaging.
      val cryptoDeleted = EncryptedBackupCrypto.cleanupInterruptedStagingFiles(dir) {
        DatabaseRecoveryGate.isProtectedFile(it)
      }
      assertTrue(cryptoDeleted >= 1)
      assertTrue(protectedStaging.exists())
      assertTrue(rollbackBak.exists())
      assertFalse(orphanStaging.exists())

      // Re-create exportTmp check & verify DatabaseMaintenanceManager spares it + rollback + protected.
      exportTmp.writeText("snap")
      exportTmp.setLastModified(oldMs)
      val dbFile = File(tempDir, "maint_guard.db")
      val db = Room.databaseBuilder(context, KurtJamboDatabase::class.java, dbFile.absolutePath)
        .allowMainThreadQueries()
        .build()
      try {
        val mgr = DatabaseMaintenanceManager(
          dbFile = dbFile,
          writableDatabaseProvider = { db.openHelper.writableDatabase },
          pruneSyncedOutbox = { _, _ -> 0 },
          tempDirsProvider = { listOf(dir) },
          ioDispatcher = Dispatchers.Unconfined,
        )
        val report = mgr.runMaintenancePass(allowVacuum = false)
        assertFalse(report.wasDeferred)
        assertFalse("Ordinary scratch.tmp should be removed", staleTmp.exists())
        assertTrue("Protected staging file must survive maintenance", protectedStaging.exists())
        assertTrue("export_snapshot temp must survive maintenance", exportTmp.exists())
        assertTrue("rollback file must survive maintenance", rollbackBak.exists())
      } finally {
        db.close()
      }
    } finally {
      DatabaseRecoveryGate.unprotectFile(protectedStaging)
    }
  }

  @Test
  fun databaseMigrationGuard_defaultTargetVersionMatchesCurrentSchemaVersion() {
    val dbName = "mig_guard_v6_default.db"
    val dbFile = context.getDatabasePath(dbName)
    dbFile.parentFile?.mkdirs()
    try {
      android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null).apply {
        execSQL("CREATE TABLE meta (id INTEGER PRIMARY KEY)")
        version = 6
        close()
      }
      // Calling prepareAppDatabase without specifying targetVersion MUST default to SCHEMA_VERSION (7).
      val outcome = DatabaseMigrationGuard.prepareAppDatabase(
        context = context,
        dbName = dbName,
        guard = DatabaseMigrationGuard(storageGuard = StorageGuard { 500L * 1024L * 1024L }),
      )
      assertTrue("Expected SnapshotReady(6 -> 7) when targetVersion defaults to SCHEMA_VERSION, got $outcome", outcome is com.example.data.local.MigrationPrepResult.SnapshotReady)
      val ready = outcome as com.example.data.local.MigrationPrepResult.SnapshotReady
      assertEquals(6, ready.info.fromVersion)
      assertEquals(KurtJamboDatabase.SCHEMA_VERSION, ready.info.toVersion)
      assertEquals(7, KurtJamboDatabase.SCHEMA_VERSION)
    } finally {
      runCatching { dbFile.delete() }
      runCatching { File("${dbFile.absolutePath}-wal").delete() }
      runCatching { File("${dbFile.absolutePath}-shm").delete() }
      runCatching { File("${dbFile.absolutePath}.pre_migration_v6.bak").delete() }
      runCatching { File("${dbFile.absolutePath}.migration_in_progress").delete() }
    }
  }
}
