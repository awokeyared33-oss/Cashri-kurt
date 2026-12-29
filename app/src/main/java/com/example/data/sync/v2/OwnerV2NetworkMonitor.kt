package com.example.data.sync.v2

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Lightweight, battery-friendly local-network connectivity observer.
 * Triggers callbacks when Wi-Fi / LAN becomes available, switches networks (e.g., router <->
 * Owner hotspot), or disconnects, without running continuous polling loops.
 */
class OwnerV2NetworkMonitor(
  context: Context,
  private val onLocalNetworkAvailable: () -> Unit,
  private val onLocalNetworkLost: () -> Unit = {},
) {
  private val connectivityManager =
    context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
  private val lock = Any()
  private var registered = false
  private var activeLocalNetwork: Network? = null

  private val callback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
      val caps = connectivityManager?.getNetworkCapabilities(network) ?: return
      if (!isLocalCapable(caps)) return
      val shouldNotify = synchronized(lock) {
        val changed = activeLocalNetwork != network
        activeLocalNetwork = network
        changed
      }
      if (shouldNotify) {
        onLocalNetworkAvailable()
      }
    }

    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
      if (!isLocalCapable(networkCapabilities)) return
      val shouldNotify = synchronized(lock) {
        val changed = activeLocalNetwork != network
        if (changed) activeLocalNetwork = network
        changed
      }
      if (shouldNotify) {
        onLocalNetworkAvailable()
      }
    }

    override fun onLost(network: Network) {
      val wasActive = synchronized(lock) {
        if (activeLocalNetwork == network) {
          activeLocalNetwork = null
          true
        } else {
          false
        }
      }
      if (wasActive) {
        onLocalNetworkLost()
      }
    }
  }

  private fun isLocalCapable(caps: NetworkCapabilities): Boolean =
    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
      caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

  fun start() {
    synchronized(lock) {
      if (registered) return
      val cm = connectivityManager ?: return
      val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        .build()
      runCatching {
        cm.registerNetworkCallback(request, callback)
        registered = true
      }
    }
  }

  fun stop() {
    synchronized(lock) {
      if (!registered) return
      runCatching {
        connectivityManager?.unregisterNetworkCallback(callback)
      }
      activeLocalNetwork = null
      registered = false
    }
  }
}
