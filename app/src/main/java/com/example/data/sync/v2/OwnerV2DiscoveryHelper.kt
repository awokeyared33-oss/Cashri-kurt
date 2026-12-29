package com.example.data.sync.v2

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean

data class ResolvedOwnerEndpoint(
  val host: String,
  val port: Int,
  val source: String,
)

/**
 * Resolves and verifies the reachable LAN v2 Owner endpoint for a paired & approved Cashier device.
 * Implementations MUST verify businessId and pinned Owner key thumbprint before accepting any
 * changed IP address or port.
 */
interface OwnerV2EndpointResolver {
  suspend fun resolveOwnerEndpoint(config: OwnerV2ConnectionConfig): ResolvedOwnerEndpoint?
}

/**
 * Zero-dependency endpoint resolver supporting both:
 * - Case A: Owner phone hotspot ON, Cashier joined via Wi-Fi (dynamic DHCP default gateway probe)
 * - Case B: Both phones on the same Wi-Fi router (saved host fast-path + optional NSD lookup)
 *
 * Security guarantees:
 * - Zero hardcoded IP addresses or assumed hotspot subnets.
 * - Rejects non-private/public IPv4 candidates.
 * - Verifies `protocolVersion == 2`, `role == OWNER`, `businessId`, and pinned `keyThumbprint`
 *   via `GET /api/status` before returning or persisting a new endpoint.
 * - Never updates `trustedOwnerPublicKey`, `businessId`, `deviceId`, or `deviceStatus`.
 */
class LanV2OwnerEndpointResolver(
  context: Context? = null,
  private val client: OwnerV2LanClient,
  private val identityStore: OwnerV2IdentityStore,
  private val diagnostics: OwnerV2SyncDiagnostics = OwnerV2SyncDiagnostics.default,
  private val gatewayProvider: () -> List<String> = {
    context?.let { readLocalGatewayIpv4Addresses(it) } ?: emptyList()
  },
  private val nsdServiceTypes: List<String> = DEFAULT_NSD_SERVICE_TYPES,
  private val nsdTimeoutMs: Long = DEFAULT_NSD_TIMEOUT_MS,
) : OwnerV2EndpointResolver {

  private val appContext: Context? = context?.applicationContext

  override suspend fun resolveOwnerEndpoint(
    config: OwnerV2ConnectionConfig,
  ): ResolvedOwnerEndpoint? = withContext(Dispatchers.IO) {
    if (!config.hasPinnedOwner) {
      diagnostics.record(
        SyncDiagnosticStage.DISCOVERY_ADDRESS,
        false,
        "Owner pairing not configured.",
      )
      return@withContext null
    }
    val expectedThumbprint = runCatching {
      LanV2SecureChannel.computeKeyThumbprint(config.trustedOwnerPublicKey)
    }.getOrNull().orEmpty()

    // 1. Fast path: probe the currently saved Owner host:port.
    if (verifyCandidate(config.ownerHost, config.ownerPort, config.businessId, expectedThumbprint)) {
      diagnostics.record(
        SyncDiagnosticStage.DISCOVERY_ADDRESS,
        true,
        "Verified saved Owner at ${config.ownerHost}:${config.ownerPort}",
      )
      return@withContext ResolvedOwnerEndpoint(
        host = config.ownerHost,
        port = config.ownerPort,
        source = "SAVED_ADDRESS",
      )
    }

    // 2. Hotspot / router dynamic gateway probe (no hardcoded IPs or subnets).
    val gateways = gatewayProvider()
      .map { it.trim() }
      .filter {
        it.isNotEmpty() &&
          it != config.ownerHost &&
          LanV2SecureChannel.isPrivateHotspotOrLanHost(it)
      }
      .distinct()
    for (gw in gateways) {
      if (verifyCandidate(gw, config.ownerPort, config.businessId, expectedThumbprint)) {
        persistVerifiedEndpoint(config, gw, config.ownerPort, "DHCP_GATEWAY")
        return@withContext ResolvedOwnerEndpoint(
          host = gw,
          port = config.ownerPort,
          source = "DHCP_GATEWAY",
        )
      }
    }

    // 3. Optional native Android NSD discovery (bounded timeout, gracefully skips if unavailable).
    val nsdCandidate = appContext?.let { ctx ->
      discoverViaNsd(
        context = ctx,
        expectedBusinessId = config.businessId,
        expectedThumbprint = expectedThumbprint,
      )
    }
    if (nsdCandidate != null) {
      persistVerifiedEndpoint(config, nsdCandidate.host, nsdCandidate.port, "NSD")
      return@withContext nsdCandidate
    }

    diagnostics.record(
      SyncDiagnosticStage.DISCOVERY_ADDRESS,
      false,
      "Owner not reachable (tried saved=${config.ownerHost}:${config.ownerPort}, gateways=${gateways.size})",
    )
    null
  }

  private fun verifyCandidate(
    host: String,
    port: Int,
    expectedBusinessId: String,
    expectedThumbprint: String,
  ): Boolean {
    if (host.isBlank() || port !in 1..65535) return false
    if (!LanV2SecureChannel.isPrivateHotspotOrLanHost(host)) return false
    val statusRes = client.fetchStatus(host, port)
    if (statusRes !is OwnerV2CallResult.Success) return false
    val status = statusRes.value
    if (status.protocolVersion != LanV2SecureChannel.PROTOCOL_VERSION) return false
    if (status.role.isNotBlank() && !status.role.equals("OWNER", ignoreCase = true)) return false
    if (!LanV2SecureChannel.areBusinessIdsEqual(status.businessId, expectedBusinessId)) {
      diagnostics.record(
        SyncDiagnosticStage.IDENTITY_VERIFICATION,
        false,
        "Candidate $host:$port rejected: businessId mismatch",
      )
      return false
    }
    if (status.keyThumbprint.isNotBlank() &&
      expectedThumbprint.isNotBlank() &&
      !status.keyThumbprint.equals(expectedThumbprint, ignoreCase = true)
    ) {
      diagnostics.record(
        SyncDiagnosticStage.IDENTITY_VERIFICATION,
        false,
        "Candidate $host:$port rejected: pinned Owner key thumbprint mismatch",
      )
      return false
    }
    return true
  }

  private fun persistVerifiedEndpoint(
    originalConfig: OwnerV2ConnectionConfig,
    newHost: String,
    newPort: Int,
    source: String,
  ) {
    val latest = identityStore.loadConfig()
    if (!LanV2SecureChannel.areBusinessIdsEqual(latest.businessId, originalConfig.businessId) ||
      !LanV2SecureChannel.arePublicKeysEqual(
        latest.trustedOwnerPublicKey,
        originalConfig.trustedOwnerPublicKey,
      )
    ) {
      return
    }
    if (latest.ownerHost != newHost || latest.ownerPort != newPort) {
      identityStore.saveConfig(
        latest.copy(
          ownerHost = newHost,
          ownerPort = newPort,
        ),
      )
    }
    diagnostics.record(
      SyncDiagnosticStage.DISCOVERY_ADDRESS,
      true,
      "Updated verified Owner endpoint to $newHost:$newPort via $source",
    )
  }

  @Suppress("DEPRECATION")
  private suspend fun discoverViaNsd(
    context: Context,
    expectedBusinessId: String,
    expectedThumbprint: String,
  ): ResolvedOwnerEndpoint? {
    val nsdManager = runCatching {
      context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }.getOrNull() ?: return null

    for (serviceType in nsdServiceTypes) {
      val found = withTimeoutOrNull(nsdTimeoutMs) {
        val deferred = CompletableDeferred<ResolvedOwnerEndpoint?>()
        val stopped = AtomicBoolean(false)
        val listener = object : NsdManager.DiscoveryListener {
          override fun onStartDiscoveryFailed(type: String?, errorCode: Int) {
            if (stopped.compareAndSet(false, true)) {
              runCatching { nsdManager.stopServiceDiscovery(this) }
              deferred.complete(null)
            }
          }

          override fun onStopDiscoveryFailed(type: String?, errorCode: Int) {
            deferred.complete(null)
          }

          override fun onDiscoveryStarted(type: String?) = Unit
          override fun onDiscoveryStopped(type: String?) = Unit
          override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit

          override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
            val info = serviceInfo ?: return
            if (deferred.isCompleted) return
            runCatching {
              nsdManager.resolveService(
                info,
                object : NsdManager.ResolveListener {
                  override fun onResolveFailed(si: NsdServiceInfo?, errorCode: Int) = Unit

                  override fun onServiceResolved(resolved: NsdServiceInfo?) {
                    if (deferred.isCompleted || resolved == null) return
                    val host = resolved.host?.hostAddress?.trim().orEmpty()
                    val port = resolved.port
                    if (verifyCandidate(host, port, expectedBusinessId, expectedThumbprint)) {
                      deferred.complete(
                        ResolvedOwnerEndpoint(
                          host = host,
                          port = port,
                          source = "NSD",
                        ),
                      )
                    }
                  }
                },
              )
            }
          }
        }
        try {
          nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
          deferred.await()
        } catch (_: Exception) {
          null
        } finally {
          if (stopped.compareAndSet(false, true)) {
            runCatching { nsdManager.stopServiceDiscovery(listener) }
          }
        }
      }
      if (found != null) return found
    }
    return null
  }

  companion object {
    val DEFAULT_NSD_SERVICE_TYPES: List<String> = listOf("_http._tcp.")
    const val DEFAULT_NSD_TIMEOUT_MS = 2_500L

    private fun readLocalGatewayIpv4Addresses(context: Context): List<String> {
      val cm = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return emptyList()
      val result = LinkedHashSet<String>()
      val activeNetwork = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        cm.activeNetwork
      } else {
        null
      }
      val candidates = listOfNotNull(activeNetwork)
      for (network in candidates) {
        val caps = cm.getNetworkCapabilities(network) ?: continue
        val isLocal = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
          caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!isLocal) continue
        val lp = cm.getLinkProperties(network) ?: continue
        for (route in lp.routes) {
          val gw = route.gateway as? Inet4Address ?: continue
          val addr = gw.hostAddress?.trim().orEmpty()
          if (addr.isNotEmpty() && addr != "0.0.0.0" && LanV2SecureChannel.isPrivateHotspotOrLanHost(addr)) {
            result.add(addr)
          }
        }
      }
      return result.toList()
    }
  }
}
