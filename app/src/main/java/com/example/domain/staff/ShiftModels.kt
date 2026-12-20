package com.example.domain.staff

import com.example.domain.auth.SessionSource
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.CurrencyConfig
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Explicit offline-first shift lifecycle state.
 * Opening cash floats, drawer counts, and reconciliation policies are intentionally omitted
 * until genuine Owner financial rules are supplied (`KJ-BLK-001`).
 */
enum class ShiftStatus(val displayLabel: String) {
  OPEN("Shift Open"),
  CLOSED("Shift Closed"),
}

/**
 * Immutable-identity cashier shift record stored locally in Room v4 (`cashier_shifts`).
 * [cashierDisplayNameSnapshot] preserves the cashier name captured when the shift started.
 */
data class CashierShift(
  val shiftId: String,
  val localReference: String,
  val businessId: String,
  val cashierId: String,
  val cashierDisplayNameSnapshot: String,
  val sessionSource: SessionSource,
  val status: ShiftStatus,
  val startedAtEpochMs: Long,
  val endedAtEpochMs: Long? = null,
  val updatedAtEpochMs: Long = startedAtEpochMs,
) {
  val isOpen: Boolean get() = status == ShiftStatus.OPEN
  val isDebugPreviewShift: Boolean get() = sessionSource == SessionSource.DEBUG_PREVIEW
}

/**
 * Authoritative SQLite transaction summary scoped to a shift's business, cashier, and time window.
 * Uses integer minor units (`Long`) exclusively — never `Float` or `Double`.
 */
data class ShiftSummary(
  val shift: CashierShift,
  val transactionCount: Int = 0,
  val cashSalesMinor: Long = 0L,
  val totalSalesMinor: Long = 0L,
  val pendingSyncCount: Int = 0,
  val syncedCount: Int = 0,
  val currencyConfig: CurrencyConfig = CurrencyConfig.ETB,
) {
  val formattedCashSales: String
    get() = MoneyFormatter.formatMinorUnits(cashSalesMinor, currencyConfig = currencyConfig)

  val formattedTotalSales: String
    get() = MoneyFormatter.formatMinorUnits(totalSalesMinor, currencyConfig = currencyConfig)
}

/**
 * Explicit failure reasons for shift lifecycle operations.
 */
enum class ShiftActionError {
  INVALID_SESSION,
  EXPIRED_SESSION,
  MISSING_BUSINESS_ID,
  SHIFT_ALREADY_OPEN,
  NO_ACTIVE_SHIFT,
  SHIFT_ALREADY_CLOSED,
  BUSINESS_MISMATCH,
  PERSISTENCE_FAILED,
}

sealed class ShiftActionResult {
  data class Success(val shift: CashierShift) : ShiftActionResult()
  data class Failure(val error: ShiftActionError, val message: String) : ShiftActionResult()
}

/**
 * Generates collision-resistant provisional local shift references (`KJ-SHF-yyMMdd-XXXXXXXX`).
 * Uses UTC date formatting + `SecureRandom` hex for API 24+ compatibility.
 */
object LocalShiftReference {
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
    return "KJ-SHF-$datePart-$suffix"
  }
}

/**
 * Formats epoch timestamps in the device's local timezone safely on API 24+
 * (recreates formatter per call to respect runtime timezone/locale changes safely).
 */
object ShiftTimeFormatter {
  fun formatLocalDateTime(epochMs: Long, locale: Locale = Locale.getDefault()): String {
    val fmt = SimpleDateFormat("MMM d, yyyy • HH:mm", locale)
    fmt.timeZone = TimeZone.getDefault()
    return fmt.format(Date(epochMs))
  }
}
