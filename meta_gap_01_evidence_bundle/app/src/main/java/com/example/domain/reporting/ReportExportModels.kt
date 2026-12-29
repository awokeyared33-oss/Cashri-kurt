package com.example.domain.reporting

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.history.TransactionDateFormatter
import com.example.domain.staff.ShiftTimeFormatter
import java.nio.charset.StandardCharsets
import java.util.TimeZone

enum class ReportExportType(
  val fileSlug: String,
  val displayLabel: String,
) {
  SALES_SUMMARY("sales_summary", "Sales Summary"),
  TRANSACTION_HISTORY("transaction_history", "Transaction History"),
  PRODUCT_PERFORMANCE("product_performance", "Product Performance"),
  CASHIER_PERFORMANCE("cashier_performance", "Cashier Performance"),
  SHIFT_SUMMARY("shift_summary", "Shift Summary"),
}

enum class ReportExportFormat(
  val extension: String,
  val mimeType: String,
  val displayLabel: String,
) {
  CSV("csv", "text/csv", "CSV Spreadsheet"),
  PLAIN_TEXT("txt", "text/plain", "Plain Text Summary"),
}

/**
 * Lightweight, RFC 4180 compliant CSV escaper with Unicode preservation and spreadsheet
 * formula-injection neutralization for text cells.
 * Zero external dependencies.
 */
object CsvEscaper {
  /**
   * Escapes a textual CSV cell. Handles commas, quotes, CR/LF newlines, Unicode,
   * and prefixes leading formula characters (`=`, `+`, `@`, `\t`, `\r`) with `'`
   * so spreadsheets never execute user-supplied text as a formula.
   */
  fun escapeText(raw: String?): String {
    if (raw.isNullOrEmpty()) return ""
    val neutralized = neutralizeFormula(raw)
    return quoteIfNeeded(neutralized)
  }

  /**
   * Escapes a trusted numeric CSV cell without formula prefixing so negative values
   * and spreadsheet sums remain valid numbers.
   */
  fun escapeNumber(value: Long): String = value.toString()

  fun escapeInt(value: Int): String = value.toString()

  private fun neutralizeFormula(value: String): String {
    val first = value.firstOrNull() ?: return value
    return if (first == '=' || first == '+' || first == '@' || first == '\t' || first == '\r') {
      "'$value"
    } else if (first == '-' && value.length > 1 && !value[1].isDigit() && value[1] != '.') {
      "'$value"
    } else {
      value
    }
  }

  private fun quoteIfNeeded(value: String): String {
    val needsQuoting = value.indexOfAny(charArrayOf(',', '"', '\n', '\r')) >= 0
    if (!needsQuoting) return value
    val escaped = value.replace("\"", "\"\"")
    return "\"$escaped\""
  }

  fun row(cells: List<String>): String = cells.joinToString(",")
}

/**
 * Authoritative metadata included on exported reports so recipients always know the business scope,
 * period, timezone, and generation timestamp. Contains ZERO credentials, PINs, or auth tokens.
 */
data class ReportExportHeader(
  val businessDisplayName: String,
  val businessId: String,
  val periodLabel: String,
  val generatedAtEpochMs: Long,
  val timeZone: TimeZone = TimeZone.getDefault(),
  val isTruncated: Boolean = false,
  val hasMixedCurrencies: Boolean = false,
) {
  fun suggestedFileName(
    type: ReportExportType,
    format: ReportExportFormat,
  ): String {
    val dateSlug = TransactionDateFormatter.formatShortDate(generatedAtEpochMs, timeZone)
    return "kj_${type.fileSlug}_$dateSlug.${format.extension}"
  }
}

/**
 * Generates CSV and plain-text reports strictly from authoritative database reporting projections.
 * Never reads screen text, never exports credentials/PINs/tokens, and never uses Float/Double.
 */
object ReportExportFormatter {

  const val UTF8_BOM: String = "\uFEFF"

  fun toUtf8Bytes(content: String, includeBomForSpreadsheet: Boolean): ByteArray {
    val payload = if (includeBomForSpreadsheet && !content.startsWith(UTF8_BOM)) {
      UTF8_BOM + content
    } else {
      content
    }
    return payload.toByteArray(StandardCharsets.UTF_8)
  }

  fun formatSalesSummaryCsv(
    header: ReportExportHeader,
    summary: SalesPeriodSummary,
    buckets: List<ReportPeriodBucket>,
    granularity: TrendGranularity,
  ): String = buildString {
    appendLine(
      CsvEscaper.row(
        listOf(
          "business_id",
          "period",
          "granularity",
          "bucket_key",
          "bucket_label",
          "currency",
          "transaction_count",
          "gross_sales",
          "gross_sales_minor",
          "cash_sales",
          "cash_sales_minor",
          "average_tx_value",
          "average_tx_value_minor",
          "pending_sync_count",
          "synced_count",
          "rejected_sync_count",
        ),
      ),
    )
    appendLine(
      CsvEscaper.row(
        listOf(
          CsvEscaper.escapeText(header.businessId),
          CsvEscaper.escapeText(header.periodLabel),
          CsvEscaper.escapeText(granularity.name),
          CsvEscaper.escapeText("TOTAL"),
          CsvEscaper.escapeText("Period Total"),
          CsvEscaper.escapeText(summary.currencyConfig.code),
          CsvEscaper.escapeInt(summary.transactionCount),
          CsvEscaper.escapeText(summary.formattedGrossSales),
          CsvEscaper.escapeNumber(summary.grossSalesMinor),
          CsvEscaper.escapeText(summary.formattedCashSales),
          CsvEscaper.escapeNumber(summary.cashSalesMinor),
          CsvEscaper.escapeText(summary.formattedAverageTransactionValue),
          CsvEscaper.escapeNumber(summary.averageTransactionValueMinor),
          CsvEscaper.escapeInt(summary.pendingSyncCount),
          CsvEscaper.escapeInt(summary.syncedCount),
          CsvEscaper.escapeInt(summary.rejectedSyncCount),
        ),
      ),
    )
    for (bucket in buckets) {
      appendLine(
        CsvEscaper.row(
          listOf(
            CsvEscaper.escapeText(header.businessId),
            CsvEscaper.escapeText(header.periodLabel),
            CsvEscaper.escapeText(granularity.name),
            CsvEscaper.escapeText(bucket.bucketKey),
            CsvEscaper.escapeText(bucket.label),
            CsvEscaper.escapeText(bucket.currencyConfig.code),
            CsvEscaper.escapeInt(bucket.transactionCount),
            CsvEscaper.escapeText(bucket.formattedGrossSales),
            CsvEscaper.escapeNumber(bucket.grossSalesMinor),
            CsvEscaper.escapeText(bucket.formattedCashSales),
            CsvEscaper.escapeNumber(bucket.cashSalesMinor),
            CsvEscaper.escapeText(bucket.formattedAverageValue),
            CsvEscaper.escapeNumber(bucket.averageTransactionValueMinor),
            "",
            "",
            "",
          ),
        ),
      )
    }
  }.trimEnd()

  fun formatTransactionsCsv(
    header: ReportExportHeader,
    rows: List<ReportExportTransactionRow>,
  ): String = buildString {
    appendLine(
      CsvEscaper.row(
        listOf(
          "business_id",
          "local_reference",
          "payment_reference",
          "created_at_local",
          "cashier_id",
          "cashier_name",
          "payment_method",
          "item_count",
          "currency",
          "subtotal_minor",
          "discount_minor",
          "grand_total",
          "grand_total_minor",
          "sale_status",
          "sync_status",
        ),
      ),
    )
    for (r in rows) {
      val formattedTotal = MoneyFormatter.formatMinorUnits(r.grandTotalMinor, currencyConfig = r.currencyConfig)
      appendLine(
        CsvEscaper.row(
          listOf(
            CsvEscaper.escapeText(header.businessId),
            CsvEscaper.escapeText(r.localReference),
            CsvEscaper.escapeText(r.paymentReference),
            CsvEscaper.escapeText(TransactionDateFormatter.formatDateTime(r.createdAtEpochMs, header.timeZone)),
            CsvEscaper.escapeText(r.cashierId),
            CsvEscaper.escapeText(r.cashierDisplayName),
            CsvEscaper.escapeText(r.paymentMethodLabel),
            CsvEscaper.escapeInt(r.itemCount),
            CsvEscaper.escapeText(r.currencyConfig.code),
            CsvEscaper.escapeNumber(r.subtotalMinor),
            CsvEscaper.escapeNumber(r.discountAmountMinor),
            CsvEscaper.escapeText(formattedTotal),
            CsvEscaper.escapeNumber(r.grandTotalMinor),
            CsvEscaper.escapeText(r.saleStatus),
            CsvEscaper.escapeText(r.syncStatus),
          ),
        ),
      )
    }
  }.trimEnd()

  fun formatProductsCsv(
    header: ReportExportHeader,
    products: List<ProductPerformanceItem>,
  ): String = buildString {
    appendLine(
      CsvEscaper.row(
        listOf(
          "business_id",
          "period",
          "product_id",
          "product_name_snapshot",
          "product_code_snapshot",
          "category_snapshot",
          "quantity_sold",
          "transaction_count",
          "currency",
          "gross_sales",
          "gross_sales_minor",
        ),
      ),
    )
    for (p in products) {
      appendLine(
        CsvEscaper.row(
          listOf(
            CsvEscaper.escapeText(header.businessId),
            CsvEscaper.escapeText(header.periodLabel),
            CsvEscaper.escapeText(p.productId),
            CsvEscaper.escapeText(p.productNameSnapshot),
            CsvEscaper.escapeText(p.productCodeSnapshot),
            CsvEscaper.escapeText(p.categoryNameSnapshot),
            CsvEscaper.escapeInt(p.quantitySold),
            CsvEscaper.escapeInt(p.transactionCount),
            CsvEscaper.escapeText(p.currencyConfig.code),
            CsvEscaper.escapeText(p.formattedGrossSales),
            CsvEscaper.escapeNumber(p.grossSalesMinor),
          ),
        ),
      )
    }
  }.trimEnd()

  fun formatCashiersCsv(
    header: ReportExportHeader,
    cashiers: List<CashierPerformanceItem>,
  ): String = buildString {
    appendLine(
      CsvEscaper.row(
        listOf(
          "business_id",
          "period",
          "cashier_id",
          "cashier_name_snapshot",
          "transaction_count",
          "currency",
          "gross_sales",
          "gross_sales_minor",
          "cash_sales",
          "cash_sales_minor",
          "average_tx_value",
          "average_tx_value_minor",
          "pending_sync_count",
          "synced_count",
        ),
      ),
    )
    for (c in cashiers) {
      appendLine(
        CsvEscaper.row(
          listOf(
            CsvEscaper.escapeText(header.businessId),
            CsvEscaper.escapeText(header.periodLabel),
            CsvEscaper.escapeText(c.cashierId),
            CsvEscaper.escapeText(c.cashierDisplayNameSnapshot),
            CsvEscaper.escapeInt(c.transactionCount),
            CsvEscaper.escapeText(c.currencyConfig.code),
            CsvEscaper.escapeText(c.formattedGrossSales),
            CsvEscaper.escapeNumber(c.grossSalesMinor),
            CsvEscaper.escapeText(c.formattedCashSales),
            CsvEscaper.escapeNumber(c.cashSalesMinor),
            CsvEscaper.escapeText(c.formattedAverageValue),
            CsvEscaper.escapeNumber(c.averageTransactionValueMinor),
            CsvEscaper.escapeInt(c.pendingSyncCount),
            CsvEscaper.escapeInt(c.syncedCount),
          ),
        ),
      )
    }
  }.trimEnd()

  fun formatShiftsCsv(
    header: ReportExportHeader,
    shifts: List<ShiftPerformanceItem>,
  ): String = buildString {
    appendLine(
      CsvEscaper.row(
        listOf(
          "business_id",
          "shift_reference",
          "cashier_id",
          "cashier_name_snapshot",
          "status",
          "started_at_local",
          "ended_at_local",
          "duration",
          "transaction_count",
          "currency",
          "gross_sales",
          "gross_sales_minor",
          "cash_sales",
          "cash_sales_minor",
          "pending_sync_count",
          "synced_count",
        ),
      ),
    )
    for (s in shifts) {
      appendLine(
        CsvEscaper.row(
          listOf(
            CsvEscaper.escapeText(header.businessId),
            CsvEscaper.escapeText(s.localReference),
            CsvEscaper.escapeText(s.cashierId),
            CsvEscaper.escapeText(s.cashierDisplayNameSnapshot),
            CsvEscaper.escapeText(s.status.name),
            CsvEscaper.escapeText(TransactionDateFormatter.formatDateTime(s.startedAtEpochMs, header.timeZone)),
            CsvEscaper.escapeText(s.endedAtEpochMs?.let { TransactionDateFormatter.formatDateTime(it, header.timeZone) }),
            CsvEscaper.escapeText(s.durationFormatted ?: "Open"),
            CsvEscaper.escapeInt(s.transactionCount),
            CsvEscaper.escapeText(s.currencyConfig.code),
            CsvEscaper.escapeText(s.formattedGrossSales),
            CsvEscaper.escapeNumber(s.grossSalesMinor),
            CsvEscaper.escapeText(s.formattedCashSales),
            CsvEscaper.escapeNumber(s.cashSalesMinor),
            CsvEscaper.escapeInt(s.pendingSyncCount),
            CsvEscaper.escapeInt(s.syncedCount),
          ),
        ),
      )
    }
  }.trimEnd()

  fun formatSalesSummaryText(
    header: ReportExportHeader,
    summary: SalesPeriodSummary,
    buckets: List<ReportPeriodBucket>,
    granularity: TrendGranularity,
  ): String = buildString {
    val currency = summary.currencyConfig.code
    appendHeader(header, "Sales Summary")
    appendLine("Gross Sales: ${summary.formattedGrossSales} $currency")
    appendLine("Transactions: ${summary.transactionCount}")
    appendLine("Avg Ticket: ${summary.formattedAverageTransactionValue} $currency")
    appendLine("Cash Sales: ${summary.formattedCashSales} $currency")
    appendLine("Pending Sync: ${summary.pendingSyncCount}")
    appendLine("Synced: ${summary.syncedCount}")
    if (summary.rejectedSyncCount > 0) {
      appendLine("Rejected Sync: ${summary.rejectedSyncCount}")
    }
    if (buckets.isNotEmpty()) {
      appendLine("--------------------------------")
      appendLine("Trend (${granularity.label}):")
      for (b in buckets) {
        appendLine("- ${b.label}: ${b.formattedGrossSales} ${b.currencyConfig.code} (${b.transactionCount} sale(s))")
      }
    }
    appendFooter(header)
  }.trimEnd()

  fun formatTransactionsText(
    header: ReportExportHeader,
    rows: List<ReportExportTransactionRow>,
  ): String = buildString {
    appendHeader(header, "Transaction History")
    if (rows.isEmpty()) {
      appendLine("No finalized production transactions found for this period.")
    } else {
      for (r in rows) {
        val total = MoneyFormatter.formatMinorUnits(r.grandTotalMinor, currencyConfig = r.currencyConfig)
        appendLine("${r.localReference} | ${TransactionDateFormatter.formatDateTime(r.createdAtEpochMs, header.timeZone)}")
        appendLine("  $total ${r.currencyConfig.code} • ${r.paymentMethodLabel} • ${r.cashierDisplayName} • ${r.syncStatus}")
      }
    }
    appendFooter(header)
  }.trimEnd()

  fun formatProductsText(
    header: ReportExportHeader,
    products: List<ProductPerformanceItem>,
  ): String = buildString {
    appendHeader(header, "Product Performance")
    if (products.isEmpty()) {
      appendLine("No historical sale items found for this period.")
    } else {
      for (p in products) {
        appendLine("- ${p.productNameSnapshot}: ${p.quantitySold} sold | ${p.formattedGrossSales} ${p.currencyConfig.code} (${p.transactionCount} sale(s))")
      }
    }
    appendFooter(header)
  }.trimEnd()

  fun formatCashiersText(
    header: ReportExportHeader,
    cashiers: List<CashierPerformanceItem>,
  ): String = buildString {
    appendHeader(header, "Cashier Performance")
    if (cashiers.isEmpty()) {
      appendLine("No cashier sales recorded for this period.")
    } else {
      for (c in cashiers) {
        appendLine("- ${c.cashierDisplayNameSnapshot} (${c.cashierId}): ${c.formattedGrossSales} ${c.currencyConfig.code} | ${c.transactionCount} sale(s) | Pending: ${c.pendingSyncCount}")
      }
    }
    appendFooter(header)
  }.trimEnd()

  fun formatShiftsText(
    header: ReportExportHeader,
    shifts: List<ShiftPerformanceItem>,
  ): String = buildString {
    appendHeader(header, "Shift Summary")
    if (shifts.isEmpty()) {
      appendLine("No production shifts found for this period.")
    } else {
      for (s in shifts) {
        val duration = s.durationFormatted ?: "Open"
        appendLine("- ${s.localReference} (${s.cashierDisplayNameSnapshot}) • ${s.status.displayLabel} • $duration")
        appendLine("  ${ShiftTimeFormatter.formatLocalDateTime(s.startedAtEpochMs)} | ${s.formattedCashSales} ${s.currencyConfig.code} cash | ${s.transactionCount} sale(s)")
      }
    }
    appendFooter(header)
  }.trimEnd()

  private fun StringBuilder.appendHeader(header: ReportExportHeader, reportTitle: String) {
    appendLine(header.businessDisplayName)
    appendLine("$reportTitle (${header.periodLabel})")
    appendLine("Business ID: ${header.businessId}")
    appendLine("Generated: ${TransactionDateFormatter.formatDateTime(header.generatedAtEpochMs, header.timeZone)}")
    appendLine("Scope: Finalized local production sales only (debug preview excluded)")
    appendLine("--------------------------------")
  }

  private fun StringBuilder.appendFooter(header: ReportExportHeader) {
    if (header.hasMixedCurrencies) {
      appendLine("Note: Mixed currencies detected; totals show primary currency only.")
    }
    if (header.isTruncated) {
      appendLine("Note: Export reached bounded row limit.")
    }
    appendLine("--------------------------------")
    appendLine("Omitted metrics: Tax breakdown, COGS/profit/margin, refunds, voids, and drawer variance require Owner policy.")
  }
}

sealed class ReportShareResult {
  data object Launched : ReportShareResult()
  data class Unavailable(val message: String) : ReportShareResult()
}

/**
 * Native Android Sharesheet helper for reports (zero extra dependencies, zero broad permissions).
 */
object ReportExportHelper {
  fun shareReportText(
    context: Context,
    subject: String,
    content: String,
    mimeType: String = "text/plain",
  ): ReportShareResult {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
      type = mimeType
      putExtra(Intent.EXTRA_SUBJECT, subject)
      putExtra(Intent.EXTRA_TEXT, content)
    }
    val chooser = Intent.createChooser(sendIntent, subject)
    if (context !is android.app.Activity) {
      chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
      context.startActivity(chooser)
      ReportShareResult.Launched
    } catch (_: ActivityNotFoundException) {
      ReportShareResult.Unavailable("No app is available on this device to share reports.")
    } catch (e: Exception) {
      ReportShareResult.Unavailable(e.message ?: "Unable to open share sheet.")
    }
  }
}
