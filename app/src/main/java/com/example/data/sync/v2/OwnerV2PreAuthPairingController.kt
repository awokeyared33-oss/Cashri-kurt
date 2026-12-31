package com.example.data.sync.v2

import com.example.data.security.OwnerPairingStorage
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.OwnerPairingRecord
import com.example.domain.sync.OwnerPairingSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Result states for the pre-login Owner QR pairing, connectivity check, and approval flow.
 * Allows Cashiers to pair a terminal with the Owner phone BEFORE entering a Cashier ID/PIN,
 * while strictly preserving Owner LAN v2 cryptography, key pinning, and manual approval.
 */
sealed class PreAuthPairingOutcome {
  data class PendingApproval(
    val businessId: String,
    val businessName: String,
    val host: String,
    val port: Int,
    val message: String,
  ) : PreAuthPairingOutcome()

  data class Approved(
    val businessId: String,
    val businessName: String,
    val host: String,
    val port: Int,
    val sessionVerified: Boolean,
    val message: String,
  ) : PreAuthPairingOutcome()

  data class Rejected(
    val message: String,
    val status: OwnerV2DeviceStatus = OwnerV2DeviceStatus.REJECTED,
  ) : PreAuthPairingOutcome()

  data class Revoked(
    val message: String,
  ) : PreAuthPairingOutcome()

  data class NetworkUnavailable(
    val data: OwnerV2PairingData?,
    val host: String,
    val port: Int,
    val localNetworkState: LocalNetworkState,
    val message: String,
  ) : PreAuthPairingOutcome()

  data class ConflictExistingOwner(
    val existingBusinessId: String,
    val incomingBusinessId: String,
    val incomingData: OwnerV2PairingData,
  ) : PreAuthPairingOutcome()

  data class InvalidQr(
    val message: String,
  ) : PreAuthPairingOutcome()
}

/**
 * Coordinates pre-login Owner LAN v2 pairing directly against [OwnerV2LanClient] and persists
 * verified pairing metadata in both [OwnerV2IdentityStore] and [OwnerPairingStorage].
 *
 * Guarantees:
 * - Zero fake Cashier ID/PIN creation or Dev Preview authentication.
 * - Verifies Owner protocol v2 reachability (`/api/status`) and pinned businessId/key before pairing.
 * - Wipes one-time `pairingToken` once the Owner server responds.
 * - Protects already-pinned Owner identities against silent replacement.
 * - Runs all network I/O on [ioDispatcher].
 */
class OwnerV2PreAuthPairingController(
  private val identityStore: OwnerV2IdentityStore,
  private val client: OwnerV2LanClient,
  private val pairingStorage: OwnerPairingStorage,
  private val networkHelper: OwnerV2NetworkHelper? = null,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

  fun loadCurrentState(): OwnerV2ConnectionConfig = identityStore.loadConfig()

  suspend fun pairFromQr(
    rawPayload: String,
    allowReplaceExistingOwner: Boolean = false,
  ): PreAuthPairingOutcome = withContext(ioDispatcher) {
    val now = clockMs()
    val existing = identityStore.loadConfig()
    val initialParse = OwnerV2QrPairing.parsePairingPayload(rawPayload, nowEpochMs = now)
    val parsedData = when (initialParse) {
      is OwnerV2PairingParseResult.Invalid -> return@withContext PreAuthPairingOutcome.InvalidQr(initialParse.reason)
      is OwnerV2PairingParseResult.ConflictExistingOwner -> {
        if (allowReplaceExistingOwner) initialParse.data.copy(allowReplaceExistingOwner = true)
        else return@withContext PreAuthPairingOutcome.ConflictExistingOwner(
          existingBusinessId = initialParse.existingBusinessId,
          incomingBusinessId = initialParse.incomingBusinessId,
          incomingData = initialParse.data,
        )
      }
      is OwnerV2PairingParseResult.Valid -> {
        val candidate = if (allowReplaceExistingOwner) {
          initialParse.data.copy(allowReplaceExistingOwner = true)
        } else {
          initialParse.data
        }
        when (val checked = OwnerV2QrPairing.validate(candidate, existingConfig = existing, nowEpochMs = now)) {
          is OwnerV2PairingParseResult.Valid -> checked.data
          is OwnerV2PairingParseResult.ConflictExistingOwner -> {
            return@withContext PreAuthPairingOutcome.ConflictExistingOwner(
              existingBusinessId = checked.existingBusinessId,
              incomingBusinessId = checked.incomingBusinessId,
              incomingData = checked.data,
            )
          }
          is OwnerV2PairingParseResult.Invalid -> {
            return@withContext PreAuthPairingOutcome.InvalidQr(checked.reason)
          }
        }
      }
    }

    pairWithValidatedData(parsedData)
  }

  suspend fun pairWithValidatedData(data: OwnerV2PairingData): PreAuthPairingOutcome =
    withContext(ioDispatcher) {
      val localNet = networkHelper?.currentLocalNetworkState() ?: LocalNetworkState.UNKNOWN

      // Check Owner server reachability & protocol v2 before sending encrypted registration.
      when (val statusRes = client.fetchStatus(data.host, data.port)) {
        is OwnerV2CallResult.NetworkError -> {
          val guidance = when (localNet) {
            LocalNetworkState.OFFLINE ->
              "No Wi-Fi or local network detected. Connect this phone to the Owner's hotspot or the same Wi-Fi network, then tap Recheck."
            LocalNetworkState.CELLULAR_ONLY ->
              "Only mobile data is active. Turn on Wi-Fi and connect to the Owner's hotspot or local Wi-Fi network, then tap Recheck."
            LocalNetworkState.WIFI_OR_ETHERNET_CONNECTED,
            LocalNetworkState.UNKNOWN,
            -> "Cannot reach Owner server at ${data.host}:${data.port}. Confirm the Owner hotspot/server is enabled and both phones are on the same network."
          }
          return@withContext PreAuthPairingOutcome.NetworkUnavailable(
            data = data,
            host = data.host,
            port = data.port,
            localNetworkState = localNet,
            message = guidance,
          )
        }

        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          return@withContext PreAuthPairingOutcome.InvalidQr(statusRes.message)
        }

        is OwnerV2CallResult.IdentityMismatch -> {
          return@withContext PreAuthPairingOutcome.Rejected(statusRes.message)
        }

        is OwnerV2CallResult.AuthOrApprovalError -> {
          return@withContext mapAuthError(statusRes)
        }

        is OwnerV2CallResult.HttpApiError -> {
          return@withContext PreAuthPairingOutcome.NetworkUnavailable(
            data = data,
            host = data.host,
            port = data.port,
            localNetworkState = localNet,
            message = statusRes.message,
          )
        }

        is OwnerV2CallResult.Success -> {
          val statusDto = statusRes.value
          if (statusDto.businessId.isNotBlank() &&
            !LanV2SecureChannel.areBusinessIdsEqual(data.businessId, statusDto.businessId)
          ) {
            return@withContext PreAuthPairingOutcome.Rejected(
              "Connected server belongs to a different business (${statusDto.businessId}). Pairing aborted.",
            )
          }
          val expectedThumbprint = LanV2SecureChannel.computeKeyThumbprint(data.publicKey)
          if (statusDto.keyThumbprint.isNotBlank() &&
            !statusDto.keyThumbprint.equals(expectedThumbprint, ignoreCase = true)
          ) {
            return@withContext PreAuthPairingOutcome.Rejected(
              "Owner server public key does not match the scanned QR code. Pairing aborted.",
            )
          }
        }
      }

      val deviceId = identityStore.getOrCreateDeviceId()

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

      val regRes = client.registerDevice(
        host = data.host,
        port = data.port,
        businessId = data.businessId,
        trustedOwnerPublicKey = data.publicKey,
        cashierName = "Cashier Terminal",
        pairingNonce = data.effectivePairingNonce,
        manualPin = data.manualPin,
      )

      when (regRes) {
        is OwnerV2CallResult.Success -> {
          val outcome = regRes.value
          val finalBizName = outcome.businessName.ifBlank { data.deviceName }
          val now = clockMs()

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
            OwnerV2DeviceStatus.PENDING_APPROVAL -> PreAuthPairingOutcome.PendingApproval(
              businessId = outcome.businessId,
              businessName = finalBizName,
              host = data.host,
              port = data.port,
              message = outcome.message.ifBlank { "Waiting for manual approval on the Owner phone." },
            )

            OwnerV2DeviceStatus.APPROVED -> {
              // Immediately attempt an encrypted v2 handshake to verify live session establishment.
              val sessionVerified = establishAndPersistVerifiedSession(
                host = data.host,
                port = data.port,
                businessId = outcome.businessId,
                businessName = finalBizName,
                trustedOwnerPublicKey = data.publicKey,
                nowEpochMs = now,
              )
              when (sessionVerified) {
                is PreAuthPairingOutcome.Approved -> sessionVerified
                is PreAuthPairingOutcome.PendingApproval -> sessionVerified
                is PreAuthPairingOutcome.Revoked -> sessionVerified
                is PreAuthPairingOutcome.Rejected -> sessionVerified
                else -> {
                  persistPairingRecord(outcome.businessId, finalBizName, data.publicKey, now)
                  PreAuthPairingOutcome.Approved(
                    businessId = outcome.businessId,
                    businessName = finalBizName,
                    host = data.host,
                    port = data.port,
                    sessionVerified = false,
                    message = "Device approved and pairing saved securely.",
                  )
                }
              }
            }

            OwnerV2DeviceStatus.REVOKED -> PreAuthPairingOutcome.Revoked(
              outcome.message.ifBlank { "This device has been revoked by the Owner." },
            )

            OwnerV2DeviceStatus.REJECTED,
            OwnerV2DeviceStatus.NOT_PAIRED,
            -> PreAuthPairingOutcome.Rejected(
              outcome.message.ifBlank { "Owner rejected device registration." },
              status = outcome.deviceStatus,
            )
          }
        }

        is OwnerV2CallResult.IdentityMismatch -> {
          saveStatus(OwnerV2DeviceStatus.REJECTED, regRes.message)
          PreAuthPairingOutcome.Rejected(regRes.message)
        }

        is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
          saveStatus(OwnerV2DeviceStatus.REJECTED, regRes.message)
          PreAuthPairingOutcome.InvalidQr(regRes.message)
        }

        is OwnerV2CallResult.AuthOrApprovalError -> {
          val mapped = regRes.status ?: OwnerV2DeviceStatus.REJECTED
          saveStatus(mapped, regRes.message)
          mapAuthError(regRes)
        }

        is OwnerV2CallResult.HttpApiError -> {
          saveStatus(OwnerV2DeviceStatus.NOT_PAIRED, regRes.message)
          PreAuthPairingOutcome.NetworkUnavailable(
            data = data,
            host = data.host,
            port = data.port,
            localNetworkState = localNet,
            message = regRes.message,
          )
        }

        is OwnerV2CallResult.NetworkError -> {
          saveStatus(OwnerV2DeviceStatus.NOT_PAIRED, regRes.message)
          PreAuthPairingOutcome.NetworkUnavailable(
            data = data,
            host = data.host,
            port = data.port,
            localNetworkState = localNet,
            message = "Connection was interrupted during pairing. Ensure both phones remain on the same Wi-Fi/hotspot and tap Recheck.",
          )
        }
      }
    }

  suspend fun checkApprovalAndVerifySession(): PreAuthPairingOutcome = withContext(ioDispatcher) {
    val cfg = identityStore.loadConfig()
    if (!cfg.hasPinnedOwner) {
      return@withContext PreAuthPairingOutcome.InvalidQr(
        "No Owner pairing configuration found. Scan the Owner QR code first.",
      )
    }
    val localNet = networkHelper?.currentLocalNetworkState() ?: LocalNetworkState.UNKNOWN
    val now = clockMs()
    val result = establishAndPersistVerifiedSession(
      host = cfg.ownerHost,
      port = cfg.ownerPort,
      businessId = cfg.businessId,
      businessName = cfg.businessName,
      trustedOwnerPublicKey = cfg.trustedOwnerPublicKey,
      nowEpochMs = now,
    )
    if (result is PreAuthPairingOutcome.NetworkUnavailable) {
      val guidance = when (localNet) {
        LocalNetworkState.OFFLINE ->
          "No Wi-Fi or local network detected. Connect to the Owner's hotspot or local Wi-Fi, then try again."
        LocalNetworkState.CELLULAR_ONLY ->
          "Only mobile data is active. Connect to the Owner's hotspot or local Wi-Fi, then try again."
        else -> result.message
      }
      return@withContext result.copy(localNetworkState = localNet, message = guidance)
    }
    result
  }

  private fun establishAndPersistVerifiedSession(
    host: String,
    port: Int,
    businessId: String,
    businessName: String,
    trustedOwnerPublicKey: String,
    nowEpochMs: Long,
  ): PreAuthPairingOutcome {
    return when (
      val sessionRes = client.establishSession(
        host = host,
        port = port,
        businessId = businessId,
        trustedOwnerPublicKey = trustedOwnerPublicKey,
      )
    ) {
      is OwnerV2CallResult.Success -> sessionRes.value.use {
        identityStore.updateConfig { latest ->
          latest.copy(
            deviceStatus = OwnerV2DeviceStatus.APPROVED,
            lastStatusMessage = "Paired and verified over encrypted LAN v2.",
            lastPairedAtEpochMs = nowEpochMs,
          )
        }
        persistPairingRecord(businessId, businessName, trustedOwnerPublicKey, nowEpochMs)
        PreAuthPairingOutcome.Approved(
          businessId = businessId,
          businessName = businessName,
          host = host,
          port = port,
          sessionVerified = true,
          message = "Device approved and encrypted LAN v2 session verified.",
        )
      }

      is OwnerV2CallResult.AuthOrApprovalError -> {
        val updated = identityStore.updateConfig { latest ->
          val currentStatus = latest.deviceStatus
          val combinedAuthMsg = sessionRes.message.contains("pending approval", ignoreCase = true) &&
            sessionRes.message.contains("revoked", ignoreCase = true)
          val resolved = when {
            sessionRes.status == OwnerV2DeviceStatus.REVOKED -> OwnerV2DeviceStatus.REVOKED
            sessionRes.status == OwnerV2DeviceStatus.PENDING_APPROVAL -> OwnerV2DeviceStatus.PENDING_APPROVAL
            combinedAuthMsg && currentStatus == OwnerV2DeviceStatus.PENDING_APPROVAL ->
              OwnerV2DeviceStatus.PENDING_APPROVAL
            sessionRes.message.contains("pending", ignoreCase = true) && !combinedAuthMsg ->
              OwnerV2DeviceStatus.PENDING_APPROVAL
            sessionRes.message.contains("revoked", ignoreCase = true) && !combinedAuthMsg ->
              OwnerV2DeviceStatus.REVOKED
            else -> OwnerV2DeviceStatus.REJECTED
          }
          latest.copy(
            deviceStatus = resolved,
            lastStatusMessage = sessionRes.message.take(200),
          )
        }
        val resolvedStatus = updated.deviceStatus
        if (resolvedStatus == OwnerV2DeviceStatus.REVOKED) {
          markStoredPairingRevoked()
          PreAuthPairingOutcome.Revoked(
            sessionRes.message.ifBlank { "This device has been revoked by the Owner." },
          )
        } else if (resolvedStatus == OwnerV2DeviceStatus.PENDING_APPROVAL) {
          PreAuthPairingOutcome.PendingApproval(
            businessId = businessId,
            businessName = businessName,
            host = host,
            port = port,
            message = "Still waiting for Owner approval on the Owner phone.",
          )
        } else {
          PreAuthPairingOutcome.Rejected(
            sessionRes.message.ifBlank { "Owner denied device authorization." },
            status = resolvedStatus,
          )
        }
      }

      is OwnerV2CallResult.IdentityMismatch -> {
        saveStatus(OwnerV2DeviceStatus.REJECTED, sessionRes.message)
        PreAuthPairingOutcome.Rejected(sessionRes.message)
      }

      is OwnerV2CallResult.ProtocolDowngradeBlocked -> {
        saveStatus(OwnerV2DeviceStatus.REJECTED, sessionRes.message)
        PreAuthPairingOutcome.InvalidQr(sessionRes.message)
      }

      is OwnerV2CallResult.HttpApiError -> PreAuthPairingOutcome.NetworkUnavailable(
        data = null,
        host = host,
        port = port,
        localNetworkState = networkHelper?.currentLocalNetworkState() ?: LocalNetworkState.UNKNOWN,
        message = sessionRes.message,
      )

      is OwnerV2CallResult.NetworkError -> PreAuthPairingOutcome.NetworkUnavailable(
        data = null,
        host = host,
        port = port,
        localNetworkState = networkHelper?.currentLocalNetworkState() ?: LocalNetworkState.UNKNOWN,
        message = "Cannot reach Owner at $host:$port to verify approval status.",
      )
    }
  }

  private fun persistPairingRecord(
    businessId: String,
    businessName: String,
    trustedOwnerPublicKey: String,
    nowEpochMs: Long,
  ) {
    val current = pairingStorage.load()
    val thumbprint = LanV2SecureChannel.computeKeyThumbprint(trustedOwnerPublicKey)
    val record = OwnerPairingRecord(
      pairedBusinessId = businessId,
      pairedOwnerId = "owner_$thumbprint",
      pairedBusinessName = businessName.ifBlank { null },
      pairedAtEpochMs = nowEpochMs,
      lastVerifiedEpochMs = nowEpochMs,
      verificationStatus = BusinessVerificationStatus.VERIFIED,
      expiresAtEpochMs = null,
      isRevoked = false,
    )
    pairingStorage.save(
      OwnerPairingSnapshot(
        pairingRecord = record,
        connectionToken = "lan_v2_$thumbprint",
        syncMetadata = current.syncMetadata.copy(lastSyncErrorSummary = null),
      ),
    )
  }

  private fun markStoredPairingRevoked() {
    val current = pairingStorage.load()
    val existingRecord = current.pairingRecord ?: return
    pairingStorage.save(
      current.copy(
        pairingRecord = existingRecord.copy(isRevoked = true),
        connectionToken = null,
      ),
    )
  }

  private fun saveStatus(status: OwnerV2DeviceStatus, message: String) {
    identityStore.updateConfig { latest ->
      latest.copy(
        deviceStatus = status,
        lastStatusMessage = message.take(200),
      )
    }
  }

  private fun mapAuthError(err: OwnerV2CallResult.AuthOrApprovalError): PreAuthPairingOutcome =
    when (err.status) {
      OwnerV2DeviceStatus.REVOKED -> PreAuthPairingOutcome.Revoked(err.message)
      OwnerV2DeviceStatus.PENDING_APPROVAL -> {
        val cfg = identityStore.loadConfig()
        PreAuthPairingOutcome.PendingApproval(
          businessId = cfg.businessId,
          businessName = cfg.businessName,
          host = cfg.ownerHost,
          port = cfg.ownerPort,
          message = err.message,
        )
      }
      else -> PreAuthPairingOutcome.Rejected(
        err.message,
        status = err.status ?: OwnerV2DeviceStatus.REJECTED,
      )
    }
}
