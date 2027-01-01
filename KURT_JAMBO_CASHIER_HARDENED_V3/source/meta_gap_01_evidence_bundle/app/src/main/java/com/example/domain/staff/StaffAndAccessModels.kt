package com.example.domain.staff

import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource

/**
 * Lightweight local staff identity record derived strictly from genuine authenticated
 * sessions supplied by the Owner contract.
 *
 * Never stores PINs, passwords, tokens, or fabricated Owner-managed staff accounts.
 */
data class StaffProfile(
  val staffId: String,
  val businessId: String,
  val displayName: String,
  val roleLabel: String,
  val isActive: Boolean,
  val lastSeenAtEpochMs: Long,
  val updatedAtEpochMs: Long,
) {
  override fun toString(): String =
    "StaffProfile(staffId=${staffId.take(4)}***, businessId=${businessId.take(4)}***, active=$isActive)"
}

/**
 * Sensitive cashier/POS operations gated by an authoritative Owner authorization policy.
 * Local app code MUST NOT invent Owner role names or treat local checks as Owner-authorized.
 */
enum class ProtectedOperation(
  val displayLabel: String,
  val missingContractReason: String,
) {
  APPLY_DISCOUNT(
    displayLabel = "Apply Discounts",
    missingContractReason = "Requires Owner discount authorization rules.",
  ),
  CHANGE_ITEM_PRICE(
    displayLabel = "Change Item Prices",
    missingContractReason = "Requires Owner price-override authorization policy.",
  ),
  CANCEL_ORDER(
    displayLabel = "Cancel Orders",
    missingContractReason = "Requires Owner order-cancellation policy.",
  ),
  VOID_FINALIZED_SALE(
    displayLabel = "Void Finalized Sales",
    missingContractReason = "Requires Owner void authorization and audit policy.",
  ),
  PROCESS_REFUND(
    displayLabel = "Process Refunds",
    missingContractReason = "Requires Owner refund authorization rules.",
  ),
  OPEN_CASH_DRAWER(
    displayLabel = "Cash Drawer Controls",
    missingContractReason = "Requires verified hardware spec and Owner drawer policy.",
  ),
  CHANGE_BUSINESS_SETTINGS(
    displayLabel = "Business Settings",
    missingContractReason = "Requires Owner administrator permission contract.",
  ),
  MANAGE_STAFF(
    displayLabel = "Manage Staff",
    missingContractReason = "Requires Owner staff directory and role contract.",
  ),
  ACCESS_SENSITIVE_REPORTS(
    displayLabel = "Sensitive Financial Reports",
    missingContractReason = "Requires Owner reporting authorization policy.",
  ),
}

/**
 * Explicit outcome of a privileged-operation authorization check.
 * Any missing contract, invalid session, expired session, or thrown error MUST resolve to [Denied].
 */
sealed class PermissionCheckResult {
  data object Allowed : PermissionCheckResult()

  data class Denied(
    val operation: ProtectedOperation,
    val reason: String,
    val isOwnerContractMissing: Boolean = false,
  ) : PermissionCheckResult()
}

/**
 * Authorization boundary for privileged operations.
 */
interface CashierPermissionPolicy {
  val isOwnerPolicyConfigured: Boolean

  fun checkPermission(
    session: CashierSession?,
    operation: ProtectedOperation,
    nowEpochMs: Long = System.currentTimeMillis(),
  ): PermissionCheckResult
}

/**
 * Fail-closed default policy active while no Owner role/permission contract exists.
 * Never grants privileged access locally.
 */
object FailClosedPermissionPolicy : CashierPermissionPolicy {
  override val isOwnerPolicyConfigured: Boolean = false

  override fun checkPermission(
    session: CashierSession?,
    operation: ProtectedOperation,
    nowEpochMs: Long,
  ): PermissionCheckResult {
    if (session == null || session.sessionId.isBlank() || session.cashierId.isBlank()) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "Sign in with a valid Owner-authenticated session.",
      )
    }
    if (session.source != SessionSource.OWNER_AUTHENTICATED) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "Debug preview sessions cannot perform privileged operations.",
      )
    }
    if (session.expiresAtEpochMs != null && nowEpochMs >= session.expiresAtEpochMs) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "Your cashier session has expired.",
      )
    }
    if (session.businessId.isNullOrBlank()) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "Verified business identity is missing.",
      )
    }
    return PermissionCheckResult.Denied(
      operation = operation,
      reason = operation.missingContractReason,
      isOwnerContractMissing = true,
    )
  }
}

/**
 * Safe wrapper that guarantees any failed or throwing permission check strictly fails closed.
 */
object CashierAccessGuard {
  fun evaluate(
    policy: CashierPermissionPolicy,
    session: CashierSession?,
    operation: ProtectedOperation,
    nowEpochMs: Long = System.currentTimeMillis(),
  ): PermissionCheckResult {
    if (session == null || session.sessionId.isBlank() || session.cashierId.isBlank()) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "No active authenticated session.",
      )
    }
    if (session.source != SessionSource.OWNER_AUTHENTICATED) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "Debug preview sessions cannot perform privileged operations.",
      )
    }
    if (session.businessId.isNullOrBlank()) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "Verified business identity is missing.",
      )
    }
    if (session.expiresAtEpochMs != null && nowEpochMs >= session.expiresAtEpochMs) {
      return PermissionCheckResult.Denied(
        operation = operation,
        reason = "Cashier session has expired.",
      )
    }
    return try {
      policy.checkPermission(session, operation, nowEpochMs)
    } catch (_: Exception) {
      PermissionCheckResult.Denied(
        operation = operation,
        reason = "Authorization check failed. Action blocked for safety.",
      )
    }
  }
}
