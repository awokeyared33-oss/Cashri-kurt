package com.example.domain.sync

import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.payment.FinalizedSale
import com.example.domain.payment.SaleStatus
import com.example.domain.payment.SyncOutboxStatus

/**
 * Immutable sale sync DTO built strictly from persisted finalized sale snapshots.
 * Contains zero credentials, PINs, tokens, or payment secrets, and uses integer minor units only.
 */
data class SaleSyncPayload(
  val outboxId: String,
  val saleId: String,
  val idempotencyKey: String,
  val businessId: String,
  val localReference: String,
  val cashierId: String,
  val createdAtEpochMs: Long,
  val currencyCode: String,
  val currencyFractionDigits: Int,
  val subtotalMinor: Long,
  val discountAmountMinor: Long,
  val taxableBaseMinor: Long,
  val taxAmountMinor: Long,
  val taxMode: String?,
  val taxRateBasisPoints: Int?,
  val grandTotalMinor: Long,
  val roundingMode: String,
  val paymentMethodCode: String,
  val paymentAmountDueMinor: Long,
  val paymentAmountReceivedMinor: Long,
  val paymentChangeDueMinor: Long,
  val localPaymentReference: String,
  val items: List<SaleSyncLineItemPayload>,
  val cashierDisplayName: String = "",
) {
  companion object {
    fun fromFinalizedSale(outboxId: String, sale: FinalizedSale): SaleSyncPayload =
      SaleSyncPayload(
        outboxId = outboxId,
        saleId = sale.saleId,
        idempotencyKey = sale.idempotencyKey,
        businessId = sale.businessId,
        localReference = sale.localReference,
        cashierId = sale.cashierId,
        createdAtEpochMs = sale.createdAtEpochMs,
        currencyCode = sale.currencyConfig.code,
        currencyFractionDigits = sale.currencyConfig.fractionDigits,
        subtotalMinor = sale.subtotalMinor,
        discountAmountMinor = sale.discountAmountMinor,
        taxableBaseMinor = sale.taxableBaseMinor,
        taxAmountMinor = sale.taxAmountMinor,
        taxMode = sale.taxMode?.name,
        taxRateBasisPoints = sale.taxRateBasisPoints,
        grandTotalMinor = sale.grandTotalMinor,
        roundingMode = sale.roundingMode.name,
        paymentMethodCode = sale.payment.method.code,
        paymentAmountDueMinor = sale.payment.amountDueMinor,
        paymentAmountReceivedMinor = sale.payment.amountReceivedMinor,
        paymentChangeDueMinor = sale.payment.changeDueMinor,
        localPaymentReference = sale.payment.localPaymentReference,
        items = sale.items.map { item ->
          SaleSyncLineItemPayload(
            saleItemId = item.saleItemId,
            productId = item.productId,
            productNameSnapshot = item.productNameSnapshot,
            productCodeSnapshot = item.productCodeSnapshot,
            categoryNameSnapshot = item.categoryNameSnapshot,
            configurationSummary = item.configurationSummary,
            quantity = item.quantity,
            unitPriceSnapshotMinor = item.unitPriceSnapshotMinor,
            lineSubtotalMinor = item.lineSubtotalMinor,
            discountAllocationMinor = item.discountAllocationMinor,
            taxAllocationMinor = item.taxAllocationMinor,
            finalLineTotalMinor = item.finalLineTotalMinor,
            isTaxable = item.isTaxable,
            isWeightBased = item.isWeightBased,
            weightGrams = item.weightGrams,
            weightLabel = item.weightLabel,
            costPriceSnapshotMinor = item.costPriceSnapshotMinor,
          )
        },
        cashierDisplayName = sale.cashierDisplayName,
      )
  }
}

data class SaleSyncLineItemPayload(
  val saleItemId: String,
  val productId: String,
  val productNameSnapshot: String,
  val productCodeSnapshot: String?,
  val categoryNameSnapshot: String,
  val configurationSummary: String,
  val quantity: Int,
  val unitPriceSnapshotMinor: Long,
  val lineSubtotalMinor: Long,
  val discountAllocationMinor: Long,
  val taxAllocationMinor: Long,
  val finalLineTotalMinor: Long,
  val isTaxable: Boolean,
  val isWeightBased: Boolean = false,
  val weightGrams: Long? = null,
  val weightLabel: String? = null,
  val costPriceSnapshotMinor: Long? = null,
)

/**
 * Explicit Owner acknowledgment for a single uploaded sale record.
 */
sealed class SaleSyncAck {
  /** Owner durably accepted and recorded this sale. */
  data class Accepted(
    val ownerReference: String? = null,
    val acceptedAtEpochMs: Long,
  ) : SaleSyncAck()

  /** Owner already possessed a record matching this `idempotencyKey`. */
  data class DuplicateAccepted(
    val ownerReference: String? = null,
    val acceptedAtEpochMs: Long,
  ) : SaleSyncAck()

  /** Owner permanently rejected this sale (e.g., invalid schema or policy mismatch). */
  data class Rejected(
    val reason: String,
    val code: String? = null,
  ) : SaleSyncAck()

  /** Temporary network/server failure; local sale stays safely queued for bounded retry. */
  data class TransientFailure(
    val reason: String,
    val retryAfterSeconds: Int? = null,
    val isRecoveryInProgress: Boolean = false,
  ) : SaleSyncAck()

  /** Owner rejected authentication token or session expired. Stop batch immediately. */
  data class AuthFailed(
    val reason: String,
    val isPermanent: Boolean = false,
  ) : SaleSyncAck()

  /** Owner reported business identity mismatch. Stop batch immediately and fail closed. */
  data class BusinessMismatch(val reason: String) : SaleSyncAck()
}

/**
 * Optional transferable image metadata attached to an Owner catalog product.
 * Never contains private Owner filesystem paths or content URIs.
 */
data class ProductImageDescriptor(
  val productId: String,
  val businessId: String,
  val imageId: String? = null,
  val mimeType: String? = null,
  val sizeBytes: Long? = null,
  val sha256: String? = null,
  val version: String? = null,
  val endpoint: String? = null,
  val removed: Boolean = false,
  val imageUpdatedAtMs: Long? = null,
) {
  val hasDownloadableImage: Boolean
    get() = !removed &&
      !imageId.isNullOrBlank() &&
      (sizeBytes == null || sizeBytes > 0L)
}

/**
 * Result of fetching a product image from the Owner LAN v2 server.
 */
sealed class ProductImageDownloadResult {
  data class Success(
    val bytes: ByteArray,
    val mimeType: String?,
    val sha256: String?,
    val version: String?,
  ) : ProductImageDownloadResult()

  data class UnsupportedByOwner(val reason: String) : ProductImageDownloadResult()
  data class NotFound(val reason: String) : ProductImageDownloadResult()
  data class Removed(val reason: String) : ProductImageDownloadResult()
  data class Replaced(val reason: String) : ProductImageDownloadResult()
  data class Rejected(val reason: String) : ProductImageDownloadResult()
  data class TransientFailure(val reason: String, val retryAfterSeconds: Int? = null) : ProductImageDownloadResult()
  data class AuthFailed(val reason: String, val isPermanent: Boolean = false) : ProductImageDownloadResult()
}

/**
 * Authoritative dining table record synchronized from Owner over authenticated encrypted LAN v2.
 * [qrTokenSecret] is redacted from [toString] and must never be logged or replaced by Cashier.
 */
data class SyncedDiningTable(
  val tableId: String,
  val businessId: String,
  val displayName: String,
  val zoneLabel: String = "",
  val qrTokenSecret: String? = null,
  val qrVersion: Int = 1,
  val isActive: Boolean = true,
  val assignedWaiterId: String? = null,
  val createdAtEpochMs: Long = 0L,
  val updatedAtEpochMs: Long = 0L,
) {
  override fun toString(): String =
    "SyncedDiningTable(tableId=$tableId, businessId=$businessId, displayName=$displayName, " +
      "qrVersion=$qrVersion, hasSecret=${!qrTokenSecret.isNullOrBlank()}, isActive=$isActive)"
}

/**
 * Owner catalog pull payload returned by a genuine Owner transport.
 */
data class CatalogSyncPayload(
  val businessId: String,
  val categories: List<CatalogCategory>,
  val products: List<CatalogProduct>,
  val serverTimestampEpochMs: Long,
  val financialConfig: AuthoritativeFinancialConfig? = null,
  val productImageDescriptors: List<ProductImageDescriptor> = emptyList(),
  val catalogVersion: Long = 0L,
  val productsVersion: Long = 0L,
  val categoriesVersion: Long = 0L,
  val imagesVersion: Long = 0L,
  val settingsVersion: Long = 0L,
  val deletedProductIds: List<String> = emptyList(),
  val deletedCategoryIds: List<String> = emptyList(),
  val isIncremental: Boolean = false,
  val tables: List<SyncedDiningTable> = emptyList(),
  val tablesVersion: Long = 0L,
  val tablesOnly: Boolean = false,
  val menuCmsSnapshot: com.example.domain.qr.QrMenuCmsSnapshot? = null,
)

sealed class CatalogSyncResult {
  data class Updated(val payload: CatalogSyncPayload) : CatalogSyncResult()
  data object NoChanges : CatalogSyncResult()
  data class RecoveryInProgress(
    val reason: String,
    val retryAfterSeconds: Int = 5,
  ) : CatalogSyncResult()
  data class AuthFailed(
    val reason: String,
    val isPermanent: Boolean = false,
  ) : CatalogSyncResult()
  data class BusinessMismatch(val reason: String) : CatalogSyncResult()
  data class Unavailable(
    val reason: String,
    val retryAfterSeconds: Int? = null,
  ) : CatalogSyncResult()
  data class Failed(
    val reason: String,
    val retryAfterSeconds: Int? = null,
  ) : CatalogSyncResult()
}

/**
 * Contract for transmitting queued sales and pulling authoritative catalog updates.
 * Must NEVER be implemented with fabricated endpoints or fake success acknowledgments.
 */
interface OwnerSyncTransport {
  val isConfigured: Boolean
  val unavailableReason: String?

  suspend fun uploadSale(
    businessId: String,
    connectionToken: String?,
    payload: SaleSyncPayload,
  ): SaleSyncAck

  /**
   * Optional batch upload API used by encrypted LAN v2 transports so a batch shares a single
   * ECDH session and signed `batchDigest`. Default implementation delegates sequentially to
   * [uploadSale] and stops on auth or business-mismatch errors.
   */
  suspend fun uploadSalesBatch(
    businessId: String,
    connectionToken: String?,
    payloads: List<SaleSyncPayload>,
  ): Map<String, SaleSyncAck> {
    val results = LinkedHashMap<String, SaleSyncAck>(payloads.size)
    for (payload in payloads) {
      val ack = try {
        uploadSale(
          businessId = businessId,
          connectionToken = connectionToken,
          payload = payload,
        )
      } catch (_: Exception) {
        SaleSyncAck.TransientFailure("Connection interrupted during upload.")
      }
      results[payload.saleId] = ack
      if (ack is SaleSyncAck.AuthFailed || ack is SaleSyncAck.BusinessMismatch) {
        break
      }
    }
    return results
  }

  suspend fun fetchCatalog(
    businessId: String,
    connectionToken: String?,
    sinceEpochMs: Long?,
  ): CatalogSyncResult

  /**
   * Forces a full catalog pull bypassing incremental version short-circuits.
   * Used after `409 IMAGE_REPLACED` when Owner may have replaced image metadata without bumping
   * catalog version counters yet.
   */
  suspend fun forceRefreshCatalog(
    businessId: String,
    connectionToken: String?,
  ): CatalogSyncResult = fetchCatalog(
    businessId = businessId,
    connectionToken = connectionToken,
    sinceEpochMs = null,
  )

  /**
   * Optional product image download endpoint over the active verified LAN v2 session.
   * Defaults to [ProductImageDownloadResult.UnsupportedByOwner] for transports/servers
   * that do not yet implement image transfer.
   */
  suspend fun downloadProductImage(
    businessId: String,
    descriptor: ProductImageDescriptor,
  ): ProductImageDownloadResult =
    ProductImageDownloadResult.UnsupportedByOwner("Owner image sync endpoint is not available.")

  /**
   * Returns the latest `menuCmsVersion` and `hasMenuCmsChanges` hint observed from the most recent
   * `/api/v2/sync/state` poll for [businessId], if supported by the transport.
   */
  fun peekRemoteMenuCmsHint(businessId: String): RemoteMenuCmsHint? = null

  /**
   * Fetches Owner v6 SmartBusiness Customer Menu CMS snapshot/delta over LAN v2.
   * Defaults to [MenuCmsSyncResult.UnsupportedByOwner] for legacy/fake transports.
   */
  suspend fun fetchMenuCms(
    businessId: String,
    sinceMenuCmsVersion: Long,
    includeUnchanged: Boolean,
  ): MenuCmsSyncResult =
    MenuCmsSyncResult.UnsupportedByOwner("Owner Menu CMS endpoint is not available.")

  /**
   * Downloads an Owner v6 CMS brand asset (`logo`, `cover`, or `banner`) over LAN v2.
   * Defaults to [ProductImageDownloadResult.UnsupportedByOwner] for legacy/fake transports.
   */
  suspend fun downloadCmsAsset(
    businessId: String,
    assetKey: String,
    imageId: String,
  ): ProductImageDownloadResult =
    ProductImageDownloadResult.UnsupportedByOwner("Owner CMS asset endpoint is not available.")

  /**
   * Optional scope allowing coordinated two-way sync (sales upload + catalog pull) to reuse
   * one verified encrypted session with shared monotonic sequence counters.
   */
  suspend fun <T> withSyncSession(
    businessId: String,
    block: suspend () -> T,
  ): T = block()
}

data class RemoteMenuCmsHint(
  val businessId: String,
  val menuCmsVersion: Long,
  val hasMenuCmsChanges: Boolean,
)

sealed class MenuCmsSyncResult {
  data class Updated(
    val response: com.example.data.sync.v2.SmartBusinessMenuCmsSyncResponseWireDto,
  ) : MenuCmsSyncResult()

  data class UpToDate(val menuCmsVersion: Long) : MenuCmsSyncResult()
  data class UnsupportedByOwner(val reason: String) : MenuCmsSyncResult()
  data class RecoveryInProgress(val reason: String, val retryAfterSeconds: Int = 5) : MenuCmsSyncResult()
  data class AuthFailed(val reason: String, val isPermanent: Boolean = false) : MenuCmsSyncResult()
  data class BusinessMismatch(val reason: String) : MenuCmsSyncResult()
  data class Failed(val reason: String, val retryAfterSeconds: Int? = null) : MenuCmsSyncResult()
}

/**
 * Fail-closed default transport active while the Owner API contract is pending.
 */
object UnavailableOwnerSyncTransport : OwnerSyncTransport {
  const val DEFAULT_UNAVAILABLE_REASON =
    "Owner synchronization contract is not configured yet. Offline sales remain saved safely."

  override val isConfigured: Boolean = false
  override val unavailableReason: String = DEFAULT_UNAVAILABLE_REASON

  override suspend fun uploadSale(
    businessId: String,
    connectionToken: String?,
    payload: SaleSyncPayload,
  ): SaleSyncAck = SaleSyncAck.TransientFailure(DEFAULT_UNAVAILABLE_REASON)

  override suspend fun fetchCatalog(
    businessId: String,
    connectionToken: String?,
    sinceEpochMs: Long?,
  ): CatalogSyncResult = CatalogSyncResult.Unavailable(DEFAULT_UNAVAILABLE_REASON)
}

/**
 * Bounded exponential backoff retry policy designed for lightweight, battery-friendly devices.
 * No continuous polling loops are scheduled.
 */
data class SyncRetryPolicy(
  val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
  val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
  val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
  val staleInProgressMs: Long = DEFAULT_STALE_IN_PROGRESS_MS,
  val batchSize: Int = DEFAULT_BATCH_SIZE,
) {
  /**
   * Computes bounded backoff delay in milliseconds using pure integer shifts (no floating-point math).
   */
  fun backoffDelayMs(attemptCount: Int): Long {
    if (attemptCount <= 0) return 0L
    val shift = (attemptCount - 1).coerceIn(0, 10)
    val multiplier = 1L shl shift
    val raw = if (baseBackoffMs > Long.MAX_VALUE / multiplier) maxBackoffMs else baseBackoffMs * multiplier
    return raw.coerceAtMost(maxBackoffMs)
  }

  fun isRetryAllowed(attemptCount: Int): Boolean = attemptCount < maxAttempts

  fun isEligibleForRetryNow(
    attemptCount: Int,
    lastUpdatedAtEpochMs: Long,
    nowEpochMs: Long,
  ): Boolean {
    if (!isRetryAllowed(attemptCount)) return false
    if (nowEpochMs < lastUpdatedAtEpochMs) return true
    val elapsed = nowEpochMs - lastUpdatedAtEpochMs
    return elapsed >= backoffDelayMs(attemptCount)
  }

  /**
   * Durable eventual retry gate for transient network/recovery failures.
   * Applies the same capped exponential backoff (`baseBackoffMs .. maxBackoffMs`) without
   * permanently stranding valid unsynced sales after [maxAttempts] transient failures.
   */
  fun isEligibleForEventualRetryNow(
    attemptCount: Int,
    lastUpdatedAtEpochMs: Long,
    nowEpochMs: Long,
  ): Boolean {
    if (nowEpochMs < lastUpdatedAtEpochMs) return true
    val elapsed = nowEpochMs - lastUpdatedAtEpochMs
    return elapsed >= backoffDelayMs(attemptCount)
  }

  companion object {
    const val DEFAULT_MAX_ATTEMPTS = 5
    const val DEFAULT_BASE_BACKOFF_MS = 30_000L // 30 seconds
    const val DEFAULT_MAX_BACKOFF_MS = 900_000L // 15 minutes
    const val DEFAULT_STALE_IN_PROGRESS_MS = 120_000L // 2 minutes
    const val DEFAULT_BATCH_SIZE = 20
  }
}

/**
 * Lightweight aggregate snapshot of outbox records for the active business.
 */
data class SyncCountsSnapshot(
  val pendingCount: Int = 0,
  val inProgressCount: Int = 0,
  val syncedCount: Int = 0,
  val failedCount: Int = 0,
  val blockedDebugCount: Int = 0,
) {
  val totalQueueCount: Int get() = pendingCount + inProgressCount + failedCount
}

/**
 * Explicit catalog sync display state for the Sync tab.
 */
enum class CatalogSyncDisplayState(val displayLabel: String) {
  UNAVAILABLE("Owner Contract Pending"),
  NOT_SYNCED("Not Synced Yet"),
  SYNCING("Syncing Catalog"),
  SYNCED("Up to Date"),
  FAILED("Catalog Sync Failed"),
  BLOCKED_DEBUG("Debug Preview (Local Only)"),
}

/**
 * Explicit result returned by a manual sync or retry execution.
 */
sealed class SyncRunResult {
  data class Completed(
    val acceptedCount: Int,
    val duplicateAcceptedCount: Int,
    val catalogUpdatedCount: Int,
    val syncedAtEpochMs: Long,
  ) : SyncRunResult()

  data class PartialFailure(
    val acceptedCount: Int,
    val failedCount: Int,
    val rejectedCount: Int,
    val message: String,
    val retryAfterSeconds: Int? = null,
    val isRecoveryInProgress: Boolean = false,
  ) : SyncRunResult()

  data class Unavailable(
    val reason: String,
    val retryAfterSeconds: Int? = null,
    val isRecoveryInProgress: Boolean = false,
  ) : SyncRunResult()

  data class AuthRequired(val reason: String) : SyncRunResult()

  data class BusinessVerificationFailed(val reason: String) : SyncRunResult()

  data class BlockedDebugSession(val reason: String) : SyncRunResult()

  data object AlreadyRunning : SyncRunResult()
}

/**
 * Explicit state-transition guard for outbox rows and sale sync eligibility.
 * Guarantees debug preview records and finalized non-eligible sales never enter the Owner upload path.
 */
object SyncStateTransitionGuard {
  private val uploadableSaleStatuses: Set<SaleStatus> = setOf(
    SaleStatus.PENDING_OWNER_SYNC,
  )

  private val allowedOutboxTransitions: Map<SyncOutboxStatus, Set<SyncOutboxStatus>> = mapOf(
    SyncOutboxStatus.PENDING to setOf(SyncOutboxStatus.IN_PROGRESS, SyncOutboxStatus.FAILED),
    SyncOutboxStatus.IN_PROGRESS to setOf(
      SyncOutboxStatus.SYNCED,
      SyncOutboxStatus.FAILED,
      SyncOutboxStatus.PENDING,
    ),
    SyncOutboxStatus.FAILED to setOf(SyncOutboxStatus.PENDING, SyncOutboxStatus.IN_PROGRESS),
    SyncOutboxStatus.SYNCED to emptySet(),
    SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW to emptySet(),
  )

  fun canTransitionOutbox(from: SyncOutboxStatus, to: SyncOutboxStatus): Boolean =
    from == to || allowedOutboxTransitions[from]?.contains(to) == true

  fun isSaleEligibleForUpload(saleStatus: SaleStatus, syncStatus: SyncOutboxStatus): Boolean =
    saleStatus in uploadableSaleStatuses &&
      syncStatus != SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW &&
      syncStatus != SyncOutboxStatus.SYNCED &&
      syncStatus != SyncOutboxStatus.IN_PROGRESS
}
