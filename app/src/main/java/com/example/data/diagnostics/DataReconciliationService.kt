package com.example.data.diagnostics

import com.example.data.local.KurtJamboDatabase
import com.example.data.qr.KjQrOrderingDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ReconciliationFinding(
  val code: String,
  val severity: String, // "INFO", "WARNING", "CRITICAL"
  val count: Int,
  val detail: String,
)

data class ReconciliationReport(
  val checkedAtEpochMs: Long,
  val businessId: String,
  val findings: List<ReconciliationFinding>,
  val pendingSyncCount: Int,
  val failedSyncCount: Int,
  val pendingBusinessEventsCount: Int,
) {
  val isHealthy: Boolean get() = findings.none { it.severity == "CRITICAL" }
  val warningCount: Int get() = findings.count { it.severity == "WARNING" }
  val criticalCount: Int get() = findings.count { it.severity == "CRITICAL" }

  fun summaryLine(): String = when {
    criticalCount > 0 -> "$criticalCount critical, $warningCount warning(s)"
    warningCount > 0 -> "$warningCount warning(s) — no critical mismatches"
    else -> "Clean (0 mismatches)"
  }

  fun toJsonObject(): JSONObject = JSONObject().apply {
    put("checkedAtEpochMs", checkedAtEpochMs)
    put("businessId", businessId)
    put("healthy", isHealthy)
    put("pendingSyncCount", pendingSyncCount)
    put("failedSyncCount", failedSyncCount)
    put("pendingBusinessEventsCount", pendingBusinessEventsCount)
    val arr = JSONArray()
    findings.forEach { f ->
      arr.put(
        JSONObject()
          .put("code", f.code)
          .put("severity", f.severity)
          .put("count", f.count)
          .put("detail", f.detail),
      )
    }
    put("findings", arr)
  }
}

/**
 * Read-only local data reconciliation service verifying financial, inventory, QR order,
 * reference integrity, image cache completeness, and cross-business isolation invariants.
 * NEVER mutates or deletes production records.
 */
class DataReconciliationService(
  private val dbProvider: () -> KurtJamboDatabase,
  private val qrDbProvider: (() -> KjQrOrderingDatabase)? = null,
  private val productImagesDir: File? = null,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  suspend fun runCheck(businessId: String): ReconciliationReport = withContext(ioDispatcher) {
    val cleanBiz = businessId.trim()
    val now = clockMs()
    val findings = ArrayList<ReconciliationFinding>()
    var pendingSync = 0
    var failedSync = 0
    var pendingEvents = 0

    if (cleanBiz.isNotEmpty()) {
      val db = dbProvider().openHelper.readableDatabase

      // 1. Sale grandTotalMinor vs summed completed payment amounts
      val salePaymentMismatches = queryCount(
        db,
        """
        SELECT COUNT(*) FROM sales s
        WHERE s.businessId = ?
          AND s.saleStatus IN ('COMPLETED_LOCAL','PENDING_OWNER_SYNC','ACCEPTED_BY_OWNER','REJECTED_BY_OWNER')
          AND ABS(s.grandTotalMinor - COALESCE((
            SELECT SUM(p.amountDueMinor) FROM payments p
            WHERE p.businessId = s.businessId AND p.saleId = s.saleId
          ), 0)) > 0
        """.trimIndent(),
        arrayOf(cleanBiz),
      )
      if (salePaymentMismatches > 0) {
        findings.add(
          ReconciliationFinding(
            "SALE_PAYMENT_TOTAL_MISMATCH",
            "CRITICAL",
            salePaymentMismatches,
            "$salePaymentMismatches finalized sale(s) do not match summed payment amounts.",
          ),
        )
      }

      // 2. Duplicate local references within business
      val dupLocalRefs = queryCount(
        db,
        """
        SELECT COUNT(*) FROM (
          SELECT localReference FROM sales
          WHERE businessId = ?
          GROUP BY localReference
          HAVING COUNT(*) > 1
        )
        """.trimIndent(),
        arrayOf(cleanBiz),
      )
      if (dupLocalRefs > 0) {
        findings.add(
          ReconciliationFinding(
            "DUPLICATE_LOCAL_REFERENCE",
            "CRITICAL",
            dupLocalRefs,
            "$dupLocalRefs duplicate sale localReference value(s) detected.",
          ),
        )
      }

      // 3. Orphan sale_items / payments / cross-business mismatches
      val orphanSaleItems = queryCount(
        db,
        """
        SELECT COUNT(*) FROM sale_items si
        LEFT JOIN sales s ON s.saleId = si.saleId AND s.businessId = si.businessId
        WHERE si.businessId = ? AND s.saleId IS NULL
        """.trimIndent(),
        arrayOf(cleanBiz),
      )
      if (orphanSaleItems > 0) {
        findings.add(
          ReconciliationFinding(
            "ORPHAN_SALE_ITEMS",
            "CRITICAL",
            orphanSaleItems,
            "$orphanSaleItems sale item(s) lack a matching parent sale in the same business.",
          ),
        )
      }

      val orphanPayments = queryCount(
        db,
        """
        SELECT COUNT(*) FROM payments p
        LEFT JOIN sales s ON s.saleId = p.saleId AND s.businessId = p.businessId
        WHERE p.businessId = ? AND s.saleId IS NULL
        """.trimIndent(),
        arrayOf(cleanBiz),
      )
      if (orphanPayments > 0) {
        findings.add(
          ReconciliationFinding(
            "ORPHAN_PAYMENTS",
            "CRITICAL",
            orphanPayments,
            "$orphanPayments payment row(s) lack a matching parent sale in the same business.",
          ),
        )
      }

      // 4. Stock quantity vs negative tracked stock
      val negativeStock = queryCount(
        db,
        """
        SELECT COUNT(*) FROM products
        WHERE businessId = ? AND trackStock = 1 AND stockQuantity IS NOT NULL AND stockQuantity < 0
        """.trimIndent(),
        arrayOf(cleanBiz),
      )
      if (negativeStock > 0) {
        findings.add(
          ReconciliationFinding(
            "NEGATIVE_TRACKED_STOCK",
            "WARNING",
            negativeStock,
            "$negativeStock tracked product(s) have negative stock quantity.",
          ),
        )
      }

      // 5. Missing local product image files
      var missingImages = 0
      db.query(
        "SELECT imageLocalPath FROM products WHERE businessId = ? AND isActive = 1 AND imageLocalPath IS NOT NULL AND imageLocalPath != ''",
        arrayOf(cleanBiz),
      ).use { cursor ->
        while (cursor.moveToNext()) {
          val path = cursor.getString(0) ?: continue
          val file = if (path.startsWith("/") || productImagesDir == null) {
            File(path)
          } else {
            File(productImagesDir, path)
          }
          if (!file.exists() || !file.isFile) missingImages++
        }
      }
      if (missingImages > 0) {
        findings.add(
          ReconciliationFinding(
            "MISSING_PRODUCT_IMAGES",
            "WARNING",
            missingImages,
            "$missingImages active product image file(s) are missing locally.",
          ),
        )
      }

      // 6. Sync backlog counts
      pendingSync = queryCount(
        db,
        "SELECT COUNT(*) FROM sync_outbox WHERE businessId = ? AND status IN ('PENDING','IN_PROGRESS')",
        arrayOf(cleanBiz),
      )
      failedSync = queryCount(
        db,
        "SELECT COUNT(*) FROM sync_outbox WHERE businessId = ? AND status = 'FAILED'",
        arrayOf(cleanBiz),
      )
      if (failedSync > 0) {
        findings.add(
          ReconciliationFinding(
            "FAILED_OUTBOX_ENTRIES",
            "WARNING",
            failedSync,
            "$failedSync sale sync outbox item(s) require retry or attention.",
          ),
        )
      }

      pendingEvents = queryCount(
        db,
        "SELECT COUNT(*) FROM business_events WHERE businessId = ? AND syncStatus = 'PENDING'",
        arrayOf(cleanBiz),
      )

      // 7. QR order settlement linkage checks
      val qrDb = runCatching { qrDbProvider?.invoke()?.openHelper?.readableDatabase }.getOrNull()
      if (qrDb != null) {
        val dupLinkedSales = queryCount(
          qrDb,
          """
          SELECT COUNT(*) FROM (
            SELECT linkedSaleId FROM qr_customer_orders
            WHERE businessId = ? AND linkedSaleId IS NOT NULL AND linkedSaleId != ''
            GROUP BY linkedSaleId
            HAVING COUNT(*) > 1
          )
          """.trimIndent(),
          arrayOf(cleanBiz),
        )
        if (dupLinkedSales > 0) {
          findings.add(
            ReconciliationFinding(
              "DUPLICATE_QR_SETTLEMENT_LINK",
              "CRITICAL",
              dupLinkedSales,
              "$dupLinkedSales saleId(s) are linked to multiple QR customer orders.",
            ),
          )
        }

        val paidWithoutInventory = queryCount(
          qrDb,
          """
          SELECT COUNT(*) FROM qr_customer_orders
          WHERE businessId = ? AND paymentStatus = 'PAID' AND inventoryDeducted = 0
          """.trimIndent(),
          arrayOf(cleanBiz),
        )
        if (paidWithoutInventory > 0) {
          findings.add(
            ReconciliationFinding(
              "QR_PAID_PENDING_INVENTORY",
              "WARNING",
              paidWithoutInventory,
              "$paidWithoutInventory paid QR order(s) have unresolved stock deduction (possible shortage).",
            ),
          )
        }
      }
    }

    ReconciliationReport(
      checkedAtEpochMs = now,
      businessId = cleanBiz,
      findings = findings,
      pendingSyncCount = pendingSync,
      failedSyncCount = failedSync,
      pendingBusinessEventsCount = pendingEvents,
    )
  }

  private fun queryCount(
    db: androidx.sqlite.db.SupportSQLiteDatabase,
    sql: String,
    args: Array<String>,
  ): Int = runCatching {
    db.query(sql, args).use { c ->
      if (c.moveToFirst()) c.getInt(0) else 0
    }
  }.getOrDefault(0)
}
