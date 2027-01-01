package com.example.data.qr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Lightweight Foreground Service keeping the Cashier local QR Ordering Server alive when the
 * app moves to the background during table service.
 *
 * Uses `foregroundServiceType="dataSync"` for Android 14+ (API 34+) compliance and gracefully
 * handles `onTimeout()` on Android 15+ (API 35+) as well as missing notification permissions.
 */
class QrHostForegroundService : Service() {

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopForegroundCompat()
      stopSelf()
      return START_NOT_STICKY
    }
    val hostLabel = intent?.getStringExtra(EXTRA_HOST_LABEL).orEmpty()
      .ifBlank { "Local QR ordering active" }
    val notification = buildNotification(hostLabel)
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        startForeground(
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
      } else {
        startForeground(NOTIFICATION_ID, notification)
      }
    } catch (_: Throwable) {
      // Gracefully fail closed without crashing on restricted OEM / denied notification setups
      stopSelf()
      return START_NOT_STICKY
    }
    return START_STICKY
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    stopForegroundCompat()
    stopSelf(startId)
  }

  private fun stopForegroundCompat() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      stopForeground(STOP_FOREGROUND_REMOVE)
    } else {
      @Suppress("DEPRECATION")
      stopForeground(true)
    }
  }

  private fun buildNotification(contentText: String): Notification {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        CHANNEL_ID,
        "Local QR Menu Server",
        NotificationManager.IMPORTANCE_LOW,
      ).apply {
        description = "Keeps the offline table QR menu server reachable on local Wi-Fi."
        setShowBadge(false)
      }
      nm.createNotificationChannel(channel)
      return Notification.Builder(this, CHANNEL_ID)
        .setContentTitle("Kurt & Jambo QR Server")
        .setContentText(contentText)
        .setSmallIcon(android.R.drawable.stat_sys_upload_done)
        .setOngoing(true)
        .build()
    }
    @Suppress("DEPRECATION")
    return Notification.Builder(this)
      .setContentTitle("Kurt & Jambo QR Server")
      .setContentText(contentText)
      .setSmallIcon(android.R.drawable.stat_sys_upload_done)
      .setOngoing(true)
      .build()
  }

  companion object {
    const val CHANNEL_ID = "kj_qr_host_service"
    const val NOTIFICATION_ID = 4109
    const val ACTION_START = "com.example.qr.ACTION_START_HOST"
    const val ACTION_STOP = "com.example.qr.ACTION_STOP_HOST"
    const val EXTRA_HOST_LABEL = "extra_host_label"

    fun startIfAllowed(context: Context, hostLabel: String) {
      val intent = Intent(context, QrHostForegroundService::class.java).apply {
        action = ACTION_START
        putExtra(EXTRA_HOST_LABEL, hostLabel)
      }
      runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          context.startForegroundService(intent)
        } else {
          context.startService(intent)
        }
      }
    }

    fun stop(context: Context) {
      runCatching {
        context.stopService(Intent(context, QrHostForegroundService::class.java))
      }
    }
  }
}
