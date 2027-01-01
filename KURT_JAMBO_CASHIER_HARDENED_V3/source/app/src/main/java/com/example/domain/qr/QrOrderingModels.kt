package com.example.domain.qr

import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource

/**
 * Authoritative constants matching `KJ_SMART_BUSINESS_3Y_CASHIER_WAITER_CONTRACT.md` (v1).
 */
object QrOrderingContract {
  const val QR_CONTRACT_VERSION = 1
  const val QR_ORDERING_DEFAULT_PORT = 8091
  const val OWNER_SYNC_LAN_PORT = 8089
  const val NSD_SERVICE_TYPE = "_kjmenu._tcp."
  const val BEACON_SERVICE_ID = "KJ_SMART_BUSINESS_QR_ORDERING"
  const val STAFF_TOKEN_HEADER = "X-KJ-Staff-Token"
  const val STAFF_SESSION_HEADER = "X-KJ-Staff-Session"
  const val CUSTOMER_SESSION_TTL_MS = 90L * 24L * 60L * 60L * 1000L // 90 days
  const val STAFF_SESSION_TTL_MS = 16L * 60L * 60L * 1000L // 16 hours
  const val MIN_IDEMPOTENCY_KEY_LEN = 8
  const val MAX_IDEMPOTENCY_KEY_LEN = 100
  const val DEFAULT_TABLE_QR_VERSION = 1
}

/**
 * Distinct staff roles supported inside the single Cashier APK.
 * Waiters are strictly prevented from approving payments, completing POS sales,
 * modifying ledgers, or marking orders as PAID.
 */
enum class StaffRole(val wireName: String, val displayLabel: String) {
  CASHIER("CASHIER", "Cashier"),
  WAITER("WAITER", "Waiter"),
  UNKNOWN("UNKNOWN", "Unknown");

  companion object {
    fun fromRoleLabel(raw: String?): StaffRole {
      val normalized = raw?.trim()?.uppercase().orEmpty()
      return when {
        normalized == "CASHIER" || normalized == "OWNER" || normalized == "MANAGER" || normalized == "ADMIN" -> CASHIER
        normalized == "WAITER" || normalized == "SERVER" -> WAITER
        normalized.contains("DEBUG") -> CASHIER
        else -> UNKNOWN
      }
    }

    fun fromWireExact(raw: String?): StaffRole? {
      val normalized = raw?.trim()?.uppercase().orEmpty()
      return when (normalized) {
        "CASHIER" -> CASHIER
        "WAITER" -> WAITER
        else -> null
      }
    }
  }
}

/**
 * Fine-grained operations enforced across local UI, settlement services, and HTTP endpoints.
 */
enum class QrOrderingOperation(val label: String) {
  VIEW_ALL_ORDERS("View All Customer Orders"),
  VIEW_ASSIGNED_ORDERS("View Assigned Orders"),
  ACCEPT_ORDER("Accept Order"),
  UPDATE_PREP_STATUS("Update Preparation Status"),
  MARK_SERVED("Mark Order Served"),
  CANCEL_ORDER("Cancel Unsettled Order"),
  REPORT_PAYMENT_TO_CASHIER("Report Collected Payment to Cashier"),
  APPROVE_AND_PROCESS_PAYMENT("Approve & Process Payment"),
  COMPLETE_POS_SALE("Complete POS Sale"),
  ISSUE_RECEIPT("Issue Receipt"),
  MANAGE_TABLES_AND_QR("Manage Tables & QR Codes"),
  MANAGE_STAFF_ACCOUNTS("Manage Staff Accounts"),
  MANAGE_QR_SERVER("Manage Local QR Server"),
  ACCESS_FINANCIAL_REPORTS("Access Financial Reports"),
  MODIFY_FINANCIAL_LEDGER("Modify Financial Ledger"),
}

sealed class QrAccessResult {
  data object Allowed : QrAccessResult()
  data class Denied(val operation: QrOrderingOperation, val reason: String) : QrAccessResult()
}

/**
 * Fail-closed RBAC policy separating Cashier and Waiter capabilities.
 * Waiters can NEVER approve payments, complete POS sales, issue receipts,
 * manage staff/tables/server, access financial reports, or modify ledgers.
 */
object QrRoleAccessPolicy {
  private val CASHIER_ALLOWED: Set<QrOrderingOperation> = setOf(
    QrOrderingOperation.VIEW_ALL_ORDERS,
    QrOrderingOperation.VIEW_ASSIGNED_ORDERS,
    QrOrderingOperation.ACCEPT_ORDER,
    QrOrderingOperation.UPDATE_PREP_STATUS,
    QrOrderingOperation.MARK_SERVED,
    QrOrderingOperation.CANCEL_ORDER,
    QrOrderingOperation.REPORT_PAYMENT_TO_CASHIER,
    QrOrderingOperation.APPROVE_AND_PROCESS_PAYMENT,
    QrOrderingOperation.COMPLETE_POS_SALE,
    QrOrderingOperation.ISSUE_RECEIPT,
    QrOrderingOperation.MANAGE_TABLES_AND_QR,
    QrOrderingOperation.MANAGE_STAFF_ACCOUNTS,
    QrOrderingOperation.MANAGE_QR_SERVER,
    QrOrderingOperation.ACCESS_FINANCIAL_REPORTS,
  )

  private val WAITER_ALLOWED: Set<QrOrderingOperation> = setOf(
    QrOrderingOperation.VIEW_ASSIGNED_ORDERS,
    QrOrderingOperation.ACCEPT_ORDER,
    QrOrderingOperation.UPDATE_PREP_STATUS,
    QrOrderingOperation.MARK_SERVED,
    QrOrderingOperation.REPORT_PAYMENT_TO_CASHIER,
  )

  fun checkRole(role: StaffRole, operation: QrOrderingOperation): QrAccessResult = when (role) {
    StaffRole.CASHIER -> {
      if (operation in CASHIER_ALLOWED) QrAccessResult.Allowed
      else QrAccessResult.Denied(operation, "Operation ${operation.label} is not permitted locally.")
    }
    StaffRole.WAITER -> {
      if (operation in WAITER_ALLOWED) QrAccessResult.Allowed
      else QrAccessResult.Denied(operation, "Waiter accounts cannot perform: ${operation.label}.")
    }
    StaffRole.UNKNOWN -> QrAccessResult.Denied(operation, "Unrecognized staff role.")
  }

  fun checkSession(
    session: CashierSession?,
    operation: QrOrderingOperation,
    expectedBusinessId: String? = null,
    nowEpochMs: Long = System.currentTimeMillis(),
  ): QrAccessResult {
    if (session == null || session.sessionId.isBlank() || session.cashierId.isBlank()) {
      return QrAccessResult.Denied(operation, "Active staff session is required.")
    }
    if (session.expiresAtEpochMs != null && nowEpochMs >= session.expiresAtEpochMs) {
      return QrAccessResult.Denied(operation, "Staff session has expired.")
    }
    if (session.source != SessionSource.DEBUG_PREVIEW) {
      val sessionBiz = session.businessId?.trim().orEmpty()
      if (sessionBiz.isBlank()) {
        return QrAccessResult.Denied(operation, "Staff session has no verified business identity.")
      }
      val targetBiz = expectedBusinessId?.trim().orEmpty()
      if (targetBiz.isNotBlank() && sessionBiz != targetBiz) {
        return QrAccessResult.Denied(operation, "Cross-business access denied.")
      }
    }
    val role = StaffRole.fromRoleLabel(session.role)
    return checkRole(role, operation)
  }

  fun canSettlePayments(session: CashierSession?): Boolean =
    checkSession(session, QrOrderingOperation.APPROVE_AND_PROCESS_PAYMENT) is QrAccessResult.Allowed

  fun isWaiterSession(session: CashierSession?): Boolean =
    session != null && StaffRole.fromRoleLabel(session.role) == StaffRole.WAITER
}

/**
 * Exact customer order lifecycle statuses from contract Section 5.
 */
enum class QrOrderStatus {
  PENDING,
  RECEIVED_BY_CASHIER,
  PREPARING,
  SERVED,
  COMPLETED,
  CANCELLED;

  val isTerminal: Boolean get() = this == COMPLETED || this == CANCELLED

  val displayLabel: String
    get() = when (this) {
      PENDING -> "Pending"
      RECEIVED_BY_CASHIER -> "Received"
      PREPARING -> "Preparing"
      SERVED -> "Served"
      COMPLETED -> "Completed"
      CANCELLED -> "Cancelled"
    }

  companion object {
    fun fromWireOrNull(raw: String?): QrOrderStatus? {
      val normalized = raw?.trim()?.uppercase().orEmpty()
      return entries.firstOrNull { it.name == normalized }
    }
  }
}

enum class QrPaymentStatus {
  UNPAID,
  PAID;

  companion object {
    fun fromWireOrNull(raw: String?): QrPaymentStatus? {
      val normalized = raw?.trim()?.uppercase().orEmpty()
      return entries.firstOrNull { it.name == normalized }
    }
  }
}

/**
 * Enforces the contract Section 5 state machine exactly:
 *   PENDING -> RECEIVED_BY_CASHIER -> PREPARING -> SERVED -> COMPLETED
 *   PENDING -> PREPARING -> SERVED -> COMPLETED
 *   PENDING | RECEIVED_BY_CASHIER | PREPARING | SERVED -> CANCELLED
 * COMPLETED and CANCELLED are terminal.
 */
object QrOrderStateMachine {
  private val ALLOWED_TRANSITIONS: Map<QrOrderStatus, Set<QrOrderStatus>> = mapOf(
    QrOrderStatus.PENDING to setOf(
      QrOrderStatus.RECEIVED_BY_CASHIER,
      QrOrderStatus.PREPARING,
      QrOrderStatus.CANCELLED,
    ),
    QrOrderStatus.RECEIVED_BY_CASHIER to setOf(
      QrOrderStatus.PREPARING,
      QrOrderStatus.CANCELLED,
    ),
    QrOrderStatus.PREPARING to setOf(
      QrOrderStatus.SERVED,
      QrOrderStatus.CANCELLED,
    ),
    QrOrderStatus.SERVED to setOf(
      QrOrderStatus.COMPLETED,
      QrOrderStatus.CANCELLED,
    ),
    QrOrderStatus.COMPLETED to emptySet(),
    QrOrderStatus.CANCELLED to emptySet(),
  )

  fun canTransition(from: QrOrderStatus, to: QrOrderStatus): Boolean =
    ALLOWED_TRANSITIONS[from]?.contains(to) == true

  fun allowedNextStatuses(from: QrOrderStatus): Set<QrOrderStatus> =
    ALLOWED_TRANSITIONS[from].orEmpty()

  fun canRolePerformTransition(role: StaffRole, from: QrOrderStatus, to: QrOrderStatus): Boolean {
    if (!canTransition(from, to)) return false
    return when (role) {
      StaffRole.CASHIER -> true
      StaffRole.WAITER -> when (to) {
        QrOrderStatus.RECEIVED_BY_CASHIER,
        QrOrderStatus.PREPARING,
        QrOrderStatus.SERVED,
        -> true
        QrOrderStatus.COMPLETED,
        QrOrderStatus.CANCELLED,
        QrOrderStatus.PENDING,
        -> false
      }
      StaffRole.UNKNOWN -> false
    }
  }
}

/**
 * Contract Section 6 error codes.
 */
object QrApiErrorCodes {
  const val INVALID_REQUEST = "INVALID_REQUEST"
  const val UNAUTHORIZED = "UNAUTHORIZED"
  const val FORBIDDEN = "FORBIDDEN"
  const val INVALID_TABLE_QR = "INVALID_TABLE_QR"
  const val INVALID_SESSION = "INVALID_SESSION"
  const val BUSINESS_MISMATCH = "BUSINESS_MISMATCH"
  const val ORDER_NOT_FOUND = "ORDER_NOT_FOUND"
  const val PRODUCT_NOT_FOUND = "PRODUCT_NOT_FOUND"
  const val ITEM_UNAVAILABLE = "ITEM_UNAVAILABLE"
  const val OUT_OF_STOCK = "OUT_OF_STOCK"
  const val INVALID_TRANSITION = "INVALID_TRANSITION"
  const val ALREADY_PAID = "ALREADY_PAID"
  const val RATE_LIMITED = "RATE_LIMITED"
  const val INTERNAL_ERROR = "INTERNAL_ERROR"
}

data class DiningTable(
  val tableId: String,
  val businessId: String,
  val displayName: String,
  val zoneLabel: String = "",
  val qrTokenSecret: String,
  val qrVersion: Int = QrOrderingContract.DEFAULT_TABLE_QR_VERSION,
  val isActive: Boolean = true,
  val assignedWaiterId: String? = null,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
) {
  override fun toString(): String =
    "DiningTable(tableId=$tableId, name=$displayName, qrVersion=$qrVersion, active=$isActive)"
}

data class CustomerOrderItem(
  val itemId: String,
  val orderId: String,
  val businessId: String,
  val productId: String,
  val productNameSnapshot: String,
  val categoryIdSnapshot: String,
  val unitLabelSnapshot: String,
  val isWeightBased: Boolean,
  val quantity: Int,
  val weightKg: Double,
  val unitPriceSnapshotMinor: Long,
  val lineTotalMinor: Long,
  val cookingStyle: String = "",
  val specialNotes: String = "",
  val isTaxable: Boolean = true,
  val weightGrams: Long? = null,
)

data class CustomerOrder(
  val orderId: String,
  val businessId: String,
  val tableId: String,
  val tableNameSnapshot: String,
  val qrVersion: Int,
  val sessionId: String,
  val customerId: String,
  val customerName: String,
  val customerPhone: String,
  val idempotencyKey: String,
  val status: QrOrderStatus,
  val paymentStatus: QrPaymentStatus,
  val currencyCode: String,
  val subtotalMinor: Long,
  val totalMinor: Long,
  val notes: String,
  val assignedWaiterId: String?,
  val paymentReportedByWaiter: Boolean,
  val reportedPaymentMethod: String?,
  val reportedAmountMinor: Long?,
  val reportedPaymentNote: String?,
  val reportedByStaffId: String?,
  val reportedByStaffName: String?,
  val reportedAtEpochMs: Long?,
  val linkedSaleId: String?,
  val linkedLocalReference: String?,
  val inventoryDeducted: Boolean,
  val lastUpdatedByStaffName: String?,
  val lastUpdatedByDeviceId: String?,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
  val items: List<CustomerOrderItem> = emptyList(),
  val taxAmountMinor: Long = 0L,
  val taxMode: String? = null,
  val taxRateBasisPoints: Int = 0,
  val taxLabel: String? = null,
)

data class QrOrderAuditEvent(
  val eventId: String,
  val orderId: String,
  val businessId: String,
  val fromStatus: String,
  val toStatus: String,
  val actorRole: String,
  val actorStaffId: String,
  val actorName: String,
  val deviceId: String,
  val note: String,
  val createdAtEpochMs: Long,
)

data class LocalStaffAccount(
  val staffId: String,
  val businessId: String,
  val displayName: String,
  val role: StaffRole,
  val assignedTableIds: Set<String> = emptySet(),
  val isActive: Boolean = true,
  val createdAtEpochMs: Long,
  val updatedAtEpochMs: Long,
) {
  override fun toString(): String =
    "LocalStaffAccount(staffId=${staffId.take(4)}***, role=${role.wireName}, active=$isActive)"
}

data class PublicMenuItemDto(
  val productId: String,
  val nameEnglish: String,
  val nameAmharic: String,
  val categoryId: String,
  val categoryName: String,
  val sellingPriceEtb: Double,
  val unitPriceMinor: Long,
  val currencyCode: String,
  val unitLabelEnglish: String,
  val unitLabelAmharic: String,
  val isWeightBased: Boolean,
  val inStock: Boolean,
  val stockQuantity: Int?,
  val status: String,
  val descriptionEnglish: String,
  val descriptionAmharic: String,
  val ingredients: String = "",
  val allergens: String = "",
  val caloriesKcal: Int? = null,
  val proteinGrams: Double? = null,
  val carbsGrams: Double? = null,
  val fatGrams: Double? = null,
  val nutritionNotes: String = "",
  val prepTimeMinutes: Int? = null,
  val servingSizeLabel: String = "",
  val isFeatured: Boolean = false,
  val displayOrder: Int = 0,
  val imageUrl: String? = null,
  val emojiIcon: String = "",
  val badge: String? = null,
  val rating: Double? = null,
  val categoryNameAmharic: String = "",
  val isPopular: Boolean = false,
  val isAvailableOnDigitalMenu: Boolean = true,
  val prepNotes: String = "",
  val currencyOverride: String = "",
)

data class BeaconInfo(
  val contractVersion: Int = QrOrderingContract.QR_CONTRACT_VERSION,
  val service: String = QrOrderingContract.BEACON_SERVICE_ID,
  val businessId: String,
  val businessNameEnglish: String,
  val businessNameAmharic: String,
  val port: Int,
  val serverTimeEpochMs: Long,
  val nsdServiceType: String = QrOrderingContract.NSD_SERVICE_TYPE,
  val hostRole: String = "CASHIER_LOCAL_HOST",
)

data class ParsedTableQr(
  val version: Int,
  val businessId: String,
  val tableId: String,
  val qrVersion: Int,
  val sig: String,
  val host: String? = null,
  val port: Int? = null,
)

data class OrderSubmissionItemInput(
  val productId: String,
  val quantity: Int,
  val weightKg: Double = 0.0,
  val cookingStyle: String = "",
  val specialNotes: String = "",
)

data class QrOrderSubmitRequest(
  val businessId: String,
  val tableId: String,
  val qrVersion: Int,
  val sig: String,
  val sessionToken: String,
  val idempotencyKey: String,
  val customerName: String = "",
  val customerPhone: String = "",
  val notes: String = "",
  val items: List<OrderSubmissionItemInput>,
)

data class QrSessionHandshakeRequest(
  val businessId: String,
  val tableId: String,
  val qrVersion: Int,
  val sig: String,
  val existingSessionToken: String? = null,
  val customerName: String = "",
  val customerPhone: String = "",
)

data class QrSessionHandshakeResponse(
  val sessionId: String,
  val sessionToken: String,
  val isReturningCustomer: Boolean,
  val customerId: String,
  val customerName: String,
  val customerPhone: String,
  val previousOrderCount: Int,
  val expiresAtMs: Long,
)
