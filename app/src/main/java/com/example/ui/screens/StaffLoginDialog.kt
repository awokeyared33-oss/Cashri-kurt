package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.data.qr.QrNsdManagerHelper
import com.example.data.qr.QrOrderingRepository
import com.example.data.qr.QrRepoResult
import com.example.data.qr.QrTokenStorage
import com.example.data.qr.WaiterHostConnectionConfig
import com.example.data.qr.WaiterRemoteClient
import com.example.data.qr.WaiterRemoteResult
import com.example.domain.auth.CashierSession
import com.example.domain.qr.QrOrderingContract
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJSecondaryButton
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import kotlinx.coroutines.launch

/**
 * Dual-mode local/LAN staff sign-in dialog:
 * - "This Device": Offline Cashier/Waiter PIN sign-in verified via PBKDF2-HMAC-SHA256 in local Room DB.
 * - "Join Cashier Host": Waiter phone connects over Wi-Fi/hotspot to Cashier-hosted port 8091 via NSD or IP.
 */
@Composable
fun StaffLoginDialog(
  defaultBusinessId: String,
  qrRepository: QrOrderingRepository?,
  waiterRemoteClient: WaiterRemoteClient?,
  tokenStorage: QrTokenStorage?,
  onAuthenticated: (CashierSession) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val nsdHelper = remember { QrNsdManagerHelper(context) }
  DisposableEffect(Unit) {
    onDispose { nsdHelper.stopDiscovery() }
  }

  val savedCfg = remember { tokenStorage?.loadWaiterHostConfig() ?: WaiterHostConnectionConfig() }
  var isRemoteTab by remember { mutableStateOf(savedCfg.host.isNotBlank()) }
  var businessId by remember { mutableStateOf(defaultBusinessId.ifBlank { savedCfg.businessId }) }
  var staffId by remember { mutableStateOf("") }
  var pin by remember { mutableStateOf("") }
  var hostIp by remember { mutableStateOf(savedCfg.host) }
  var hostPort by remember { mutableStateOf(savedCfg.port.toString()) }
  var staffToken by remember { mutableStateOf(savedCfg.staffToken) }
  var isSubmitting by remember { mutableStateOf(false) }
  var isDiscovering by remember { mutableStateOf(false) }
  var statusNote by remember { mutableStateOf<String?>(null) }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  Dialog(onDismissRequest = onDismiss) {
    Surface(
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier
          .padding(KJSpacing.Lg)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        Text(
          text = "Waiter / Local Staff Sign In",
          style = MaterialTheme.typography.titleMedium.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.Bold,
          ),
        )
        Text(
          text = "Works completely offline on your restaurant Wi-Fi or Cashier hotspot.",
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
          KJCategoryChip(
            label = "Join Cashier Host",
            isSelected = isRemoteTab,
            onClick = {
              isRemoteTab = true
              errorMessage = null
            },
            modifier = Modifier.testTag("staff_login_tab_remote"),
          )
          KJCategoryChip(
            label = "This Device",
            isSelected = !isRemoteTab,
            onClick = {
              isRemoteTab = false
              errorMessage = null
            },
            modifier = Modifier.testTag("staff_login_tab_local"),
          )
        }

        if (isRemoteTab) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Xs),
          ) {
            OutlinedTextField(
              value = hostIp,
              onValueChange = { hostIp = it.trim() },
              label = { Text("Cashier IP") },
              singleLine = true,
              modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
              value = hostPort,
              onValueChange = { hostPort = it.filter { ch -> ch.isDigit() }.take(5) },
              label = { Text("Port") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
              modifier = Modifier.weight(0.5f),
            )
          }
          KJSecondaryButton(
            text = if (isDiscovering) "Scanning local network…" else "Auto-Find Cashier Host",
            leadingIcon = Icons.Rounded.WifiFind,
            enabled = !isDiscovering,
            onClick = {
              isDiscovering = true
              statusNote = "Searching _kjmenu._tcp. on local Wi-Fi / hotspot…"
              errorMessage = null
              nsdHelper.discoverHosts(
                onHostResolved = { found ->
                  hostIp = found.host
                  hostPort = found.port.toString()
                  isDiscovering = false
                  statusNote = "Found ${found.serviceName} at ${found.host}:${found.port}"
                  nsdHelper.stopDiscovery()
                },
                onError = { err ->
                  isDiscovering = false
                  errorMessage = err
                },
              )
            },
            modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
            value = staffToken,
            onValueChange = { staffToken = it.trim() },
            label = { Text("Staff Pairing Token (from Cashier)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
        } else {
          OutlinedTextField(
            value = businessId,
            onValueChange = { businessId = it.trim() },
            label = { Text("Business ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
        }

        OutlinedTextField(
          value = staffId,
          onValueChange = { staffId = it.trim() },
          label = { Text("Staff ID") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("staff_login_id_input"),
        )
        OutlinedTextField(
          value = pin,
          onValueChange = { pin = it.filter { ch -> ch.isDigit() }.take(8) },
          label = { Text("PIN (4–8 digits)") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("staff_login_pin_input"),
        )

        statusNote?.let {
          Text(text = it, style = MaterialTheme.typography.labelSmall.copy(color = KJColors.PrimaryBlue))
        }
        errorMessage?.let {
          Text(text = it, style = MaterialTheme.typography.labelSmall.copy(color = KJColors.Danger))
        }

        Spacer(modifier = Modifier.height(KJSpacing.Xs))
        KJPrimaryButton(
          text = if (isSubmitting) "Signing in…" else "Sign In",
          enabled = !isSubmitting && staffId.isNotBlank() && pin.length in 4..8,
          onClick = {
            errorMessage = null
            isSubmitting = true
            scope.launch {
              if (isRemoteTab) {
                val client = waiterRemoteClient ?: run {
                  errorMessage = "Remote Waiter client unavailable."
                  isSubmitting = false
                  return@launch
                }
                val port = hostPort.toIntOrNull() ?: QrOrderingContract.QR_ORDERING_DEFAULT_PORT
                when (
                  val res = client.loginWaiter(
                    host = hostIp,
                    port = port,
                    expectedBusinessId = businessId,
                    staffToken = staffToken,
                    staffId = staffId,
                    pin = pin.toCharArray(),
                  )
                ) {
                  is WaiterRemoteResult.Success -> {
                    val (session, sessionToken) = res.value
                    tokenStorage?.saveWaiterHostConfig(
                      WaiterHostConnectionConfig(
                        host = hostIp,
                        port = port,
                        businessId = session.businessId.orEmpty(),
                        staffToken = staffToken,
                        staffSessionToken = sessionToken,
                      ),
                    )
                    pin = ""
                    isSubmitting = false
                    onAuthenticated(session)
                  }
                  is WaiterRemoteResult.Failure -> {
                    errorMessage = res.message
                    isSubmitting = false
                  }
                }
              } else {
                val repo = qrRepository ?: run {
                  errorMessage = "Local staff database unavailable."
                  isSubmitting = false
                  return@launch
                }
                when (
                  val res = repo.authenticateLocalStaff(
                    businessId = businessId,
                    staffId = staffId,
                    pin = pin.toCharArray(),
                  )
                ) {
                  is QrRepoResult.Success -> {
                    tokenStorage?.clearWaiterHostConfig()
                    pin = ""
                    isSubmitting = false
                    onAuthenticated(res.value.first)
                  }
                  is QrRepoResult.Error -> {
                    errorMessage = res.message
                    isSubmitting = false
                  }
                }
              }
            }
          },
          modifier = Modifier.testTag("staff_login_submit_button"),
        )
        if (isSubmitting) {
          CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
        }
        TextButton(
          onClick = onDismiss,
          modifier = Modifier.align(Alignment.End),
        ) {
          Text("Cancel")
        }
      }
    }
  }
}
