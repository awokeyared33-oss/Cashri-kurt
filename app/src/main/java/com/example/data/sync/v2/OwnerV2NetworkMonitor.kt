package com.example.data.sync.v2

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Lightweight, battery-friendly local-network connectivity observer.
 * Triggers a single retry callback when Wi-Fi / LAN becomes available rather than running
 * aggressive continuous polling loops on older 2 GB RAM devices.
 */
class OwnerV2NetworkMonitor(
  context: Context,
  private val onLocalNetworkAvailable: () -> Unit,
) {
  private val connectivityManager =
    context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
  private var registered = false

  private val callback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
      val caps = connectivityManager?.getNetworkCapabilities(network) ?: return
      val isLocalCapable = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
      if (isLocalCapable) {
        onLocalNetworkAvailable()
      }
    }
  }

  fun start() {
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

  fun stop() {
    if (!registered) return
    runCatching {
      connectivityManager?.unregisterNetworkCallback(callback)
    }
    registered = false
  }
}
