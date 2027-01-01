package com.example.domain.payment

import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.cart.CartLineItem
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import com.example.domain.finance.DiscountSpec
import com.example.domain.finance.FinancialEngine
import com.example.domain.finance.FinancialRoundingMode
import com.example.domain.finance.OrderFinancialBreakdown
import com.example.domain.finance.TaxConfiguration
import com.example.domain.finance.TaxMode
import com.example.domain.receipt.ReceiptDocument
import java.math.BigInteger
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Supported payment method catalog.
 * Only [CASH] is operationally implemented offline in Batch 5.
 * External / deferred methods remain explicitly unavailable until verified Owner contracts
 * and provider integrations exist.
 */
enum class PaymentMethod(
  val code: String,
  val displayLabel: String,
  val isAvailableInBatch5: Boolean,
  val unavailableReason: String?,
) {
  CASH(
    code = "CASH",
    displayLabel = "Cash",
    isAvailableInBatch5 = true,
    unavailableReason = null,
  ),
  CARD(
    code = "CARD",
    displayLabel = "Card",
    isAvailableInBatch5 = false,
    unavailableReason = "No verified card terminal or processor is configured.",
  ),
  BANK_TRANSFER(
    code = "BANK_TRANSFER",
    displayLabel = "Bank Transfer",
    isAvailableInBatch5 = false,
    unavailableReason = "Transfer verification requires Owner integration.",
  ),
  MOBILE_MONEY(
    code = "MOBILE_MONEY",
    displayLabel = "Mobile Money",
    isAvailableInBatch5 = false,
    unavailableReason = "No mobile money provider is configured.",
  ),
  CREDIT(
    code = "CREDIT",
    displayLabel = "Credit",
    isAvailableInBatch5 = false,
    unavailableReason = "Customer credit requires Owner authorization policy.",
  ),
  ;

  companion object {
    /**
     * Strict fail-closed lookup by exact persisted Cashier [code].
     * Never defaults unknown, blank, wrong-case, or whitespace-padded values to [CASH].
     */
    fun fromCodeOrNull(rawCode: String?): PaymentMethod? {
      if (rawCode.isNullOrEmpty()) return null
      return entries.firstOrNull { it.code == rawCode }
    }
  }
}

/**
 * Outcome returned by a [PaymentMethodGateway] for external or deferred payment rails.
 * Prevents fake "paid" responses when no real processor is connected.
 */
sealed class PaymentGatewayOutcome {
  data class Unavailable(val method: PaymentMethod, val reason: String) : PaymentGatewayOutcome()
}

interface PaymentMethodGateway {
  fun checkAvailability(method: PaymentMethod): PaymentGatewayOutcome
}

object FailClosedExternalPaymentGateway : PaymentMethodGateway {
  override fun checkAvailability(method: PaymentMethod): PaymentGatewayOutcome =
    PaymentGatewayOutcome.Unavailable(
      method = method,
      reason = method.unavailableReason ?: "${method.displayLabel} is not available.",
    )
}

/**
 * Explicit local sale lifecycle states.
 * Never claims Owner acceptance before authenticated synchronization occurs (Batch 7).
 */
enum class SaleStatus {
  DRAFT,
  AWAITING_TENDER,
  FINALIZING,
  COMPLETED_LOCAL,
  PENDING_OWNER_SYNC,
  ACCEPTED_BY_OWNER,
  REJECTED_BY_OWNER,
  FAILED_LOCAL_PERSISTENCE,
}

/**
 * Explicit sync outbox status for future Owner synchronization (Batch 7).
 */
enum class SyncOutboxStatus {
  PENDING,
  IN_PROGRESS,
  SYNCED,
  FAILED,
  BLOCKED_DEBUG_PREVIEW,
}

/**
 * Deterministic state-transition guard preventing illegal sale lifecycle jumps.
 */
object SaleStateTransitions {
  private val allowed: Map<SaleStatus, Set<SaleStatus>> = mapOf(
    SaleStatus.DRAFT to setOf(SaleStatus.AWAITING_TENDER, SaleStatus.FINALIZING),
    SaleStatus.AWAITING_TENDER to setOf(SaleStatus.FINALIZING, SaleStatus.DRAFT),
    SaleStatus.FINALIZING to setOf(
      SaleStatus.COMPLETED_LOCAL,
      SaleStatus.PENDING_OWNER_SYNC,
      SaleStatus.FAILED_LOCAL_PERSISTENCE,
    ),
    SaleStatus.COMPLETED_LOCAL to setOf(SaleStatus.PENDING_OWNER_SYNC),
    SaleStatus.PENDING_OWNER_SYNC to setOf(SaleStatus.ACCEPTED_BY_OWNER, SaleStatus.REJECTED_BY_OWNER),
    SaleStatus.FAILED_LOCAL_PERSISTENCE to setOf(SaleStatus.AWAITING_TENDER, SaleStatus.FINALIZING),
    SaleStatus.REJECTED_BY_OWNER to emptySet(),
    SaleStatus.ACCEPTED_BY_OWNER to emptySet(),
  )

  fun canTransition(from: SaleStatus, to: SaleStatus): Boolean =
    from == to || (allowed[from]?.contains(to) == true)
}

/**
 * Explicit payment record status persisted inside the payments table.
 */
enum class PaymentStatus {
  COMPLETED_LOCAL,
  PENDING_VERIFICATION,
  FAILED,
}

/**
 * Explicit validation error codes for integer minor-unit cash tender parsing and checking.
 */
enum class CashTenderError {
  EMPTY,
  MALFORMED,
  NEGATIVE,
  INVALID_PRECISION,
  OVERFLOW,
  INSUFFICIENT,
}

sealed class CashTenderValidationResult {
  data class Valid(
    val amountDueMinor: Long,
    val amountReceivedMinor: Long,
    val changeDueMinor: Long,
  ) : CashTenderValidationResult() {
    val isExact: Boolean get() = changeDueMinor == 0L
  }

  data class Invalid(
    val error: CashTenderError,
    val message: String,
    val parsedAmountMinor: Long? = null,
    val shortfallMinor: Long? = null,
  ) : CashTenderValidationResult()
}

/**
 * Strict integer minor-unit cash tender parser and validator.
 * Never uses Float or Double arithmetic.
 */
object CashTenderValidator {
  private val BIG_LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE)

  fun parseToMinorUnits(
    rawInput: String,
    currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  ): Result<Long> {
    val cleaned = rawInput.trim().replace(",", "")
    if (cleaned.isEmpty()) {
      return Result.failure(TenderParseException(CashTenderError.EMPTY, "Enter cash amount received."))
    }
    if (cleaned.startsWith("-")) {
      return Result.failure(TenderParseException(CashTenderError.NEGATIVE, "Cash amount cannot be negative."))
    }
    val normalized = if (cleaned.startsWith("+")) cleaned.substring(1) else cleaned
    if (normalized.isEmpty()) {
      return Result.failure(TenderParseException(CashTenderError.MALFORMED, "Enter a valid cash amount."))
    }

    val parts = normalized.split('.')
    if (parts.size > 2) {
      return Result.failure(TenderParseException(CashTenderError.MALFORMED, "Enter a valid cash amount."))
    }
    val wholePart = parts[0]
    val fracPart = if (parts.size == 2) parts[1] else ""

    if (wholePart.isEmpty() && fracPart.isEmpty()) {
      return Result.failure(TenderParseException(CashTenderError.MALFORMED, "Enter a valid cash amount."))
    }
    if (wholePart.isNotEmpty() && !wholePart.all { it.isDigit() }) {
      return Result.failure(TenderParseException(CashTenderError.MALFORMED, "Cash amount must contain digits only."))
    }
    if (fracPart.isNotEmpty() && !fracPart.all { it.isDigit() }) {
      return Result.failure(TenderParseException(CashTenderError.MALFORMED, "Cash amount must contain digits only."))
    }
    if (parts.size == 2 && fracPart.isEmpty()) {
      // Allow trailing dot during typing only as invalid for final submission? Treat as malformed unless digits present.
      return Result.failure(TenderParseException(CashTenderError.MALFORMED, "Enter digits after the decimal point."))
    }
    if (fracPart.length > currencyConfig.fractionDigits) {
      val msg = if (currencyConfig.fractionDigits == 0) {
        "${currencyConfig.code} does not support fractional amounts."
      } else {
        "Enter at most ${currencyConfig.fractionDigits} decimal places for ${currencyConfig.code}."
      }
      return Result.failure(TenderParseException(CashTenderError.INVALID_PRECISION, msg))
    }

    return try {
      val wholeDigits = wholePart.ifEmpty { "0" }
      val paddedFrac = fracPart.padEnd(currencyConfig.fractionDigits, '0')
      val combinedDigits = (wholeDigits + paddedFrac).trimStart('0').ifEmpty { "0" }
      val bigVal = BigInteger(combinedDigits)
      if (bigVal.compareTo(BIG_LONG_MAX) > 0) {
        Result.failure(TenderParseException(CashTenderError.OVERFLOW, "Entered cash amount is too large."))
      } else {
        Result.success(bigVal.toLong())
      }
    } catch (_: Exception) {
      Result.failure(TenderParseException(CashTenderError.MALFORMED, "Enter a valid cash amount."))
    }
  }

  fun validate(
    rawInput: String,
    amountDueMinor: Long,
    currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  ): CashTenderValidationResult {
    if (amountDueMinor < 0L) {
      return CashTenderValidationResult.Invalid(
        error = CashTenderError.NEGATIVE,
        message = "Amount due cannot be negative.",
      )
    }
    val parsed = parseToMinorUnits(rawInput, currencyConfig)
    val receivedMinor = parsed.getOrElse { ex ->
      val typed = ex as? TenderParseException
      return CashTenderValidationResult.Invalid(
        error = typed?.error ?: CashTenderError.MALFORMED,
        message = ex.message ?: "Enter a valid cash amount.",
      )
    }
    return validateMinor(receivedMinor, amountDueMinor)
  }

  fun validateMinor(
    receivedMinor: Long,
    amountDueMinor: Long,
  ): CashTenderValidationResult {
    if (amountDueMinor < 0L || receivedMinor < 0L) {
      return CashTenderValidationResult.Invalid(
        error = CashTenderError.NEGATIVE,
        message = "Amounts cannot be negative.",
        parsedAmountMinor = receivedMinor,
      )
    }
    if (receivedMinor < amountDueMinor) {
      val shortfall = try {
        FinancialEngine.safeSubtract(amountDueMinor, receivedMinor)
      } catch (_: ArithmeticException) {
        return CashTenderValidationResult.Invalid(
          error = CashTenderError.OVERFLOW,
          message = "Amount shortfall overflow.",
        )
      }
      return CashTenderValidationResult.Invalid(
        error = CashTenderError.INSUFFICIENT,
        message = "Cash received is less than the amount due.",
        parsedAmountMinor = receivedMinor,
        shortfallMinor = shortfall,
      )
    }
    val changeMinor = try {
      FinancialEngine.safeSubtract(receivedMinor, amountDueMinor)
    } catch (_: ArithmeticException) {
      return CashTenderValidationResult.Invalid(
        error = CashTenderError.OVERFLOW,
        message = "Change calculation overflow.",
      )
    }
    return CashTenderValidationResult.Valid(
      amountDueMinor = amountDueMinor,
      amountReceivedMinor = receivedMinor,
      changeDueMinor = changeMinor,
    )
  }

  /**
   * Formats minor units as an editable plain decimal string without grouping commas
   * (e.g., 10500L -> "105", 10550L -> "105.50").
   */
  fun formatEditableMinor(
    amountMinor: Long,
    currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  ): String {
    val safeMinor = amountMinor.coerceAtLeast(0L)
    if (currencyConfig.fractionDigits == 0) return safeMinor.toString()
    val divisor = currencyConfig.minorUnitsPerMajor
    val major = safeMinor / divisor
    val frac = safeMinor % divisor
    return if (frac == 0L) {
      major.toString()
    } else {
      "$major.${frac.toString().padStart(currencyConfig.fractionDigits, '0')}"
    }
  }

  /**
   * Builds practical, deduplicated quick cash button values starting with Exact amount.
   * Uses strictly integer minor-unit arithmetic.
   */
  fun quickCashAmounts(
    amountDueMinor: Long,
    currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
  ): List<Long> {
    if (amountDueMinor < 0L) return emptyList()
    val unit = currencyConfig.minorUnitsPerMajor
    val candidates = linkedSetOf<Long>()
    candidates.add(amountDueMinor)

    val stepList = listOf(10L, 50L, 100L, 200L, 500L, 1_000L)
    for (stepMajor in stepList) {
      val stepMinor = try {
        FinancialEngine.safeMultiply(stepMajor, unit)
      } catch (_: ArithmeticException) {
        continue
      }
      if (stepMinor <= 0L) continue
      val roundedUp = try {
        val rem = amountDueMinor % stepMinor
        if (rem == 0L) amountDueMinor else FinancialEngine.safeAdd(amountDueMinor, stepMinor - rem)
      } catch (_: ArithmeticException) {
        continue
      }
      if (roundedUp > amountDueMinor) {
        candidates.add(roundedUp)
      }
      if (candidates.size >= 4) break
    }
    return candidates.toList()
  }

  private class TenderParseException(
    val error: CashTenderError,
    message: String,
  ) : RuntimeException(message)
}

/**
 * Generates collision-resistant provisional local transaction references.
 * Explicitly prefixed with `KJ-LOC-` to distinguish offline local records from
 * future Owner-assigned authoritative fiscal/receipt sequence numbers.
 */
object LocalTransactionReference {
  private val secureRandom = SecureRandom()
  private const val HEX_CHARS = "0123456789ABCDEF"

  fun generate(epochMs: Long = System.currentTimeMillis()): String {
    val formatter = SimpleDateFormat("yyMMdd", Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
    }
    val datePart = formatter.format(Date(epochMs))
    val randomBytes = ByteArray(4)
    secureRandom.nextBytes(randomBytes)
    val suffix = buildString(8) {
      for (b in randomBytes) {
        val v = b.toInt() and 0xFF
        append(HEX_CHARS[v ushr 4])
        append(HEX_CHARS[v and 0x0F])
      }
    }
    return "KJ-LOC-$datePart-$suffix"
  }

  fun newIdempotencyKey(): String = UUID.randomUUID().toString()
}

/**
 * Immutable line-item snapshot persisted inside `sale_items`.
 */
data class FinalizedSaleItem(
  val saleItemId: String,
  val saleId: String,
  val businessId: String,
  val productId: String,
  val productNameSnapshot: String,
  val productCodeSnapshot: String? = null,
  val categoryNameSnapshot: String,
  val configurationSummary: String,
  val encodedSelectedOptions: String,
  val quantity: Int,
  val unitPriceSnapshotMinor: Long,
  val lineSubtotalMinor: Long,
  val discountAllocationMinor: Long = 0L,
  val taxAllocationMinor: Long = 0L,
  val finalLineTotalMinor: Long,
  val isTaxable: Boolean,
  val isWeightBased: Boolean = false,
  val weightGrams: Long? = null,
  val weightLabel: String? = null,
  val costPriceSnapshotMinor: Long? = null,
) {
  fun formattedUnitPrice(currencyConfig: CurrencyConfig): String =
    MoneyFormatter.formatMinorUnits(unitPriceSnapshotMinor, currencyConfig = currencyConfig)

  fun formattedLineTotal(currencyConfig: CurrencyConfig): String =
    MoneyFormatter.formatMinorUnits(finalLineTotalMinor, currencyConfig = currencyConfig)
}

/**
 * Immutable payment record persisted inside `payments`.
 * Strictly forbids storing card numbers, CVV, PINs, or authentication credentials.
 */
data class FinalizedPayment(
  val paymentId: String,
  val saleId: String,
  val businessId: String,
  val method: PaymentMethod,
  val amountDueMinor: Long,
  val amountReceivedMinor: Long,
  val changeDueMinor: Long,
  val currencyCode: String,
  val paymentStatus: PaymentStatus,
  val localPaymentReference: String,
  val providerReference: String? = null,
  val createdAtEpochMs: Long,
)

/**
 * Immutable finalized sale header + child items + payment snapshot.
 * Receipts render exclusively from this persisted record.
 */
data class FinalizedSale(
  val saleId: String,
  val idempotencyKey: String,
  val localReference: String,
  val businessId: String,
  val cashierId: String,
  val cashierDisplayName: String,
  val sessionSource: SessionSource,
  val createdAtEpochMs: Long,
  val currencyConfig: CurrencyConfig,
  val subtotalMinor: Long,
  val discountAmountMinor: Long,
  val discountLabel: String?,
  val taxableBaseMinor: Long,
  val taxAmountMinor: Long,
  val taxMode: TaxMode?,
  val taxRateBasisPoints: Int?,
  val taxLabel: String?,
  val grandTotalMinor: Long,
  val roundingMode: FinancialRoundingMode,
  val saleStatus: SaleStatus,
  val syncStatus: SyncOutboxStatus,
  val isProvisionalReference: Boolean = true,
  val receiptCreatedAtEpochMs: Long,
  val items: List<FinalizedSaleItem>,
  val payment: FinalizedPayment,
  val shiftId: String? = null,
  val customerId: String? = null,
) {
  val formattedGrandTotal: String
    get() = MoneyFormatter.formatMinorUnits(grandTotalMinor, currencyConfig = currencyConfig)

  val formattedSubtotal: String
    get() = MoneyFormatter.formatMinorUnits(subtotalMinor, currencyConfig = currencyConfig)

  val formattedDiscount: String
    get() = MoneyFormatter.formatMinorUnits(discountAmountMinor, currencyConfig = currencyConfig)

  val formattedTax: String
    get() = MoneyFormatter.formatMinorUnits(taxAmountMinor, currencyConfig = currencyConfig)

  val formattedAmountReceived: String
    get() = MoneyFormatter.formatMinorUnits(payment.amountReceivedMinor, currencyConfig = currencyConfig)

  val formattedChangeDue: String
    get() = MoneyFormatter.formatMinorUnits(payment.changeDueMinor, currencyConfig = currencyConfig)

  val totalItemCount: Int
    get() = items.fold(0L) { acc, item -> acc + item.quantity }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/**
 * Input contract for atomic, idempotent cash sale finalization.
 */
data class SaleFinalizationRequest(
  val idempotencyKey: String,
  val activeSession: CashierSession?,
  val activeBusinessId: String,
  val cartItems: List<CartLineItem>,
  val currencyConfig: CurrencyConfig,
  val taxConfiguration: TaxConfiguration,
  val discountSpec: DiscountSpec = DiscountSpec.None,
  val paymentMethod: PaymentMethod,
  val cashReceivedMinor: Long,
  val expectedBreakdown: OrderFinancialBreakdown? = null,
  val roundingMode: FinancialRoundingMode = FinancialRoundingMode.HALF_UP,
  val clearCartOnSuccess: Boolean = true,
  val shiftId: String? = null,
  val customerId: String? = null,
  val deductTrackedInventory: Boolean = true,
  val sourceType: String = "POS_SALE",
  val deviceId: String = "CASHIER-POS",
)

enum class SaleFinalizationFailureReason {
  INVALID_SESSION,
  EXPIRED_SESSION,
  BUSINESS_MISMATCH,
  EMPTY_CART,
  INVALID_CART_ITEM,
  FINANCIAL_CONFIG_INCOMPLETE,
  FINANCIAL_CALCULATION_ERROR,
  PAYMENT_METHOD_UNAVAILABLE,
  INVALID_TENDER,
  INSUFFICIENT_TENDER,
  IDEMPOTENCY_CONFLICT,
  PERSISTENCE_FAILED,
}

sealed class SaleFinalizationResult {
  data class Success(
    val sale: FinalizedSale,
    val receipt: ReceiptDocument,
    val wasDuplicate: Boolean = false,
  ) : SaleFinalizationResult()

  data class Failure(
    val reason: SaleFinalizationFailureReason,
    val message: String,
  ) : SaleFinalizationResult()
}
