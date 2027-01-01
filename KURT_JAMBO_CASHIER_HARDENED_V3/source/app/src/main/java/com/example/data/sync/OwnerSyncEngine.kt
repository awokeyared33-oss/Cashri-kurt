package com.example.data.sync

import com.example.data.catalog.ProductImageSaveResult
import com.example.data.catalog.ProductImageStorage
import com.example.data.local.CatalogRepository
import com.example.data.local.SaleDao
import com.example.data.payment.SaleFinalizerRepository
import com.example.data.security.FinancialConfigStorage
import com.example.data.security.OwnerPairingStorage
import com.example.domain.auth.CashierSession
import com.example.domain.auth.SessionSource
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus
import com.example.domain.sync.BusinessIdentityCheck
import com.example.domain.sync.BusinessIdentityVerifier
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.FailClosedOwnerPairingGateway
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingRequest
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPairingSnapshot
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.ProductImageDescriptor
import com.example.domain.sync.ProductImageDownloadResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncCountsSnapshot
import com.example.domain.sync.SyncMetadataRecord
import com.example.domain.sync.SyncRetryPolicy
import com.example.domain.sync.SyncRunResult
import com.example.domain.sync.SyncStateTransitionGuard
import com.example.domain.sync.UnavailableOwnerSyncTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Coordinates Owner pairing state, encrypted connection metadata, business verification,
 * durable offline outbox synchronization, and validated catalog updates.
 */
interface OwnerSyncCoordinator {
  val isPairingContractConfigured: Boolean
  val isSyncContractConfigured: Boolean
  val unavailableContractReason: String?

  fun observeCounts(businessId: String): Flow<SyncCountsSnapshot>
  fun observeSnapshot(): Flow<OwnerPairingSnapshot>
  suspend fun loadSnapshot(): OwnerPairingSnapshot
  suspend fun recoverStaleEntries(businessId: String): Int
  suspend fun pairWithOwner(activeSession: CashierSession?, pairingPayload: String): OwnerPairingResult
  suspend fun checkApprovalStatus(activeSession: CashierSession?): OwnerPairingResult? = null
  suspend fun unpair(activeSession: CashierSession?)
  suspend fun syncNow(activeSession: CashierSession?): SyncRunResult
  suspend fun retryFailed(activeSession: CashierSession?): SyncRunResult
}

/**
 * Room- and Keystore-backed offline-first synchronization coordinator.
 *
 * Guarantees:
 * - Fail-closed behavior when Owner contracts are unconfigured (zero fake successes).
 * - Strict single-business isolation across session, pairing, outgoing sales, and incoming catalog.
 * - `DEBUG_PREVIEW` sessions and `BLOCKED_DEBUG_PREVIEW` sales can never be uploaded.
 * - Mutex-serialized runs prevent concurrent duplicate uploads.
 * - Process-death recovery resets stale `IN_PROGRESS` entries back to `PENDING`.
 * - Bounded FIFO batches and bounded integer exponential backoff (no background polling).
 * - Immutable finalized sale snapshots are never modified during sync or catalog refresh.
 */
class RoomOwnerSyncCoordinator(
  private val saleDao: SaleDao,
  private val saleFinalizer: SaleFinalizerRepository,
  private val catalogRepository: CatalogRepository,
  private val pairingStorage: OwnerPairingStorage,
  private val pairingGateway: OwnerPairingGateway = FailClosedOwnerPairingGateway,
  private val syncTransport: OwnerSyncTransport = UnavailableOwnerSyncTransport,
  private val retryPolicy: SyncRetryPolicy = SyncRetryPolicy(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val diagnostics: com.example.data.sync.v2.OwnerV2SyncDiagnostics =
    com.example.data.sync.v2.OwnerV2SyncDiagnostics.default,
  private val financialConfigStorage: FinancialConfigStorage? = null,
  private val onFinancialConfigUpdated: (suspend (AuthoritativeFinancialConfig) -> Unit)? = null,
  private val productImageStorage: ProductImageStorage? = null,
  private val catalogVersionStore: com.example.data.sync.v2.OwnerV2CatalogVersionStore? = null,
  private val onTablesSynced: (suspend (businessId: String, tables: List<com.example.domain.sync.SyncedDiningTable>, syncedAtEpochMs: Long) -> Int)? = null,
  private val menuCmsStore: com.example.data.qr.QrMenuCmsStore? = null,
  private val roomMenuCmsStore: com.example.data.qr.RoomQrMenuCmsStore? = menuCmsStore as? com.example.data.qr.RoomQrMenuCmsStore,
) : OwnerSyncCoordinator {

  private val syncMutex = Mutex()
  private val snapshotFlow = MutableStateFlow(OwnerPairingSnapshot())
  @Volatile
  private var snapshotLoaded = false

  override val isPairingContractConfigured: Boolean
    get() = pairingGateway.isContractConfigured

  override val isSyncContractConfigured: Boolean
    get() = syncTransport.isConfigured

  override val unavailableContractReason: String?
    get() = pairingGateway.unavailableContractReason ?: syncTransport.unavailableReason

  override fun observeCounts(businessId: String): Flow<SyncCountsSnapshot> {
    val cleanId = businessId.trim()
    if (cleanId.isBlank()) return flowOf(SyncCountsSnapshot())
    return saleDao.observeOutboxCounts(cleanId)
      .map { row ->
        SyncCountsSnapshot(
          pendingCount = row.pendingCount,
          inProgressCount = row.inProgressCount,
          syncedCount = row.syncedCount,
          failedCount = row.failedCount,
          blockedDebugCount = row.blockedDebugCount,
        )
      }
      .flowOn(ioDispatcher)
  }

  override fun observeSnapshot(): Flow<OwnerPairingSnapshot> = snapshotFlow.asStateFlow()

  override suspend fun loadSnapshot(): OwnerPairingSnapshot = withContext(ioDispatcher) {
    val loaded = pairingStorage.load()
    snapshotLoaded = true
    snapshotFlow.value = loaded
    loaded
  }

  override suspend fun recoverStaleEntries(businessId: String): Int = withContext(ioDispatcher) {
    val cleanId = businessId.trim()
    if (cleanId.isBlank()) return@withContext 0
    val now = clockMs()
    val staleBefore = now - retryPolicy.staleInProgressMs
    saleDao.recoverStaleInProgressEntries(
      businessId = cleanId,
      staleBeforeEpochMs = staleBefore,
      updatedAtEpochMs = now,
      limit = retryPolicy.batchSize.coerceAtLeast(1) * 2,
    )
  }

  override suspend fun pairWithOwner(
    activeSession: CashierSession?,
    pairingPayload: String,
  ): OwnerPairingResult = withContext(ioDispatcher) {
    val now = clockMs()
    if (activeSession == null || activeSession.sessionId.isBlank() || activeSession.cashierId.isBlank()) {
      return@withContext OwnerPairingResult.Rejected(
        "Sign in with an Owner-authenticated cashier session before pairing.",
      )
    }
    if (activeSession.source != SessionSource.OWNER_AUTHENTICATED) {
      return@withContext OwnerPairingResult.Rejected(
        "Debug preview sessions cannot pair with the Owner application.",
      )
    }
    if (activeSession.expiresAtEpochMs != null && now >= activeSession.expiresAtEpochMs) {
      return@withContext OwnerPairingResult.AuthExpired(
        "Your cashier session has expired. Please sign in again.",
      )
    }
    val sessionBusinessId = activeSession.businessId?.trim().orEmpty()
    if (sessionBusinessId.isBlank()) {
      return@withContext OwnerPairingResult.BusinessVerificationFailed(
        "Active cashier session does not have a verified business ID.",
      )
    }
    if (!pairingGateway.isContractConfigured) {
      return@withContext OwnerPairingResult.Unavailable(
        pairingGateway.unavailableContractReason
          ?: FailClosedOwnerPairingGateway.DEFAULT_UNAVAILABLE_REASON,
      )
    }
    val result = try {
      pairingGateway.pair(
        OwnerPairingRequest(
          pairingPayload = pairingPayload,
          activeSession = activeSession,
          requestedAtEpochMs = now,
        ),
      )
    } catch (_: Exception) {
      return@withContext OwnerPairingResult.Unavailable(
        "Unable to reach the Owner pairing service. Please try again.",
      )
    }

    when (result) {
      is OwnerPairingResult.Paired -> {
        val record = result.pairingRecord
        if (!BusinessIdentityVerifier.verifyRecordBelongsToBusiness(
            expectedBusinessId = sessionBusinessId,
            recordBusinessId = record.pairedBusinessId,
          )
        ) {
          return@withContext OwnerPairingResult.BusinessVerificationFailed(
            "Paired Owner business does not match your active cashier business.",
          )
        }
        if (record.verificationStatus != BusinessVerificationStatus.VERIFIED) {
          return@withContext OwnerPairingResult.BusinessVerificationFailed(
            "Owner business identity verification failed.",
          )
        }
        val verifiedAtMs = clockMs()
        if (!record.isActiveAndVerified(verifiedAtMs)) {
          return@withContext OwnerPairingResult.BusinessVerificationFailed(
            "Owner pairing record is inactive, expired, revoked, or missing owner identity.",
          )
        }
        val currentMeta = ensureSnapshotLoaded().syncMetadata
        val next = OwnerPairingSnapshot(
          pairingRecord = record,
          connectionToken = result.connectionToken,
          syncMetadata = currentMeta.copy(lastSyncErrorSummary = null),
        )
        pairingStorage.save(next)
        snapshotFlow.value = next
        result
      }

      is OwnerPairingResult.PendingApproval,
      is OwnerPairingResult.Conflict,
      is OwnerPairingResult.AuthExpired,
      is OwnerPairingResult.BusinessVerificationFailed,
      is OwnerPairingResult.Rejected,
      is OwnerPairingResult.Unavailable,
      is OwnerPairingResult.InProgress,
      -> result
    }
  }

  override suspend fun checkApprovalStatus(activeSession: CashierSession?): OwnerPairingResult? =
    withContext(ioDispatcher) {
      if (activeSession == null ||
        activeSession.source != SessionSource.OWNER_AUTHENTICATED ||
        !pairingGateway.isContractConfigured
      ) {
        return@withContext null
      }
      val current = ensureSnapshotLoaded()
      val existingRecord = current.pairingRecord ?: OwnerPairingRecord(
        pairedBusinessId = activeSession.businessId?.trim().orEmpty(),
        pairedOwnerId = "owner_v2",
        pairedAtEpochMs = clockMs(),
        lastVerifiedEpochMs = 0L,
        verificationStatus = BusinessVerificationStatus.UNVERIFIED,
      )
      val result = try {
        pairingGateway.verifyConnection(
          pairingRecord = existingRecord,
          connectionToken = current.connectionToken,
          nowEpochMs = clockMs(),
        )
      } catch (_: Exception) {
        return@withContext OwnerPairingResult.Unavailable(
          "Unable to reach Owner to check approval status.",
        )
      }
      when (result) {
        is OwnerPairingResult.Paired -> {
          val sessionBiz = activeSession.businessId?.trim().orEmpty()
          if (BusinessIdentityVerifier.verifyRecordBelongsToBusiness(
              expectedBusinessId = sessionBiz,
              recordBusinessId = result.pairingRecord.pairedBusinessId,
            ) && result.pairingRecord.isActiveAndVerified(clockMs())
          ) {
            val next = OwnerPairingSnapshot(
              pairingRecord = result.pairingRecord,
              connectionToken = result.connectionToken,
              syncMetadata = current.syncMetadata.copy(lastSyncErrorSummary = null),
            )
            saveSnapshot(next)
          }
          result
        }
        is OwnerPairingResult.Rejected -> {
          if (current.pairingRecord != null && result.reason.contains("revoked", ignoreCase = true)) {
            saveSnapshot(
              current.copy(
                pairingRecord = current.pairingRecord.copy(isRevoked = true),
                syncMetadata = current.syncMetadata.copy(
                  lastSyncErrorSummary = sanitizeErrorSummary(result.reason, "Device revoked by Owner."),
                ),
              ),
            )
          }
          result
        }
        else -> result
      }
    }

  override suspend fun unpair(activeSession: CashierSession?) = withContext(ioDispatcher) {
    val current = ensureSnapshotLoaded()
    val record = current.pairingRecord
    if (record != null) {
      runCatching {
        pairingGateway.unpair(record, current.connectionToken)
      }
    }
    pairingStorage.clearPairingKeepMetadata()
    snapshotFlow.value = current.copy(
      pairingRecord = null,
      connectionToken = null,
    )
  }

  override suspend fun syncNow(activeSession: CashierSession?): SyncRunResult =
    executeSync(activeSession = activeSession, includeFailedRetry = false)

  override suspend fun retryFailed(activeSession: CashierSession?): SyncRunResult =
    executeSync(activeSession = activeSession, includeFailedRetry = true)

  private suspend fun executeSync(
    activeSession: CashierSession?,
    includeFailedRetry: Boolean,
  ): SyncRunResult {
    if (!syncMutex.tryLock()) {
      return SyncRunResult.AlreadyRunning
    }
    return try {
      com.example.data.local.DatabaseRecoveryGate.runWithSyncAccess {
        withContext(ioDispatcher) {
        val now = clockMs()
        if (activeSession == null || activeSession.sessionId.isBlank()) {
          return@withContext SyncRunResult.AuthRequired(
            "Sign in with an Owner-authenticated cashier session before syncing.",
          )
        }
        if (activeSession.source != SessionSource.OWNER_AUTHENTICATED) {
          return@withContext SyncRunResult.BlockedDebugSession(
            "Debug preview sessions cannot sync sales to the Owner system.",
          )
        }
        if (!syncTransport.isConfigured) {
          return@withContext SyncRunResult.Unavailable(
            syncTransport.unavailableReason
              ?: UnavailableOwnerSyncTransport.DEFAULT_UNAVAILABLE_REASON,
          )
        }

        val currentSnapshot = ensureSnapshotLoaded()
        val identityCheck = BusinessIdentityVerifier.verifyForSync(
          activeSession = activeSession,
          pairingRecord = currentSnapshot.pairingRecord,
          nowEpochMs = now,
        )
        val verifiedBusinessId = when (identityCheck) {
          is BusinessIdentityCheck.Verified -> identityCheck.businessId
          is BusinessIdentityCheck.Rejected -> {
            return@withContext when (identityCheck.status) {
              OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED ->
                SyncRunResult.BusinessVerificationFailed(identityCheck.reason)
              OwnerConnectionStatus.AUTH_EXPIRED,
              OwnerConnectionStatus.NOT_CONNECTED,
              OwnerConnectionStatus.PAIRING_REJECTED,
              -> SyncRunResult.AuthRequired(identityCheck.reason)
              else -> SyncRunResult.Unavailable(identityCheck.reason)
            }
          }
        }

        // Process-death recovery for stale IN_PROGRESS entries
        saleDao.recoverStaleInProgressEntries(
          businessId = verifiedBusinessId,
          staleBeforeEpochMs = now - retryPolicy.staleInProgressMs,
          updatedAtEpochMs = now,
          limit = retryPolicy.batchSize.coerceAtLeast(1) * 2,
        )

        // Optionally re-queue retryable transient FAILED entries respecting capped exponential backoff
        // without permanently stranding valid unsynced sales after maxAttempts transient failures.
        if (includeFailedRetry) {
          val retryCandidates = saleDao.getRetryableTransientFailedOutboxEntries(
            businessId = verifiedBusinessId,
            limit = retryPolicy.batchSize,
          )
          for (entry in retryCandidates) {
            if (retryPolicy.isEligibleForEventualRetryNow(
                attemptCount = entry.attemptCount,
                lastUpdatedAtEpochMs = entry.updatedAtEpochMs,
                nowEpochMs = now,
              )
            ) {
              val sale = saleDao.getSaleById(verifiedBusinessId, entry.entityId) ?: continue
              if (sale.saleStatus == SaleStatus.PENDING_OWNER_SYNC.name &&
                sale.syncStatus != SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW.name
              ) {
                saleDao.updateOutboxState(
                  businessId = verifiedBusinessId,
                  outboxId = entry.outboxId,
                  newStatus = SyncOutboxStatus.PENDING.name,
                  attemptCount = entry.attemptCount,
                  updatedAtEpochMs = now,
                )
                saleDao.updateSaleSyncState(
                  businessId = verifiedBusinessId,
                  saleId = sale.saleId,
                  newSaleStatus = sale.saleStatus,
                  newSyncStatus = SyncOutboxStatus.PENDING.name,
                )
              }
            }
          }
        }

        val queue = saleDao.getClaimableOutboxEntries(
          businessId = verifiedBusinessId,
          limit = retryPolicy.batchSize,
        )

        var acceptedCount = 0
        var duplicateAcceptedCount = 0
        var failedCount = 0
        var rejectedCount = 0
        var lastError: String? = null
        var lastRetryAfterSeconds: Int? = null
        var isRecoveryInProgress = false
        var authFailedReason: String? = null
        var authFailedPermanent = false
        var mismatchReason: String? = null

        val validBatch = ArrayList<Pair<com.example.data.local.LocalSyncOutboxEntity, com.example.domain.payment.FinalizedSale>>(queue.size)
        val payloads = ArrayList<SaleSyncPayload>(queue.size)

        for (queued in queue) {
          val claimed = saleDao.claimOutboxEntryForUpload(
            businessId = verifiedBusinessId,
            outboxId = queued.outboxId,
            updatedAtEpochMs = clockMs(),
          ) ?: continue

          val finalizedSale = saleFinalizer.getFinalizedSale(verifiedBusinessId, claimed.entityId)
          if (finalizedSale == null ||
            finalizedSale.sessionSource != SessionSource.OWNER_AUTHENTICATED ||
            !BusinessIdentityVerifier.verifyRecordBelongsToBusiness(
              expectedBusinessId = verifiedBusinessId,
              recordBusinessId = finalizedSale.businessId,
            ) ||
            !SyncStateTransitionGuard.isSaleEligibleForUpload(
              saleStatus = finalizedSale.saleStatus,
              syncStatus = SyncOutboxStatus.PENDING,
            )
          ) {
            saleDao.applySaleSyncOutcome(
              businessId = verifiedBusinessId,
              outboxId = claimed.outboxId,
              saleId = claimed.entityId,
              newOutboxStatus = SyncOutboxStatus.FAILED.name,
              newSaleStatus = SaleStatus.REJECTED_BY_OWNER.name,
              updatedAtEpochMs = clockMs(),
              rejectionCode = "LOCAL_INTEGRITY_FAILED",
              rejectionReason = "A queued sale failed local integrity verification.",
            )
            rejectedCount++
            lastError = "A queued sale failed local integrity verification."
            continue
          }

          validBatch.add(claimed to finalizedSale)
          payloads.add(SaleSyncPayload.fromFinalizedSale(claimed.outboxId, finalizedSale))
        }

        syncTransport.withSyncSession(verifiedBusinessId) {
          if (payloads.isNotEmpty()) {
            val ackMap = try {
              syncTransport.uploadSalesBatch(
                businessId = verifiedBusinessId,
                connectionToken = currentSnapshot.connectionToken,
                payloads = payloads,
              )
            } catch (_: Exception) {
              payloads.associate {
                it.saleId to SaleSyncAck.TransientFailure("Connection interrupted during upload.")
              }
            }

            for ((claimed, finalizedSale) in validBatch) {
              if (authFailedReason != null || mismatchReason != null) {
                // Leave remaining claimed items safely pending for next run.
                saleDao.applySaleSyncOutcome(
                  businessId = verifiedBusinessId,
                  outboxId = claimed.outboxId,
                  saleId = finalizedSale.saleId,
                  newOutboxStatus = SyncOutboxStatus.PENDING.name,
                  newSaleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
                  updatedAtEpochMs = clockMs(),
                )
                continue
              }

              val ack = ackMap[finalizedSale.saleId]
                ?: SaleSyncAck.TransientFailure("Owner did not return an acknowledgement for this sale.")

              when (ack) {
                is SaleSyncAck.Accepted -> {
                  saleDao.applySaleSyncOutcome(
                    businessId = verifiedBusinessId,
                    outboxId = claimed.outboxId,
                    saleId = finalizedSale.saleId,
                    newOutboxStatus = SyncOutboxStatus.SYNCED.name,
                    newSaleStatus = SaleStatus.ACCEPTED_BY_OWNER.name,
                    updatedAtEpochMs = clockMs(),
                    ownerReference = ack.ownerReference,
                    ownerAckTimestampMs = ack.acceptedAtEpochMs,
                  )
                  acceptedCount++
                }

                is SaleSyncAck.DuplicateAccepted -> {
                  saleDao.applySaleSyncOutcome(
                    businessId = verifiedBusinessId,
                    outboxId = claimed.outboxId,
                    saleId = finalizedSale.saleId,
                    newOutboxStatus = SyncOutboxStatus.SYNCED.name,
                    newSaleStatus = SaleStatus.ACCEPTED_BY_OWNER.name,
                    updatedAtEpochMs = clockMs(),
                    ownerReference = ack.ownerReference,
                    ownerAckTimestampMs = ack.acceptedAtEpochMs,
                  )
                  duplicateAcceptedCount++
                }

                is SaleSyncAck.Rejected -> {
                  val safeReason = sanitizeErrorSummary(ack.reason, "Owner rejected one or more sales.")
                  saleDao.applySaleSyncOutcome(
                    businessId = verifiedBusinessId,
                    outboxId = claimed.outboxId,
                    saleId = finalizedSale.saleId,
                    newOutboxStatus = SyncOutboxStatus.FAILED.name,
                    newSaleStatus = SaleStatus.REJECTED_BY_OWNER.name,
                    updatedAtEpochMs = clockMs(),
                    rejectionCode = ack.code ?: "OWNER_REJECTED",
                    rejectionReason = safeReason,
                  )
                  rejectedCount++
                  lastError = safeReason
                }

                is SaleSyncAck.TransientFailure -> {
                  val safeReason = sanitizeErrorSummary(
                    ack.reason,
                    "Temporary connection issue. Sales stay saved locally.",
                  )
                  saleDao.applySaleSyncOutcome(
                    businessId = verifiedBusinessId,
                    outboxId = claimed.outboxId,
                    saleId = finalizedSale.saleId,
                    newOutboxStatus = SyncOutboxStatus.FAILED.name,
                    newSaleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
                    updatedAtEpochMs = clockMs(),
                    rejectionCode = "TRANSIENT_FAILURE",
                    rejectionReason = safeReason,
                  )
                  failedCount++
                  lastError = safeReason
                  if (ack.retryAfterSeconds != null) {
                    lastRetryAfterSeconds = maxOf(lastRetryAfterSeconds ?: 0, ack.retryAfterSeconds)
                  }
                  if (ack.isRecoveryInProgress) {
                    isRecoveryInProgress = true
                  }
                }

                is SaleSyncAck.AuthFailed -> {
                  saleDao.applySaleSyncOutcome(
                    businessId = verifiedBusinessId,
                    outboxId = claimed.outboxId,
                    saleId = finalizedSale.saleId,
                    newOutboxStatus = SyncOutboxStatus.PENDING.name,
                    newSaleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
                    updatedAtEpochMs = clockMs(),
                  )
                  authFailedReason = sanitizeErrorSummary(ack.reason, "Owner authentication expired.")
                  if (ack.isPermanent) authFailedPermanent = true
                }

                is SaleSyncAck.BusinessMismatch -> {
                  saleDao.applySaleSyncOutcome(
                    businessId = verifiedBusinessId,
                    outboxId = claimed.outboxId,
                    saleId = finalizedSale.saleId,
                    newOutboxStatus = SyncOutboxStatus.PENDING.name,
                    newSaleStatus = SaleStatus.PENDING_OWNER_SYNC.name,
                    updatedAtEpochMs = clockMs(),
                  )
                  mismatchReason = sanitizeErrorSummary(ack.reason, "Business identity verification failed.")
                }
              }
            }
          }

          if (authFailedReason != null) {
            // Preserve long-term persistent pairing on transient 401 session expiry / clock skew.
            // Only expire/revoke pairing on explicit permanent revocation or identity invalidation.
            val nextPairing = if (authFailedPermanent) {
              currentSnapshot.pairingRecord?.copy(
                expiresAtEpochMs = clockMs(),
                isRevoked = true,
              )
            } else {
              currentSnapshot.pairingRecord
            }
            saveSnapshot(
              currentSnapshot.copy(
                pairingRecord = nextPairing,
                syncMetadata = currentSnapshot.syncMetadata.copy(
                  lastSyncAttemptEpochMs = clockMs(),
                  lastSyncErrorSummary = authFailedReason,
                ),
              ),
            )
            return@withSyncSession SyncRunResult.AuthRequired(authFailedReason)
          }

          if (mismatchReason != null) {
            val failedPairing = currentSnapshot.pairingRecord?.copy(
              verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
            )
            saveSnapshot(
              currentSnapshot.copy(
                pairingRecord = failedPairing,
                syncMetadata = currentSnapshot.syncMetadata.copy(
                  lastSyncAttemptEpochMs = clockMs(),
                  lastSyncErrorSummary = mismatchReason,
                ),
              ),
            )
            return@withSyncSession SyncRunResult.BusinessVerificationFailed(mismatchReason)
          }

          // Pull catalog updates safely (strictly single-business verified; never modifies historical sales)
          var catalogUpdatedCount = 0
          var catalogSyncEpochMs = currentSnapshot.syncMetadata.lastCatalogSyncEpochMs
          val catalogResult = try {
            syncTransport.fetchCatalog(
              businessId = verifiedBusinessId,
              connectionToken = currentSnapshot.connectionToken,
              sinceEpochMs = currentSnapshot.syncMetadata.lastCatalogSyncEpochMs,
            )
          } catch (_: Exception) {
            CatalogSyncResult.Failed("Unable to refresh catalog from Owner.")
          }

          when (catalogResult) {
            is CatalogSyncResult.Updated -> {
              when (
                val persistOutcome = persistVerifiedCatalogPayload(
                  verifiedBusinessId = verifiedBusinessId,
                  payload = catalogResult.payload,
                )
              ) {
                is CatalogPersistOutcome.IdentityMismatch -> {
                  saveSnapshot(
                    currentSnapshot.copy(
                      pairingRecord = currentSnapshot.pairingRecord?.copy(
                        verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
                      ),
                      syncMetadata = currentSnapshot.syncMetadata.copy(
                        lastSyncAttemptEpochMs = clockMs(),
                        lastSyncErrorSummary = persistOutcome.message,
                      ),
                    ),
                  )
                  return@withSyncSession SyncRunResult.BusinessVerificationFailed(persistOutcome.message)
                }
                is CatalogPersistOutcome.Committed -> {
                  catalogUpdatedCount = persistOutcome.updatedCount
                  catalogSyncEpochMs = clockMs()
                  // Best-effort product image sync: never rolls back or fails the catalog commit.
                  if (productImageStorage != null && catalogResult.payload.productImageDescriptors.isNotEmpty()) {
                    syncProductImagesBestEffort(
                      businessId = verifiedBusinessId,
                      descriptors = catalogResult.payload.productImageDescriptors,
                      storage = productImageStorage,
                      serverTimestampEpochMs = catalogResult.payload.serverTimestampEpochMs,
                      connectionToken = currentSnapshot.connectionToken,
                      allowReplacedRefresh = true,
                    )
                  }
                }
                is CatalogPersistOutcome.Failed -> {
                  failedCount++
                  lastError = persistOutcome.message
                }
              }
            }

            is CatalogSyncResult.RecoveryInProgress -> {
              failedCount++
              isRecoveryInProgress = true
              lastRetryAfterSeconds = maxOf(lastRetryAfterSeconds ?: 0, catalogResult.retryAfterSeconds.coerceAtLeast(1))
              lastError = sanitizeErrorSummary(
                catalogResult.reason,
                "Owner database recovery in progress. Sync will retry shortly.",
              )
              diagnostics.record(
                com.example.data.sync.v2.SyncDiagnosticStage.HTTP_STATUS,
                false,
                "Owner recovery in progress; retryAfter=${catalogResult.retryAfterSeconds}s",
              )
            }

            CatalogSyncResult.NoChanges -> {
              catalogSyncEpochMs = clockMs()
              diagnostics.record(
                com.example.data.sync.v2.SyncDiagnosticStage.ROOM_TRANSACTION,
                true,
                "Catalog unchanged.",
              )
            }

            is CatalogSyncResult.AuthFailed -> {
              val msg = sanitizeErrorSummary(catalogResult.reason, "Owner authentication expired.")
              val nextPairing = if (catalogResult.isPermanent) {
                currentSnapshot.pairingRecord?.copy(
                  expiresAtEpochMs = clockMs(),
                  isRevoked = true,
                )
              } else {
                currentSnapshot.pairingRecord
              }
              saveSnapshot(
                currentSnapshot.copy(
                  pairingRecord = nextPairing,
                  syncMetadata = currentSnapshot.syncMetadata.copy(
                    lastSyncAttemptEpochMs = clockMs(),
                    lastSyncErrorSummary = msg,
                  ),
                ),
              )
              return@withSyncSession SyncRunResult.AuthRequired(msg)
            }

            is CatalogSyncResult.BusinessMismatch -> {
              val msg = sanitizeErrorSummary(catalogResult.reason, "Business verification failed.")
              saveSnapshot(
                currentSnapshot.copy(
                  pairingRecord = currentSnapshot.pairingRecord?.copy(
                    verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
                  ),
                  syncMetadata = currentSnapshot.syncMetadata.copy(
                    lastSyncAttemptEpochMs = clockMs(),
                    lastSyncErrorSummary = msg,
                  ),
                ),
              )
              return@withSyncSession SyncRunResult.BusinessVerificationFailed(msg)
            }

            is CatalogSyncResult.Unavailable -> {
              failedCount++
              if (catalogResult.retryAfterSeconds != null) {
                lastRetryAfterSeconds = maxOf(lastRetryAfterSeconds ?: 0, catalogResult.retryAfterSeconds)
              }
              lastError = sanitizeErrorSummary(
                catalogResult.reason,
                "Owner is unreachable on the local network.",
              )
              diagnostics.record(
                com.example.data.sync.v2.SyncDiagnosticStage.TCP_HTTP_CONNECT,
                false,
                lastError.orEmpty(),
              )
            }

            is CatalogSyncResult.Failed -> {
              failedCount++
              if (catalogResult.retryAfterSeconds != null) {
                lastRetryAfterSeconds = maxOf(lastRetryAfterSeconds ?: 0, catalogResult.retryAfterSeconds)
              }
              lastError = sanitizeErrorSummary(catalogResult.reason, "Catalog refresh failed.")
              diagnostics.record(
                com.example.data.sync.v2.SyncDiagnosticStage.CATALOG_PARSE,
                false,
                lastError.orEmpty(),
              )
            }
          }

          // Owner v6 Customer Menu CMS sync: runs after catalog commit OR on catalog NoChanges
          // when Owner reported a newer menuCmsVersion or local Room CMS tables are empty.
          val activeRoomCms = roomMenuCmsStore
          if (activeRoomCms != null) {
            when (
              val cmsOutcome = syncOwnerMenuCmsBestEffort(
                verifiedBusinessId = verifiedBusinessId,
                cmsStore = activeRoomCms,
                storage = productImageStorage,
              )
            ) {
              is MenuCmsSyncOutcome.IdentityMismatch -> {
                saveSnapshot(
                  currentSnapshot.copy(
                    pairingRecord = currentSnapshot.pairingRecord?.copy(
                      verificationStatus = BusinessVerificationStatus.MISMATCH_FAILED,
                    ),
                    syncMetadata = currentSnapshot.syncMetadata.copy(
                      lastSyncAttemptEpochMs = clockMs(),
                      lastSyncErrorSummary = cmsOutcome.message,
                    ),
                  ),
                )
                return@withSyncSession SyncRunResult.BusinessVerificationFailed(cmsOutcome.message)
              }
              is MenuCmsSyncOutcome.AuthFailed -> {
                val nextPairing = if (cmsOutcome.isPermanent) {
                  currentSnapshot.pairingRecord?.copy(
                    expiresAtEpochMs = clockMs(),
                    isRevoked = true,
                  )
                } else {
                  currentSnapshot.pairingRecord
                }
                saveSnapshot(
                  currentSnapshot.copy(
                    pairingRecord = nextPairing,
                    syncMetadata = currentSnapshot.syncMetadata.copy(
                      lastSyncAttemptEpochMs = clockMs(),
                      lastSyncErrorSummary = cmsOutcome.message,
                    ),
                  ),
                )
                return@withSyncSession SyncRunResult.AuthRequired(cmsOutcome.message)
              }
              is MenuCmsSyncOutcome.RecoveryInProgress -> {
                failedCount++
                isRecoveryInProgress = true
                lastRetryAfterSeconds = maxOf(lastRetryAfterSeconds ?: 0, cmsOutcome.retryAfterSeconds.coerceAtLeast(1))
                lastError = cmsOutcome.message
              }
              is MenuCmsSyncOutcome.Updated -> {
                catalogUpdatedCount += cmsOutcome.updatedCount
                catalogSyncEpochMs = clockMs()
              }
              is MenuCmsSyncOutcome.Failed -> {
                failedCount++
                lastError = cmsOutcome.message
              }
              MenuCmsSyncOutcome.Skipped -> Unit
            }
          }

          val finishedAt = clockMs()
          val hasFailures = failedCount > 0 || rejectedCount > 0
          val updatedMeta = SyncMetadataRecord(
            lastSuccessfulSyncEpochMs = if (!hasFailures) {
              finishedAt
            } else {
              currentSnapshot.syncMetadata.lastSuccessfulSyncEpochMs
            },
            lastCatalogSyncEpochMs = catalogSyncEpochMs,
            lastSyncAttemptEpochMs = finishedAt,
            lastSyncErrorSummary = if (hasFailures) lastError else null,
            lastRejectedCount = rejectedCount,
          )
          saveSnapshot(currentSnapshot.copy(syncMetadata = updatedMeta))

          if (hasFailures) {
            diagnostics.record(
              com.example.data.sync.v2.SyncDiagnosticStage.UI_REFRESH_COMPLETE,
              false,
              "Sync partial/failed: accepted=${acceptedCount + duplicateAcceptedCount}, failed=$failedCount, rejected=$rejectedCount",
            )
            SyncRunResult.PartialFailure(
              acceptedCount = acceptedCount + duplicateAcceptedCount,
              failedCount = failedCount,
              rejectedCount = rejectedCount,
              message = lastError ?: "Some items could not be synchronized. Saved sales remain safe.",
              retryAfterSeconds = lastRetryAfterSeconds,
              isRecoveryInProgress = isRecoveryInProgress,
            )
          } else {
            diagnostics.record(
              com.example.data.sync.v2.SyncDiagnosticStage.UI_REFRESH_COMPLETE,
              true,
              "Sync complete: accepted=$acceptedCount, dup=$duplicateAcceptedCount, catalog=$catalogUpdatedCount, at=$finishedAt",
            )
            SyncRunResult.Completed(
              acceptedCount = acceptedCount,
              duplicateAcceptedCount = duplicateAcceptedCount,
              catalogUpdatedCount = catalogUpdatedCount,
              syncedAtEpochMs = finishedAt,
            )
          }
        }
        }
      } ?: SyncRunResult.Unavailable(
        "Database maintenance or recovery is in progress. Sync will retry shortly.",
      )
    } finally {
      syncMutex.unlock()
    }
  }

  private fun ensureSnapshotLoaded(): OwnerPairingSnapshot {
    if (!snapshotLoaded) {
      val loaded = pairingStorage.load()
      snapshotLoaded = true
      snapshotFlow.value = loaded
    }
    return snapshotFlow.value
  }

  private fun saveSnapshot(snapshot: OwnerPairingSnapshot) {
    pairingStorage.save(snapshot)
    snapshotFlow.value = snapshot
  }

  private sealed class CatalogPersistOutcome {
    data class Committed(val updatedCount: Int) : CatalogPersistOutcome()
    data class IdentityMismatch(val message: String) : CatalogPersistOutcome()
    data class Failed(val message: String) : CatalogPersistOutcome()
  }

  private suspend fun persistVerifiedCatalogPayload(
    verifiedBusinessId: String,
    payload: com.example.domain.sync.CatalogSyncPayload,
  ): CatalogPersistOutcome {
    val allCategoriesMatch = payload.categories.all {
      BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, it.businessId)
    }
    val allProductsMatch = payload.products.all {
      BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, it.businessId)
    }
    val allTablesMatch = payload.tables.all {
      it.businessId.isBlank() || BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, it.businessId)
    }
    val envelopeMatches = BusinessIdentityVerifier.verifyRecordBelongsToBusiness(
      expectedBusinessId = verifiedBusinessId,
      recordBusinessId = payload.businessId,
    )
    val financialConfig = payload.financialConfig
    val financialConfigMatches = financialConfig == null ||
      BusinessIdentityVerifier.verifyRecordBelongsToBusiness(
        expectedBusinessId = verifiedBusinessId,
        recordBusinessId = financialConfig.businessId,
      )
    if (!envelopeMatches || !allCategoriesMatch || !allProductsMatch || !allTablesMatch || !financialConfigMatches) {
      val msg = "Catalog update rejected due to business identity mismatch."
      diagnostics.record(
        com.example.data.sync.v2.SyncDiagnosticStage.IDENTITY_VERIFICATION,
        false,
        msg,
      )
      return CatalogPersistOutcome.IdentityMismatch(msg)
    }

    val previousFinancialConfig = if (financialConfig != null) {
      runCatching { financialConfigStorage?.load(verifiedBusinessId) }.getOrNull()
    } else {
      null
    }
    var savedNewFinancialConfig = false
    return try {
      if (!payload.tablesOnly) {
        if (financialConfig != null && financialConfigStorage != null) {
          financialConfigStorage.save(financialConfig)
          savedNewFinancialConfig = true
        }
        if (payload.isIncremental) {
          catalogRepository.saveIncrementalCatalogDelta(
            businessId = verifiedBusinessId,
            categories = payload.categories,
            products = payload.products,
            deletedProductIds = payload.deletedProductIds,
            deletedCategoryIds = payload.deletedCategoryIds,
            updatedAtEpochMs = payload.serverTimestampEpochMs,
          )
        } else {
          catalogRepository.saveFullCatalogSnapshot(
            businessId = verifiedBusinessId,
            categories = payload.categories,
            products = payload.products,
            updatedAtEpochMs = payload.serverTimestampEpochMs,
          )
        }
        if (payload.deletedProductIds.isNotEmpty()) {
          val existingPaths = runCatching { catalogRepository.getProductImagePaths(verifiedBusinessId) }
            .getOrDefault(emptyMap())
          for (deletedId in payload.deletedProductIds) {
            val cleanId = deletedId.trim()
            if (cleanId.isEmpty()) continue
            val oldPath = existingPaths[cleanId]
            if (!oldPath.isNullOrBlank()) {
              runCatching { productImageStorage?.removeImageFile(oldPath) }
            }
            runCatching {
              catalogRepository.updateProductImageLocalPath(
                businessId = verifiedBusinessId,
                productId = cleanId,
                imageLocalPath = null,
                updatedAtEpochMs = payload.serverTimestampEpochMs,
              )
            }
            catalogVersionStore?.clearImageUpdatedAtMs(verifiedBusinessId, cleanId)
          }
        }
        if (financialConfig != null) {
          onFinancialConfigUpdated?.invoke(financialConfig)
        }
        val cmsSnapshot = payload.menuCmsSnapshot
        if (cmsSnapshot != null && menuCmsStore != null &&
          BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, cmsSnapshot.businessId)
        ) {
          if (payload.isIncremental) {
            menuCmsStore.applyDelta(
              update = cmsSnapshot,
              deletedProductIds = payload.deletedProductIds,
              deletedCategoryIds = payload.deletedCategoryIds,
            )
          } else {
            menuCmsStore.saveFull(cmsSnapshot)
          }
        }
      }
      val tablesUpdatedCount = if (payload.tables.isNotEmpty() && onTablesSynced != null) {
        onTablesSynced.invoke(verifiedBusinessId, payload.tables, payload.serverTimestampEpochMs)
      } else {
        0
      }
      if (payload.catalogVersion > 0L) {
        val existingVersions = catalogVersionStore?.load(verifiedBusinessId)
        val effectiveTablesVer = if (payload.tablesVersion > 0L) payload.tablesVersion else (existingVersions?.tablesVersion ?: 0L)
        catalogVersionStore?.save(
          businessId = verifiedBusinessId,
          snapshot = com.example.data.sync.v2.CatalogVersionSnapshot(
            catalogVersion = payload.catalogVersion,
            productsVersion = payload.productsVersion,
            categoriesVersion = payload.categoriesVersion,
            imagesVersion = payload.imagesVersion,
            settingsVersion = payload.settingsVersion,
            updatedAtEpochMs = payload.serverTimestampEpochMs,
            tablesVersion = effectiveTablesVer,
            menuCmsVersion = existingVersions?.menuCmsVersion ?: 0L,
          ),
        )
      }
      if (!payload.tablesOnly) {
        com.example.data.cache.CacheHygieneManager.shared.onProductOrCategoryChanged()
      }
      val updatedCount = if (payload.tablesOnly) {
        tablesUpdatedCount
      } else {
        payload.products.size + payload.deletedProductIds.size + payload.deletedCategoryIds.size + tablesUpdatedCount
      }
      diagnostics.record(
        com.example.data.sync.v2.SyncDiagnosticStage.ROOM_TRANSACTION,
        true,
        "Committed catalog ${if (payload.tablesOnly) "tables-only" else if (payload.isIncremental) "delta" else "snapshot"}: products=${payload.products.size}, deleted=${payload.deletedProductIds.size}, deletedCats=${payload.deletedCategoryIds.size}, categories=${payload.categories.size}, tables=${payload.tables.size}, tablesApplied=$tablesUpdatedCount, ver=${payload.catalogVersion}, tablesVer=${payload.tablesVersion}, finComplete=${financialConfig?.isCompleteForCheckout}",
      )
      CatalogPersistOutcome.Committed(updatedCount)
    } catch (dbErr: Exception) {
      if (savedNewFinancialConfig) {
        val finStorage = financialConfigStorage
        if (finStorage != null) {
          runCatching {
            if (previousFinancialConfig != null) {
              finStorage.save(previousFinancialConfig)
            } else {
              finStorage.clear(verifiedBusinessId)
            }
          }
        }
      }
      val msg = sanitizeErrorSummary(
        "Local catalog save failed (${dbErr.javaClass.simpleName}). Previous catalog kept.",
        "Local catalog save failed. Previous catalog kept.",
      )
      diagnostics.record(
        com.example.data.sync.v2.SyncDiagnosticStage.ROOM_TRANSACTION,
        false,
        msg,
      )
      CatalogPersistOutcome.Failed(msg)
    }
  }

  private suspend fun syncProductImagesBestEffort(
    businessId: String,
    descriptors: List<ProductImageDescriptor>,
    storage: ProductImageStorage,
    serverTimestampEpochMs: Long,
    connectionToken: String? = null,
    allowReplacedRefresh: Boolean = true,
    forceRedownloadProductIds: Set<String> = emptySet(),
  ) {
    val existingPaths = runCatching { catalogRepository.getProductImagePaths(businessId) }
      .getOrDefault(emptyMap())
    var downloaded = 0
    var removed = 0
    var failed = 0
    var unsupported = false
    val replacedProductIds = LinkedHashSet<String>()

    for (descriptor in descriptors) {
      if (!BusinessIdentityVerifier.verifyRecordBelongsToBusiness(businessId, descriptor.businessId)) {
        continue
      }
      val previousPath = existingPaths[descriptor.productId]
      if (descriptor.removed) {
        if (!previousPath.isNullOrBlank()) {
          storage.removeImageFile(previousPath)
        }
        runCatching {
          catalogRepository.updateProductImageLocalPath(
            businessId = businessId,
            productId = descriptor.productId,
            imageLocalPath = null,
            updatedAtEpochMs = serverTimestampEpochMs,
          )
        }
        catalogVersionStore?.clearImageUpdatedAtMs(businessId, descriptor.productId)
        removed++
        continue
      }
      if (!descriptor.hasDownloadableImage || unsupported) continue
      val forceRedownload = descriptor.productId in forceRedownloadProductIds
      val storedUpdatedAt = catalogVersionStore?.getImageUpdatedAtMs(businessId, descriptor.productId)
      val timestampChanged = descriptor.imageUpdatedAtMs != null &&
        descriptor.imageUpdatedAtMs > 0L &&
        storedUpdatedAt != null &&
        descriptor.imageUpdatedAtMs != storedUpdatedAt
      val hasExpectedSha = !descriptor.sha256.isNullOrBlank()
      if (!forceRedownload &&
        !timestampChanged &&
        hasExpectedSha &&
        storage.isLocalImageCurrent(previousPath, descriptor.sha256, descriptor.sizeBytes)
      ) {
        continue
      }
      when (val result = runCatching { syncTransport.downloadProductImage(businessId, descriptor) }.getOrNull()) {
        is ProductImageDownloadResult.Success -> {
          val saveRes = storage.saveValidatedImage(
            businessId = businessId,
            productId = descriptor.productId,
            bytes = result.bytes,
            declaredMimeType = result.mimeType ?: descriptor.mimeType,
            expectedSha256 = result.sha256 ?: descriptor.sha256,
            expectedSizeBytes = descriptor.sizeBytes,
            previousLocalPath = previousPath,
          )
          if (saveRes is ProductImageSaveResult.Saved) {
            runCatching {
              catalogRepository.updateProductImageLocalPath(
                businessId = businessId,
                productId = descriptor.productId,
                imageLocalPath = saveRes.absolutePath,
                updatedAtEpochMs = serverTimestampEpochMs,
              )
            }
            if (descriptor.imageUpdatedAtMs != null && descriptor.imageUpdatedAtMs > 0L) {
              catalogVersionStore?.saveImageUpdatedAtMs(
                businessId = businessId,
                productId = descriptor.productId,
                imageUpdatedAtMs = descriptor.imageUpdatedAtMs,
              )
            } else if (forceRedownload) {
              catalogVersionStore?.clearImageUpdatedAtMs(businessId, descriptor.productId)
            }
            downloaded++
          } else {
            failed++
          }
        }
        is ProductImageDownloadResult.Removed -> {
          if (!previousPath.isNullOrBlank()) {
            storage.removeImageFile(previousPath)
          }
          runCatching {
            catalogRepository.updateProductImageLocalPath(
              businessId = businessId,
              productId = descriptor.productId,
              imageLocalPath = null,
              updatedAtEpochMs = serverTimestampEpochMs,
            )
          }
          catalogVersionStore?.clearImageUpdatedAtMs(businessId, descriptor.productId)
          removed++
        }
        is ProductImageDownloadResult.Replaced -> {
          if (allowReplacedRefresh) {
            replacedProductIds.add(descriptor.productId)
          } else {
            failed++
          }
        }
        is ProductImageDownloadResult.UnsupportedByOwner -> {
          unsupported = true
        }
        is ProductImageDownloadResult.NotFound -> {
          failed++
        }
        is ProductImageDownloadResult.Rejected,
        is ProductImageDownloadResult.TransientFailure,
        is ProductImageDownloadResult.AuthFailed,
        null,
        -> {
          failed++
        }
      }
    }

    // At most one bounded catalog refresh + image retry when Owner returned 409 IMAGE_REPLACED.
    if (allowReplacedRefresh && replacedProductIds.isNotEmpty() && !unsupported) {
      val refreshedCatalog = runCatching {
        syncTransport.forceRefreshCatalog(
          businessId = businessId,
          connectionToken = connectionToken,
        )
      }.getOrNull()
      if (refreshedCatalog is CatalogSyncResult.Updated) {
        val persistOutcome = persistVerifiedCatalogPayload(
          verifiedBusinessId = businessId,
          payload = refreshedCatalog.payload,
        )
        if (persistOutcome is CatalogPersistOutcome.Committed) {
          val refreshedDescriptors = refreshedCatalog.payload.productImageDescriptors
            .filter { it.productId in replacedProductIds }
          if (refreshedDescriptors.isNotEmpty()) {
            syncProductImagesBestEffort(
              businessId = businessId,
              descriptors = refreshedDescriptors,
              storage = storage,
              serverTimestampEpochMs = refreshedCatalog.payload.serverTimestampEpochMs,
              connectionToken = connectionToken,
              allowReplacedRefresh = false,
              forceRedownloadProductIds = replacedProductIds,
            )
          }
        } else {
          failed += replacedProductIds.size
        }
      } else {
        failed += replacedProductIds.size
      }
    }

    if (downloaded > 0 || removed > 0 || failed > 0 || unsupported) {
      diagnostics.record(
        com.example.data.sync.v2.SyncDiagnosticStage.UI_REFRESH_COMPLETE,
        failed == 0 && !unsupported,
        if (unsupported) {
          "Product image sync skipped (Owner endpoint not available yet)."
        } else {
          "Product images synced: downloaded=$downloaded, removed=$removed, failed=$failed"
        },
      )
    }
  }

  private sealed class MenuCmsSyncOutcome {
    data object Skipped : MenuCmsSyncOutcome()
    data class Updated(val updatedCount: Int) : MenuCmsSyncOutcome()
    data class RecoveryInProgress(val message: String, val retryAfterSeconds: Int) : MenuCmsSyncOutcome()
    data class AuthFailed(val message: String, val isPermanent: Boolean) : MenuCmsSyncOutcome()
    data class IdentityMismatch(val message: String) : MenuCmsSyncOutcome()
    data class Failed(val message: String) : MenuCmsSyncOutcome()
  }

  private suspend fun syncOwnerMenuCmsBestEffort(
    verifiedBusinessId: String,
    cmsStore: com.example.data.qr.RoomQrMenuCmsStore,
    storage: ProductImageStorage?,
  ): MenuCmsSyncOutcome {
    val prevBusinessId = catalogVersionStore?.getLastBusinessId()
    val businessSwitched = prevBusinessId != null && prevBusinessId != verifiedBusinessId
    if (businessSwitched) {
      catalogVersionStore?.markActiveBusiness(verifiedBusinessId)
    }
    val localVersion = if (businessSwitched) {
      0L
    } else {
      catalogVersionStore?.load(verifiedBusinessId)?.menuCmsVersion ?: 0L
    }
    val localEmpty = runCatching { cmsStore.isEmptyForBusiness(verifiedBusinessId) }.getOrDefault(false)
    val hint = syncTransport.peekRemoteMenuCmsHint(verifiedBusinessId)
    val shouldPull = localEmpty ||
      businessSwitched ||
      hint == null ||
      hint.hasMenuCmsChanges ||
      (hint.menuCmsVersion > 0L && hint.menuCmsVersion != localVersion)
    if (!shouldPull) {
      return MenuCmsSyncOutcome.Skipped
    }
    val requestFull = localEmpty || businessSwitched || localVersion <= 0L
    val sinceVer = if (requestFull) 0L else localVersion
    val result = runCatching {
      syncTransport.fetchMenuCms(
        businessId = verifiedBusinessId,
        sinceMenuCmsVersion = sinceVer,
        includeUnchanged = requestFull,
      )
    }.getOrElse {
      return MenuCmsSyncOutcome.Failed("Unable to fetch Menu CMS from Owner.")
    }

    return when (result) {
      is com.example.domain.sync.MenuCmsSyncResult.UnsupportedByOwner -> MenuCmsSyncOutcome.Skipped
      is com.example.domain.sync.MenuCmsSyncResult.UpToDate -> {
        if (result.menuCmsVersion > 0L && result.menuCmsVersion != localVersion) {
          catalogVersionStore?.saveMenuCmsVersion(verifiedBusinessId, result.menuCmsVersion, clockMs())
        }
        MenuCmsSyncOutcome.Skipped
      }
      is com.example.domain.sync.MenuCmsSyncResult.RecoveryInProgress ->
        MenuCmsSyncOutcome.RecoveryInProgress(
          sanitizeErrorSummary(result.reason, "Owner database recovery in progress."),
          result.retryAfterSeconds,
        )
      is com.example.domain.sync.MenuCmsSyncResult.AuthFailed ->
        MenuCmsSyncOutcome.AuthFailed(
          sanitizeErrorSummary(result.reason, "Owner authentication expired."),
          result.isPermanent,
        )
      is com.example.domain.sync.MenuCmsSyncResult.BusinessMismatch ->
        MenuCmsSyncOutcome.IdentityMismatch(
          sanitizeErrorSummary(result.reason, "Menu CMS business verification failed."),
        )
      is com.example.domain.sync.MenuCmsSyncResult.Failed ->
        MenuCmsSyncOutcome.Failed(sanitizeErrorSummary(result.reason, "Menu CMS sync failed."))
      is com.example.domain.sync.MenuCmsSyncResult.Updated -> {
        val dto = result.response
        if (!BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, dto.businessId)) {
          return MenuCmsSyncOutcome.IdentityMismatch("Menu CMS response business ID mismatch.")
        }
        if (dto.config != null &&
          !BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, dto.config.businessId)
        ) {
          return MenuCmsSyncOutcome.IdentityMismatch("Menu CMS config business ID mismatch.")
        }
        if (dto.banners.any { !BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, it.businessId) } ||
          dto.categories.any { !BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, it.businessId) } ||
          dto.itemDetails.any { !BusinessIdentityVerifier.verifyRecordBelongsToBusiness(verifiedBusinessId, it.businessId) }
        ) {
          return MenuCmsSyncOutcome.IdentityMismatch("Menu CMS payload contains cross-business records.")
        }

        val configEntity = dto.config?.let { c ->
          com.example.data.qr.CustomerMenuConfigEntity(
            businessId = verifiedBusinessId,
            restaurantNameEnglish = c.restaurantNameEnglish,
            restaurantNameAmharic = c.restaurantNameAmharic,
            restaurantSubtitleEnglish = c.restaurantSubtitleEnglish,
            restaurantSubtitleAmharic = c.restaurantSubtitleAmharic,
            welcomeHeadlineAmharic = c.welcomeHeadlineAmharic,
            welcomeHeadlineEnglish = c.welcomeHeadlineEnglish,
            welcomeDescriptionAmharic = c.welcomeDescriptionAmharic,
            welcomeDescriptionEnglish = c.welcomeDescriptionEnglish,
            contactPhone = c.contactPhone,
            contactAddress = c.contactAddress,
            contactHours = c.contactHours,
            contactEmail = c.contactEmail,
            contactSocial = c.contactSocial,
            logoAssetKey = c.logoAssetKey,
            logoImageId = c.logoImageId,
            logoImageVersion = c.logoImageVersion,
            logoSha256 = c.logoSha256.lowercase(),
            coverAssetKey = c.coverAssetKey,
            coverImageId = c.coverImageId,
            coverImageVersion = c.coverImageVersion,
            coverSha256 = c.coverSha256.lowercase(),
            defaultLanguage = if (c.defaultLanguage.equals("EN", ignoreCase = true)) {
              com.example.data.qr.CustomerMenuConfigEntity.LANG_ENGLISH
            } else {
              com.example.data.qr.CustomerMenuConfigEntity.LANG_AMHARIC
            },
            secondaryLanguage = if (c.secondaryLanguage.equals("AM", ignoreCase = true)) {
              com.example.data.qr.CustomerMenuConfigEntity.LANG_AMHARIC
            } else {
              com.example.data.qr.CustomerMenuConfigEntity.LANG_ENGLISH
            },
            showBanners = c.showBanners,
            showPrices = c.showPrices,
            showIngredients = c.showIngredients,
            showAllergens = c.showAllergens,
            showPrepTime = c.showPrepTime,
            showCalories = c.showCalories,
            showFeaturedSection = c.showFeaturedSection,
            orderingInstructionsAmharic = c.orderingInstructionsAmharic,
            orderingInstructionsEnglish = c.orderingInstructionsEnglish,
            currencySymbol = c.currencySymbol.ifBlank { "ብር" },
            contentVersion = c.contentVersion,
            updatedAtMs = c.updatedAtMs.takeIf { it > 0L } ?: dto.serverTimestamp,
          )
        }
        val bannerEntities = dto.banners.map { b ->
          com.example.data.qr.CustomerMenuBannerEntity(
            bannerId = b.bannerId,
            businessId = verifiedBusinessId,
            headlineAmharic = b.headlineAmharic,
            headlineEnglish = b.headlineEnglish,
            subtitleAmharic = b.subtitleAmharic,
            subtitleEnglish = b.subtitleEnglish,
            buttonTextAmharic = b.buttonTextAmharic,
            buttonTextEnglish = b.buttonTextEnglish,
            targetCategoryId = b.targetCategoryId,
            assetKey = b.assetKey,
            imageId = b.imageId,
            imageVersion = b.imageVersion,
            imageSha256 = b.imageSha256.lowercase(),
            isEnabled = b.isEnabled,
            displayOrder = b.displayOrder,
            updatedAtMs = b.updatedAtMs.takeIf { it > 0L } ?: dto.serverTimestamp,
          )
        }
        val categoryEntities = dto.categories.map { cat ->
          com.example.data.qr.CustomerMenuCategoryEntity(
            businessId = verifiedBusinessId,
            categoryId = cat.categoryId,
            nameAmharic = cat.nameAmharic,
            nameEnglish = cat.nameEnglish,
            iconEmoji = cat.iconEmoji.ifBlank { "🍽️" },
            displayOrder = cat.displayOrder,
            isVisible = cat.isVisible,
            isBuiltIn = cat.isBuiltIn,
            updatedAtMs = cat.updatedAtMs.takeIf { it > 0L } ?: dto.serverTimestamp,
          )
        }
        val itemDetailEntities = dto.itemDetails.map { d ->
          com.example.data.qr.MenuItemDetailEntity(
            businessId = verifiedBusinessId,
            productId = d.productId,
            descriptionEnglish = d.descriptionEnglish,
            descriptionAmharic = d.descriptionAmharic,
            ingredients = d.ingredients,
            allergens = d.allergens,
            caloriesKcal = d.caloriesKcal,
            proteinGrams = d.proteinGrams,
            carbsGrams = d.carbsGrams,
            fatGrams = d.fatGrams,
            nutritionNotes = d.nutritionNotes,
            prepTimeMinutes = d.prepTimeMinutes,
            prepNotes = d.prepNotes,
            servingSizeLabel = d.servingSizeLabel,
            isAvailableOnDigitalMenu = d.isAvailableOnDigitalMenu,
            isFeatured = d.isFeatured,
            isPopular = d.isPopular,
            ratingScore = d.ratingScore,
            customCategoryId = d.customCategoryId,
            currencyOverride = d.currencyOverride,
            displayOrder = d.displayOrder,
            status = d.status,
            imageId = d.imageId,
            imageVersion = d.imageVersion,
            updatedAtMs = d.updatedAtMs.takeIf { it > 0L } ?: dto.serverTimestamp,
          )
        }

        // Per Owner v6 LAN v2 CMS spec, every non-upToDate response contains the full
        // authoritative CMS snapshot for businessId. Commit atomically BEFORE advancing
        // menuCmsVersion so deleted banners, categories, and item details are removed cleanly.
        try {
          cmsStore.replaceFullOwnerSnapshot(
            businessId = verifiedBusinessId,
            config = configEntity,
            banners = bannerEntities,
            categories = categoryEntities,
            itemDetails = itemDetailEntities,
          )
        } catch (dbErr: Exception) {
          val msg = sanitizeErrorSummary(
            "Local Menu CMS save failed (${dbErr.javaClass.simpleName}). Previous menu kept.",
            "Local Menu CMS save failed. Previous menu kept.",
          )
          diagnostics.record(com.example.data.sync.v2.SyncDiagnosticStage.ROOM_TRANSACTION, false, msg)
          return MenuCmsSyncOutcome.Failed(msg)
        }

        // Room transaction committed -> now persist menuCmsVersion safely.
        if (dto.menuCmsVersion > 0L) {
          catalogVersionStore?.saveMenuCmsVersion(
            businessId = verifiedBusinessId,
            menuCmsVersion = dto.menuCmsVersion,
            updatedAtEpochMs = dto.serverTimestamp.takeIf { it > 0L } ?: clockMs(),
          )
        }

        // Best-effort CMS brand assets download/removal (logo, cover, banners).
        if (storage != null) {
          syncCmsAssetsBestEffort(
            businessId = verifiedBusinessId,
            config = configEntity,
            banners = bannerEntities,
            cmsStore = cmsStore,
            storage = storage,
            serverTimestampMs = dto.serverTimestamp.takeIf { it > 0L } ?: clockMs(),
            removeUnreferencedBannerAssets = true,
          )
        }

        val count = (if (configEntity != null) 1 else 0) +
          bannerEntities.size +
          categoryEntities.size +
          itemDetailEntities.size
        diagnostics.record(
          com.example.data.sync.v2.SyncDiagnosticStage.ROOM_TRANSACTION,
          true,
          "Committed Menu CMS ${if (requestFull) "full" else "delta"}: banners=${bannerEntities.size}, categories=${categoryEntities.size}, details=${itemDetailEntities.size}, cmsVer=${dto.menuCmsVersion}",
        )
        MenuCmsSyncOutcome.Updated(count)
      }
    }
  }

  private suspend fun syncCmsAssetsBestEffort(
    businessId: String,
    config: com.example.data.qr.CustomerMenuConfigEntity?,
    banners: List<com.example.data.qr.CustomerMenuBannerEntity>,
    cmsStore: com.example.data.qr.RoomQrMenuCmsStore,
    storage: ProductImageStorage,
    serverTimestampMs: Long,
    removeUnreferencedBannerAssets: Boolean,
  ) {
    data class ExpectedAsset(
      val assetKey: String,
      val imageId: String,
      val version: Long,
      val sha256: String,
    )

    val expected = LinkedHashMap<String, ExpectedAsset>()
    if (config != null) {
      val logoKey = com.example.domain.qr.CmsAssetKeys.cmsLogoAssetKey(businessId)
      expected[logoKey] = ExpectedAsset(
        assetKey = config.logoAssetKey.ifBlank { logoKey },
        imageId = config.logoImageId,
        version = config.logoImageVersion,
        sha256 = config.logoSha256,
      )
      val coverKey = com.example.domain.qr.CmsAssetKeys.cmsCoverAssetKey(businessId)
      expected[coverKey] = ExpectedAsset(
        assetKey = config.coverAssetKey.ifBlank { coverKey },
        imageId = config.coverImageId,
        version = config.coverImageVersion,
        sha256 = config.coverSha256,
      )
    }
    for (b in banners) {
      val derivedKey = com.example.domain.qr.CmsAssetKeys.cmsBannerAssetKey(businessId, b.bannerId)
      val key = b.assetKey.trim().ifBlank { derivedKey }
      if (!com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(businessId, key)) continue
      expected[key] = ExpectedAsset(
        assetKey = key,
        imageId = b.imageId,
        version = b.imageVersion,
        sha256 = b.imageSha256,
      )
    }

    val existingAssets = runCatching { cmsStore.getAllAssetMetadata(businessId) }
      .getOrDefault(emptyList())
      .associateBy { it.assetKey }

    // On full snapshot, remove stale banner asset files & metadata no longer present on Owner.
    if (removeUnreferencedBannerAssets) {
      val bannerPrefix = "${com.example.domain.qr.CmsAssetKeys.cmsAssetPrefix(businessId)}_b_"
      for ((key, meta) in existingAssets) {
        if (key.startsWith(bannerPrefix) && key !in expected.keys) {
          storage.removeImageFile(meta.localPath)
          runCatching { cmsStore.deleteAssetMetadata(businessId, key) }
        }
      }
    }

    for ((_, asset) in expected) {
      if (!com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(businessId, asset.assetKey)) continue
      val existing = existingAssets[asset.assetKey]
      // Both assetKey and imageId empty (or imageId cleared) signals deletion on Owner.
      if (asset.imageId.isBlank()) {
        if (existing != null) {
          storage.removeImageFile(existing.localPath)
          runCatching { cmsStore.deleteAssetMetadata(businessId, asset.assetKey) }
        }
        continue
      }
      val upToDate = existing != null &&
        existing.imageId == asset.imageId &&
        (asset.sha256.isBlank() || existing.sha256.equals(asset.sha256, ignoreCase = true)) &&
        storage.isLocalImageCurrent(existing.localPath, existing.sha256.ifBlank { asset.sha256 }, existing.sizeBytes)
      if (upToDate) continue

      when (val dl = runCatching { syncTransport.downloadCmsAsset(businessId, asset.assetKey, asset.imageId) }.getOrNull()) {
        is ProductImageDownloadResult.Success -> {
          val saveRes = storage.saveValidatedCmsAsset(
            businessId = businessId,
            assetKey = asset.assetKey,
            bytes = dl.bytes,
            declaredMimeType = dl.mimeType,
            expectedSha256 = dl.sha256 ?: asset.sha256.takeIf { it.isNotBlank() },
            previousLocalPath = existing?.localPath,
          )
          if (saveRes is ProductImageSaveResult.Saved) {
            runCatching {
              cmsStore.upsertAssetMetadata(
                com.example.data.qr.CmsAssetMetadataEntity(
                  businessId = businessId,
                  assetKey = asset.assetKey,
                  imageId = asset.imageId,
                  version = dl.version?.toLongOrNull() ?: asset.version,
                  mimeType = saveRes.mimeType,
                  sha256 = saveRes.sha256,
                  sizeBytes = saveRes.sizeBytes,
                  localPath = saveRes.absolutePath,
                  updatedAtMs = serverTimestampMs,
                ),
              )
            }
          }
        }
        is ProductImageDownloadResult.Removed -> {
          if (existing != null) {
            storage.removeImageFile(existing.localPath)
            runCatching { cmsStore.deleteAssetMetadata(businessId, asset.assetKey) }
          }
        }
        is ProductImageDownloadResult.UnsupportedByOwner -> return
        else -> Unit
      }
    }
  }

  private fun sanitizeErrorSummary(raw: String, fallback: String): String {
    val cleaned = raw.trim().take(160)
    return cleaned.ifBlank { fallback }
  }
}
