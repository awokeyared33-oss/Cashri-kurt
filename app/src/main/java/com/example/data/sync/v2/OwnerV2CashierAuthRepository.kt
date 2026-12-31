package com.example.data.sync.v2

import com.example.data.auth.CashierAuthRepository
import com.example.domain.auth.AuthResult
import com.example.domain.auth.CashierSession
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.SessionSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Production [CashierAuthRepository] backed by Owner LAN v2 `POST /api/v2/auth/cashier/verify`.
 *
 * Security guarantees:
 * - Strictly requires a paired & Owner-approved device (`OwnerV2DeviceStatus.APPROVED`).
 * - Reuses an active, non-expired `TRAFFIC`-keyed [OwnerV2Session] matching the pinned Owner
 *   identity so monotonic C2S/S2C sequence counters advance safely across requests.
 * - Evicts and re-establishes the device session at most once on stale HTTP 401 session errors.
 * - Never stores, caches, or logs plaintext PINs; unconditionally wipes [pin] in `finally`.
 * - Persists only non-sensitive identity metadata (`cashierId`, `cashierName`, `credentialVersion`,
 *   `verifiedAtMs`, `businessId`, `sessionId`).
 */
class OwnerV2CashierAuthRepository(
  private val identityStore: OwnerV2IdentityStore,
  private val client: OwnerV2LanClient,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val endpointResolver: OwnerV2EndpointResolver? = null,
) : CashierAuthRepository {

  private val sessionLock = Any()
  private val refreshLock = Any()
  private var activeSession: OwnerV2Session? = null

  override fun currentConnectionState(): LoginConnectionState {
    val cfg = identityStore.loadConfig()
    return if (cfg.hasPinnedOwner && cfg.deviceStatus == OwnerV2DeviceStatus.APPROVED) {
      LoginConnectionState.CONNECTED
    } else {
      LoginConnectionState.AUTH_NOT_CONFIGURED
    }
  }

  fun clearCachedSession() {
    synchronized(sessionLock) {
      activeSession?.close()
      activeSession = null
    }
  }

  override suspend fun authenticate(cashierId: String, pin: CharArray): AuthResult =
    try {
      withContext(ioDispatcher) {
        val cfg = identityStore.loadConfig()
        if (!cfg.hasPinnedOwner || cfg.deviceStatus != OwnerV2DeviceStatus.APPROVED) {
          clearCachedSession()
          return@withContext AuthResult.AuthUnavailable
        }

        val sessionRes = getOrEstablishSession(cfg)
        var session = when (sessionRes) {
          is OwnerV2CallResult.Success -> sessionRes.value
          is OwnerV2CallResult.NetworkError,
          is OwnerV2CallResult.HttpApiError,
          -> return@withContext AuthResult.ConnectionUnavailable
          is OwnerV2CallResult.AuthOrApprovalError -> {
            updateDeviceStatusIfDefinitive(cfg, sessionRes)
            return@withContext AuthResult.AuthUnavailable
          }
          is OwnerV2CallResult.IdentityMismatch,
          is OwnerV2CallResult.ProtocolDowngradeBlocked,
          -> return@withContext AuthResult.AuthUnavailable
        }

        var verifyRes = client.verifyCashierCredentials(session, cashierId, pin)
        if (verifyRes is OwnerV2CallResult.AuthOrApprovalError &&
          verifyRes.status == null && (
            verifyRes.rehandshakeRequired ||
              verifyRes.errorCode == OwnerV2ErrorCodes.REAUTH_REQUIRED ||
              verifyRes.errorCode == OwnerV2ErrorCodes.REFRESH_REPLAY_DETECTED ||
              (verifyRes.httpCode == 401 &&
                (verifyRes.errorCode == null || verifyRes.errorCode == OwnerV2ErrorCodes.SESSION_EXPIRED))
            )
        ) {
          // Owner evicted/expired the cached session; retry once with a fresh handshake.
          clearCachedSession()
          val refreshed = getOrEstablishSession(cfg)
          session = when (refreshed) {
            is OwnerV2CallResult.Success -> refreshed.value
            is OwnerV2CallResult.NetworkError,
            is OwnerV2CallResult.HttpApiError,
            -> return@withContext AuthResult.ConnectionUnavailable
            is OwnerV2CallResult.AuthOrApprovalError -> {
              updateDeviceStatusIfDefinitive(cfg, refreshed)
              return@withContext AuthResult.AuthUnavailable
            }
            is OwnerV2CallResult.IdentityMismatch,
            is OwnerV2CallResult.ProtocolDowngradeBlocked,
            -> return@withContext AuthResult.AuthUnavailable
          }
          verifyRes = client.verifyCashierCredentials(session, cashierId, pin)
        }

        mapVerifyResult(session, verifyRes, cfg)
      }
    } finally {
      pin.fill('\u0000')
    }

  private suspend fun getOrEstablishSession(cfg: OwnerV2ConnectionConfig): OwnerV2CallResult<OwnerV2Session> {
    val now = client.adjustedClockMs()
    val reusable = synchronized(sessionLock) {
      val cached = activeSession
      if (cached != null &&
        !cached.isClosed &&
        !cached.isExpired(now) &&
        cached.host == cfg.ownerHost &&
        cached.port == cfg.ownerPort &&
        LanV2SecureChannel.areBusinessIdsEqual(cached.businessId, cfg.businessId) &&
        LanV2SecureChannel.arePublicKeysEqual(cached.trustedOwnerPublicKey, cfg.trustedOwnerPublicKey)
      ) {
        cached
      } else {
        cached?.close()
        activeSession = null
        null
      }
    }
    if (reusable != null) {
      if (reusable.shouldRefresh(now)) {
        val refreshedOrReuse = synchronized(refreshLock) {
          val latest = synchronized(sessionLock) { activeSession }
          if (latest != null && latest !== reusable && !latest.isClosed && !latest.shouldRefresh(client.adjustedClockMs())) {
            return@synchronized OwnerV2CallResult.Success(latest)
          }
          val toRefresh = latest?.takeIf { !it.isClosed } ?: reusable
          if (toRefresh.isClosed) return@synchronized null
          val rotated = client.refreshSession(toRefresh)
          if (rotated is OwnerV2CallResult.Success) {
            synchronized(sessionLock) { activeSession = rotated.value }
            rotated
          } else {
            synchronized(sessionLock) {
              if (activeSession === toRefresh) activeSession = null
            }
            toRefresh.close()
            null
          }
        }
        if (refreshedOrReuse != null) {
          return refreshedOrReuse
        }
      } else {
        return OwnerV2CallResult.Success(reusable)
      }
    }

    var created = client.establishSession(
      host = cfg.ownerHost,
      port = cfg.ownerPort,
      businessId = cfg.businessId,
      trustedOwnerPublicKey = cfg.trustedOwnerPublicKey,
    )
    if (created is OwnerV2CallResult.NetworkError && endpointResolver != null) {
      val resolved = endpointResolver.resolveOwnerEndpoint(cfg)
      val latestCfg = identityStore.loadConfig()
      if (resolved != null &&
        LanV2SecureChannel.areBusinessIdsEqual(latestCfg.businessId, cfg.businessId) &&
        LanV2SecureChannel.arePublicKeysEqual(latestCfg.trustedOwnerPublicKey, cfg.trustedOwnerPublicKey) &&
        (resolved.host != cfg.ownerHost || resolved.port != cfg.ownerPort)
      ) {
        created = client.establishSession(
          host = resolved.host,
          port = resolved.port,
          businessId = cfg.businessId,
          trustedOwnerPublicKey = cfg.trustedOwnerPublicKey,
        )
      }
    }
    if (created is OwnerV2CallResult.Success) {
      synchronized(sessionLock) {
        activeSession?.close()
        activeSession = created.value
      }
    }
    return created
  }

  private fun mapVerifyResult(
    session: OwnerV2Session,
    res: OwnerV2CallResult<CashierCredentialVerifyResponseDto>,
    cfg: OwnerV2ConnectionConfig,
  ): AuthResult = when (res) {
    is OwnerV2CallResult.Success -> {
      val dto = res.value
      when (dto.parsedStatus) {
        CashierCredentialVerifyStatus.VERIFIED -> {
          if (!dto.authorized || dto.cashierId.isBlank()) {
            AuthResult.AuthUnavailable
          } else {
            val verifiedAt = dto.verifiedAtMs.takeIf { it > 0L } ?: clockMs()
            AuthResult.Success(
              CashierSession(
                sessionId = session.sessionId,
                cashierId = dto.cashierId,
                displayName = dto.cashierName.ifBlank { dto.cashierId },
                businessId = dto.businessId,
                role = "CASHIER",
                source = SessionSource.OWNER_AUTHENTICATED,
                authenticatedAtEpochMs = verifiedAt,
                expiresAtEpochMs = null,
                credentialVersion = dto.credentialVersion.coerceAtLeast(0),
                verifiedAtMs = verifiedAt,
              ),
            )
          }
        }
        CashierCredentialVerifyStatus.INVALID_CREDENTIALS -> AuthResult.InvalidCredentials
        CashierCredentialVerifyStatus.ACCOUNT_INACTIVE -> AuthResult.AccountUnavailable
        CashierCredentialVerifyStatus.RATE_LIMITED ->
          AuthResult.RateLimited(retryAfterSeconds = dto.retryAfterSeconds.coerceAtLeast(0))
        null -> AuthResult.AuthUnavailable
      }
    }

    is OwnerV2CallResult.NetworkError -> AuthResult.ConnectionUnavailable

    is OwnerV2CallResult.HttpApiError -> {
      if (res.httpCode == 429) {
        AuthResult.RateLimited(retryAfterSeconds = (res.retryAfterSeconds ?: 5).coerceAtLeast(0))
      } else {
        AuthResult.ConnectionUnavailable
      }
    }

    is OwnerV2CallResult.AuthOrApprovalError -> {
      clearCachedSession()
      updateDeviceStatusIfDefinitive(cfg, res)
      AuthResult.AuthUnavailable
    }

    is OwnerV2CallResult.IdentityMismatch,
    is OwnerV2CallResult.ProtocolDowngradeBlocked,
    -> {
      clearCachedSession()
      AuthResult.AuthUnavailable
    }
  }

  private fun updateDeviceStatusIfDefinitive(
    cfg: OwnerV2ConnectionConfig,
    err: OwnerV2CallResult.AuthOrApprovalError,
  ) {
    val definitive = err.status ?: return
    if (err.httpCode == 403 && definitive != cfg.deviceStatus) {
      identityStore.updateConfig { latest ->
        if (definitive == latest.deviceStatus) {
          latest
        } else {
          latest.copy(
            deviceStatus = definitive,
            lastStatusMessage = err.message.take(200),
          )
        }
      }
    }
  }
}
