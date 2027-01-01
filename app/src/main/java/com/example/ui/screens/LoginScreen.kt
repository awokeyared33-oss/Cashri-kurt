package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.LoginValidationError
import com.example.domain.auth.SessionMessage
import com.example.ui.auth.LoginAuthError
import com.example.ui.auth.LoginPairingUiState
import com.example.ui.auth.LoginUiState
import com.example.ui.components.KJBrandHeader
import com.example.ui.components.KJLoginWavePanel
import com.example.ui.sync.OwnerQrScannerDialog
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import com.example.ui.theme.ManropeFontFamily

/**
 * Approved Kurt & Jambo Cashier Login Screen with pre-auth Owner LAN v2 QR pairing.
 *
 * Allows scanning the Owner QR code BEFORE entering any Cashier ID or PIN, guides Wi-Fi/hotspot
 * connectivity when unreachable, tracks PENDING_APPROVAL / APPROVED / REJECTED / REVOKED states,
 * and preserves normal Cashier ID/PIN login for previously paired devices.
 */
@Composable
fun LoginScreen(
  uiState: LoginUiState,
  onCashierIdChange: (String) -> Unit,
  onPinChange: (String) -> Unit,
  onTogglePinVisibility: () -> Unit,
  onSubmitLogin: () -> Unit,
  onDebugPreviewAccess: () -> Unit,
  modifier: Modifier = Modifier,
  sessionNotice: SessionMessage? = null,
  showDebugQuickAccess: Boolean = BuildConfig.DEBUG,
  onScanOwnerQrClick: () -> Unit = {},
  onDismissQrScanner: () -> Unit = {},
  onQrScanned: (String) -> Unit = {},
  onCheckApprovalStatus: () -> Unit = {},
  onRecheckNetworkAndPair: () -> Unit = {},
  onOpenWifiSettings: () -> Unit = {},
  onConfirmReplaceExistingOwner: () -> Unit = {},
  onCancelReplaceExistingOwner: () -> Unit = {},
  onDismissPairingBanner: () -> Unit = {},
  onOpenStaffLogin: (() -> Unit)? = null,
) {
  val focusManager = LocalFocusManager.current

  if (uiState.isQrScannerOpen) {
    OwnerQrScannerDialog(
      onQrDecoded = onQrScanned,
      onDismiss = onDismissQrScanner,
    )
  }

  if (uiState.pairingUiState == LoginPairingUiState.CONFLICT_EXISTING_OWNER) {
    AlertDialog(
      onDismissRequest = onCancelReplaceExistingOwner,
      title = {
        Text(text = stringResource(R.string.login_pairing_conflict_title))
      },
      text = {
        Text(
          text = stringResource(
            R.string.login_pairing_conflict_message,
            uiState.conflictExistingBusinessId,
            uiState.conflictIncomingBusinessId,
          ),
        )
      },
      confirmButton = {
        Button(
          onClick = onConfirmReplaceExistingOwner,
          modifier = Modifier.testTag("login_pairing_conflict_confirm"),
        ) {
          Text(stringResource(R.string.login_pairing_conflict_confirm))
        }
      },
      dismissButton = {
        TextButton(
          onClick = onCancelReplaceExistingOwner,
          modifier = Modifier.testTag("login_pairing_conflict_cancel"),
        ) {
          Text(stringResource(R.string.action_cancel))
        }
      },
    )
  }

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.White)
      .windowInsetsPadding(WindowInsets.systemBars)
      .imePadding()
      .testTag("screen_login"),
    contentAlignment = Alignment.TopCenter,
  ) {
    // Proportional targets kept aligned with design specs across 4.5"–6.5" viewports
    val upperMinHeight = (maxHeight * 0.19f).coerceIn(96.dp, 168.dp)
    val waveMinHeight = (maxHeight * 0.58f).coerceIn(360.dp, 540.dp)
    val footerMinHeight = (maxHeight * 0.13f).coerceIn(64.dp, 128.dp)
    val isCompactHeight = maxHeight < 640.dp

    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth)
        .verticalScroll(rememberScrollState()),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      // Upper white brand header
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = upperMinHeight)
          .padding(
            top = if (isCompactHeight) KJSpacing.Xs else KJSpacing.Sm,
            bottom = if (isCompactHeight) 2.dp else KJSpacing.Xs,
          )
          .testTag("login_upper_header"),
        contentAlignment = Alignment.Center,
      ) {
        KJBrandHeader(
          showCashierBadge = false,
          showTagline = false,
          logoSize = if (isCompactHeight) 48.dp else 54.dp,
        )
      }

      // Main deep-blue organic curved-zigzag section
      KJLoginWavePanel(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = waveMinHeight)
          .testTag("login_wave_panel"),
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(
              start = KJSpacing.Xl,
              end = KJSpacing.Xl,
              top = if (isCompactHeight) 24.dp else 36.dp,
              bottom = if (isCompactHeight) 20.dp else 30.dp,
            ),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = stringResource(R.string.brand_name),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = if (isCompactHeight) 20.sp else 21.sp,
            color = KJColors.White,
            textAlign = TextAlign.Center,
          )
          Text(
            text = stringResource(R.string.brand_role_cashier),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = if (isCompactHeight) 15.sp else 16.sp,
            letterSpacing = 1.6.sp,
            color = KJColors.White,
            textAlign = TextAlign.Center,
          )

          Spacer(modifier = Modifier.height(if (isCompactHeight) KJSpacing.Xs else KJSpacing.Sm))

          Text(
            text = stringResource(R.string.login_welcome_back),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = KJColors.White,
            textAlign = TextAlign.Center,
          )
          Text(
            text = stringResource(R.string.login_subtitle),
            style = MaterialTheme.typography.bodySmall.copy(
              color = Color(0xFFDCE6FB),
              fontSize = 12.sp,
            ),
            textAlign = TextAlign.Center,
          )

          Spacer(modifier = Modifier.height(if (isCompactHeight) KJSpacing.Sm else KJSpacing.Md))

          // Prominent Owner QR Scan CTA — works BEFORE entering Cashier ID or PIN
          Button(
            onClick = {
              focusManager.clearFocus()
              onScanOwnerQrClick()
            },
            enabled = !uiState.isPairingBusy,
            shape = RoundedCornerShape(KJCornerRadius.Button),
            colors = ButtonDefaults.buttonColors(
              containerColor = KJColors.White,
              contentColor = KJColors.PrimaryBlue,
              disabledContainerColor = KJColors.White.copy(alpha = 0.7f),
              disabledContentColor = KJColors.PrimaryBlue.copy(alpha = 0.7f),
            ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 1.dp),
            contentPadding = PaddingValues(horizontal = KJSpacing.Md, vertical = 10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("login_scan_owner_qr_button"),
          ) {
            if (uiState.isPairingBusy) {
              CircularProgressIndicator(
                color = KJColors.PrimaryBlue,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(KJSpacing.Sm))
              Text(
                text = stringResource(
                  if (uiState.pairingUiState == LoginPairingUiState.CHECKING_NETWORK) {
                    R.string.login_checking_network
                  } else {
                    R.string.login_pairing_in_progress
                  },
                ),
                style = MaterialTheme.typography.labelMedium.copy(
                  color = KJColors.PrimaryBlue,
                  fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
              )
            } else {
              Icon(
                imageVector = Icons.Rounded.QrCodeScanner,
                contentDescription = null,
                tint = KJColors.PrimaryBlue,
                modifier = Modifier.size(20.dp),
              )
              Spacer(modifier = Modifier.width(KJSpacing.Sm))
              Text(
                text = stringResource(R.string.login_scan_owner_qr_action),
                style = MaterialTheme.typography.labelLarge.copy(
                  color = KJColors.PrimaryBlue,
                  fontWeight = FontWeight.Bold,
                  fontSize = 14.sp,
                ),
                maxLines = 1,
              )
            }
          }

          // Pairing & Approval Status Panel (when active)
          if (uiState.pairingUiState != LoginPairingUiState.Idle &&
            uiState.pairingUiState != LoginPairingUiState.CONFLICT_EXISTING_OWNER &&
            !uiState.isPairingBusy
          ) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            LoginPairingStatusCard(
              uiState = uiState,
              onCheckApprovalStatus = onCheckApprovalStatus,
              onRecheckNetworkAndPair = onRecheckNetworkAndPair,
              onOpenWifiSettings = onOpenWifiSettings,
              onScanNewQr = onScanOwnerQrClick,
              onDismiss = onDismissPairingBanner,
            )
          }

          // Session expired / invalid notice or authentication failure banner
          val bannerText = when {
            uiState.authError != null -> authErrorMessage(uiState.authError, uiState.rateLimitRetrySeconds)
            sessionNotice == SessionMessage.SESSION_EXPIRED -> stringResource(R.string.login_session_expired)
            sessionNotice == SessionMessage.SESSION_INVALID -> stringResource(R.string.login_session_invalid)
            else -> null
          }
          if (bannerText != null) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            val isWarning = uiState.authError == LoginAuthError.AUTH_UNAVAILABLE ||
              uiState.authError == LoginAuthError.CONNECTION_UNAVAILABLE ||
              uiState.authError == LoginAuthError.RATE_LIMITED ||
              sessionNotice == SessionMessage.SESSION_EXPIRED
            Surface(
              color = if (isWarning) Color(0x33E9A23B) else Color(0x33E05252),
              shape = RoundedCornerShape(KJCornerRadius.Small),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("login_feedback_banner"),
            ) {
              Text(
                text = bannerText,
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.White,
                  fontWeight = FontWeight.Medium,
                ),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = KJSpacing.Md, vertical = KJSpacing.Xs + 2.dp),
              )
            }
          }

          Spacer(modifier = Modifier.height(if (isCompactHeight) KJSpacing.Sm else KJSpacing.Md))

          // Subtle section divider for paired-device Cashier ID/PIN login
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(
              modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(Color(0x44FFFFFF)),
            )
            Text(
              text = stringResource(R.string.login_paired_login_section_title),
              style = MaterialTheme.typography.labelSmall.copy(
                color = Color(0xFFDCE6FB),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(horizontal = KJSpacing.Sm),
            )
            Box(
              modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(Color(0x44FFFFFF)),
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          // Cashier ID field (for previously paired devices)
          KJLoginInputField(
            value = uiState.cashierId,
            onValueChange = onCashierIdChange,
            placeholder = stringResource(R.string.login_cashier_id_hint),
            leadingIcon = Icons.Rounded.Person,
            leadingIconContentDesc = stringResource(R.string.login_cashier_id_cd),
            enabled = !uiState.isSubmitting,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Ascii,
              imeAction = ImeAction.Next,
            ),
            modifier = Modifier.testTag("login_cashier_id_input"),
          )
          if (uiState.cashierIdError != null) {
            Text(
              text = validationErrorMessage(uiState.cashierIdError),
              style = MaterialTheme.typography.labelSmall.copy(
                color = Color(0xFFFFCACA),
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, top = 3.dp)
                .testTag("login_cashier_id_error"),
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          // Masked PIN field with visibility toggle
          KJLoginInputField(
            value = uiState.pin,
            onValueChange = onPinChange,
            placeholder = stringResource(R.string.login_pin_hint),
            leadingIcon = Icons.Rounded.Lock,
            leadingIconContentDesc = stringResource(R.string.login_pin_cd),
            enabled = !uiState.isSubmitting,
            visualTransformation = if (uiState.isPinVisible) {
              VisualTransformation.None
            } else {
              PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.NumberPassword,
              imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
              onDone = {
                focusManager.clearFocus()
                onSubmitLogin()
              },
            ),
            trailingContent = {
              IconButton(
                onClick = onTogglePinVisibility,
                enabled = !uiState.isSubmitting,
                modifier = Modifier.testTag("login_pin_visibility_toggle"),
              ) {
                Icon(
                  imageVector = if (uiState.isPinVisible) {
                    Icons.Rounded.VisibilityOff
                  } else {
                    Icons.Rounded.Visibility
                  },
                  contentDescription = stringResource(
                    if (uiState.isPinVisible) R.string.login_hide_pin_cd else R.string.login_show_pin_cd,
                  ),
                  tint = KJColors.SecondaryText,
                  modifier = Modifier.size(20.dp),
                )
              }
            },
            modifier = Modifier.testTag("login_pin_input"),
          )
          if (uiState.pinError != null) {
            Text(
              text = validationErrorMessage(uiState.pinError),
              style = MaterialTheme.typography.labelSmall.copy(
                color = Color(0xFFFFCACA),
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, top = 3.dp)
                .testTag("login_pin_error"),
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Md))

          // Primary Login button
          Button(
            onClick = {
              focusManager.clearFocus()
              onSubmitLogin()
            },
            enabled = !uiState.isSubmitting,
            shape = RoundedCornerShape(KJCornerRadius.Button),
            colors = ButtonDefaults.buttonColors(
              containerColor = KJColors.SecondaryBlue,
              contentColor = KJColors.White,
              disabledContainerColor = KJColors.SecondaryBlue.copy(alpha = 0.55f),
              disabledContentColor = KJColors.White.copy(alpha = 0.85f),
            ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = 10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("login_submit_button"),
          ) {
            if (uiState.isSubmitting) {
              CircularProgressIndicator(
                color = KJColors.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier
                  .size(20.dp)
                  .testTag("login_loading_indicator"),
              )
              Spacer(modifier = Modifier.width(KJSpacing.Sm))
              Text(
                text = stringResource(R.string.login_signing_in),
                style = MaterialTheme.typography.labelLarge.copy(color = KJColors.White),
              )
            } else {
              Spacer(modifier = Modifier.width(20.dp))
              Text(
                text = stringResource(R.string.login_action),
                style = MaterialTheme.typography.labelLarge.copy(
                  color = KJColors.White,
                  fontSize = 15.sp,
                ),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
              )
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = KJColors.White,
                modifier = Modifier.size(20.dp),
              )
            }
          }

          Spacer(modifier = Modifier.height(KJSpacing.Sm + 2.dp))

          // Honest connection / authentication availability indicator
          val (dotColor, statusText) = when {
            uiState.pairingUiState == LoginPairingUiState.APPROVED ->
              KJColors.Success to stringResource(R.string.login_pairing_approved_verified_badge)
            uiState.pairingUiState == LoginPairingUiState.PENDING_APPROVAL ->
              KJColors.Warning to stringResource(R.string.login_pairing_pending_title)
            uiState.pairingUiState == LoginPairingUiState.REVOKED ->
              KJColors.Danger to stringResource(R.string.login_pairing_revoked_title)
            uiState.connectionState == LoginConnectionState.CONNECTED ->
              KJColors.Success to stringResource(R.string.login_status_connected)
            uiState.connectionState == LoginConnectionState.CONNECTION_UNAVAILABLE ->
              KJColors.Danger to stringResource(R.string.login_status_connection_unavailable)
            else ->
              KJColors.Warning to stringResource(R.string.login_status_auth_unavailable)
          }
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.testTag("login_connection_status"),
          ) {
            Box(
              modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(KJCornerRadius.Pill))
                .background(dotColor),
            )
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            Text(
              text = statusText,
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
              ),
              maxLines = 1,
            )
          }
        }
      }

      // Bottom white footer with version, security notice, and debug-only access
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = footerMinHeight)
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Xs + 2.dp)
          .testTag("login_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Text(
          text = stringResource(R.string.login_footer_version, BuildConfig.VERSION_NAME),
          style = KJTextStyles.Metadata.copy(
            fontSize = 11.sp,
            color = KJColors.SecondaryText,
          ),
          textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = stringResource(R.string.login_footer_security),
          style = KJTextStyles.Metadata.copy(
            fontSize = 10.sp,
            color = KJColors.SecondaryText,
          ),
          textAlign = TextAlign.Center,
        )
        if (onOpenStaffLogin != null) {
          Spacer(modifier = Modifier.height(4.dp))
          OutlinedButton(
            onClick = onOpenStaffLogin,
            shape = RoundedCornerShape(KJCornerRadius.Button),
            border = BorderStroke(1.dp, KJColors.PrimaryBlue),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            modifier = Modifier
              .heightIn(min = KJSpacing.MinTouchTarget)
              .testTag("login_staff_waiter_button"),
          ) {
            Text(
              text = stringResource(R.string.login_staff_waiter_action),
              style = MaterialTheme.typography.labelMedium.copy(
                color = KJColors.PrimaryBlue,
                fontWeight = FontWeight.SemiBold,
              ),
            )
          }
        }
        if (showDebugQuickAccess) {
          TextButton(
            onClick = onDebugPreviewAccess,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
            modifier = Modifier
              .heightIn(min = KJSpacing.MinTouchTarget)
              .testTag("login_debug_preview_button"),
          ) {
            Text(
              text = stringResource(R.string.login_debug_preview_access),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.SecondaryBlue,
                fontWeight = FontWeight.SemiBold,
              ),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun LoginPairingStatusCard(
  uiState: LoginUiState,
  onCheckApprovalStatus: () -> Unit,
  onRecheckNetworkAndPair: () -> Unit,
  onOpenWifiSettings: () -> Unit,
  onScanNewQr: () -> Unit,
  onDismiss: () -> Unit,
) {
  val (containerColor, icon, titleText, accentColor) = when (uiState.pairingUiState) {
    LoginPairingUiState.PENDING_APPROVAL -> Quad(
      Color(0x38E9A23B),
      Icons.Rounded.HourglassTop,
      stringResource(R.string.login_pairing_pending_title),
      Color(0xFFFFE0A3),
    )
    LoginPairingUiState.APPROVED -> Quad(
      Color(0x3322B573),
      Icons.Rounded.CheckCircle,
      stringResource(R.string.login_pairing_approved_title),
      Color(0xFFA8F5CF),
    )
    LoginPairingUiState.NETWORK_UNAVAILABLE -> Quad(
      Color(0x38E9A23B),
      Icons.Rounded.WifiOff,
      stringResource(R.string.login_pairing_network_title),
      Color(0xFFFFE0A3),
    )
    LoginPairingUiState.REVOKED -> Quad(
      Color(0x40E05252),
      Icons.Rounded.Block,
      stringResource(R.string.login_pairing_revoked_title),
      Color(0xFFFFCACA),
    )
    LoginPairingUiState.REJECTED -> Quad(
      Color(0x40E05252),
      Icons.Rounded.Block,
      stringResource(R.string.login_pairing_rejected_title),
      Color(0xFFFFCACA),
    )
    LoginPairingUiState.INVALID_QR -> Quad(
      Color(0x40E05252),
      Icons.Rounded.QrCodeScanner,
      stringResource(R.string.sync_conn_rejected),
      Color(0xFFFFCACA),
    )
    else -> return
  }

  Surface(
    color = containerColor,
    shape = RoundedCornerShape(KJCornerRadius.Small),
    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.5f)),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("login_pairing_status_card"),
  ) {
    Column(
      modifier = Modifier.padding(KJSpacing.Md),
      verticalArrangement = Arrangement.spacedBy(KJSpacing.Xs + 2.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = accentColor,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = titleText,
          style = MaterialTheme.typography.labelMedium.copy(
            color = KJColors.White,
            fontWeight = FontWeight.Bold,
          ),
          modifier = Modifier.testTag("login_pairing_status_title"),
        )
      }

      if (uiState.pairedBusinessName.isNotBlank() &&
        (uiState.pairingUiState == LoginPairingUiState.PENDING_APPROVAL ||
          uiState.pairingUiState == LoginPairingUiState.APPROVED)
      ) {
        val meta = if (uiState.pairedHostPort.isNotBlank()) {
          "${uiState.pairedBusinessName} • ${uiState.pairedHostPort}"
        } else {
          uiState.pairedBusinessName
        }
        Text(
          text = meta,
          style = MaterialTheme.typography.bodySmall.copy(
            color = Color(0xFFEBF2FF),
            fontWeight = FontWeight.Medium,
          ),
        )
      }

      val credentialContractNote = stringResource(R.string.login_credential_contract_note)
      val approvedBadgeFallback = stringResource(R.string.login_pairing_approved_verified_badge)
      val bodyMessage = when (uiState.pairingUiState) {
        LoginPairingUiState.NETWORK_UNAVAILABLE ->
          uiState.pairingErrorMessage ?: stringResource(R.string.login_pairing_hotspot_guidance)
        LoginPairingUiState.APPROVED ->
          buildString {
            append(uiState.pairingMessage ?: approvedBadgeFallback)
            append("\n")
            append(credentialContractNote)
          }
        LoginPairingUiState.PENDING_APPROVAL ->
          uiState.pairingMessage ?: "Waiting for Owner approval on the Owner phone."
        else -> uiState.pairingErrorMessage ?: uiState.pairingMessage.orEmpty()
      }

      if (bodyMessage.isNotBlank()) {
        Text(
          text = bodyMessage,
          style = MaterialTheme.typography.bodySmall.copy(
            color = KJColors.White.copy(alpha = 0.94f),
            lineHeight = 17.sp,
          ),
        )
      }

      if (uiState.pairingUiState == LoginPairingUiState.NETWORK_UNAVAILABLE) {
        Text(
          text = stringResource(R.string.login_pairing_hotspot_guidance),
          style = MaterialTheme.typography.labelSmall.copy(
            color = Color(0xFFEBF2FF),
            lineHeight = 15.sp,
          ),
        )
        if (uiState.wifiSettingsError) {
          Text(
            text = stringResource(R.string.login_wifi_settings_unavailable),
            style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFFFE0A3)),
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          OutlinedButton(
            onClick = onOpenWifiSettings,
            border = BorderStroke(1.dp, KJColors.White.copy(alpha = 0.7f)),
            contentPadding = PaddingValues(horizontal = KJSpacing.Sm, vertical = 6.dp),
            modifier = Modifier
              .weight(1f)
              .heightIn(min = 48.dp)
              .testTag("login_open_wifi_settings_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Wifi,
              contentDescription = null,
              tint = KJColors.White,
              modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = stringResource(R.string.login_action_open_wifi_settings),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.White,
                fontWeight = FontWeight.SemiBold,
              ),
              maxLines = 1,
            )
          }
          Button(
            onClick = onRecheckNetworkAndPair,
            colors = ButtonDefaults.buttonColors(
              containerColor = KJColors.White,
              contentColor = KJColors.PrimaryBlue,
            ),
            contentPadding = PaddingValues(horizontal = KJSpacing.Sm, vertical = 6.dp),
            modifier = Modifier
              .weight(1f)
              .heightIn(min = 48.dp)
              .testTag("login_recheck_connection_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Refresh,
              contentDescription = null,
              tint = KJColors.PrimaryBlue,
              modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = stringResource(R.string.login_action_recheck_connection),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.PrimaryBlue,
                fontWeight = FontWeight.Bold,
              ),
              maxLines = 1,
            )
          }
        }
      } else if (uiState.pairingUiState == LoginPairingUiState.PENDING_APPROVAL) {
        Button(
          onClick = onCheckApprovalStatus,
          colors = ButtonDefaults.buttonColors(
            containerColor = KJColors.White,
            contentColor = KJColors.PrimaryBlue,
          ),
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("login_check_approval_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = KJColors.PrimaryBlue,
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(KJSpacing.Xs))
          Text(
            text = stringResource(R.string.login_action_check_approval),
            style = MaterialTheme.typography.labelMedium.copy(
              color = KJColors.PrimaryBlue,
              fontWeight = FontWeight.Bold,
            ),
          )
        }
      } else if (uiState.pairingUiState == LoginPairingUiState.APPROVED) {
        OutlinedButton(
          onClick = onCheckApprovalStatus,
          border = BorderStroke(1.dp, KJColors.White.copy(alpha = 0.7f)),
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("login_verify_connection_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = KJColors.White,
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(KJSpacing.Xs))
          Text(
            text = stringResource(R.string.login_action_verify_connection),
            style = MaterialTheme.typography.labelMedium.copy(
              color = KJColors.White,
              fontWeight = FontWeight.SemiBold,
            ),
          )
        }
      } else {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          OutlinedButton(
            onClick = onScanNewQr,
            border = BorderStroke(1.dp, KJColors.White.copy(alpha = 0.7f)),
            modifier = Modifier
              .weight(1f)
              .heightIn(min = 48.dp)
              .testTag("login_rescan_qr_button"),
          ) {
            Text(
              text = stringResource(R.string.login_scan_new_owner_qr_action),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.White,
                fontWeight = FontWeight.SemiBold,
              ),
              maxLines = 1,
            )
          }
          TextButton(
            onClick = onDismiss,
            modifier = Modifier
              .heightIn(min = 48.dp)
              .testTag("login_dismiss_pairing_button"),
          ) {
            Text(
              text = stringResource(R.string.login_action_dismiss),
              style = MaterialTheme.typography.labelSmall.copy(color = KJColors.White),
            )
          }
        }
      }
    }
  }
}

private data class Quad<A, B, C, D>(
  val first: A,
  val second: B,
  val third: C,
  val fourth: D,
)

@Composable
private fun KJLoginInputField(
  value: String,
  onValueChange: (String) -> Unit,
  placeholder: String,
  leadingIcon: ImageVector,
  leadingIconContentDesc: String,
  enabled: Boolean,
  modifier: Modifier = Modifier,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
  trailingContent: @Composable (() -> Unit)? = null,
) {
  Surface(
    shape = RoundedCornerShape(KJCornerRadius.Input),
    color = KJColors.White,
    shadowElevation = 2.dp,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = KJSpacing.Md, end = if (trailingContent != null) 2.dp else KJSpacing.Md),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = leadingIcon,
        contentDescription = leadingIconContentDesc,
        tint = KJColors.PrimaryBlue,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(KJSpacing.Sm + 2.dp))
      Box(
        modifier = Modifier
          .weight(1f)
          .heightIn(min = 48.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        BasicTextField(
          value = value,
          onValueChange = onValueChange,
          enabled = enabled,
          singleLine = true,
          visualTransformation = visualTransformation,
          keyboardOptions = keyboardOptions,
          keyboardActions = keyboardActions,
          textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = KJColors.MainText,
            fontSize = 15.sp,
          ),
          cursorBrush = SolidColor(KJColors.PrimaryBlue),
          modifier = modifier.fillMaxWidth(),
          decorationBox = { innerTextField ->
            if (value.isEmpty()) {
              Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium.copy(
                  color = KJColors.SecondaryText,
                  fontSize = 14.sp,
                ),
                maxLines = 1,
              )
            }
            innerTextField()
          },
        )
      }
      if (trailingContent != null) {
        trailingContent()
      }
    }
  }
}

@Composable
private fun validationErrorMessage(error: LoginValidationError): String =
  when (error) {
    LoginValidationError.EMPTY_CASHIER_ID -> stringResource(R.string.login_error_empty_cashier_id)
    LoginValidationError.INVALID_CASHIER_ID -> stringResource(R.string.login_error_invalid_cashier_id)
    LoginValidationError.EMPTY_PIN -> stringResource(R.string.login_error_empty_pin)
    LoginValidationError.PIN_NOT_NUMERIC -> stringResource(R.string.login_error_pin_numeric)
    LoginValidationError.PIN_TOO_SHORT -> stringResource(R.string.login_error_pin_short)
    LoginValidationError.PIN_TOO_LONG -> stringResource(R.string.login_error_pin_long)
  }

@Composable
private fun authErrorMessage(error: LoginAuthError, retryAfterSeconds: Int = 0): String =
  when (error) {
    LoginAuthError.INVALID_CREDENTIALS -> stringResource(R.string.login_error_invalid_credentials)
    LoginAuthError.ACCOUNT_UNAVAILABLE -> stringResource(R.string.login_error_account_unavailable)
    LoginAuthError.RATE_LIMITED -> if (retryAfterSeconds > 0) {
      stringResource(R.string.login_error_rate_limited_seconds, retryAfterSeconds)
    } else {
      stringResource(R.string.login_error_rate_limited)
    }
    LoginAuthError.CONNECTION_UNAVAILABLE -> stringResource(R.string.login_error_connection_unavailable)
    LoginAuthError.AUTH_UNAVAILABLE -> stringResource(R.string.login_error_auth_unavailable)
  }
