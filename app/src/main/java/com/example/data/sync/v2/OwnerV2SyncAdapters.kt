package com.example.data.sync.v2

import com.example.domain.catalog.CatalogCategory
import com.example.domain.catalog.CatalogProduct
import com.example.domain.finance.AuthoritativeFinancialConfig
import com.example.domain.finance.TaxConfiguration
import com.example.domain.payment.PaymentMethod
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncPayload
import com.example.domain.sync.CatalogSyncResult
import com.example.domain.sync.OwnerPairingGateway
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingRequest
import com.example.domain.sync.OwnerPairingResult
import com.example.domain.sync.OwnerPaymentMethodCodec
import com.example.domain.sync.OwnerSyncTransport
import com.example.domain.sync.ProductImageDescriptor
import com.example.domain.sync.ProductImageDownloadResult
import com.example.domain.sync.SaleSyncAck
import com.example.domain.sync.SaleSyncPayload
import com.example.domain.sync.SyncedDiningTable
import java.math.BigDecimal
import java.util.Locale

/**
 * Production Owner LAN v2 implementation of [OwnerPairingGateway].
 *
 * Implements:
 * - QR URI (`kurtjumbo://pair?...`) & manual pairing field validation
 * - Conflict detection before replacing an already-pinned Owner/business
 * - Encrypted `/api/v2/register/complete` registration with one-time token or PIN
 * - Honest `APPROVED`, `PENDING_APPROVAL`, `REVOKED`, and `REJECTED` handling
 * - Immediate wiping of one-time `pairingToken` once the Owner server replies
 */
class LanV2OwnerPairingGateway(
  private val identityStore: OwnerV2IdentityStore,
  private val client: OwnerV2LanClient,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : OwnerPairingGateway {

  override val isContractConfigured: Boolean = true
  override val unavailableContractReason: String? = null

  override suspend fun pair(request: OwnerPairingRequest): OwnerPairingResult {
    val existing = when (val loadState = identityStore.loadConfigResult()) {
      is IdentityLoadState.Ready -> loadState.config
      IdentityLoadState.Empty -> OwnerV2ConnectionConfig()
      is IdentityLoadState.TemporarilyUnavailable ->
        return OwnerPairingResult.Unavailable(loadState.reason)
      is IdentityLoadState.PermanentlyInvalidated ->
        return OwnerPairingResult.Rejected(loadState.reason)
    }
    val parsed = when (val p = OwnerV2QrPairing.parsePairingPayload(request.pairingPayload)) {
      is OwnerV2PairingParseResult.Invalid -> return OwnerPairingResult.Rejected(p.reason)
      is OwnerV2PairingParseResult.ConflictExistingOwner -> p
      is OwnerV2PairingParseResult.Valid -> OwnerV2QrPairing.validate(p.data, existingConfig = existing)
    }

    val data = when (parsed) {
      is OwnerV2PairingParseResult.Valid -> parsed.data
      is OwnerV2PairingParseResult.ConflictExistingOwner -> {
        return OwnerPairingResult.Conflict(
          existingBusinessId = parsed.existingBusinessId,
          incomingBusinessId = parsed.incomingBusinessId,
          message = "This cashier is already paired with another Owner/business. Replacing it requires confirmation.",
        )
      }
      is OwnerV2PairingParseResult.Invalid -> return OwnerPairingResult.Rejected(parsed.reason)
    }

    val sessionBiz = request.activeSession.businessId?.trim().orEmpty()
    if (sessionBiz.isBlank()) {
      return OwnerPairingResult.BusinessVerificationFailed(
        "Active cashier session is missing a verified business ID.",
      )
    }
    if (!LanV2SecureChannel.areBusinessIdsEqual(sessionBiz, data.businessId)) {
      return OwnerPairingResult.BusinessVerificationFailed(
        "Owner QR business ID (${data.businessId}) does not match active cashier business ($sessionBiz).",
      )
    }

    val deviceId = identityStore.getOrCreateDeviceId()
    // Atomically save pinned target configuration prior to registration (token wiped after server reply).
    identityStore.updateConfig { current ->
      OwnerV2ConnectionConfig(
        deviceId = current.deviceId.ifBlank { deviceId },
        ownerHost = data.host,
        ownerPort = data.port,
        businessId = data.businessId,
        businessName = data.deviceName,
        trustedOwnerPublicKey = data.publicKey,
        pendingPairingToken = data.effectivePairingNonce,
        deviceStatus = OwnerV2DeviceStatus.NOT_PAIRED,
        lastStatusMessage = "",
        lastPairedAtEpochMs = current.lastPairedAtEpochMs,
        nextTxSequenceNumber = current.nextTxSequenceNumber,
        pendingSaleSequences = current.pendingSaleSequences,
      )
    }

    val cashierName = request.activeSession.displayName.trim().ifBlank { request.activeSession.cashierId }
    val regResult = client.registerDevice(
      host = data.host,
      port = data.port,
      businessId = data.businessId,
      trustedOwnerPublicKey = data.publicKey,
      cashierName = cashierName,
      pairingNonce = data.effectivePairingNonce,
      manualPin = data.manualPin,
    )

    return when (regResult) {
      is OwnerV2CallResult.Success -> {
        val outcome = regResult.value
        val now = clockMs()
        val finalBizName = outcome.businessName.ifBlank { data.deviceName }
        // Reload latest identity config atomically so concurrent sequence reservations are never lost.
        identityStore.updateConfig { current ->
          OwnerV2ConnectionConfig(
            deviceId = current.deviceId.ifBlank { deviceId },
            ownerHost = data.host,
            ownerPort = data.port,
            businessId = outcome.businessId,
            businessName = finalBizName,
            trustedOwnerPublicKey = data.publicKey,
            pendingPairingToken = "",
            deviceStatus = outcome.deviceStatus,
            lastStatusMessage = outcome.message,
            lastPairedAtEpochMs = if (outcome.deviceStatus == OwnerV2DeviceStatus.APPROVED) {
              now
            } else {
              current.lastPairedAtEpochMs
            },
            nextTxSequenceNumber = current.nextTxSequenceNumber,
            pendingSaleSequences = current.pendingSaleSequences,
          )
        }
        when (outcome.deviceStatus) {
          OwnerV2DeviceStatus.APPROVED -> OwnerPairingResult.Paired(
            pairingRecord = buildVerifiedRecord(
              businessId = outcome.businessId,
              businessName = finalBizName,
              trustedOwnerPublicKey = data.publicKey,
              nowEpochMs = now,
            ),
            connectionToken = "lan_v2_${LanV2SecureChannel.computeKeyThumbprint(data.publicKey)}",
          )
          OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerPairingResult.PendingApproval(
            statusMessage = outcome.message,
            businessId = outcome.businessId,
            businessName = finalBizName,
          )
          OwnerV2DeviceStatus.REVOKED -> OwnerPairingResult.Rejected(
            "Device is revoked by Owner. Ask the Owner to re-authorize this cashier device.",
          )
          OwnerV2DeviceStatus.REJECTED,
          OwnerV2DeviceStatus.NOT_PAIRED,
          -> OwnerPairingResult.Rejected(outcome.message)
        }
      }

      is OwnerV2CallResult.IdentityMismatch -> {
        saveStatus(OwnerV2DeviceStatus.REJECTED, regResult.message)
        OwnerPairingResult.BusinessVerificationFailed(regResult.message)
      }

      is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
        saveStatus(OwnerV2DeviceStatus.REJECTED, regResult.message)
        OwnerPairingResult.Rejected(regResult.message)
      }

      is OwnerV2CallResult.AuthOrApprovalError -> {
        val status = regResult.status ?: OwnerV2DeviceStatus.REJECTED
        saveStatus(status, regResult.message)
        OwnerPairingResult.Rejected(regResult.message)
      }

      is OwnerV2CallResult.HttpApiError -> {
        saveStatus(OwnerV2DeviceStatus.NOT_PAIRED, regResult.message)
        OwnerPairingResult.Unavailable(regResult.message)
      }

      is OwnerV2CallResult.NetworkError -> {
        saveStatus(OwnerV2DeviceStatus.NOT_PAIRED, regResult.message)
        OwnerPairingResult.Unavailable(regResult.message)
      }
    }
  }

  override suspend fun verifyConnection(
    pairingRecord: OwnerPairingRecord,
    connectionToken: String?,
    nowEpochMs: Long,
  ): OwnerPairingResult {
    val cfg = identityStore.loadConfig()
    if (!cfg.hasPinnedOwner) {
      return OwnerPairingResult.Unavailable("No Owner LAN v2 pairing configuration stored.")
    }
    return when (
      val sessionRes = client.establishSession(
        host = cfg.ownerHost,
        port = cfg.ownerPort,
        businessId = cfg.businessId,
        trustedOwnerPublicKey = cfg.trustedOwnerPublicKey,
      )
    ) {
      is OwnerV2CallResult.Success -> sessionRes.value.use {
        val updated = identityStore.updateConfig { latest ->
          latest.copy(
            deviceStatus = OwnerV2DeviceStatus.APPROVED,
            lastStatusMessage = "Connected over encrypted LAN v2.",
            lastPairedAtEpochMs = nowEpochMs,
          )
        }
        OwnerPairingResult.Paired(
          pairingRecord = buildVerifiedRecord(
            businessId = updated.businessId.ifBlank { cfg.businessId },
            businessName = updated.businessName.ifBlank { cfg.businessName },
            trustedOwnerPublicKey = updated.trustedOwnerPublicKey.ifBlank { cfg.trustedOwnerPublicKey },
            nowEpochMs = nowEpochMs,
          ),
          connectionToken = connectionToken
            ?: "lan_v2_${LanV2SecureChannel.computeKeyThumbprint(updated.trustedOwnerPublicKey.ifBlank { cfg.trustedOwnerPublicKey })}",
        )
      }

      is OwnerV2CallResult.AuthOrApprovalError -> {
        val updated = identityStore.updateConfig { latest ->
          val newStatus = when (sessionRes.status) {
            OwnerV2DeviceStatus.REVOKED -> OwnerV2DeviceStatus.REVOKED
            OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerV2DeviceStatus.PENDING_APPROVAL
            else -> latest.deviceStatus
          }
          latest.copy(deviceStatus = newStatus, lastStatusMessage = sessionRes.message)
        }
        when (updated.deviceStatus) {
          OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerPairingResult.PendingApproval(
            statusMessage = sessionRes.message,
            businessId = updated.businessId.ifBlank { cfg.businessId },
            businessName = updated.businessName.ifBlank { cfg.businessName },
          )
          OwnerV2DeviceStatus.REVOKED -> OwnerPairingResult.Rejected(
            "Device was revoked by Owner. Ask the Owner to approve or re-pair this device.",
          )
          else -> OwnerPairingResult.AuthExpired(sessionRes.message)
        }
      }

      is OwnerV2CallResult.IdentityMismatch -> {
        identityStore.updateConfig { latest -> latest.copy(lastStatusMessage = sessionRes.message) }
        OwnerPairingResult.BusinessVerificationFailed(sessionRes.message)
      }

      is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
        identityStore.updateConfig { latest -> latest.copy(lastStatusMessage = sessionRes.message) }
        OwnerPairingResult.Rejected(sessionRes.message)
      }

      is OwnerV2CallResult.HttpApiError -> {
        OwnerPairingResult.Unavailable(sessionRes.message)
      }

      is OwnerV2CallResult.NetworkError -> {
        OwnerPairingResult.Unavailable(sessionRes.message)
      }
    }
  }

  override suspend fun unpair(
    pairingRecord: OwnerPairingRecord,
    connectionToken: String?,
  ) {
    identityStore.clearPairing()
  }

  private fun saveStatus(status: OwnerV2DeviceStatus, message: String) {
    identityStore.updateConfig { latest ->
      latest.copy(
        deviceStatus = status,
        lastStatusMessage = message.take(200),
        pendingPairingToken = "",
      )
    }
  }

  private fun buildVerifiedRecord(
    businessId: String,
    businessName: String,
    trustedOwnerPublicKey: String,
    nowEpochMs: Long,
  ): OwnerPairingRecord = OwnerPairingRecord(
    pairedBusinessId = businessId,
    pairedBusinessName = businessName.ifBlank { null },
    pairedOwnerId = "owner_${LanV2SecureChannel.computeKeyThumbprint(trustedOwnerPublicKey)}",
    pairedAtEpochMs = nowEpochMs,
    lastVerifiedEpochMs = nowEpochMs,
    expiresAtEpochMs = null,
    verificationStatus = BusinessVerificationStatus.VERIFIED,
    isRevoked = false,
  )
}

/**
 * Production Owner LAN v2 implementation of [OwnerSyncTransport].
 *
 * Guarantees:
 * - Single ephemeral ECDH-P256 / HKDF-SHA256 / AES-256-GCM session per batch or catalog sync
 * - Exact canonical `%.4f` SHA-256 checksum & `batchDigest` signed by Cashier EC identity key
 * - Sets wire `cashierId = deviceId` to satisfy Owner's strict `SPOOFED_IDENTITY` rule while
 *   keeping `cashierName` set to the real cashier name and local Room `sales.cashierId` untouched
 * - Maps payment methods via [OwnerPaymentMethodCodec] (fails closed on unmapped methods)
 * - Uses `BigDecimal` conversion between Cashier integer minor units and Owner decimal wire fields
 * - Never fabricates `ownerReference` (absent from Owner v2 push response)
 */
class LanV2OwnerSyncTransport(
  private val identityStore: OwnerV2IdentityStore,
  private val client: OwnerV2LanClient,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val endpointResolver: OwnerV2EndpointResolver? = null,
  private val diagnostics: OwnerV2SyncDiagnostics = OwnerV2SyncDiagnostics.default,
  private val catalogVersionStore: OwnerV2CatalogVersionStore = InMemoryOwnerV2CatalogVersionStore(),
  private val productCategoryIdLookup: suspend (businessId: String, productIds: Collection<String>) -> Map<String, String> = { _, _ -> emptyMap() },
  private val includeQrSecrets: Boolean = true,
  private val needsTablesRefresh: suspend (businessId: String) -> Boolean = { false },
) : OwnerSyncTransport {

  override val isConfigured: Boolean = true
  override val unavailableReason: String? = null

  private val scopedLock = Any()
  private val refreshLock = Any()
  @Volatile
  private var inScopedSync: Boolean = false
  private var scopedSession: OwnerV2Session? = null
  private val latestMenuCmsHintByBiz = java.util.concurrent.ConcurrentHashMap<String, com.example.domain.sync.RemoteMenuCmsHint>()

  override suspend fun <T> withSyncSession(
    businessId: String,
    block: suspend () -> T,
  ): T {
    synchronized(scopedLock) {
      inScopedSync = true
    }
    return try {
      block()
    } finally {
      closeScopedSession()
      synchronized(scopedLock) {
        inScopedSync = false
      }
    }
  }

  private fun closeScopedSession() {
    val toClose = synchronized(scopedLock) {
      val s = scopedSession
      scopedSession = null
      s
    }
    toClose?.close()
  }

  private fun getReusableScopedSession(cfg: OwnerV2ConnectionConfig): OwnerV2Session? {
    val now = client.adjustedClockMs()
    val candidate = synchronized(scopedLock) {
      if (!inScopedSync) return@synchronized null
      val s = scopedSession ?: return@synchronized null
      if (s.isClosed ||
        s.isExpired(now) ||
        s.host != cfg.ownerHost ||
        s.port != cfg.ownerPort ||
        !LanV2SecureChannel.areBusinessIdsEqual(s.businessId, cfg.businessId) ||
        !LanV2SecureChannel.arePublicKeysEqual(s.trustedOwnerPublicKey, cfg.trustedOwnerPublicKey)
      ) {
        s.close()
        scopedSession = null
        null
      } else {
        s
      }
    } ?: return null

    // Proactively refresh before expiry or when Owner recommended rotation.
    // Serialize refreshes under refreshLock so concurrent callers never race on the same session.
    if (candidate.shouldRefresh(now)) {
      return synchronized(refreshLock) {
        val latest = synchronized(scopedLock) {
          if (!inScopedSync) null else scopedSession
        }
        if (latest != null && latest !== candidate && !latest.isClosed && !latest.shouldRefresh(client.adjustedClockMs())) {
          return@synchronized latest
        }
        val toRefresh = latest?.takeIf { !it.isClosed } ?: candidate
        if (toRefresh.isClosed) return@synchronized null
        when (val refreshed = client.refreshSession(toRefresh)) {
          is OwnerV2CallResult.Success -> {
            diagnostics.record(
              SyncDiagnosticStage.DEVICE_SESSION_STATE,
              true,
              "Proactively rotated LAN v2 session with fresh ECDH keys before expiry.",
            )
            synchronized(scopedLock) {
              if (inScopedSync) {
                scopedSession = refreshed.value
                refreshed.value
              } else {
                refreshed.value.close()
                null
              }
            }
          }
          else -> {
            // Close old session safely; caller falls back to fresh handshake without clearing pairing.
            diagnostics.record(
              SyncDiagnosticStage.DEVICE_SESSION_STATE,
              false,
              "Session refresh failed; falling back to fresh LAN v2 handshake.",
            )
            synchronized(scopedLock) {
              if (scopedSession === toRefresh) scopedSession = null
            }
            toRefresh.close()
            null
          }
        }
      }
    }
    return candidate
  }

  private fun storeScopedSessionIfActive(session: OwnerV2Session): Boolean = synchronized(scopedLock) {
    if (inScopedSync) {
      if (scopedSession !== session) {
        scopedSession?.close()
        scopedSession = session
      }
      true
    } else {
      false
    }
  }

  private suspend fun acquireSessionWithDiscovery(
    cfg: OwnerV2ConnectionConfig,
  ): Pair<OwnerV2Session?, OwnerV2CallResult<OwnerV2Session>?> {
    getReusableScopedSession(cfg)?.let { return it to null }

    diagnostics.record(
      SyncDiagnosticStage.DEVICE_SESSION_STATE,
      true,
      "Opening LAN v2 session for device=${cfg.deviceId.take(8)} status=${cfg.deviceStatus}",
    )

    val initialRes = client.establishSession(
      host = cfg.ownerHost,
      port = cfg.ownerPort,
      businessId = cfg.businessId,
      trustedOwnerPublicKey = cfg.trustedOwnerPublicKey,
    )
    if (initialRes is OwnerV2CallResult.Success) {
      diagnostics.record(
        SyncDiagnosticStage.DISCOVERY_ADDRESS,
        true,
        "Connected to pinned Owner at ${cfg.ownerHost}:${cfg.ownerPort}",
      )
      storeScopedSessionIfActive(initialRes.value)
      return initialRes.value to null
    }
    if (initialRes !is OwnerV2CallResult.NetworkError || endpointResolver == null) {
      return null to initialRes
    }

    val resolved = endpointResolver.resolveOwnerEndpoint(cfg) ?: return null to initialRes
    val latestCfg = identityStore.loadConfig()
    if (!LanV2SecureChannel.areBusinessIdsEqual(latestCfg.businessId, cfg.businessId) ||
      !LanV2SecureChannel.arePublicKeysEqual(latestCfg.trustedOwnerPublicKey, cfg.trustedOwnerPublicKey)
    ) {
      return null to OwnerV2CallResult.IdentityMismatch("Pinned Owner identity changed during discovery.")
    }
    if (resolved.host == cfg.ownerHost && resolved.port == cfg.ownerPort) {
      return null to initialRes
    }

    val retryRes = client.establishSession(
      host = resolved.host,
      port = resolved.port,
      businessId = cfg.businessId,
      trustedOwnerPublicKey = cfg.trustedOwnerPublicKey,
    )
    return if (retryRes is OwnerV2CallResult.Success) {
      storeScopedSessionIfActive(retryRes.value)
      retryRes.value to null
    } else {
      null to retryRes
    }
  }

  override suspend fun uploadSale(
    businessId: String,
    connectionToken: String?,
    payload: SaleSyncPayload,
  ): SaleSyncAck {
    val map = uploadSalesBatch(businessId, connectionToken, listOf(payload))
    return map[payload.saleId] ?: SaleSyncAck.TransientFailure("No Owner response for sale.")
  }

  override suspend fun uploadSalesBatch(
    businessId: String,
    connectionToken: String?,
    payloads: List<SaleSyncPayload>,
  ): Map<String, SaleSyncAck> {
    if (payloads.isEmpty()) return emptyMap()
    val cfg = when (val loadState = identityStore.loadConfigResult()) {
      is IdentityLoadState.Ready -> loadState.config
      IdentityLoadState.Empty -> {
        val ack = SaleSyncAck.TransientFailure("Owner LAN v2 pairing is not configured.")
        return payloads.associate { it.saleId to ack }
      }
      is IdentityLoadState.TemporarilyUnavailable -> {
        val ack = SaleSyncAck.TransientFailure(loadState.reason)
        return payloads.associate { it.saleId to ack }
      }
      is IdentityLoadState.PermanentlyInvalidated -> {
        val ack = SaleSyncAck.AuthFailed(loadState.reason)
        return payloads.associate { it.saleId to ack }
      }
    }
    if (!cfg.hasPinnedOwner) {
      val ack = SaleSyncAck.TransientFailure("Owner LAN v2 pairing is not configured.")
      return payloads.associate { it.saleId to ack }
    }
    if (!LanV2SecureChannel.areBusinessIdsEqual(cfg.businessId, businessId)) {
      val ack = SaleSyncAck.BusinessMismatch(
        "Paired Owner business does not match active cashier business.",
      )
      return payloads.associate { it.saleId to ack }
    }
    if (cfg.deviceStatus == OwnerV2DeviceStatus.REVOKED) {
      val ack = SaleSyncAck.AuthFailed("Device has been revoked by Owner.", isPermanent = true)
      return payloads.associate { it.saleId to ack }
    }
    if (cfg.deviceStatus == OwnerV2DeviceStatus.PENDING_APPROVAL) {
      val ack = SaleSyncAck.AuthFailed("Device is still awaiting Owner approval.", isPermanent = false)
      return payloads.associate { it.saleId to ack }
    }

    val results = LinkedHashMap<String, SaleSyncAck>(payloads.size)
    val preparedDrafts = ArrayList<CashierTransactionPushWireDto>(payloads.size)
    val deviceId = try {
      identityStore.getOrCreateDeviceId()
    } catch (e: OwnerV2IdentityUnavailableException) {
      val ack = if (e.state is IdentityLoadState.PermanentlyInvalidated) {
        SaleSyncAck.AuthFailed(e.message ?: "Pairing identity is unavailable.")
      } else {
        SaleSyncAck.TransientFailure(e.message ?: "Pairing identity is temporarily unavailable.")
      }
      return payloads.associate { it.saleId to ack }
    }

    // Look up authoritative local category IDs (not category name snapshots) for wire DTOs.
    val distinctProductIds = payloads.flatMap { p -> p.items.map { it.productId } }
      .filter { it.isNotBlank() }
      .distinct()
    val categoryIdByProductId = if (distinctProductIds.isNotEmpty()) {
      runCatching { productCategoryIdLookup(businessId, distinctProductIds) }.getOrDefault(emptyMap())
    } else {
      emptyMap()
    }

    // Step 1: Validate and build unsigned DTO drafts WITHOUT consuming sequence numbers.
    for (payload in payloads) {
      val converted = convertPayloadToDraftWireDto(payload, deviceId, categoryIdByProductId)
      if (converted is WireConversionResult.Ok) {
        preparedDrafts.add(converted.dto)
      } else if (converted is WireConversionResult.Rejected) {
        results[payload.saleId] = SaleSyncAck.Rejected(
          reason = converted.reason,
          code = converted.code,
        )
      }
    }

    if (preparedDrafts.isEmpty()) return results

    // Step 2: Acquire encrypted session BEFORE reserving sequence numbers so offline retries
    // or failed handshakes never consume sequences.
    val (sessionOrNull, sessionErr) = acquireSessionWithDiscovery(cfg)
    var session = sessionOrNull ?: when (sessionErr) {
      is OwnerV2CallResult.AuthOrApprovalError -> {
        handleSessionAuthFailure(cfg, sessionErr)
        val isPerm = sessionErr.status == OwnerV2DeviceStatus.REVOKED
        val ack = SaleSyncAck.AuthFailed(sessionErr.message, isPermanent = isPerm)
        for (draft in preparedDrafts) results[draft.id] = ack
        return results
      }
      is OwnerV2CallResult.IdentityMismatch -> {
        val ack = SaleSyncAck.BusinessMismatch(sessionErr.message)
        for (draft in preparedDrafts) results[draft.id] = ack
        return results
      }
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
        val ack = SaleSyncAck.Rejected(sessionErr.message, code = "PROTOCOL_DOWNGRADE_BLOCKED")
        for (draft in preparedDrafts) results[draft.id] = ack
        return results
      }
      is OwnerV2CallResult.HttpApiError -> {
        val isRecovery = sessionErr.httpCode == 503 || sessionErr.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS
        val ack = SaleSyncAck.TransientFailure(
          reason = sessionErr.message,
          retryAfterSeconds = sessionErr.retryAfterSeconds,
          isRecoveryInProgress = isRecovery,
        )
        for (draft in preparedDrafts) results[draft.id] = ack
        return results
      }
      is OwnerV2CallResult.NetworkError -> {
        val ack = SaleSyncAck.TransientFailure(
          reason = sessionErr.message,
          retryAfterSeconds = sessionErr.retryAfterSeconds,
        )
        for (draft in preparedDrafts) results[draft.id] = ack
        return results
      }
      else -> {
        val ack = SaleSyncAck.TransientFailure("Unable to establish LAN v2 session.")
        for (draft in preparedDrafts) results[draft.id] = ack
        return results
      }
    }

    val ownsSession = synchronized(scopedLock) { scopedSession !== session }

    // Step 3: Atomically reserve monotonic sequences right before transmission, reusing any
    // previously reserved sequence for the same saleId across retries/process death.
    val reservedSequences = try {
      identityStore.reserveSequenceForSales(preparedDrafts.map { it.id })
    } catch (e: OwnerV2IdentityUnavailableException) {
      if (ownsSession) session.close()
      val ack = if (e.state is IdentityLoadState.PermanentlyInvalidated) {
        SaleSyncAck.AuthFailed(e.message ?: "Unable to reserve transaction sequence.")
      } else {
        SaleSyncAck.TransientFailure(e.message ?: "Unable to reserve transaction sequence.")
      }
      for (draft in preparedDrafts) results[draft.id] = ack
      return results
    }

    val wireTransactions = preparedDrafts.map { draft ->
      val seq = reservedSequences[draft.id] ?: error("Missing reserved sequence for sale ${draft.id}")
      val sequenced = draft.copy(sequenceNumber = seq)
      sequenced.copy(checksum = LanV2SecureChannel.computeTransactionChecksum(sequenced))
    }

    val batchCashierName = payloads.firstOrNull { it.cashierDisplayName.isNotBlank() }
      ?.cashierDisplayName?.trim()
      ?: "Cashier"

    val uploadState = SessionHolder(session, ownsSession)
    return try {
      uploadChunkWith413Split(
        cfg = cfg,
        holder = uploadState,
        batchCashierName = batchCashierName,
        chunk = wireTransactions,
        results = results,
      )
      results
    } finally {
      if (uploadState.ownsSession) {
        uploadState.session.close()
        uploadState.ownsSession = false
      }
    }
  }

  private class SessionHolder(
    var session: OwnerV2Session,
    var ownsSession: Boolean,
  )

  private fun isRetryableSessionExpired(err: OwnerV2CallResult.AuthOrApprovalError): Boolean =
    err.status == null && (
      err.rehandshakeRequired ||
        err.errorCode == OwnerV2ErrorCodes.REAUTH_REQUIRED ||
        err.errorCode == OwnerV2ErrorCodes.REFRESH_REPLAY_DETECTED ||
        (err.httpCode == 401 &&
          (err.errorCode == null || err.errorCode == OwnerV2ErrorCodes.SESSION_EXPIRED))
      )

  private sealed class SplitOutcome {
    data object Continue : SplitOutcome()
    data class StopBatch(val ack: SaleSyncAck) : SplitOutcome()
  }

  private fun mapSessionAcquireFailureToAck(
    cfg: OwnerV2ConnectionConfig,
    sessionErr: OwnerV2CallResult<OwnerV2Session>?,
  ): SaleSyncAck = when (sessionErr) {
    is OwnerV2CallResult.AuthOrApprovalError -> {
      handleSessionAuthFailure(cfg, sessionErr)
      SaleSyncAck.AuthFailed(
        sessionErr.message,
        isPermanent = sessionErr.status == OwnerV2DeviceStatus.REVOKED,
      )
    }
    is OwnerV2CallResult.IdentityMismatch -> SaleSyncAck.BusinessMismatch(sessionErr.message)
    is OwnerV2CallResult.ProtocolDowngradeBlocked ->
      SaleSyncAck.Rejected(sessionErr.message, code = "PROTOCOL_DOWNGRADE_BLOCKED")
    is OwnerV2CallResult.HttpApiError -> {
      val isRecovery = sessionErr.httpCode == 503 || sessionErr.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS
      SaleSyncAck.TransientFailure(
        reason = sessionErr.message,
        retryAfterSeconds = sessionErr.retryAfterSeconds,
        isRecoveryInProgress = isRecovery,
      )
    }
    is OwnerV2CallResult.NetworkError -> SaleSyncAck.TransientFailure(
      reason = sessionErr.message,
      retryAfterSeconds = sessionErr.retryAfterSeconds,
    )
    else -> SaleSyncAck.TransientFailure("Unable to establish LAN v2 session.")
  }

  private suspend fun uploadChunkWith413Split(
    cfg: OwnerV2ConnectionConfig,
    holder: SessionHolder,
    batchCashierName: String,
    chunk: List<CashierTransactionPushWireDto>,
    results: MutableMap<String, SaleSyncAck>,
  ): SplitOutcome {
    if (chunk.isEmpty()) return SplitOutcome.Continue

    // Never transmit over a closed session (e.g., after a sibling split chunk encountered a network error).
    if (holder.session.isClosed) {
      val (fresh, freshErr) = acquireSessionWithDiscovery(cfg)
      if (fresh == null) {
        val ack = mapSessionAcquireFailureToAck(cfg, freshErr)
        for (tx in chunk) results[tx.id] = ack
        return SplitOutcome.StopBatch(ack)
      }
      holder.session = fresh
      holder.ownsSession = synchronized(scopedLock) { scopedSession !== fresh }
    }

    var pushRes = client.pushTransactions(
      session = holder.session,
      cashierName = batchCashierName,
      transactions = chunk,
    )
    // Retry once with a fresh handshake strictly on expired/stale session 401 (never on clock skew or revocation).
    if (pushRes is OwnerV2CallResult.AuthOrApprovalError && isRetryableSessionExpired(pushRes)) {
      if (!holder.ownsSession) closeScopedSession() else holder.session.close()
      holder.ownsSession = false
      val (refreshed, _) = acquireSessionWithDiscovery(cfg)
      if (refreshed != null) {
        holder.session = refreshed
        holder.ownsSession = synchronized(scopedLock) { scopedSession !== refreshed }
        pushRes = client.pushTransactions(
          session = holder.session,
          cashierName = batchCashierName,
          transactions = chunk,
        )
      }
    }
    return when (pushRes) {
      is OwnerV2CallResult.Success -> {
        val resp = pushRes.value
        val ackTime = if (resp.serverTimestamp > 0L) resp.serverTimestamp else clockMs()
        val ackSet = resp.acknowledgedIds.toSet()
        val rejSet = resp.rejectedIds.toSet()
        val reasonByTx = resp.rejectedReasons.associateBy { it.transactionId }
        val terminalIds = ArrayList<String>(chunk.size)

        for (tx in chunk) {
          when {
            tx.id in ackSet -> {
              terminalIds.add(tx.id)
              // Owner v2 PushTransactionsResponse does not include a per-transaction ownerReference.
              results[tx.id] = SaleSyncAck.Accepted(
                ownerReference = null,
                acceptedAtEpochMs = ackTime,
              )
            }
            tx.id in rejSet || reasonByTx.containsKey(tx.id) -> {
              terminalIds.add(tx.id)
              val info = reasonByTx[tx.id]
              val msg = info?.reasonMessage?.takeIf { it.isNotBlank() }
                ?: resp.message.ifBlank { "Rejected by Owner server." }
              results[tx.id] = SaleSyncAck.Rejected(
                reason = msg,
                code = info?.reasonCode?.takeIf { it.isNotBlank() } ?: "OWNER_REJECTED",
              )
            }
            else -> {
              results[tx.id] = SaleSyncAck.TransientFailure(
                resp.message.ifBlank { "Owner did not acknowledge this transaction." },
              )
            }
          }
        }
        // Release only terminal saleIds; unacknowledged sales keep their reserved sequence.
        if (terminalIds.isNotEmpty()) {
          runCatching { identityStore.releaseSequenceForSales(terminalIds) }
        }
        SplitOutcome.Continue
      }

      is OwnerV2CallResult.HttpApiError -> {
        // Safe HTTP 413 batch splitting: preserve reserved sequence numbers and never drop queued sales.
        if (pushRes.httpCode == 413 && chunk.size > 1) {
          val mid = chunk.size / 2
          diagnostics.record(
            SyncDiagnosticStage.HTTP_STATUS,
            true,
            "HTTP 413 received for batch of ${chunk.size}; splitting into $mid + ${chunk.size - mid}.",
          )
          val left = chunk.subList(0, mid)
          val right = chunk.subList(mid, chunk.size)
          val leftOutcome = uploadChunkWith413Split(cfg, holder, batchCashierName, left, results)
          if (leftOutcome is SplitOutcome.StopBatch) {
            for (tx in right) results[tx.id] = leftOutcome.ack
            return leftOutcome
          }
          return uploadChunkWith413Split(cfg, holder, batchCashierName, right, results)
        }
        if (pushRes.httpCode == 413) {
          val ack = SaleSyncAck.TransientFailure(
            reason = "Single sale payload exceeds Owner 1 MiB limit. Saved locally for review.",
          )
          for (tx in chunk) results[tx.id] = ack
          return SplitOutcome.Continue
        }
        val isRecovery = pushRes.httpCode == 503 || pushRes.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS
        val ack = SaleSyncAck.TransientFailure(
          reason = pushRes.message,
          retryAfterSeconds = pushRes.retryAfterSeconds,
          isRecoveryInProgress = isRecovery,
        )
        for (tx in chunk) results[tx.id] = ack
        if (isRecovery || pushRes.httpCode == 429) {
          SplitOutcome.StopBatch(ack)
        } else {
          SplitOutcome.Continue
        }
      }

      is OwnerV2CallResult.AuthOrApprovalError -> {
        if (!holder.ownsSession) closeScopedSession() else holder.session.close()
        holder.ownsSession = false
        handleSessionAuthFailure(cfg, pushRes)
        val isPerm = pushRes.status == OwnerV2DeviceStatus.REVOKED
        val ack = SaleSyncAck.AuthFailed(pushRes.message, isPermanent = isPerm)
        for (tx in chunk) results[tx.id] = ack
        SplitOutcome.StopBatch(ack)
      }

      is OwnerV2CallResult.IdentityMismatch -> {
        if (!holder.ownsSession) closeScopedSession() else holder.session.close()
        holder.ownsSession = false
        val ack = SaleSyncAck.BusinessMismatch(pushRes.message)
        for (tx in chunk) results[tx.id] = ack
        SplitOutcome.StopBatch(ack)
      }

      is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
        if (!holder.ownsSession) closeScopedSession() else holder.session.close()
        holder.ownsSession = false
        val ack = SaleSyncAck.Rejected(pushRes.message, code = "PROTOCOL_DOWNGRADE_BLOCKED")
        for (tx in chunk) results[tx.id] = ack
        SplitOutcome.StopBatch(ack)
      }

      is OwnerV2CallResult.NetworkError -> {
        if (!holder.ownsSession) closeScopedSession() else holder.session.close()
        holder.ownsSession = false
        val ack = SaleSyncAck.TransientFailure(
          reason = pushRes.message,
          retryAfterSeconds = pushRes.retryAfterSeconds,
        )
        for (tx in chunk) results[tx.id] = ack
        SplitOutcome.Continue
      }
    }
  }

  override suspend fun fetchCatalog(
    businessId: String,
    connectionToken: String?,
    sinceEpochMs: Long?,
  ): CatalogSyncResult = fetchCatalogInternal(
    businessId = businessId,
    connectionToken = connectionToken,
    forceFullSnapshot = false,
  )

  override suspend fun forceRefreshCatalog(
    businessId: String,
    connectionToken: String?,
  ): CatalogSyncResult = fetchCatalogInternal(
    businessId = businessId,
    connectionToken = connectionToken,
    forceFullSnapshot = true,
  )

  private suspend fun fetchCatalogInternal(
    businessId: String,
    connectionToken: String?,
    forceFullSnapshot: Boolean,
  ): CatalogSyncResult {
    val cfg = when (val loadState = identityStore.loadConfigResult()) {
      is IdentityLoadState.Ready -> loadState.config
      IdentityLoadState.Empty ->
        return CatalogSyncResult.Unavailable("Owner LAN v2 pairing is not configured.")
      is IdentityLoadState.TemporarilyUnavailable ->
        return CatalogSyncResult.Unavailable(loadState.reason)
      is IdentityLoadState.PermanentlyInvalidated ->
        return CatalogSyncResult.AuthFailed(loadState.reason)
    }
    if (!cfg.hasPinnedOwner) {
      return CatalogSyncResult.Unavailable("Owner LAN v2 pairing is not configured.")
    }
    if (!LanV2SecureChannel.areBusinessIdsEqual(cfg.businessId, businessId)) {
      return CatalogSyncResult.BusinessMismatch(
        "Paired Owner business does not match active cashier business.",
      )
    }

    if (cfg.deviceStatus == OwnerV2DeviceStatus.REVOKED) {
      return CatalogSyncResult.AuthFailed("Device has been revoked by Owner.", isPermanent = true)
    }
    if (cfg.deviceStatus == OwnerV2DeviceStatus.PENDING_APPROVAL) {
      return CatalogSyncResult.AuthFailed("Device is still awaiting Owner approval.", isPermanent = false)
    }

    val (sessionOrNull, sessionErr) = acquireSessionWithDiscovery(cfg)
    var session = sessionOrNull ?: when (sessionErr) {
      is OwnerV2CallResult.AuthOrApprovalError -> {
        handleSessionAuthFailure(cfg, sessionErr)
        return CatalogSyncResult.AuthFailed(
          reason = sessionErr.message,
          isPermanent = sessionErr.status == OwnerV2DeviceStatus.REVOKED,
        )
      }
      is OwnerV2CallResult.HttpApiError -> {
        return if (sessionErr.httpCode == 503 || sessionErr.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS) {
          CatalogSyncResult.RecoveryInProgress(
            reason = sessionErr.message,
            retryAfterSeconds = sessionErr.retryAfterSeconds ?: OwnerV2LanClient.DEFAULT_RECOVERY_RETRY_SECONDS,
          )
        } else {
          CatalogSyncResult.Unavailable(sessionErr.message, retryAfterSeconds = sessionErr.retryAfterSeconds)
        }
      }
      is OwnerV2CallResult.IdentityMismatch -> return CatalogSyncResult.BusinessMismatch(sessionErr.message)
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return CatalogSyncResult.Failed(sessionErr.message)
      is OwnerV2CallResult.NetworkError -> return CatalogSyncResult.Unavailable(sessionErr.message, sessionErr.retryAfterSeconds)
      else -> return CatalogSyncResult.Unavailable("Unable to establish LAN v2 session.")
    }

    var ownsSession = synchronized(scopedLock) { scopedSession !== session }
    catalogVersionStore.markActiveBusiness(businessId)
    val storedVersions = catalogVersionStore.load(businessId)
    val forceTablesPull = includeQrSecrets && runCatching { needsTablesRefresh(businessId) }.getOrDefault(false)
    return try {
      // Step 1: Lightweight POST /api/v2/sync/state check (graceful fallback if older Owner omits endpoint).
      var stateRes = client.fetchSyncState(session, storedVersions)
      if (stateRes is OwnerV2CallResult.AuthOrApprovalError && isRetryableSessionExpired(stateRes)) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
          ownsSession = synchronized(scopedLock) { scopedSession !== refreshed }
          stateRes = client.fetchSyncState(session, storedVersions)
        }
      }
      when (stateRes) {
        is OwnerV2CallResult.Success -> {
          val state = stateRes.value
          if (state.recoveryInProgress) {
            return CatalogSyncResult.RecoveryInProgress(
              reason = "Owner database recovery is in progress. Sync paused temporarily.",
              retryAfterSeconds = OwnerV2LanClient.DEFAULT_RECOVERY_RETRY_SECONDS,
            )
          }
          latestMenuCmsHintByBiz[businessId.trim()] = com.example.domain.sync.RemoteMenuCmsHint(
            businessId = state.businessId,
            menuCmsVersion = state.menuCmsVersion,
            hasMenuCmsChanges = state.hasMenuCmsChanges ||
              (state.menuCmsVersion > 0L && state.menuCmsVersion != storedVersions.menuCmsVersion),
          )
          val remoteSnapshot = CatalogVersionSnapshot(
            catalogVersion = state.catalogVersion,
            productsVersion = state.productsVersion,
            categoriesVersion = state.categoriesVersion,
            imagesVersion = state.imagesVersion,
            settingsVersion = state.settingsVersion,
            updatedAtEpochMs = state.serverTimestamp,
            tablesVersion = state.tablesVersion,
            menuCmsVersion = storedVersions.menuCmsVersion,
          )
          // Short-circuit catalog pull only when catalog/tables versions match.
          // OwnerSyncEngine checks peekRemoteMenuCmsHint() even on NoChanges so CMS-only edits sync.
          val catalogMatches = storedVersions.copy(menuCmsVersion = 0L)
            .matches(remoteSnapshot.copy(menuCmsVersion = 0L))
          if (!forceFullSnapshot && !forceTablesPull && catalogMatches) {
            return CatalogSyncResult.NoChanges
          }
          // Proactively rotate session if sync/state recommended refresh.
          if (session.shouldRefresh(client.adjustedClockMs())) {
            val rotated = synchronized(refreshLock) {
              if (session.isClosed) null else client.refreshSession(session)
            }
            if (rotated is OwnerV2CallResult.Success) {
              session = rotated.value
              val stored = synchronized(scopedLock) {
                if (inScopedSync) {
                  scopedSession = rotated.value
                  true
                } else {
                  false
                }
              }
              ownsSession = !stored
            } else {
              // Refresh failed; never reuse old session. Fall back to fresh authenticated handshake.
              if (!ownsSession) closeScopedSession() else session.close()
              val (fresh, freshErr) = acquireSessionWithDiscovery(cfg)
              if (fresh == null) {
                return when (freshErr) {
                  is OwnerV2CallResult.AuthOrApprovalError -> {
                    handleSessionAuthFailure(cfg, freshErr)
                    CatalogSyncResult.AuthFailed(
                      reason = freshErr.message,
                      isPermanent = freshErr.status == OwnerV2DeviceStatus.REVOKED,
                    )
                  }
                  is OwnerV2CallResult.IdentityMismatch -> CatalogSyncResult.BusinessMismatch(freshErr.message)
                  is OwnerV2CallResult.ProtocolDowngradeBlocked -> CatalogSyncResult.Failed(freshErr.message)
                  is OwnerV2CallResult.HttpApiError -> CatalogSyncResult.Unavailable(freshErr.message, retryAfterSeconds = freshErr.retryAfterSeconds)
                  is OwnerV2CallResult.NetworkError -> CatalogSyncResult.Unavailable(freshErr.message, retryAfterSeconds = freshErr.retryAfterSeconds)
                  else -> CatalogSyncResult.Unavailable("Session refresh failed and re-handshake was unavailable.")
                }
              }
              session = fresh
              ownsSession = synchronized(scopedLock) { scopedSession !== fresh }
            }
          }
        }
        is OwnerV2CallResult.HttpApiError -> {
          if (stateRes.httpCode == 503 || stateRes.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS) {
            return CatalogSyncResult.RecoveryInProgress(
              reason = stateRes.message,
              retryAfterSeconds = stateRes.retryAfterSeconds ?: OwnerV2LanClient.DEFAULT_RECOVERY_RETRY_SECONDS,
            )
          }
          if (stateRes.httpCode == 429) {
            return CatalogSyncResult.Unavailable(stateRes.message, retryAfterSeconds = stateRes.retryAfterSeconds)
          }
          if (stateRes.httpCode == 404 || stateRes.httpCode == 405 || stateRes.httpCode == 501) {
            // Re-establish session cleanly so C2S seq stays aligned without ever reusing a GCM nonce.
            if (!ownsSession) closeScopedSession() else session.close()
            val (fresh, freshErr) = acquireSessionWithDiscovery(cfg)
            if (fresh == null) {
              return CatalogSyncResult.Unavailable(
                (freshErr as? OwnerV2CallResult.NetworkError)?.message ?: stateRes.message,
              )
            }
            session = fresh
            ownsSession = synchronized(scopedLock) { scopedSession !== fresh }
          }
        }
        is OwnerV2CallResult.AuthOrApprovalError -> {
          if (!ownsSession) closeScopedSession()
          handleSessionAuthFailure(cfg, stateRes)
          return CatalogSyncResult.AuthFailed(
            reason = stateRes.message,
            isPermanent = stateRes.status == OwnerV2DeviceStatus.REVOKED,
          )
        }
        is OwnerV2CallResult.IdentityMismatch -> {
          if (!ownsSession) closeScopedSession()
          return CatalogSyncResult.BusinessMismatch(stateRes.message)
        }
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          if (!ownsSession) closeScopedSession()
          return CatalogSyncResult.Failed(stateRes.message)
        }
        is OwnerV2CallResult.NetworkError -> {
          // HTTP 404/405/501 are returned as typed HttpApiError; NetworkError indicates transport failure.
          if (!ownsSession) closeScopedSession()
          return CatalogSyncResult.Unavailable(stateRes.message, retryAfterSeconds = stateRes.retryAfterSeconds)
        }
      }

      // Step 2: Pull catalog delta (or full snapshot when forceFullSnapshot/forceTablesPull is true).
      val sinceVersion = if (forceFullSnapshot || forceTablesPull) null else storedVersions.catalogVersion.takeIf { it > 0L }
      val includeUnchanged = forceFullSnapshot || forceTablesPull
      var res = client.fetchCatalog(
        session = session,
        sinceCatalogVersion = sinceVersion,
        includeUnchanged = includeUnchanged,
        includeQrSecrets = includeQrSecrets,
      )
      if (res is OwnerV2CallResult.AuthOrApprovalError && isRetryableSessionExpired(res)) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
          ownsSession = synchronized(scopedLock) { scopedSession !== refreshed }
          res = client.fetchCatalog(
            session = session,
            sinceCatalogVersion = sinceVersion,
            includeUnchanged = includeUnchanged,
            includeQrSecrets = includeQrSecrets,
          )
        }
      }
      when (res) {
        is OwnerV2CallResult.Success -> mapCatalogResponse(
          dto = res.value,
          expectedBusinessId = businessId,
          isIncremental = !forceFullSnapshot && !forceTablesPull && sinceVersion != null,
        )
        is OwnerV2CallResult.HttpApiError -> {
          if (res.httpCode == 503 || res.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS) {
            CatalogSyncResult.RecoveryInProgress(
              reason = res.message,
              retryAfterSeconds = res.retryAfterSeconds ?: OwnerV2LanClient.DEFAULT_RECOVERY_RETRY_SECONDS,
            )
          } else {
            CatalogSyncResult.Failed(res.message, retryAfterSeconds = res.retryAfterSeconds)
          }
        }
        is OwnerV2CallResult.AuthOrApprovalError -> {
          if (!ownsSession) closeScopedSession()
          handleSessionAuthFailure(cfg, res)
          CatalogSyncResult.AuthFailed(
            reason = res.message,
            isPermanent = res.status == OwnerV2DeviceStatus.REVOKED,
          )
        }
        is OwnerV2CallResult.IdentityMismatch -> {
          if (!ownsSession) closeScopedSession()
          CatalogSyncResult.BusinessMismatch(res.message)
        }
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          if (!ownsSession) closeScopedSession()
          CatalogSyncResult.Failed(res.message)
        }
        is OwnerV2CallResult.NetworkError -> {
          if (!ownsSession) closeScopedSession()
          CatalogSyncResult.Failed(res.message, retryAfterSeconds = res.retryAfterSeconds)
        }
      }
    } finally {
      if (ownsSession) session.close()
    }
  }

  override suspend fun downloadProductImage(
    businessId: String,
    descriptor: ProductImageDescriptor,
  ): ProductImageDownloadResult {
    val imageId = descriptor.imageId?.trim().takeIf { !it.isNullOrEmpty() }
      ?: return ProductImageDownloadResult.Rejected("Missing image ID.")
    val cfg = when (val loadState = identityStore.loadConfigResult()) {
      is IdentityLoadState.Ready -> loadState.config
      is IdentityLoadState.TemporarilyUnavailable ->
        return ProductImageDownloadResult.TransientFailure(loadState.reason)
      is IdentityLoadState.PermanentlyInvalidated ->
        return ProductImageDownloadResult.AuthFailed(loadState.reason, isPermanent = true)
      IdentityLoadState.Empty ->
        return ProductImageDownloadResult.UnsupportedByOwner("Owner LAN v2 pairing is not configured.")
    }
    if (!cfg.hasPinnedOwner || !LanV2SecureChannel.areBusinessIdsEqual(cfg.businessId, businessId)) {
      return ProductImageDownloadResult.Rejected("Paired Owner business mismatch for image transfer.")
    }
    val (sessionOrNull, sessionErr) = acquireSessionWithDiscovery(cfg)
    var session = sessionOrNull ?: when (sessionErr) {
      is OwnerV2CallResult.AuthOrApprovalError ->
        return ProductImageDownloadResult.AuthFailed(
          sessionErr.message,
          isPermanent = sessionErr.status == OwnerV2DeviceStatus.REVOKED,
        )
      is OwnerV2CallResult.HttpApiError ->
        return ProductImageDownloadResult.TransientFailure(sessionErr.message, sessionErr.retryAfterSeconds)
      is OwnerV2CallResult.NetworkError ->
        return ProductImageDownloadResult.TransientFailure(sessionErr.message, sessionErr.retryAfterSeconds)
      else ->
        return ProductImageDownloadResult.Rejected("Unable to establish session for image download.")
    }
    var ownsSession = synchronized(scopedLock) { scopedSession !== session }
    val endpoint = descriptor.endpoint?.trim()?.takeIf { it.isNotEmpty() }
      ?: OwnerV2LanClient.ENDPOINT_PRODUCT_IMAGE
    return try {
      var res = client.downloadProductImage(
        session = session,
        productId = descriptor.productId,
        imageId = imageId,
        endpointPath = endpoint,
      )
      if (res is OwnerV2CallResult.AuthOrApprovalError && isRetryableSessionExpired(res)) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
          ownsSession = synchronized(scopedLock) { scopedSession !== refreshed }
          res = client.downloadProductImage(
            session = session,
            productId = descriptor.productId,
            imageId = imageId,
            endpointPath = endpoint,
          )
        }
      }
      when (res) {
        is OwnerV2CallResult.Success -> ProductImageDownloadResult.Success(
          bytes = res.value.bytes,
          mimeType = res.value.mimeType ?: descriptor.mimeType,
          sha256 = res.value.sha256 ?: descriptor.sha256,
          version = res.value.version ?: descriptor.version,
        )
        is OwnerV2CallResult.HttpApiError -> when {
          res.httpCode == 404 && res.errorCode == OwnerV2ErrorCodes.IMAGE_REMOVED ->
            ProductImageDownloadResult.Removed(res.message)
          res.httpCode == 404 && !res.errorCode.isNullOrBlank() ->
            ProductImageDownloadResult.NotFound(res.message)
          res.httpCode == 404 || res.httpCode == 405 || res.httpCode == 501 ->
            ProductImageDownloadResult.UnsupportedByOwner(res.message)
          res.httpCode == 409 && res.errorCode == OwnerV2ErrorCodes.IMAGE_REPLACED ->
            ProductImageDownloadResult.Replaced(res.message)
          res.httpCode == 409 ->
            ProductImageDownloadResult.Replaced(res.message)
          else ->
            ProductImageDownloadResult.TransientFailure(res.message, res.retryAfterSeconds)
        }
        is OwnerV2CallResult.AuthOrApprovalError -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.AuthFailed(
            res.message,
            isPermanent = res.status == OwnerV2DeviceStatus.REVOKED,
          )
        }
        is OwnerV2CallResult.IdentityMismatch -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.Rejected(res.message)
        }
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.Rejected(res.message)
        }
        is OwnerV2CallResult.NetworkError -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.TransientFailure(res.message, res.retryAfterSeconds)
        }
      }
    } finally {
      if (ownsSession) session.close()
    }
  }

  override fun peekRemoteMenuCmsHint(businessId: String): com.example.domain.sync.RemoteMenuCmsHint? =
    latestMenuCmsHintByBiz[businessId.trim()]

  override suspend fun fetchMenuCms(
    businessId: String,
    sinceMenuCmsVersion: Long,
    includeUnchanged: Boolean,
  ): com.example.domain.sync.MenuCmsSyncResult {
    val cfg = when (val loadState = identityStore.loadConfigResult()) {
      is IdentityLoadState.Ready -> loadState.config
      IdentityLoadState.Empty ->
        return com.example.domain.sync.MenuCmsSyncResult.UnsupportedByOwner("Owner LAN v2 pairing is not configured.")
      is IdentityLoadState.TemporarilyUnavailable ->
        return com.example.domain.sync.MenuCmsSyncResult.Failed(loadState.reason)
      is IdentityLoadState.PermanentlyInvalidated ->
        return com.example.domain.sync.MenuCmsSyncResult.AuthFailed(loadState.reason, isPermanent = true)
    }
    if (!cfg.hasPinnedOwner || !LanV2SecureChannel.areBusinessIdsEqual(cfg.businessId, businessId)) {
      return com.example.domain.sync.MenuCmsSyncResult.BusinessMismatch(
        "Paired Owner business does not match active cashier business.",
      )
    }
    if (cfg.deviceStatus == OwnerV2DeviceStatus.REVOKED) {
      return com.example.domain.sync.MenuCmsSyncResult.AuthFailed("Device has been revoked by Owner.", isPermanent = true)
    }
    if (cfg.deviceStatus == OwnerV2DeviceStatus.PENDING_APPROVAL) {
      return com.example.domain.sync.MenuCmsSyncResult.AuthFailed("Device is still awaiting Owner approval.", isPermanent = false)
    }

    val (sessionOrNull, sessionErr) = acquireSessionWithDiscovery(cfg)
    var session = sessionOrNull ?: when (sessionErr) {
      is OwnerV2CallResult.AuthOrApprovalError -> {
        handleSessionAuthFailure(cfg, sessionErr)
        return com.example.domain.sync.MenuCmsSyncResult.AuthFailed(
          sessionErr.message,
          isPermanent = sessionErr.status == OwnerV2DeviceStatus.REVOKED,
        )
      }
      is OwnerV2CallResult.HttpApiError -> {
        return if (sessionErr.httpCode == 503 || sessionErr.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS) {
          com.example.domain.sync.MenuCmsSyncResult.RecoveryInProgress(
            sessionErr.message,
            retryAfterSeconds = sessionErr.retryAfterSeconds ?: OwnerV2LanClient.DEFAULT_RECOVERY_RETRY_SECONDS,
          )
        } else {
          com.example.domain.sync.MenuCmsSyncResult.Failed(sessionErr.message, sessionErr.retryAfterSeconds)
        }
      }
      is OwnerV2CallResult.IdentityMismatch ->
        return com.example.domain.sync.MenuCmsSyncResult.BusinessMismatch(sessionErr.message)
      else ->
        return com.example.domain.sync.MenuCmsSyncResult.Failed(
          (sessionErr as? OwnerV2CallResult.NetworkError)?.message ?: "Unable to establish LAN v2 session.",
        )
    }

    var ownsSession = synchronized(scopedLock) { scopedSession !== session }
    return try {
      var res = client.fetchMenuCms(
        session = session,
        sinceMenuCmsVersion = sinceMenuCmsVersion,
        includeUnchanged = includeUnchanged,
      )
      if (res is OwnerV2CallResult.AuthOrApprovalError && isRetryableSessionExpired(res)) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
          ownsSession = synchronized(scopedLock) { scopedSession !== refreshed }
          res = client.fetchMenuCms(
            session = session,
            sinceMenuCmsVersion = sinceMenuCmsVersion,
            includeUnchanged = includeUnchanged,
          )
        }
      }
      when (res) {
        is OwnerV2CallResult.Success -> {
          val dto = res.value
          if (dto.upToDate) {
            com.example.domain.sync.MenuCmsSyncResult.UpToDate(dto.menuCmsVersion)
          } else {
            com.example.domain.sync.MenuCmsSyncResult.Updated(dto)
          }
        }
        is OwnerV2CallResult.HttpApiError -> when {
          res.httpCode == 404 || res.httpCode == 405 || res.httpCode == 501 ->
            com.example.domain.sync.MenuCmsSyncResult.UnsupportedByOwner(res.message)
          res.httpCode == 503 || res.errorCode == OwnerV2ErrorCodes.RECOVERY_IN_PROGRESS ->
            com.example.domain.sync.MenuCmsSyncResult.RecoveryInProgress(
              res.message,
              retryAfterSeconds = res.retryAfterSeconds ?: OwnerV2LanClient.DEFAULT_RECOVERY_RETRY_SECONDS,
            )
          else ->
            com.example.domain.sync.MenuCmsSyncResult.Failed(res.message, res.retryAfterSeconds)
        }
        is OwnerV2CallResult.AuthOrApprovalError -> {
          if (!ownsSession) closeScopedSession()
          handleSessionAuthFailure(cfg, res)
          com.example.domain.sync.MenuCmsSyncResult.AuthFailed(
            res.message,
            isPermanent = res.status == OwnerV2DeviceStatus.REVOKED,
          )
        }
        is OwnerV2CallResult.IdentityMismatch -> {
          if (!ownsSession) closeScopedSession()
          com.example.domain.sync.MenuCmsSyncResult.BusinessMismatch(res.message)
        }
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          if (!ownsSession) closeScopedSession()
          com.example.domain.sync.MenuCmsSyncResult.Failed(res.message)
        }
        is OwnerV2CallResult.NetworkError -> {
          if (!ownsSession) closeScopedSession()
          com.example.domain.sync.MenuCmsSyncResult.Failed(res.message, res.retryAfterSeconds)
        }
      }
    } finally {
      if (ownsSession) session.close()
    }
  }

  override suspend fun downloadCmsAsset(
    businessId: String,
    assetKey: String,
    imageId: String,
  ): ProductImageDownloadResult {
    val cleanKey = assetKey.trim()
    if (!com.example.domain.qr.CmsAssetKeys.isAllowedCmsAssetKey(businessId, cleanKey)) {
      return ProductImageDownloadResult.Rejected("Rejected invalid or cross-business CMS asset key.")
    }
    val cfg = when (val loadState = identityStore.loadConfigResult()) {
      is IdentityLoadState.Ready -> loadState.config
      is IdentityLoadState.TemporarilyUnavailable ->
        return ProductImageDownloadResult.TransientFailure(loadState.reason)
      is IdentityLoadState.PermanentlyInvalidated ->
        return ProductImageDownloadResult.AuthFailed(loadState.reason, isPermanent = true)
      IdentityLoadState.Empty ->
        return ProductImageDownloadResult.UnsupportedByOwner("Owner LAN v2 pairing is not configured.")
    }
    if (!cfg.hasPinnedOwner || !LanV2SecureChannel.areBusinessIdsEqual(cfg.businessId, businessId)) {
      return ProductImageDownloadResult.Rejected("Paired Owner business mismatch for CMS asset transfer.")
    }
    val (sessionOrNull, sessionErr) = acquireSessionWithDiscovery(cfg)
    var session = sessionOrNull ?: when (sessionErr) {
      is OwnerV2CallResult.AuthOrApprovalError ->
        return ProductImageDownloadResult.AuthFailed(
          sessionErr.message,
          isPermanent = sessionErr.status == OwnerV2DeviceStatus.REVOKED,
        )
      is OwnerV2CallResult.HttpApiError ->
        return ProductImageDownloadResult.TransientFailure(sessionErr.message, sessionErr.retryAfterSeconds)
      is OwnerV2CallResult.NetworkError ->
        return ProductImageDownloadResult.TransientFailure(sessionErr.message, sessionErr.retryAfterSeconds)
      else ->
        return ProductImageDownloadResult.Rejected("Unable to establish session for CMS asset download.")
    }
    var ownsSession = synchronized(scopedLock) { scopedSession !== session }
    return try {
      var res = client.downloadCmsAsset(
        session = session,
        assetKey = cleanKey,
        imageId = imageId.trim(),
      )
      if (res is OwnerV2CallResult.AuthOrApprovalError && isRetryableSessionExpired(res)) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
          ownsSession = synchronized(scopedLock) { scopedSession !== refreshed }
          res = client.downloadCmsAsset(
            session = session,
            assetKey = cleanKey,
            imageId = imageId.trim(),
          )
        }
      }
      when (res) {
        is OwnerV2CallResult.Success -> ProductImageDownloadResult.Success(
          bytes = res.value.bytes,
          mimeType = res.value.mimeType,
          sha256 = res.value.sha256,
          version = res.value.version,
        )
        is OwnerV2CallResult.HttpApiError -> when {
          res.httpCode == 404 &&
            (res.errorCode == OwnerV2ErrorCodes.ASSET_REMOVED ||
              res.errorCode == OwnerV2ErrorCodes.IMAGE_REMOVED) ->
            ProductImageDownloadResult.Removed(res.message)
          res.httpCode == 404 && !res.errorCode.isNullOrBlank() ->
            ProductImageDownloadResult.NotFound(res.message)
          res.httpCode == 404 || res.httpCode == 405 || res.httpCode == 501 ->
            ProductImageDownloadResult.UnsupportedByOwner(res.message)
          res.httpCode == 409 ->
            ProductImageDownloadResult.Replaced(res.message)
          else ->
            ProductImageDownloadResult.TransientFailure(res.message, res.retryAfterSeconds)
        }
        is OwnerV2CallResult.AuthOrApprovalError -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.AuthFailed(
            res.message,
            isPermanent = res.status == OwnerV2DeviceStatus.REVOKED,
          )
        }
        is OwnerV2CallResult.IdentityMismatch -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.Rejected(res.message)
        }
        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.Rejected(res.message)
        }
        is OwnerV2CallResult.NetworkError -> {
          if (!ownsSession) closeScopedSession()
          ProductImageDownloadResult.TransientFailure(res.message, res.retryAfterSeconds)
        }
      }
    } finally {
      if (ownsSession) session.close()
    }
  }

  private fun mapCatalogResponse(
    dto: CatalogSyncResponseWireDto,
    expectedBusinessId: String,
    isIncremental: Boolean = false,
  ): CatalogSyncResult {
    if (!LanV2SecureChannel.areBusinessIdsEqual(expectedBusinessId, dto.businessId)) {
      return CatalogSyncResult.BusinessMismatch(
        "Catalog business ID (${dto.businessId}) does not match expected business ($expectedBusinessId).",
      )
    }
    if (dto.recoveryInProgress) {
      return CatalogSyncResult.RecoveryInProgress(
        reason = "Owner database recovery is in progress. Sync paused temporarily.",
        retryAfterSeconds = OwnerV2LanClient.DEFAULT_RECOVERY_RETRY_SECONDS,
      )
    }
    val mappedTables = ArrayList<SyncedDiningTable>(dto.tables.size)
    val seenTableIds = HashSet<String>(dto.tables.size)
    for (t in dto.tables) {
      val cleanTid = t.tableId.trim()
      if (cleanTid.isEmpty() || !seenTableIds.add(cleanTid)) {
        return CatalogSyncResult.Failed("Malformed or duplicate dining table ID received from Owner.")
      }
      val tableBiz = t.businessId?.trim().takeIf { !it.isNullOrEmpty() } ?: dto.businessId
      if (!LanV2SecureChannel.areBusinessIdsEqual(dto.businessId, tableBiz)) {
        return CatalogSyncResult.BusinessMismatch(
          "Dining table $cleanTid business ID ($tableBiz) does not match catalog business (${dto.businessId}).",
        )
      }
      if (t.displayName.isBlank()) {
        return CatalogSyncResult.Failed("Dining table $cleanTid is missing display name.")
      }
      if (t.qrVersion < 1) {
        return CatalogSyncResult.Failed("Invalid QR version for dining table $cleanTid.")
      }
      mappedTables.add(
        SyncedDiningTable(
          tableId = cleanTid,
          businessId = tableBiz,
          displayName = t.displayName.trim(),
          zoneLabel = t.zoneLabel.trim(),
          qrTokenSecret = t.qrTokenSecret?.trim()?.takeIf { it.isNotEmpty() },
          qrVersion = t.qrVersion,
          isActive = t.isActive,
          assignedWaiterId = t.assignedWaiterId?.trim()?.takeIf { it.isNotEmpty() },
          createdAtEpochMs = t.createdAtEpochMs,
          updatedAtEpochMs = t.updatedAtEpochMs,
        ),
      )
    }
    if (dto.upToDate) {
      val updatedTs = if (dto.timestamp > 0L) dto.timestamp else clockMs()
      if (dto.catalogVersion > 0L) {
        val existingMenuCmsVer = catalogVersionStore.load(dto.businessId).menuCmsVersion
        catalogVersionStore.save(
          dto.businessId,
          CatalogVersionSnapshot(
            catalogVersion = dto.catalogVersion,
            productsVersion = dto.productsVersion,
            categoriesVersion = dto.categoriesVersion,
            imagesVersion = dto.imagesVersion,
            settingsVersion = dto.settingsVersion,
            updatedAtEpochMs = updatedTs,
            tablesVersion = dto.tablesVersion,
            menuCmsVersion = existingMenuCmsVer,
          ),
        )
      }
      if (mappedTables.isEmpty()) {
        return CatalogSyncResult.NoChanges
      }
      return CatalogSyncResult.Updated(
        CatalogSyncPayload(
          businessId = dto.businessId,
          categories = emptyList(),
          products = emptyList(),
          serverTimestampEpochMs = updatedTs,
          catalogVersion = dto.catalogVersion,
          productsVersion = dto.productsVersion,
          categoriesVersion = dto.categoriesVersion,
          imagesVersion = dto.imagesVersion,
          settingsVersion = dto.settingsVersion,
          isIncremental = true,
          tables = mappedTables,
          tablesVersion = dto.tablesVersion,
          tablesOnly = true,
        ),
      )
    }
    if (!dto.taxRate.isFinite() || dto.taxRate < 0.0 || dto.taxRate > 1.0) {
      return CatalogSyncResult.Failed("Invalid tax rate received from Owner catalog.")
    }
    val serverTimestamp = if (dto.timestamp > 0L) dto.timestamp else clockMs()
    val currencyCode = dto.currencyCode.trim().ifBlank { "ETB" }
    val currencySymbol = dto.currencySymbol.trim().ifBlank { currencyCode }
    val financialConfig = AuthoritativeFinancialConfig.fromCatalogWireOrNull(
      businessId = dto.businessId,
      currencyCode = currencyCode,
      currencySymbol = currencySymbol,
      currencyFractionDigits = dto.currencyFractionDigits,
      taxPolicyRaw = dto.taxPolicy,
      discountPolicyRaw = dto.discountPolicy,
      roundingModeRaw = dto.roundingMode,
      taxModeRaw = dto.taxMode,
      taxRateBasisPoints = dto.taxRateBasisPoints,
      taxCalculationModeRaw = dto.taxCalculationMode,
      financialConfigCompleteRaw = dto.financialConfigComplete,
      legacyTaxRate = dto.taxRate,
      updatedAtEpochMs = serverTimestamp,
    )
    val fractionDigits = financialConfig?.currencyFractionDigits
      ?: dto.currencyFractionDigits?.takeIf { it in 0..com.example.domain.finance.CurrencyConfig.MAX_FRACTION_DIGITS }
      ?: 2
    val effectiveTaxConfig = financialConfig?.toTaxConfiguration()
    val isProductTaxable = when (effectiveTaxConfig) {
      TaxConfiguration.ZeroTax -> false
      is TaxConfiguration.Configured -> effectiveTaxConfig.rateBasisPoints > 0
      TaxConfiguration.Unconfigured, null -> (dto.taxRateBasisPoints ?: 0) > 0 || dto.taxRate > 0.0
    }

    val seenCategoryIds = HashSet<String>(dto.categories.size)
    val categories = ArrayList<CatalogCategory>(dto.categories.size)
    for ((idx, cat) in dto.categories.withIndex()) {
      val cleanId = cat.id.trim()
      if (cleanId.isEmpty() || !seenCategoryIds.add(cleanId)) {
        return CatalogSyncResult.Failed("Malformed or duplicate category ID received from Owner.")
      }
      val displayName = cat.englishName.trim().ifBlank { cat.amharicName.trim() }.ifBlank { cleanId }
      categories.add(
        CatalogCategory(
          id = cleanId,
          businessId = dto.businessId,
          name = displayName,
          sortOrder = if (cat.displayOrder >= 0) cat.displayOrder else idx,
          isActive = cat.isActive,
        ),
      )
    }
    val categoryNameById = categories.associate { it.id to it.name }

    val seenProductIds = HashSet<String>(dto.products.size)
    val products = ArrayList<CatalogProduct>(dto.products.size)
    val imageDescriptors = ArrayList<ProductImageDescriptor>()
    for (p in dto.products) {
      val cleanId = p.id.trim()
      if (cleanId.isEmpty() || !seenProductIds.add(cleanId)) {
        return CatalogSyncResult.Failed("Malformed or duplicate product ID received from Owner.")
      }
      if (!p.price.isFinite() || p.price < 0.0) {
        return CatalogSyncResult.Failed("Invalid price received from Owner for product $cleanId.")
      }
      if (!p.stockQty.isFinite() || p.stockQty < 0.0) {
        return CatalogSyncResult.Failed("Invalid stock quantity received from Owner for product $cleanId.")
      }
      if (p.unit.trim().isEmpty()) {
        return CatalogSyncResult.Failed("Invalid unit received from Owner for product $cleanId.")
      }
      val unitPriceMinor = LanV2SecureChannel.wireDoubleToMinorUnitsOrNull(p.price, fractionDigits)
        ?: return CatalogSyncResult.Failed("Invalid price received from Owner for product $cleanId.")
      val costPriceMinor = if (p.costPrice.isFinite() && p.costPrice > 0.0) {
        LanV2SecureChannel.wireDoubleToMinorUnitsOrNull(p.costPrice, fractionDigits)
      } else {
        null
      }
      val name = p.nameEnglish.trim().ifBlank { p.nameAmharic.trim() }.ifBlank { cleanId }
      val catId = p.categoryId.trim()
      val catName = categoryNameById[catId] ?: catId.ifBlank { "General" }
      val trackStock = !p.isWeightBased
      val stockInt = if (trackStock) p.stockQty.toInt().coerceAtLeast(0) else null

      products.add(
        CatalogProduct(
          id = cleanId,
          businessId = dto.businessId,
          categoryId = catId,
          categoryName = catName,
          name = name,
          code = p.sku.trim().takeIf { it.isNotEmpty() },
          unitPriceMinor = unitPriceMinor,
          currencyCode = currencyCode,
          isAvailable = p.isAvailable,
          isActive = p.isActive,
          trackStock = trackStock,
          stockQuantity = stockInt,
          isTaxable = isProductTaxable,
          updatedAtEpochMs = p.updatedAtEpochMs,
          costPriceMinor = costPriceMinor,
          isWeightBased = p.isWeightBased,
          unit = p.unit.trim().ifBlank { "PIECE" },
        ),
      )

      if (p.imageRemoved || !p.imageId.isNullOrBlank()) {
        imageDescriptors.add(
          ProductImageDescriptor(
            productId = cleanId,
            businessId = dto.businessId,
            imageId = p.imageId,
            mimeType = p.imageMimeType,
            sizeBytes = p.imageSizeBytes,
            sha256 = p.imageSha256,
            version = p.imageVersion,
            endpoint = p.imageEndpoint,
            removed = p.imageRemoved,
            imageUpdatedAtMs = p.imageUpdatedAtMs,
          ),
        )
      }
    }

    val cmsCategories = LinkedHashMap<String, com.example.domain.qr.QrMenuCategoryMeta>(dto.categories.size)
    for ((idx, cat) in dto.categories.withIndex()) {
      val cleanId = cat.id.trim()
      if (cleanId.isEmpty()) continue
      cmsCategories[cleanId] = com.example.domain.qr.QrMenuCategoryMeta(
        categoryId = cleanId,
        nameAmharic = cat.amharicName.trim(),
        nameEnglish = cat.englishName.trim(),
        emojiIcon = cat.emojiIcon.trim(),
        displayOrder = if (cat.displayOrder >= 0) cat.displayOrder else idx,
        isActive = cat.isActive,
      )
    }
    val cmsProducts = LinkedHashMap<String, com.example.domain.qr.QrMenuProductMeta>(dto.products.size)
    for (p in dto.products) {
      val cleanId = p.id.trim()
      if (cleanId.isEmpty()) continue
      val unitLower = p.unit.trim().lowercase(java.util.Locale.ROOT)
      val derivedUnitEn = p.unitLabelEnglish.trim().ifBlank {
        when (unitLower) {
          "kg", "kilogram" -> "kg"
          "g", "gram" -> "g"
          "l", "liter", "litre" -> "L"
          "plate" -> "plate"
          "cup" -> "cup"
          "bottle" -> "bottle"
          else -> "item"
        }
      }
      val derivedUnitAm = p.unitLabelAmharic.trim().ifBlank {
        when (unitLower) {
          "kg", "kilogram" -> "ኪ.ግ"
          "g", "gram" -> "ግራም"
          "l", "liter", "litre" -> "ሊትር"
          "plate" -> "ሳህን"
          "cup" -> "ስኒ"
          "bottle" -> "ጠርሙስ"
          else -> "ፍሬ"
        }
      }
      cmsProducts[cleanId] = com.example.domain.qr.QrMenuProductMeta(
        productId = cleanId,
        nameAmharic = p.nameAmharic.trim(),
        nameEnglish = p.nameEnglish.trim(),
        descriptionAmharic = p.descriptionAmharic.trim(),
        descriptionEnglish = p.descriptionEnglish.trim(),
        unitLabelAmharic = derivedUnitAm,
        unitLabelEnglish = derivedUnitEn,
        isWeightBased = p.isWeightBased,
        emojiIcon = p.emojiIcon.trim(),
        badge = p.badge?.trim()?.takeIf { it.isNotEmpty() },
        ingredients = p.ingredients.trim(),
        allergens = p.allergens.trim(),
        prepTimeMinutes = p.prepTimeMinutes,
        servingSizeLabel = p.servingSizeLabel.trim(),
        caloriesKcal = p.caloriesKcal,
        proteinGrams = p.proteinGrams,
        carbsGrams = p.carbsGrams,
        fatGrams = p.fatGrams,
        nutritionNotes = p.nutritionNotes.trim(),
        rating = p.rating,
        isFeatured = p.isFeatured,
        displayOrder = p.displayOrder,
      )
    }
    val cmsBanners = dto.banners.map { b ->
      com.example.domain.qr.QrMenuBanner(
        bannerId = b.bannerId,
        titleAmharic = b.titleAmharic,
        titleEnglish = b.titleEnglish,
        subtitleAmharic = b.subtitleAmharic,
        subtitleEnglish = b.subtitleEnglish,
        ctaLabelAmharic = b.ctaLabelAmharic,
        ctaLabelEnglish = b.ctaLabelEnglish,
        imageProductId = b.imageProductId,
        imageUrl = b.imageUrl,
        targetCategoryId = b.targetCategoryId,
        targetProductId = b.targetProductId,
        displayOrder = b.displayOrder,
        isActive = b.isActive,
      )
    }
    val menuCmsSnapshot = com.example.domain.qr.QrMenuCmsSnapshot(
      businessId = dto.businessId,
      businessNameEnglish = dto.businessNameEnglish.trim(),
      businessNameAmharic = dto.businessNameAmharic.trim(),
      branch = dto.branch.trim(),
      currencyCode = currencyCode,
      currencySymbol = currencySymbol,
      defaultLanguage = dto.defaultLanguage,
      catalogVersion = dto.catalogVersion,
      imagesVersion = dto.imagesVersion,
      updatedAtEpochMs = serverTimestamp,
      banners = cmsBanners,
      hasExplicitBanners = dto.hasExplicitBanners,
      categories = cmsCategories,
      products = cmsProducts,
    )

    return CatalogSyncResult.Updated(
      CatalogSyncPayload(
        businessId = dto.businessId,
        categories = categories,
        products = products,
        serverTimestampEpochMs = serverTimestamp,
        financialConfig = financialConfig,
        productImageDescriptors = imageDescriptors,
        catalogVersion = dto.catalogVersion,
        productsVersion = dto.productsVersion,
        categoriesVersion = dto.categoriesVersion,
        imagesVersion = dto.imagesVersion,
        settingsVersion = dto.settingsVersion,
        deletedProductIds = dto.deletedProductIds,
        deletedCategoryIds = dto.deletedCategoryIds,
        isIncremental = isIncremental,
        tables = mappedTables,
        tablesVersion = dto.tablesVersion,
        menuCmsSnapshot = menuCmsSnapshot,
      ),
    )
  }

  private fun convertPayloadToDraftWireDto(
    payload: SaleSyncPayload,
    deviceId: String,
    categoryIdByProductId: Map<String, String> = emptyMap(),
  ): WireConversionResult {
    if (payload.items.isEmpty()) {
      return WireConversionResult.Rejected(
        code = OwnerV2RejectionReasons.INVALID_FINANCIAL_MATH,
        reason = "Sale has no line items and cannot be uploaded.",
      )
    }
    val localMethod = PaymentMethod.fromCodeOrNull(payload.paymentMethodCode)
      ?: return WireConversionResult.Rejected(
        code = "UNMAPPED_PAYMENT_METHOD",
        reason = "Unsupported local payment method '${payload.paymentMethodCode}' for Owner v2.",
      )
    val ownerWireMethod = OwnerPaymentMethodCodec.toOwnerWireCodeOrNull(localMethod)
      ?: return WireConversionResult.Rejected(
        code = "UNMAPPED_PAYMENT_METHOD",
        reason = "Payment method '${localMethod.code}' is not mapped in Owner v2 (supported: cash, credit).",
      )

    val fd = payload.currencyFractionDigits.coerceIn(0, com.example.domain.finance.CurrencyConfig.MAX_FRACTION_DIGITS)
    val subtotal = LanV2SecureChannel.minorUnitsToWireDouble(payload.subtotalMinor, fd)
    val tax = LanV2SecureChannel.minorUnitsToWireDouble(payload.taxAmountMinor, fd)
    val total = LanV2SecureChannel.minorUnitsToWireDouble(payload.grandTotalMinor, fd)
    val tendered = LanV2SecureChannel.minorUnitsToWireDouble(payload.paymentAmountReceivedMinor, fd)
    val changeDue = LanV2SecureChannel.minorUnitsToWireDouble(payload.paymentChangeDueMinor, fd)

    val cashAmount = if (ownerWireMethod == "cash") total else 0.0
    val creditAmount = if (ownerWireMethod == "credit") total else 0.0

    var totalCostMinor = 0L
    val wireItems = payload.items.map { item ->
      val unitPrice = LanV2SecureChannel.minorUnitsToWireDouble(item.unitPriceSnapshotMinor, fd)
      val lineTotal = LanV2SecureChannel.minorUnitsToWireDouble(item.finalLineTotalMinor, fd)
      val itemCostMinor = item.costPriceSnapshotMinor?.takeIf { it >= 0L }
      val costPrice = if (itemCostMinor != null) {
        val lineCostMinor = if (item.isWeightBased && item.weightGrams != null && item.weightGrams > 0L) {
          com.example.domain.finance.FinancialEngine.multiplyDivideRounded(
            value = itemCostMinor,
            multiplier = item.weightGrams,
            divisor = 1000L,
            roundingMode = com.example.domain.finance.FinancialRoundingMode.HALF_UP,
          )
        } else {
          runCatching { Math.multiplyExact(itemCostMinor, item.quantity.toLong()) }.getOrDefault(0L)
        }
        totalCostMinor = runCatching { Math.addExact(totalCostMinor, lineCostMinor) }.getOrDefault(totalCostMinor)
        LanV2SecureChannel.minorUnitsToWireDouble(itemCostMinor, fd)
      } else {
        0.0
      }
      val isWeight = item.isWeightBased
      val weightKg = if (isWeight && item.weightGrams != null && item.weightGrams > 0L) {
        BigDecimal.valueOf(item.weightGrams, 3).toDouble()
      } else {
        0.0
      }
      val resolvedCategoryId = categoryIdByProductId[item.productId]?.takeIf { it.isNotBlank() }
        ?: item.categoryNameSnapshot
      SyncCartItemWireDto(
        id = item.saleItemId,
        productId = item.productId,
        productNameAmharic = "",
        productNameEnglish = item.productNameSnapshot,
        productCategoryId = resolvedCategoryId,
        unitPrice = unitPrice,
        costPrice = costPrice,
        unit = if (isWeight) "KG" else "PIECE",
        isWeightBased = isWeight,
        quantity = item.quantity,
        weightKg = weightKg,
        servingLabel = item.configurationSummary,
        cookingStyle = "",
        customPriceMultiplier = 1.0,
        totalPrice = lineTotal,
      )
    }
    val totalCost = LanV2SecureChannel.minorUnitsToWireDouble(totalCostMinor, fd)

    val expectedTaxRate = payload.taxRateBasisPoints?.let { bps ->
      BigDecimal.valueOf(bps.toLong(), 4).toDouble()
    }

    // OwnerSyncServer strictly requires tx.cashierId == req.deviceId (otherwise SPOOFED_IDENTITY).
    // Local Room `sales.cashierId` remains completely untouched.
    // sequenceNumber = 0L placeholder; populated atomically right before send.
    return WireConversionResult.Ok(
      CashierTransactionPushWireDto(
        id = payload.saleId,
        orderNumber = payload.localReference,
        sequenceNumber = 0L,
        timestamp = payload.createdAtEpochMs,
        cashierId = deviceId,
        cashierName = payload.cashierDisplayName.trim().ifBlank { payload.cashierId },
        deviceId = deviceId,
        customerName = null,
        subtotal = subtotal,
        tax = tax,
        total = total,
        totalCost = totalCost,
        paymentMethod = ownerWireMethod,
        amountTendered = tendered,
        changeDue = changeDue,
        telebirrRef = null,
        cashAmount = cashAmount,
        telebirrAmount = 0.0,
        cbeAmount = 0.0,
        creditAmount = creditAmount,
        items = wireItems,
        expectedTaxRate = expectedTaxRate,
      ),
    )
  }

  private fun handleSessionAuthFailure(
    cfg: OwnerV2ConnectionConfig,
    err: OwnerV2CallResult.AuthOrApprovalError,
  ) {
    // Atomically reload latest config so reserved pendingSaleSequences / nextTxSequenceNumber are never overwritten by a stale snapshot.
    when (identityStore.loadConfigResult()) {
      is IdentityLoadState.Ready -> identityStore.updateConfig { latest ->
        val nextStatus = when (err.status) {
          OwnerV2DeviceStatus.REVOKED -> OwnerV2DeviceStatus.REVOKED
          OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerV2DeviceStatus.PENDING_APPROVAL
          else -> latest.deviceStatus
        }
        if (nextStatus != latest.deviceStatus || err.message != latest.lastStatusMessage) {
          latest.copy(
            deviceStatus = nextStatus,
            lastStatusMessage = err.message.take(200),
          )
        } else {
          latest
        }
      }
      else -> {
        val nextStatus = when (err.status) {
          OwnerV2DeviceStatus.REVOKED -> OwnerV2DeviceStatus.REVOKED
          OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerV2DeviceStatus.PENDING_APPROVAL
          else -> cfg.deviceStatus
        }
        if (nextStatus != cfg.deviceStatus || err.message != cfg.lastStatusMessage) {
          runCatching {
            identityStore.saveConfig(
              cfg.copy(
                deviceStatus = nextStatus,
                lastStatusMessage = err.message.take(200),
              ),
            )
          }
        }
      }
    }
  }

  private sealed class WireConversionResult {
    data class Ok(val dto: CashierTransactionPushWireDto) : WireConversionResult()
    data class Rejected(val code: String, val reason: String) : WireConversionResult()
  }
}
