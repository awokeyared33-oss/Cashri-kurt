package com.example.data.sync.v2

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings

/**
 * Lightweight, zero-permission local network inspection and Wi-Fi settings launcher
 * compatible with Android 7.0+ (API 24+).
 *
 * Avoids requesting location permissions or running continuous network polling.
 */
enum class LocalNetworkState {
  WIFI_OR_ETHERNET_CONNECTED,
  CELLULAR_ONLY,
  OFFLINE,
  UNKNOWN,
}

interface OwnerV2NetworkHelper {
  fun currentLocalNetworkState(): LocalNetworkState
  fun openWifiSettings(context: Context): Boolean
}

class AndroidOwnerV2NetworkHelper(
  context: Context,
) : OwnerV2NetworkHelper {
  private val appContext = context.applicationContext

  override fun currentLocalNetworkState(): LocalNetworkState {
    val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      ?: return LocalNetworkState.UNKNOWN
    return runCatching {
      val network = cm.activeNetwork ?: return@runCatching LocalNetworkState.OFFLINE
      val caps = cm.getNetworkCapabilities(network) ?: return@runCatching LocalNetworkState.OFFLINE
      when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
          caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
          LocalNetworkState.WIFI_OR_ETHERNET_CONNECTED
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
          LocalNetworkState.CELLULAR_ONLY
        else -> LocalNetworkState.UNKNOWN
      }
    }.getOrDefault(LocalNetworkState.UNKNOWN)
  }

  override fun openWifiSettings(context: Context): Boolean {
    val primaryIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      Intent(Settings.Panel.ACTION_WIFI)
    } else {
      Intent(Settings.ACTION_WIFI_SETTINGS)
    }.apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (runCatching { context.startActivity(primaryIntent) }.isSuccess) {
      return true
    }
    val fallbackIntent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching { context.startActivity(fallbackIntent) }.isSuccess
  }
}
