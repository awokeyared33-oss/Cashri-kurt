package com.example.data.qr

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.example.domain.qr.QrOrderingContract
import java.net.Inet4Address
import java.net.NetworkInterface

data class DiscoveredQrHost(
  val serviceName: String,
  val host: String,
  val port: Int,
)

/**
 * Zero-permission local network IPv4 enumerator and Android NSD (`_kjmenu._tcp.`) helper.
 * Supports:
 * - Cashier phone hosting Android Portable Hotspot (`ap0`, `swlan0`, `wlan0`, `rndis0`)
 * - Dedicated venue Wi-Fi router (`wlan0`, `eth0`)
 * - Dynamic IP reassignment recovery without hardcoded IP addresses.
 */
object QrLocalNetworkHelper {

  /**
   * Returns all non-loopback private/hotspot IPv4 addresses sorted with hotspot/Wi-Fi interfaces first.
   */
  fun enumerateLocalIpv4Addresses(): List<String> = runCatching {
    val preferred = mutableListOf<String>()
    val others = mutableListOf<String>()
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching emptyList()
    while (interfaces.hasMoreElements()) {
      val ni = interfaces.nextElement()
      if (!ni.isUp || ni.isLoopback) continue
      val name = ni.name.orEmpty().lowercase()
      val isLikelyLan = name.startsWith("wlan") || name.startsWith("ap") ||
        name.startsWith("swlan") || name.startsWith("eth") || name.startsWith("rndis") ||
        name.startsWith("softap") || name.startsWith("wifi")
      val addrs = ni.inetAddresses
      while (addrs.hasMoreElements()) {
        val addr = addrs.nextElement()
        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
          val ip = addr.hostAddress ?: continue
          if (isPrivateIpv4(ip)) {
            if (isLikelyLan) preferred.add(ip) else others.add(ip)
          }
        }
      }
    }
    (preferred + others).distinct()
  }.getOrDefault(emptyList())

  fun primaryLocalIpv4(): String =
    enumerateLocalIpv4Addresses().firstOrNull() ?: "127.0.0.1"

  fun isPrivateIpv4(ip: String): Boolean {
    val parts = ip.split('.')
    if (parts.size != 4) return false
    val a = parts[0].toIntOrNull() ?: return false
    val b = parts[1].toIntOrNull() ?: return false
    return a == 10 ||
      (a == 192 && b == 168) ||
      (a == 172 && b in 16..31) ||
      a == 127
  }

  fun serviceNameForBusiness(businessId: String): String {
    val prefix = businessId.trim().replace(Regex("[^A-Za-z0-9]"), "").take(10).ifBlank { "LOCAL" }
    return "KJMenu-$prefix"
  }
}

/**
 * Registers `_kjmenu._tcp.` via Android `NsdManager` when Cashier hosts the QR ordering server,
 * and discovers `_kjmenu._tcp.` hosts when running in Waiter remote mode.
 */
class QrNsdManagerHelper(
  context: Context,
) {
  private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
  private var registrationListener: NsdManager.RegistrationListener? = null
  private var discoveryListener: NsdManager.DiscoveryListener? = null
  private val lock = Any()

  fun registerService(
    businessId: String,
    port: Int,
    onResult: (Boolean, String) -> Unit = { _, _ -> },
  ): Unit = synchronized(lock) {
    unregisterService()
    val mgr = nsdManager ?: run {
      onResult(false, "NSD service unavailable on this device.")
      return
    }
    val serviceInfo = NsdServiceInfo().apply {
      serviceName = QrLocalNetworkHelper.serviceNameForBusiness(businessId)
      serviceType = QrOrderingContract.NSD_SERVICE_TYPE
      this.port = port
    }
    val listener = object : NsdManager.RegistrationListener {
      override fun onServiceRegistered(info: NsdServiceInfo) {
        onResult(true, "Advertised as ${info.serviceName} (${QrOrderingContract.NSD_SERVICE_TYPE})")
      }

      override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
        onResult(false, "NSD registration failed (code $errorCode)")
      }

      override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
      override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
    }
    registrationListener = listener
    runCatching {
      mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
    }.onFailure {
      registrationListener = null
      onResult(false, it.message ?: "NSD registration error")
    }
    Unit
  }

  fun unregisterService(): Unit = synchronized(lock) {
    val listener = registrationListener ?: return
    registrationListener = null
    runCatching { nsdManager?.unregisterService(listener) }
    Unit
  }

  fun discoverHosts(
    onHostResolved: (DiscoveredQrHost) -> Unit,
    onError: (String) -> Unit = {},
  ): Unit = synchronized(lock) {
    stopDiscovery()
    val mgr = nsdManager ?: run {
      onError("NSD discovery unavailable on this device.")
      return
    }
    val listener = object : NsdManager.DiscoveryListener {
      override fun onDiscoveryStarted(regType: String) = Unit

      override fun onServiceFound(service: NsdServiceInfo) {
        if (!service.serviceType.contains("_kjmenu._tcp")) return
        runCatching {
          mgr.resolveService(
            service,
            object : NsdManager.ResolveListener {
              override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
              override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host?.hostAddress ?: return
                if (host.isNotBlank() && info.port > 0) {
                  onHostResolved(DiscoveredQrHost(info.serviceName.orEmpty(), host, info.port))
                }
              }
            },
          )
        }
      }

      override fun onServiceLost(service: NsdServiceInfo) = Unit
      override fun onDiscoveryStopped(serviceType: String) = Unit
      override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
        onError("NSD discovery start failed (code $errorCode)")
      }
      override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
    }
    discoveryListener = listener
    runCatching {
      mgr.discoverServices(QrOrderingContract.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }.onFailure {
      discoveryListener = null
      onError(it.message ?: "NSD discovery error")
    }
    Unit
  }

  fun stopDiscovery(): Unit = synchronized(lock) {
    val listener = discoveryListener ?: return
    discoveryListener = null
    runCatching { nsdManager?.stopServiceDiscovery(listener) }
    Unit
  }
}
