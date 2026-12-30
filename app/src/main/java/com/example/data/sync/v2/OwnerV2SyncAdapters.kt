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
    // Save pinned target configuration prior to registration (token wiped after server reply).
    val nextSeq = existing.nextTxSequenceNumber.coerceAtLeast(1L)
    val preservedPending = existing.pendingSaleSequences
    identityStore.saveConfig(
      OwnerV2ConnectionConfig(
        deviceId = deviceId,
        ownerHost = data.host,
        ownerPort = data.port,
        businessId = data.businessId,
        businessName = data.deviceName,
        trustedOwnerPublicKey = data.publicKey,
        pendingPairingToken = data.effectivePairingNonce,
        deviceStatus = OwnerV2DeviceStatus.NOT_PAIRED,
        lastStatusMessage = "",
        lastPairedAtEpochMs = existing.lastPairedAtEpochMs,
        nextTxSequenceNumber = nextSeq,
        pendingSaleSequences = preservedPending,
      ),
    )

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
        identityStore.saveConfig(
          OwnerV2ConnectionConfig(
            deviceId = deviceId,
            ownerHost = data.host,
            ownerPort = data.port,
            businessId = outcome.businessId,
            businessName = finalBizName,
            trustedOwnerPublicKey = data.publicKey,
            pendingPairingToken = "",
            deviceStatus = outcome.deviceStatus,
            lastStatusMessage = outcome.message,
            lastPairedAtEpochMs = if (outcome.deviceStatus == OwnerV2DeviceStatus.APPROVED) now else existing.lastPairedAtEpochMs,
            nextTxSequenceNumber = nextSeq,
            pendingSaleSequences = preservedPending,
          ),
        )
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
        val updated = cfg.copy(
          deviceStatus = OwnerV2DeviceStatus.APPROVED,
          lastStatusMessage = "Connected over encrypted LAN v2.",
          lastPairedAtEpochMs = nowEpochMs,
        )
        identityStore.saveConfig(updated)
        OwnerPairingResult.Paired(
          pairingRecord = buildVerifiedRecord(
            businessId = cfg.businessId,
            businessName = cfg.businessName,
            trustedOwnerPublicKey = cfg.trustedOwnerPublicKey,
            nowEpochMs = nowEpochMs,
          ),
          connectionToken = connectionToken
            ?: "lan_v2_${LanV2SecureChannel.computeKeyThumbprint(cfg.trustedOwnerPublicKey)}",
        )
      }

      is OwnerV2CallResult.AuthOrApprovalError -> {
        val newStatus = when (sessionRes.status) {
          OwnerV2DeviceStatus.REVOKED -> OwnerV2DeviceStatus.REVOKED
          OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerV2DeviceStatus.PENDING_APPROVAL
          else -> cfg.deviceStatus
        }
        identityStore.saveConfig(cfg.copy(deviceStatus = newStatus, lastStatusMessage = sessionRes.message))
        when (newStatus) {
          OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerPairingResult.PendingApproval(
            statusMessage = sessionRes.message,
            businessId = cfg.businessId,
            businessName = cfg.businessName,
          )
          OwnerV2DeviceStatus.REVOKED -> OwnerPairingResult.Rejected(
            "Device was revoked by Owner. Ask the Owner to approve or re-pair this device.",
          )
          else -> OwnerPairingResult.AuthExpired(sessionRes.message)
        }
      }

      is OwnerV2CallResult.IdentityMismatch -> {
        identityStore.saveConfig(cfg.copy(lastStatusMessage = sessionRes.message))
        OwnerPairingResult.BusinessVerificationFailed(sessionRes.message)
      }

      is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
        identityStore.saveConfig(cfg.copy(lastStatusMessage = sessionRes.message))
        OwnerPairingResult.Rejected(sessionRes.message)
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
    val cfg = identityStore.loadConfig()
    identityStore.saveConfig(
      cfg.copy(
        deviceStatus = status,
        lastStatusMessage = message.take(200),
        pendingPairingToken = "",
      ),
    )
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
) : OwnerSyncTransport {

  override val isConfigured: Boolean = true
  override val unavailableReason: String? = null

  private val scopedLock = Any()
  @Volatile
  private var inScopedSync: Boolean = false
  private var scopedSession: OwnerV2Session? = null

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
    val now = clockMs()
    return synchronized(scopedLock) {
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
    }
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

    // Step 1: Validate and build unsigned DTO drafts WITHOUT consuming sequence numbers.
    for (payload in payloads) {
      val converted = convertPayloadToDraftWireDto(payload, deviceId)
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
      is OwnerV2CallResult.NetworkError -> {
        val ack = SaleSyncAck.TransientFailure(sessionErr.message)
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

    return try {
      var pushRes = client.pushTransactions(
        session = session,
        cashierName = batchCashierName,
        transactions = wireTransactions,
      )
      // Retry once with a fresh handshake when a cached transport session returns HTTP 401 (stale/expired session).
      if (pushRes is OwnerV2CallResult.AuthOrApprovalError &&
        pushRes.httpCode == 401 &&
        pushRes.status == null
      ) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
          pushRes = client.pushTransactions(
            session = session,
            cashierName = batchCashierName,
            transactions = wireTransactions,
          )
        }
      }
      when (pushRes) {
        is OwnerV2CallResult.Success -> {
          val resp = pushRes.value
          val ackTime = if (resp.serverTimestamp > 0L) resp.serverTimestamp else clockMs()
          val ackSet = resp.acknowledgedIds.toSet()
          val rejSet = resp.rejectedIds.toSet()
          val reasonByTx = resp.rejectedReasons.associateBy { it.transactionId }
          val terminalIds = ArrayList<String>(wireTransactions.size)

          for (tx in wireTransactions) {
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
          results
        }

        is OwnerV2CallResult.AuthOrApprovalError -> {
          if (!ownsSession) closeScopedSession()
          handleSessionAuthFailure(cfg, pushRes)
          val isPerm = pushRes.status == OwnerV2DeviceStatus.REVOKED
          val ack = SaleSyncAck.AuthFailed(pushRes.message, isPermanent = isPerm)
          for (tx in wireTransactions) results[tx.id] = ack
          results
        }

        is OwnerV2CallResult.IdentityMismatch -> {
          if (!ownsSession) closeScopedSession()
          val ack = SaleSyncAck.BusinessMismatch(pushRes.message)
          for (tx in wireTransactions) results[tx.id] = ack
          results
        }

        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          if (!ownsSession) closeScopedSession()
          val ack = SaleSyncAck.Rejected(pushRes.message, code = "PROTOCOL_DOWNGRADE_BLOCKED")
          for (tx in wireTransactions) results[tx.id] = ack
          results
        }

        is OwnerV2CallResult.NetworkError -> {
          if (!ownsSession) closeScopedSession()
          val ack = SaleSyncAck.TransientFailure(pushRes.message)
          for (tx in wireTransactions) results[tx.id] = ack
          results
        }
      }
    } finally {
      if (ownsSession) session.close()
    }
  }

  override suspend fun fetchCatalog(
    businessId: String,
    connectionToken: String?,
    sinceEpochMs: Long?,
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

    val (sessionOrNull, sessionErr) = acquireSessionWithDiscovery(cfg)
    var session = sessionOrNull ?: when (sessionErr) {
      is OwnerV2CallResult.AuthOrApprovalError -> {
        handleSessionAuthFailure(cfg, sessionErr)
        return CatalogSyncResult.AuthFailed(
          reason = sessionErr.message,
          isPermanent = sessionErr.status == OwnerV2DeviceStatus.REVOKED,
        )
      }
      is OwnerV2CallResult.IdentityMismatch -> return CatalogSyncResult.BusinessMismatch(sessionErr.message)
      is OwnerV2CallResult.ProtocolDowngradeBlocked -> return CatalogSyncResult.Failed(sessionErr.message)
      is OwnerV2CallResult.NetworkError -> return CatalogSyncResult.Unavailable(sessionErr.message)
      else -> return CatalogSyncResult.Unavailable("Unable to establish LAN v2 session.")
    }

    val ownsSession = synchronized(scopedLock) { scopedSession !== session }
    return try {
      var res = client.fetchCatalog(session)
      // Retry once with a fresh handshake when a cached session returns HTTP 401.
      if (res is OwnerV2CallResult.AuthOrApprovalError &&
        res.httpCode == 401 &&
        res.status == null
      ) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
          res = client.fetchCatalog(session)
        }
      }
      when (res) {
        is OwnerV2CallResult.Success -> mapCatalogResponse(res.value, businessId)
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
          CatalogSyncResult.Failed(res.message)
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
      is OwnerV2CallResult.NetworkError ->
        return ProductImageDownloadResult.TransientFailure(sessionErr.message)
      else ->
        return ProductImageDownloadResult.Rejected("Unable to establish session for image download.")
    }
    val ownsSession = synchronized(scopedLock) { scopedSession !== session }
    val endpoint = descriptor.endpoint?.trim()?.takeIf { it.isNotEmpty() }
      ?: OwnerV2LanClient.ENDPOINT_PRODUCT_IMAGE
    return try {
      var res = client.downloadProductImage(
        session = session,
        productId = descriptor.productId,
        imageId = imageId,
        endpointPath = endpoint,
      )
      if (res is OwnerV2CallResult.AuthOrApprovalError && res.httpCode == 401 && res.status == null) {
        if (!ownsSession) closeScopedSession() else session.close()
        val (refreshed, _) = acquireSessionWithDiscovery(cfg)
        if (refreshed != null) {
          session = refreshed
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
          val msg = res.message
          when {
            msg.contains("HTTP 404") && msg.contains("image", ignoreCase = true) && !msg.contains("endpoint", ignoreCase = true) ->
              ProductImageDownloadResult.NotFound(msg)
            msg.contains("HTTP 404") || msg.contains("HTTP 405") || msg.contains("HTTP 501") ->
              ProductImageDownloadResult.UnsupportedByOwner(msg)
            else -> ProductImageDownloadResult.TransientFailure(msg)
          }
        }
      }
    } finally {
      if (ownsSession) session.close()
    }
  }

  private fun mapCatalogResponse(
    dto: CatalogSyncResponseWireDto,
    expectedBusinessId: String,
  ): CatalogSyncResult {
    if (!LanV2SecureChannel.areBusinessIdsEqual(expectedBusinessId, dto.businessId)) {
      return CatalogSyncResult.BusinessMismatch(
        "Catalog business ID (${dto.businessId}) does not match expected business ($expectedBusinessId).",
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
          isActive = true,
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
          isAvailable = true,
          isActive = true,
          trackStock = trackStock,
          stockQuantity = stockInt,
          isTaxable = isProductTaxable,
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
          ),
        )
      }
    }

    return CatalogSyncResult.Updated(
      CatalogSyncPayload(
        businessId = dto.businessId,
        categories = categories,
        products = products,
        serverTimestampEpochMs = serverTimestamp,
        financialConfig = financialConfig,
        productImageDescriptors = imageDescriptors,
      ),
    )
  }

  private fun convertPayloadToDraftWireDto(
    payload: SaleSyncPayload,
    deviceId: String,
  ): WireConversionResult {
    if (payload.items.isEmpty()) {
      return WireConversionResult.Rejected(
        code = OwnerV2RejectionReasons.INVALID_FINANCIAL_MATH,
        reason = "Sale has no line items and cannot be uploaded.",
      )
    }
    val localMethod = PaymentMethod.entries.firstOrNull {
      it.code.equals(payload.paymentMethodCode, ignoreCase = true)
    } ?: return WireConversionResult.Rejected(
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

    val wireItems = payload.items.map { item ->
      val unitPrice = LanV2SecureChannel.minorUnitsToWireDouble(item.unitPriceSnapshotMinor, fd)
      val lineTotal = LanV2SecureChannel.minorUnitsToWireDouble(item.finalLineTotalMinor, fd)
      SyncCartItemWireDto(
        id = item.saleItemId,
        productId = item.productId,
        productNameAmharic = "",
        productNameEnglish = item.productNameSnapshot,
        productCategoryId = item.categoryNameSnapshot,
        unitPrice = unitPrice,
        costPrice = 0.0,
        unit = "PIECE",
        isWeightBased = false,
        quantity = item.quantity,
        weightKg = 0.0,
        servingLabel = item.configurationSummary,
        cookingStyle = "",
        customPriceMultiplier = 1.0,
        totalPrice = lineTotal,
      )
    }

    val expectedTaxRate = payload.taxRateBasisPoints?.let { bps ->
      bps.toDouble() / 10_000.0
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
        totalCost = 0.0,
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
    val nextStatus = when (err.status) {
      OwnerV2DeviceStatus.REVOKED -> OwnerV2DeviceStatus.REVOKED
      OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerV2DeviceStatus.PENDING_APPROVAL
      else -> cfg.deviceStatus
    }
    if (nextStatus != cfg.deviceStatus || err.message != cfg.lastStatusMessage) {
      identityStore.saveConfig(
        cfg.copy(
          deviceStatus = nextStatus,
          lastStatusMessage = err.message.take(200),
        ),
      )
    }
  }

  private sealed class WireConversionResult {
    data class Ok(val dto: CashierTransactionPushWireDto) : WireConversionResult()
    data class Rejected(val code: String, val reason: String) : WireConversionResult()
  }
}
