package com.example.domain.receipt

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.TaxMode
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.PaymentMethod
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class ReceiptLineItem(
  val productName: String,
  val configurationSummary: String,
  val quantity: Int,
  val unitPriceFormatted: String,
  val lineTotalFormatted: String,
  val isTaxable: Boolean,
)

/**
 * Printer-independent, immutable receipt snapshot derived strictly from a [FinalizedSale].
 * Never reads live catalog records and omits unconfigured business address/contact fields
 * rather than inventing placeholders.
 */
data class ReceiptDocument(
  val saleId: String,
  val localReference: String,
  val isProvisionalReference: Boolean,
  val businessDisplayName: String,
  val businessAddress: String? = null,
  val businessContact: String? = null,
  val cashierDisplayName: String,
  val cashierId: String,
  val timestampEpochMs: Long,
  val currencyConfig: CurrencyConfig,
  val items: List<ReceiptLineItem>,
  val totalQuantity: Int,
  val subtotalMinor: Long,
  val discountAmountMinor: Long,
  val discountLabel: String?,
  val taxAmountMinor: Long,
  val taxMode: TaxMode?,
  val taxRateBasisPoints: Int?,
  val taxLabel: String?,
  val grandTotalMinor: Long,
  val paymentMethod: PaymentMethod,
  val amountReceivedMinor: Long,
  val changeDueMinor: Long,
  val saleStatus: SaleStatus,
  val syncStatus: SyncOutboxStatus,
  val isDebugPreviewSale: Boolean,
  val timeZoneId: String? = null,
) {
  val formattedSubtotal: String
    get() = MoneyFormatter.formatMinorUnits(subtotalMinor, currencyConfig = currencyConfig)

  val formattedDiscount: String
    get() = MoneyFormatter.formatMinorUnits(discountAmountMinor, currencyConfig = currencyConfig)

  val formattedTax: String
    get() = MoneyFormatter.formatMinorUnits(taxAmountMinor, currencyConfig = currencyConfig)

  val formattedGrandTotal: String
    get() = MoneyFormatter.formatMinorUnits(grandTotalMinor, currencyConfig = currencyConfig)

  val formattedAmountReceived: String
    get() = MoneyFormatter.formatMinorUnits(amountReceivedMinor, currencyConfig = currencyConfig)

  val formattedChangeDue: String
    get() = MoneyFormatter.formatMinorUnits(changeDueMinor, currencyConfig = currencyConfig)

  val formattedTaxLabel: String
    get() {
      val base = taxLabel ?: "Tax"
      val bps = taxRateBasisPoints ?: return base
      val whole = bps / 100
      val frac = bps % 100
      val pct = if (frac == 0) "$whole%" else "$whole.${frac.toString().padStart(2, '0').trimEnd('0')}%"
      return when (taxMode) {
        TaxMode.INCLUSIVE -> "$base ($pct incl.)"
        TaxMode.EXCLUSIVE, null -> "$base ($pct)"
      }
    }

  internal fun resolvedTimeZone(): TimeZone =
    timeZoneId?.let { TimeZone.getTimeZone(it) } ?: TimeZone.getDefault()

  fun formatTimestamp(timeZone: TimeZone = resolvedTimeZone()): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    formatter.timeZone = timeZone
    return formatter.format(Date(timestampEpochMs))
  }

  val formattedTimestamp: String
    get() = formatTimestamp()

  companion object {
    const val DEFAULT_BRAND_NAME = "Kurt & Jambo Restaurant"

    fun fromFinalizedSale(
      sale: FinalizedSale,
      businessDisplayName: String = DEFAULT_BRAND_NAME,
      businessAddress: String? = null,
      businessContact: String? = null,
      timeZone: TimeZone? = null,
    ): ReceiptDocument {
      val lineItems = sale.items.map { item ->
        ReceiptLineItem(
          productName = item.productNameSnapshot,
          configurationSummary = item.configurationSummary,
          quantity = item.quantity,
          unitPriceFormatted = item.formattedUnitPrice(sale.currencyConfig),
          lineTotalFormatted = item.formattedLineTotal(sale.currencyConfig),
          isTaxable = item.isTaxable,
        )
      }
      return ReceiptDocument(
        saleId = sale.saleId,
        localReference = sale.localReference,
        isProvisionalReference = sale.isProvisionalReference,
        businessDisplayName = businessDisplayName,
        businessAddress = businessAddress?.takeIf { it.isNotBlank() },
        businessContact = businessContact?.takeIf { it.isNotBlank() },
        cashierDisplayName = sale.cashierDisplayName,
        cashierId = sale.cashierId,
        timestampEpochMs = sale.createdAtEpochMs,
        currencyConfig = sale.currencyConfig,
        items = lineItems,
        totalQuantity = sale.totalItemCount,
        subtotalMinor = sale.subtotalMinor,
        discountAmountMinor = sale.discountAmountMinor,
        discountLabel = sale.discountLabel,
        taxAmountMinor = sale.taxAmountMinor,
        taxMode = sale.taxMode,
        taxRateBasisPoints = sale.taxRateBasisPoints,
        taxLabel = sale.taxLabel,
        grandTotalMinor = sale.grandTotalMinor,
        paymentMethod = sale.payment.method,
        amountReceivedMinor = sale.payment.amountReceivedMinor,
        changeDueMinor = sale.payment.changeDueMinor,
        saleStatus = sale.saleStatus,
        syncStatus = sale.syncStatus,
        isDebugPreviewSale = sale.syncStatus == SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW,
        timeZoneId = timeZone?.id,
      )
    }
  }
}

/**
 * Generates clean, printer-independent plain-text receipts for preview export and native sharing.
 * Contains zero PINs, credentials, card data, or internal tokens.
 */
object ReceiptFormatter {
  private const val DIVIDER = "--------------------------------"

  fun formatPlainText(
    receipt: ReceiptDocument,
    timeZone: TimeZone? = null,
  ): String = buildString {
    val currency = receipt.currencyConfig.code
    appendLine(receipt.businessDisplayName)
    receipt.businessAddress?.let { appendLine(it) }
    receipt.businessContact?.let { appendLine(it) }
    if (receipt.isDebugPreviewSale) {
      appendLine("DEBUG PREVIEW • NOT PRODUCTION")
    }
    appendLine(DIVIDER)
    val refLabel = if (receipt.isProvisionalReference) "Local Ref (Provisional)" else "Receipt Ref"
    appendLine("$refLabel: ${receipt.localReference}")
    appendLine("Date: ${receipt.formatTimestamp(timeZone ?: receipt.resolvedTimeZone())}")
    appendLine("Cashier: ${receipt.cashierDisplayName} (${receipt.cashierId})")
    appendLine(DIVIDER)
    for (item in receipt.items) {
      appendLine("${item.quantity}x ${item.productName}")
      if (item.configurationSummary.isNotBlank()) {
        appendLine("   ${item.configurationSummary}")
      }
      appendLine("   ${item.unitPriceFormatted} $currency each = ${item.lineTotalFormatted} $currency")
    }
    appendLine(DIVIDER)
    appendLine("Items: ${receipt.totalQuantity}")
    appendLine("Subtotal: ${receipt.formattedSubtotal} $currency")
    if (receipt.discountAmountMinor > 0L) {
      val label = receipt.discountLabel ?: "Discount"
      appendLine("$label: -${receipt.formattedDiscount} $currency")
    }
    appendLine("${receipt.formattedTaxLabel}: ${receipt.formattedTax} $currency")
    appendLine("TOTAL: ${receipt.formattedGrandTotal} $currency")
    appendLine(DIVIDER)
    appendLine("Payment: ${receipt.paymentMethod.displayLabel}")
    appendLine("Received: ${receipt.formattedAmountReceived} $currency")
    appendLine("Change: ${receipt.formattedChangeDue} $currency")
    appendLine(DIVIDER)
    val statusText = when (receipt.syncStatus) {
      SyncOutboxStatus.SYNCED -> "Synced with Owner"
      SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW -> "Completed Locally • Debug Preview"
      SyncOutboxStatus.PENDING,
      SyncOutboxStatus.IN_PROGRESS,
      SyncOutboxStatus.FAILED,
      -> "Completed Locally • Pending Owner Sync"
    }
    appendLine("Status: $statusText")
    appendLine("Thank you for dining with us!")
  }.trimEnd()
}

/**
 * Printer-independent printing boundary.
 * Failures never reverse or invalidate an already finalized sale.
 */
sealed class ReceiptPrintResult {
  data object Success : ReceiptPrintResult()
  data class Unavailable(val message: String) : ReceiptPrintResult()
  data class Failed(val message: String) : ReceiptPrintResult()
}

interface ReceiptPrinter {
  val isConfigured: Boolean
  suspend fun printReceipt(receipt: ReceiptDocument): ReceiptPrintResult
}

/**
 * Default honest printer stub until ESC/POS hardware model, transport, and paper width are specified.
 */
object UnconfiguredReceiptPrinter : ReceiptPrinter {
  override val isConfigured: Boolean = false

  override suspend fun printReceipt(receipt: ReceiptDocument): ReceiptPrintResult =
    ReceiptPrintResult.Unavailable(
      "Thermal printer is not configured yet. Your sale is safely saved and you can share or view the receipt.",
    )
}

/**
 * Lightweight native Android text share helper requiring zero extra dependencies.
 */
sealed class ReceiptShareResult {
  data object Launched : ReceiptShareResult()
  data class Unavailable(val message: String) : ReceiptShareResult()
}

object ReceiptShareHelper {
  fun shareReceiptText(
    context: Context,
    receipt: ReceiptDocument,
  ): ReceiptShareResult {
    val text = ReceiptFormatter.formatPlainText(receipt)
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(Intent.EXTRA_SUBJECT, "Receipt ${receipt.localReference}")
      putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(sendIntent, "Share Receipt")
    if (context !is android.app.Activity) {
      chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
      context.startActivity(chooser)
      ReceiptShareResult.Launched
    } catch (_: ActivityNotFoundException) {
      ReceiptShareResult.Unavailable("No app is available on this device to share receipts.")
    } catch (e: Exception) {
      ReceiptShareResult.Unavailable(e.message ?: "Unable to open share sheet.")
    }
  }
}
