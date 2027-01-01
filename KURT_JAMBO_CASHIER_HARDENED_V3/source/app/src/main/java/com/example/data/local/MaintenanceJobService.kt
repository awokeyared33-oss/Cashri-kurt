package com.example.data.local

import android.app.job.JobParameters
import android.app.job.JobService
import com.example.data.qr.KjQrOrderingDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Lightweight API 24+ idle [JobService] performing safe WAL checkpointing, `PRAGMA optimize`,
 * `PRAGMA quick_check`, and obsolete synced outbox pruning across BOTH `kurt_jambo_cashier.db`
 * and `kj_qr_ordering.db`. Zero WorkManager APK bloat.
 */
class MaintenanceJobService : JobService() {
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onStartJob(params: JobParameters?): Boolean {
    serviceScope.launch {
      try {
        val appCtx = applicationContext
        val mainDbFile = appCtx.getDatabasePath(KurtJamboDatabase.DATABASE_NAME)
        val qrDbFile = appCtx.getDatabasePath(KjQrOrderingDatabase.DATABASE_NAME)
        val mainDb = KurtJamboDatabase.getInstance(appCtx)
        val qrDb = runCatching { KjQrOrderingDatabase.getInstance(appCtx) }.getOrNull()
        val prefs = appCtx.getSharedPreferences(DatabaseMaintenanceManager.PREFS_NAME, MODE_PRIVATE)
        val manager = DatabaseMaintenanceManager(
          dbFile = mainDbFile,
          writableDatabaseProvider = { mainDb.openHelper.writableDatabase },
          pruneSyncedOutbox = { cutoffMs, minRetain ->
            mainDb.saleDao().pruneSyncedOutboxBefore(cutoffMs, minRetain)
          },
          prefs = prefs,
          secondaryDbFile = qrDbFile,
          secondaryDbProvider = qrDb?.let { db -> { db.openHelper.writableDatabase } },
        )
        manager.runMaintenancePass(allowVacuum = true, useTruncateCheckpoint = true)
      } catch (_: Throwable) {
        // Never crash background idle job.
      } finally {
        jobFinished(params, false)
      }
    }
    return true
  }

  override fun onStopJob(params: JobParameters?): Boolean {
    serviceScope.cancel()
    return true
  }

  override fun onDestroy() {
    serviceScope.cancel()
    super.onDestroy()
  }
}
