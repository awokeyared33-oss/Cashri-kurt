package com.example.domain.sync

import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource

/**
 * Required Owner connection lifecycle states.
 * Never reports [CONNECTED] unless a genuine, verified Owner pairing contract and session exist.
 */
enum class OwnerConnectionStatus(val displayLabel: String) {
  NOT_CONNECTED("Not Connected"),
  PAIRING_IN_PROGRESS("Pairing In Progress"),
  CONNECTED("Connected"),
  AUTH_EXPIRED("Authentication Expired"),
  CONNECTION_UNAVAILABLE("Connection Unavailable"),
  PAIRING_REJECTED("Pairing Rejected"),
  BUSINESS_VERIFICATION_FAILED("Business Verification Failed"),
}

/**
 * Truthful real-time LAN v2 connection states shown across Sales and Sync screens.
 * Never reports [CONNECTED] solely from a cached pairing record without live verification.
 */
enum class OwnerLiveConnectionState(val displayLabel: String) {
  CONNECTED("Connected"),
  CONNECTING("Connecting"),
  TEMPORARILY_DISCONNECTED("Temporarily disconnected"),
  RECONNECTING("Reconnecting"),
  PAIRING_REQUIRED("Pairing required"),
  AUTHENTICATION_FAILED("Authentication failed"),
  NETWORK_UNAVAILABLE("Network unavailable"),
}

/**
 * Explicit business identity verification state separating authenticated pairing
 * from unverified or mismatched business identities.
 */
enum class BusinessVerificationStatus(val displayLabel: String) {
  UNVERIFIED("Unverified"),
  VERIFIED("Verified"),
  MISMATCH_FAILED("Verification Failed"),
}

/**
 * Explicit authentication status displayed on the Sync screen.
 */
enum class OwnerAuthStatus(val displayLabel: String) {
  UNCONFIGURED("Contract Pending"),
  DEBUG_PREVIEW_BLOCKED("Debug Preview (Blocked)"),
  SIGNED_OUT("Not Signed In"),
  AUTHENTICATED("Authenticated"),
  EXPIRED("Expired"),
}

/**
 * Non-secret metadata for an authenticated Owner pairing.
 * Credentials/tokens are NEVER stored in this data class or exposed via `toString()`.
 */
data class OwnerPairingRecord(
  val pairedBusinessId: String,
  val pairedBusinessName: String? = null,
  val pairedOwnerId: String,
  val pairedAtEpochMs: Long,
  val lastVerifiedEpochMs: Long,
  val expiresAtEpochMs: Long? = null,
  val verificationStatus: BusinessVerificationStatus = BusinessVerificationStatus.UNVERIFIED,
  val isRevoked: Boolean = false,
) {
  fun isExpired(nowEpochMs: Long): Boolean =
    expiresAtEpochMs != null && nowEpochMs >= expiresAtEpochMs

  fun isActiveAndVerified(nowEpochMs: Long): Boolean =
    pairedBusinessId.isNotBlank() &&
      pairedOwnerId.isNotBlank() &&
      !isRevoked &&
      !isExpired(nowEpochMs) &&
      verificationStatus == BusinessVerificationStatus.VERIFIED

  override fun toString(): String =
    "OwnerPairingRecord(pairedBusinessId=${pairedBusinessId.take(4)}***, verified=$verificationStatus, revoked=$isRevoked)"
}

/**
 * Persisted non-secret sync telemetry metadata stored encrypted alongside pairing state.
 * Null timestamps honestly represent "never synced yet".
 */
data class SyncMetadataRecord(
  val lastSuccessfulSyncEpochMs: Long? = null,
  val lastCatalogSyncEpochMs: Long? = null,
  val lastSyncAttemptEpochMs: Long? = null,
  val lastSyncErrorSummary: String? = null,
  val lastRejectedCount: Int = 0,
)

/**
 * Combined encrypted snapshot held by [com.example.data.security.OwnerPairingStorage].
 * [connectionToken] is strictly nullable and omitted from `toString()` to avoid accidental leaks.
 */
data class OwnerPairingSnapshot(
  val pairingRecord: OwnerPairingRecord? = null,
  val connectionToken: String? = null,
  val syncMetadata: SyncMetadataRecord = SyncMetadataRecord(),
) {
  override fun toString(): String =
    "OwnerPairingSnapshot(hasPairing=${pairingRecord != null}, hasToken=${!connectionToken.isNullOrBlank()}, lastSync=${syncMetadata.lastSuccessfulSyncEpochMs})"
}

/**
 * Input submitted when initiating a real Owner pairing flow once a genuine contract exists.
 */
data class OwnerPairingRequest(
  val pairingPayload: String,
  val activeSession: CashierSession,
  val requestedAtEpochMs: Long,
)

/**
 * Explicit outcomes returned by [OwnerPairingGateway].
 */
sealed class OwnerPairingResult {
  data class Paired(
    val pairingRecord: OwnerPairingRecord,
    val connectionToken: String? = null,
  ) : OwnerPairingResult()

  data class InProgress(val statusMessage: String) : OwnerPairingResult()

  data class PendingApproval(
    val statusMessage: String,
    val businessId: String = "",
    val businessName: String = "",
  ) : OwnerPairingResult()

  data class Conflict(
    val existingBusinessId: String,
    val incomingBusinessId: String,
    val message: String,
  ) : OwnerPairingResult()

  data class Rejected(val reason: String) : OwnerPairingResult()

  data class BusinessVerificationFailed(val reason: String) : OwnerPairingResult()

  data class AuthExpired(val reason: String) : OwnerPairingResult()

  data class Unavailable(val reason: String) : OwnerPairingResult()
}

/**
 * Contract for verifying Owner identity, verifying business identity, and establishing
 * a secure connection. Real implementation must be supplied by the separate Owner contract.
 */
interface OwnerPairingGateway {
  val isContractConfigured: Boolean
  val unavailableContractReason: String?

  suspend fun pair(request: OwnerPairingRequest): OwnerPairingResult

  suspend fun verifyConnection(
    pairingRecord: OwnerPairingRecord,
    connectionToken: String?,
    nowEpochMs: Long,
  ): OwnerPairingResult

  suspend fun unpair(
    pairingRecord: OwnerPairingRecord,
    connectionToken: String?,
  )
}

/**
 * Fail-closed default implementation used while no genuine Owner pairing contract exists.
 * Never fabricates endpoints, QR formats, credentials, tokens, or business IDs.
 */
object FailClosedOwnerPairingGateway : OwnerPairingGateway {
  const val DEFAULT_UNAVAILABLE_REASON =
    "Owner pairing contract is not configured yet. Offline sales continue normally on this device."

  override val isContractConfigured: Boolean = false
  override val unavailableContractReason: String = DEFAULT_UNAVAILABLE_REASON

  override suspend fun pair(request: OwnerPairingRequest): OwnerPairingResult =
    OwnerPairingResult.Unavailable(DEFAULT_UNAVAILABLE_REASON)

  override suspend fun verifyConnection(
    pairingRecord: OwnerPairingRecord,
    connectionToken: String?,
    nowEpochMs: Long,
  ): OwnerPairingResult = OwnerPairingResult.Unavailable(DEFAULT_UNAVAILABLE_REASON)

  override suspend fun unpair(
    pairingRecord: OwnerPairingRecord,
    connectionToken: String?,
  ) = Unit
}

/**
 * Result of fail-closed business & session identity verification.
 */
sealed class BusinessIdentityCheck {
  data class Verified(val businessId: String) : BusinessIdentityCheck()

  data class Rejected(
    val status: OwnerConnectionStatus,
    val verificationStatus: BusinessVerificationStatus,
    val reason: String,
  ) : BusinessIdentityCheck()
}

/**
 * Pure fail-closed validator guaranteeing strict single-business isolation across
 * active cashier session, stored Owner pairing, and outgoing/incoming payloads.
 */
object BusinessIdentityVerifier {

  fun verifyForSync(
    activeSession: CashierSession?,
    pairingRecord: OwnerPairingRecord?,
    nowEpochMs: Long,
  ): BusinessIdentityCheck {
    if (activeSession == null || activeSession.sessionId.isBlank() || activeSession.cashierId.isBlank()) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.NOT_CONNECTED,
        verificationStatus = BusinessVerificationStatus.UNVERIFIED,
        reason = "Sign in with an Owner-authenticated cashier session before syncing.",
      )
    }
    if (activeSession.source != SessionSource.OWNER_AUTHENTICATED) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.NOT_CONNECTED,
        verificationStatus = BusinessVerificationStatus.UNVERIFIED,
        reason = "Debug preview sessions cannot pair with or sync to the Owner system.",
      )
    }
    if (activeSession.expiresAtEpochMs != null && nowEpochMs >= activeSession.expiresAtEpochMs) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.AUTH_EXPIRED,
        verificationStatus = BusinessVerificationStatus.UNVERIFIED,
        reason = "Your cashier session has expired. Sign in again to continue syncing.",
      )
    }
    val sessionBusinessId = activeSession.businessId?.trim().orEmpty()
    if (sessionBusinessId.isBlank()) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
        verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
        reason = "Active cashier session is missing a verified business ID.",
      )
    }
    if (pairingRecord == null) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.NOT_CONNECTED,
        verificationStatus = BusinessVerificationStatus.UNVERIFIED,
        reason = "This device is not paired with an Owner business.",
      )
    }
    if (pairingRecord.isRevoked) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.PAIRING_REJECTED,
        verificationStatus = BusinessVerificationStatus.UNVERIFIED,
        reason = "The Owner pairing was revoked. Re-pair with the Owner application.",
      )
    }
    if (pairingRecord.isExpired(nowEpochMs)) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.AUTH_EXPIRED,
        verificationStatus = pairingRecord.verificationStatus,
        reason = "Owner connection authentication has expired.",
      )
    }
    if (pairingRecord.verificationStatus != BusinessVerificationStatus.VERIFIED) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
        verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
        reason = "Paired business identity has not been verified.",
      )
    }
    val pairedBusinessId = pairingRecord.pairedBusinessId.trim()
    if (pairedBusinessId.isBlank() || pairedBusinessId != sessionBusinessId) {
      return BusinessIdentityCheck.Rejected(
        status = OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
        verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
        reason = "Paired business does not match the active cashier session.",
      )
    }
    return BusinessIdentityCheck.Verified(businessId = sessionBusinessId)
  }

  fun verifyRecordBelongsToBusiness(
    expectedBusinessId: String,
    recordBusinessId: String,
  ): Boolean {
    val expected = expectedBusinessId.trim()
    val actual = recordBusinessId.trim()
    return expected.isNotBlank() && actual.isNotBlank() && expected == actual
  }
}

/**
 * Deterministic state-transition guard for [OwnerConnectionStatus].
 */
object OwnerConnectionStateTransitions {
  private val allowed: Map<OwnerConnectionStatus, Set<OwnerConnectionStatus>> = mapOf(
    OwnerConnectionStatus.NOT_CONNECTED to setOf(
      OwnerConnectionStatus.PAIRING_IN_PROGRESS,
      OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
      OwnerConnectionStatus.PAIRING_REJECTED,
      OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
      OwnerConnectionStatus.CONNECTED,
    ),
    OwnerConnectionStatus.PAIRING_IN_PROGRESS to setOf(
      OwnerConnectionStatus.CONNECTED,
      OwnerConnectionStatus.PAIRING_REJECTED,
      OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
      OwnerConnectionStatus.AUTH_EXPIRED,
      OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
      OwnerConnectionStatus.NOT_CONNECTED,
    ),
    OwnerConnectionStatus.CONNECTED to setOf(
      OwnerConnectionStatus.AUTH_EXPIRED,
      OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
      OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
      OwnerConnectionStatus.PAIRING_REJECTED,
      OwnerConnectionStatus.NOT_CONNECTED,
    ),
    OwnerConnectionStatus.AUTH_EXPIRED to setOf(
      OwnerConnectionStatus.PAIRING_IN_PROGRESS,
      OwnerConnectionStatus.CONNECTED,
      OwnerConnectionStatus.PAIRING_REJECTED,
      OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
      OwnerConnectionStatus.NOT_CONNECTED,
    ),
    OwnerConnectionStatus.CONNECTION_UNAVAILABLE to setOf(
      OwnerConnectionStatus.PAIRING_IN_PROGRESS,
      OwnerConnectionStatus.CONNECTED,
      OwnerConnectionStatus.AUTH_EXPIRED,
      OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
      OwnerConnectionStatus.NOT_CONNECTED,
    ),
    OwnerConnectionStatus.PAIRING_REJECTED to setOf(
      OwnerConnectionStatus.PAIRING_IN_PROGRESS,
      OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
      OwnerConnectionStatus.NOT_CONNECTED,
    ),
    OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED to setOf(
      OwnerConnectionStatus.PAIRING_IN_PROGRESS,
      OwnerConnectionStatus.CONNECTION_UNAVAILABLE,
      OwnerConnectionStatus.NOT_CONNECTED,
    ),
  )

  fun canTransition(from: OwnerConnectionStatus, to: OwnerConnectionStatus): Boolean =
    from == to || allowed[from]?.contains(to) == true
}
