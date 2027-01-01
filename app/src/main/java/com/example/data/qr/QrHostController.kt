package com.example.data.qr

import android.content.Context
import com.example.data.catalog.ProductImageStorage
import com.example.domain.qr.QrOrderingContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class QrHostStatus(
  val isRunning: Boolean = false,
  val boundPort: Int = QrOrderingContract.QR_ORDERING_DEFAULT_PORT,
  val primaryIp: String = "127.0.0.1",
  val availableIps: List<String> = emptyList(),
  val nsdAdvertised: Boolean = false,
  val statusMessage: String = "QR server stopped",
  val businessId: String = "",
) {
  val baseUrl: String get() = "http://$primaryIp:$boundPort"
}

/**
 * Coordinates the Cashier-hosted QR ordering HTTP server, NSD advertisement, and automatic
 * re-announcement whenever Wi-Fi/hotspot networks change or DHCP reassigns an IP address.
 */
class QrHostController(
  context: Context,
  private val repository: QrOrderingRepository,
  private val tokenStorage: QrTokenStorage,
  private val productImageStorage: ProductImageStorage? = null,
  private val onStaffAuthEvent: ((businessId: String, action: String, outcome: String, actorId: String, details: String) -> Unit)? = null,
) {
  private val appContext = context.applicationContext
  private val nsdHelper = QrNsdManagerHelper(appContext)
  private val _status = MutableStateFlow(QrHostStatus())
  val status: StateFlow<QrHostStatus> = _status.asStateFlow()

  @Volatile
  private var activeBusinessId: String = ""

  @Volatile
  private var activeBusinessNameEn: String = "Kurt & Jambo Restaurant"

  @Volatile
  private var activeBusinessNameAm: String = "ኩርት እና ጃምቦ"

  private val server = QrOrderingHttpServer(
    repository = repository,
    businessIdProvider = { activeBusinessId },
    businessNameProvider = {
      val cached = repository.loadCachedBusinessNames(activeBusinessId)
      val en = cached?.first?.takeIf { it.isNotBlank() } ?: activeBusinessNameEn
      val am = cached?.second?.takeIf { it.isNotBlank() } ?: activeBusinessNameAm
      en to am
    },
    productImageStorage = productImageStorage,
    onStaffAuthEvent = onStaffAuthEvent,
  )

  fun startHosting(
    businessId: String,
    businessNameEnglish: String = "Kurt & Jambo Restaurant",
    businessNameAmharic: String = "ኩርት እና ጃምቦ",
    port: Int = QrOrderingContract.QR_ORDERING_DEFAULT_PORT,
  ) {
    val cleanBiz = businessId.trim()
    if (cleanBiz.isEmpty()) {
      _status.value = QrHostStatus(statusMessage = "Sign in to a business before starting QR ordering.")
      return
    }
    activeBusinessId = cleanBiz
    activeBusinessNameEn = businessNameEnglish.ifBlank { "Kurt & Jambo Restaurant" }
    activeBusinessNameAm = businessNameAmharic.ifBlank { "ኩርት እና ጃምቦ" }
    tokenStorage.getOrCreateStaffToken(cleanBiz)
    tokenStorage.setHostModeEnabled(cleanBiz, true)

    val ips = QrLocalNetworkHelper.enumerateLocalIpv4Addresses()
    val primary = ips.firstOrNull() ?: "127.0.0.1"
    val res = server.start(port)
    if (res.isSuccess) {
      val bound = res.getOrDefault(port)
      _status.value = QrHostStatus(
        isRunning = true,
        boundPort = bound,
        primaryIp = primary,
        availableIps = ips,
        nsdAdvertised = false,
        statusMessage = "Hosting QR ordering on $primary:$bound",
        businessId = cleanBiz,
      )
      QrHostForegroundService.startIfAllowed(appContext, "Live on $primary:$bound")
      nsdHelper.registerService(cleanBiz, bound) { ok, msg ->
        _status.value = _status.value.copy(
          nsdAdvertised = ok,
          statusMessage = if (ok) "Live on $primary:$bound • $msg" else "Live on $primary:$bound",
        )
      }
    } else {
      val err = res.exceptionOrNull()?.message ?: "Port $port busy"
      _status.value = QrHostStatus(
        isRunning = false,
        boundPort = port,
        primaryIp = primary,
        availableIps = ips,
        statusMessage = "Unable to start QR server: $err",
        businessId = cleanBiz,
      )
    }
  }

  fun stopHosting(persistDisabled: Boolean = false) {
    nsdHelper.unregisterService()
    server.stop()
    QrHostForegroundService.stop(appContext)
    if (persistDisabled && activeBusinessId.isNotBlank()) {
      tokenStorage.setHostModeEnabled(activeBusinessId, false)
    }
    _status.value = _status.value.copy(
      isRunning = false,
      nsdAdvertised = false,
      statusMessage = "QR server stopped",
    )
  }

  /**
   * Called automatically on Android `ConnectivityManager` callbacks when Wi-Fi/hotspot reconnects
   * or DHCP reassigns the Cashier phone's IP address.
   */
  fun onNetworkChanged() {
    val ips = QrLocalNetworkHelper.enumerateLocalIpv4Addresses()
    val primary = ips.firstOrNull() ?: "127.0.0.1"
    if (server.isRunning && activeBusinessId.isNotBlank()) {
      val port = server.boundPort
      _status.value = _status.value.copy(
        primaryIp = primary,
        availableIps = ips,
        statusMessage = "Network updated • Live on $primary:$port",
      )
      nsdHelper.registerService(activeBusinessId, port) { ok, _ ->
        _status.value = _status.value.copy(nsdAdvertised = ok)
      }
    } else {
      _status.value = _status.value.copy(primaryIp = primary, availableIps = ips)
    }
  }
}
