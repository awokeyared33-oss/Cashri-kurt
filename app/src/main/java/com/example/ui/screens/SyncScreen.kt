package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.CatalogSyncDisplayState
import com.example.domain.sync.OwnerAuthStatus
import com.example.domain.sync.OwnerConnectionStatus
import com.example.domain.sync.OwnerLiveConnectionState
import com.example.ui.components.KJConfirmationDialog
import com.example.ui.components.KJDangerOutlineButton
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJScreenHeader
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.data.sync.v2.OwnerV2DeviceStatus
import com.example.ui.sync.OwnerQrScannerDialog
import com.example.ui.sync.SyncUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Batch 7 Owner Sync screen.
 * Displays honest pairing, business verification, authentication, outbox counts,
 * catalog sync status, and safe manual sync/retry controls.
 * Never fabricates connection success or sync timestamps.
 */
@Composable
fun SyncScreen(
  uiState: SyncUiState,
  onConnectClick: () -> Unit,
  onDismissPairingDialog: () -> Unit,
  onPairingPayloadChange: (String) -> Unit,
  onSubmitPairing: () -> Unit,
  onSyncNow: () -> Unit,
  onRetryFailed: () -> Unit,
  onRequestUnpair: () -> Unit,
  onDismissUnpairDialog: () -> Unit,
  onConfirmUnpair: () -> Unit,
  modifier: Modifier = Modifier,
  onOpenQrScanner: () -> Unit = {},
  onDismissQrScanner: () -> Unit = {},
  onQrCodeScanned: (String) -> Unit = {},
  onSetManualPairingMode: (Boolean) -> Unit = {},
  onManualHostChange: (String) -> Unit = {},
  onManualPortChange: (String) -> Unit = {},
  onManualBusinessIdChange: (String) -> Unit = {},
  onManualPublicKeyChange: (String) -> Unit = {},
  onManualPairingTokenChange: (String) -> Unit = {},
  onManualOwnerPinChange: (String) -> Unit = {},
  onCheckApprovalStatus: () -> Unit = {},
  onConfirmReplaceOwner: () -> Unit = {},
  onDismissConflictDialog: () -> Unit = {},
) {
  val dateFormat = remember {
    SimpleDateFormat("MMM d, yyyy • HH:mm", Locale.US)
  }

  val isPendingApproval = uiState.ownerDeviceStatus == OwnerV2DeviceStatus.PENDING_APPROVAL
  val isRevoked = uiState.ownerDeviceStatus == OwnerV2DeviceStatus.REVOKED

  val headerTone = when {
    isRevoked -> KJStatusTone.DANGER
    isPendingApproval -> KJStatusTone.WARNING
    uiState.hasLiveConnectionFeed -> when (uiState.liveConnectionState) {
      OwnerLiveConnectionState.CONNECTED -> KJStatusTone.SUCCESS
      OwnerLiveConnectionState.CONNECTING,
      OwnerLiveConnectionState.RECONNECTING,
      -> KJStatusTone.INFO
      OwnerLiveConnectionState.AUTHENTICATION_FAILED -> KJStatusTone.DANGER
      OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED,
      OwnerLiveConnectionState.NETWORK_UNAVAILABLE,
      OwnerLiveConnectionState.PAIRING_REQUIRED,
      -> KJStatusTone.WARNING
    }
    uiState.connectionStatus == OwnerConnectionStatus.CONNECTED -> KJStatusTone.SUCCESS
    uiState.connectionStatus == OwnerConnectionStatus.PAIRING_IN_PROGRESS -> KJStatusTone.INFO
    uiState.connectionStatus == OwnerConnectionStatus.PAIRING_REJECTED ||
      uiState.connectionStatus == OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED ||
      uiState.connectionStatus == OwnerConnectionStatus.AUTH_EXPIRED
    -> KJStatusTone.DANGER
    else -> KJStatusTone.WARNING
  }

  val headerLabel = when {
    isRevoked -> stringResource(R.string.sync_conn_revoked)
    isPendingApproval -> stringResource(R.string.sync_conn_pending_approval)
    uiState.hasLiveConnectionFeed -> when (uiState.liveConnectionState) {
      OwnerLiveConnectionState.CONNECTED -> stringResource(R.string.live_conn_connected)
      OwnerLiveConnectionState.CONNECTING -> stringResource(R.string.live_conn_connecting)
      OwnerLiveConnectionState.TEMPORARILY_DISCONNECTED -> stringResource(R.string.live_conn_temp_disconnected)
      OwnerLiveConnectionState.RECONNECTING -> stringResource(R.string.live_conn_reconnecting)
      OwnerLiveConnectionState.PAIRING_REQUIRED -> stringResource(R.string.live_conn_pairing_required)
      OwnerLiveConnectionState.AUTHENTICATION_FAILED -> stringResource(R.string.live_conn_auth_failed)
      OwnerLiveConnectionState.NETWORK_UNAVAILABLE -> stringResource(R.string.live_conn_network_unavailable)
    }
    uiState.connectionStatus == OwnerConnectionStatus.NOT_CONNECTED -> stringResource(R.string.sync_conn_not_connected)
    uiState.connectionStatus == OwnerConnectionStatus.PAIRING_IN_PROGRESS -> stringResource(R.string.sync_conn_pairing)
    uiState.connectionStatus == OwnerConnectionStatus.CONNECTED -> stringResource(R.string.sync_conn_connected)
    uiState.connectionStatus == OwnerConnectionStatus.AUTH_EXPIRED -> stringResource(R.string.sync_conn_auth_expired)
    uiState.connectionStatus == OwnerConnectionStatus.CONNECTION_UNAVAILABLE -> stringResource(R.string.sync_conn_unavailable)
    uiState.connectionStatus == OwnerConnectionStatus.PAIRING_REJECTED -> stringResource(R.string.sync_conn_rejected)
    else -> stringResource(R.string.sync_conn_verification_failed)
  }

  if (uiState.isQrScannerVisible) {
    OwnerQrScannerDialog(
      onQrDecoded = onQrCodeScanned,
      onDismiss = onDismissQrScanner,
    )
  }

  if (uiState.isPairingDialogVisible && !uiState.isQrScannerVisible) {
    OwnerPairingDialog(
      uiState = uiState,
      onPayloadChange = onPairingPayloadChange,
      onOpenQrScanner = onOpenQrScanner,
      onSetManualMode = onSetManualPairingMode,
      onManualHostChange = onManualHostChange,
      onManualPortChange = onManualPortChange,
      onManualBusinessIdChange = onManualBusinessIdChange,
      onManualPublicKeyChange = onManualPublicKeyChange,
      onManualPairingTokenChange = onManualPairingTokenChange,
      onManualOwnerPinChange = onManualOwnerPinChange,
      onSubmit = onSubmitPairing,
      onDismiss = onDismissPairingDialog,
    )
  }

  if (!uiState.pairingConflictMessage.isNullOrBlank()) {
    KJConfirmationDialog(
      title = stringResource(R.string.sync_conflict_title),
      message = uiState.pairingConflictMessage,
      confirmLabel = stringResource(R.string.sync_conflict_confirm),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = true,
      onConfirm = onConfirmReplaceOwner,
      onDismiss = onDismissConflictDialog,
    )
  }

  if (uiState.isUnpairDialogVisible) {
    KJConfirmationDialog(
      title = stringResource(R.string.sync_unpair_dialog_title),
      message = stringResource(R.string.sync_unpair_dialog_message),
      confirmLabel = stringResource(R.string.sync_unpair_confirm),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = true,
      onConfirm = onConfirmUnpair,
      onDismiss = onDismissUnpairDialog,
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_sync"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth)
        .verticalScroll(rememberScrollState())
        .padding(bottom = KJSpacing.BottomNavClearance),
    ) {
      KJScreenHeader(
        title = stringResource(R.string.sync_title),
        subtitle = stringResource(R.string.sync_subtitle),
        trailingContent = {
          KJStatusIndicator(
            label = headerLabel,
            tone = headerTone,
            showDot = true,
          )
        },
      )

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        // Primary Owner Connection Status Card
        KJInfoCard(modifier = Modifier.testTag("sync_connection_card")) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
          ) {
            val iconBg = when (headerTone) {
              KJStatusTone.SUCCESS -> KJColors.SuccessContainer
              KJStatusTone.DANGER -> KJColors.DangerContainer
              KJStatusTone.INFO -> KJColors.LightBlue
              else -> KJColors.WarningContainer
            }
            val iconTint = when (headerTone) {
              KJStatusTone.SUCCESS -> KJColors.Success
              KJStatusTone.DANGER -> KJColors.Danger
              KJStatusTone.INFO -> KJColors.PrimaryBlue
              else -> KJColors.Warning
            }
            val iconVector = when (uiState.connectionStatus) {
              OwnerConnectionStatus.CONNECTED -> Icons.Rounded.CloudDone
              OwnerConnectionStatus.PAIRING_IN_PROGRESS -> Icons.Rounded.Sync
              OwnerConnectionStatus.PAIRING_REJECTED,
              OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
              OwnerConnectionStatus.AUTH_EXPIRED,
              -> Icons.Rounded.WarningAmber
              else -> Icons.Rounded.CloudOff
            }

            Box(
              modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(iconBg),
              contentAlignment = Alignment.Center,
            ) {
              if (uiState.isSyncing || uiState.isPairingInProgress) {
                CircularProgressIndicator(
                  modifier = Modifier.size(20.dp),
                  strokeWidth = 2.dp,
                  color = iconTint,
                )
              } else {
                Icon(
                  imageVector = iconVector,
                  contentDescription = null,
                  tint = iconTint,
                  modifier = Modifier.size(22.dp),
                )
              }
            }
            Spacer(modifier = Modifier.width(KJSpacing.Md))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.sync_status_card_title),
                style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
              )
              Text(
                text = headerLabel,
                style = MaterialTheme.typography.bodySmall.copy(
                  color = iconTint,
                  fontWeight = FontWeight.SemiBold,
                ),
                modifier = Modifier.testTag("sync_connection_status_label"),
              )
            }
          }

          Spacer(modifier = Modifier.height(KJSpacing.Md))
          HorizontalDivider(color = KJColors.Border)
          Spacer(modifier = Modifier.height(KJSpacing.Md))

          SyncDetailRow(
            icon = Icons.Rounded.VerifiedUser,
            label = stringResource(R.string.sync_business_verification_label),
            value = when (uiState.verificationStatus) {
              BusinessVerificationStatus.UNVERIFIED -> stringResource(R.string.sync_ver_unverified)
              BusinessVerificationStatus.VERIFIED -> stringResource(R.string.sync_ver_verified)
              BusinessVerificationStatus.MISMATCH_FAILED -> stringResource(R.string.sync_ver_failed)
            },
            valueColor = when (uiState.verificationStatus) {
              BusinessVerificationStatus.VERIFIED -> KJColors.Success
              BusinessVerificationStatus.MISMATCH_FAILED -> KJColors.Danger
              BusinessVerificationStatus.UNVERIFIED -> KJColors.SecondaryText
            },
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          SyncDetailRow(
            icon = Icons.Rounded.Lock,
            label = stringResource(R.string.sync_auth_status_label),
            value = when (uiState.authStatus) {
              OwnerAuthStatus.UNCONFIGURED -> stringResource(R.string.sync_auth_unconfigured)
              OwnerAuthStatus.DEBUG_PREVIEW_BLOCKED -> stringResource(R.string.sync_auth_debug_blocked)
              OwnerAuthStatus.SIGNED_OUT -> stringResource(R.string.sync_auth_signed_out)
              OwnerAuthStatus.AUTHENTICATED -> stringResource(R.string.sync_auth_authenticated)
              OwnerAuthStatus.EXPIRED -> stringResource(R.string.sync_auth_expired)
            },
            valueColor = when (uiState.authStatus) {
              OwnerAuthStatus.AUTHENTICATED -> KJColors.Success
              OwnerAuthStatus.EXPIRED -> KJColors.Danger
              OwnerAuthStatus.DEBUG_PREVIEW_BLOCKED -> KJColors.Warning
              else -> KJColors.SecondaryText
            },
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          SyncDetailRow(
            icon = Icons.Rounded.CheckCircle,
            label = stringResource(R.string.sync_last_success_label),
            value = uiState.lastSuccessfulSyncEpochMs?.let {
              dateFormat.format(Date(it))
            } ?: stringResource(R.string.sync_never_synced),
            valueColor = if (uiState.lastSuccessfulSyncEpochMs != null) {
              KJColors.MainText
            } else {
              KJColors.SecondaryText
            },
            testTag = "sync_last_success_value",
          )

          if (!uiState.pairedBusinessName.isNullOrBlank() || !uiState.pairedBusinessId.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            SyncDetailRow(
              icon = Icons.Rounded.Link,
              label = stringResource(R.string.sync_paired_business_label),
              value = uiState.pairedBusinessName ?: uiState.pairedBusinessId.orEmpty(),
              valueColor = KJColors.DeepNavy,
            )
          }

          if (!uiState.pairedHostDisplay.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            SyncDetailRow(
              icon = Icons.Rounded.Router,
              label = stringResource(R.string.sync_owner_host_label),
              value = uiState.pairedHostDisplay,
              valueColor = KJColors.MainText,
              testTag = "sync_owner_host_value",
            )
          }

          if (uiState.isSyncContractConfigured) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            SyncDetailRow(
              icon = Icons.Rounded.Security,
              label = stringResource(R.string.sync_owner_protocol_label),
              value = stringResource(R.string.sync_owner_protocol_v2),
              valueColor = KJColors.PrimaryBlue,
            )
          }

          if (uiState.isDebugPreviewSession) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            SyncNoticeBanner(
              text = stringResource(R.string.session_sync_blocked_note),
              tone = KJStatusTone.WARNING,
            )
          } else if (!uiState.isPairingContractConfigured || !uiState.isSyncContractConfigured) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            SyncNoticeBanner(
              text = uiState.unavailableReason
                ?: stringResource(R.string.sync_contract_unavailable_note),
              tone = KJStatusTone.INFO,
            )
          }

          val feedback = uiState.statusFeedback ?: uiState.lastErrorSummary
          if (!feedback.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            SyncNoticeBanner(
              text = feedback,
              tone = if (uiState.isFeedbackError || uiState.lastErrorSummary != null) {
                KJStatusTone.DANGER
              } else {
                KJStatusTone.INFO
              },
            )
          }
        }

        // Sales Outbox Counts Grid
        KJInfoCard(modifier = Modifier.testTag("sync_counts_card")) {
          Text(
            text = stringResource(R.string.sync_queue_summary_title),
            style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
          )
          Text(
            text = stringResource(R.string.sync_queue_summary_subtitle),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
          )
          Spacer(modifier = Modifier.height(KJSpacing.Md))
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            SyncCountTile(
              label = stringResource(R.string.sync_count_pending),
              count = uiState.counts.pendingCount + uiState.counts.inProgressCount,
              accentColor = KJColors.Warning,
              containerColor = KJColors.WarningContainer,
              modifier = Modifier
                .weight(1f)
                .testTag("sync_count_pending"),
            )
            SyncCountTile(
              label = stringResource(R.string.sync_count_synced),
              count = uiState.counts.syncedCount,
              accentColor = KJColors.Success,
              containerColor = KJColors.SuccessContainer,
              modifier = Modifier
                .weight(1f)
                .testTag("sync_count_synced"),
            )
            SyncCountTile(
              label = stringResource(R.string.sync_count_failed),
              count = uiState.counts.failedCount,
              accentColor = KJColors.Danger,
              containerColor = KJColors.DangerContainer,
              modifier = Modifier
                .weight(1f)
                .testTag("sync_count_failed"),
            )
          }
          if (uiState.counts.blockedDebugCount > 0 || uiState.isDebugPreviewSession) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(KJCornerRadius.Small))
                .background(KJColors.Background)
                .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Small))
                .padding(horizontal = KJSpacing.Md, vertical = KJSpacing.Sm),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = stringResource(R.string.sync_count_debug_blocked),
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
              )
              Text(
                text = uiState.counts.blockedDebugCount.toString(),
                style = KJTextStyles.PriceCompact.copy(
                  color = KJColors.DeepNavy,
                  fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.testTag("sync_count_debug_blocked"),
              )
            }
          }
        }

        // Catalog Sync Status Card
        KJInfoCard(modifier = Modifier.testTag("sync_catalog_card")) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.weight(1f),
            ) {
              Box(
                modifier = Modifier
                  .size(40.dp)
                  .clip(RoundedCornerShape(KJCornerRadius.Small))
                  .background(KJColors.LightBlue),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Inventory2,
                  contentDescription = null,
                  tint = KJColors.PrimaryBlue,
                  modifier = Modifier.size(20.dp),
                )
              }
              Spacer(modifier = Modifier.width(KJSpacing.Md))
              Column {
                Text(
                  text = stringResource(R.string.sync_catalog_title),
                  style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                )
                Text(
                  text = uiState.lastCatalogSyncEpochMs?.let {
                    stringResource(R.string.sync_catalog_last_updated, dateFormat.format(Date(it)))
                  } ?: stringResource(R.string.sync_catalog_never_updated),
                  style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
                )
              }
            }
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            val (catalogLabel, catalogTone) = when (uiState.catalogSyncState) {
              CatalogSyncDisplayState.UNAVAILABLE ->
                stringResource(R.string.sync_catalog_unavailable) to KJStatusTone.WARNING
              CatalogSyncDisplayState.NOT_SYNCED ->
                stringResource(R.string.sync_catalog_not_synced) to KJStatusTone.NEUTRAL
              CatalogSyncDisplayState.SYNCING ->
                stringResource(R.string.sync_catalog_syncing) to KJStatusTone.INFO
              CatalogSyncDisplayState.SYNCED ->
                stringResource(R.string.sync_catalog_synced) to KJStatusTone.SUCCESS
              CatalogSyncDisplayState.FAILED ->
                stringResource(R.string.sync_catalog_failed) to KJStatusTone.DANGER
              CatalogSyncDisplayState.BLOCKED_DEBUG ->
                stringResource(R.string.sync_catalog_debug) to KJStatusTone.WARNING
            }
            KJStatusIndicator(label = catalogLabel, tone = catalogTone)
          }
        }

        // Actions Card
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          if (isPendingApproval && uiState.isPairingContractConfigured && !uiState.isDebugPreviewSession) {
            KJPrimaryButton(
              text = stringResource(R.string.sync_action_check_approval),
              onClick = onCheckApprovalStatus,
              enabled = !uiState.isPairingInProgress,
              leadingIcon = Icons.Rounded.Refresh,
              modifier = Modifier.testTag("sync_check_approval_button"),
            )
          }

          KJPrimaryButton(
            text = if (uiState.pairedBusinessId == null) {
              stringResource(R.string.sync_action_connect)
            } else {
              stringResource(R.string.sync_action_reconnect)
            },
            onClick = onConnectClick,
            enabled = !uiState.isDebugPreviewSession && !uiState.isPairingInProgress,
            leadingIcon = Icons.Rounded.Link,
            modifier = Modifier.testTag("sync_connect_button"),
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            KJSecondaryButton(
              text = stringResource(R.string.sync_action_sync_now_optional),
              onClick = onSyncNow,
              enabled = uiState.canSyncNow,
              leadingIcon = Icons.Rounded.Sync,
              modifier = Modifier
                .weight(1f)
                .testTag("sync_now_button"),
            )
            KJSecondaryButton(
              text = stringResource(R.string.sync_action_retry_failed),
              onClick = onRetryFailed,
              enabled = uiState.canRetryFailed,
              leadingIcon = Icons.Rounded.Refresh,
              modifier = Modifier
                .weight(1f)
                .testTag("sync_retry_failed_button"),
            )
          }

          if (uiState.canUnpair) {
            KJDangerOutlineButton(
              text = stringResource(R.string.sync_action_unpair),
              onClick = onRequestUnpair,
              modifier = Modifier.testTag("sync_unpair_button"),
            )
          }
        }

        if (uiState.isSyncContractConfigured && !uiState.isDebugPreviewSession) {
          Text(
            text = stringResource(R.string.sync_auto_enabled_note),
            style = KJTextStyles.Metadata.copy(color = KJColors.PrimaryBlue),
            modifier = Modifier.padding(horizontal = KJSpacing.Xs),
          )
        }

        Text(
          text = stringResource(R.string.sync_offline_reassurance),
          style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
          modifier = Modifier.padding(horizontal = KJSpacing.Xs, vertical = KJSpacing.Xs),
        )
      }
    }
  }
}

@Composable
private fun SyncDetailRow(
  icon: ImageVector,
  label: String,
  value: String,
  valueColor: Color,
  testTag: String? = null,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = KJColors.SecondaryBlue,
        modifier = Modifier.size(16.dp),
      )
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
      Text(
        text = label,
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
      )
    }
    Spacer(modifier = Modifier.width(KJSpacing.Sm))
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.copy(
        color = valueColor,
        fontWeight = FontWeight.SemiBold,
      ),
      modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier,
    )
  }
}

@Composable
private fun SyncCountTile(
  label: String,
  count: Int,
  accentColor: Color,
  containerColor: Color,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .clip(RoundedCornerShape(KJCornerRadius.Button))
      .background(containerColor)
      .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Button))
      .padding(vertical = KJSpacing.Md, horizontal = KJSpacing.Sm),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(
      text = count.toString(),
      style = KJTextStyles.PriceLarge.copy(color = accentColor),
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = label,
      style = KJTextStyles.Metadata.copy(
        color = KJColors.DeepNavy,
        fontWeight = FontWeight.Medium,
      ),
      maxLines = 1,
    )
  }
}

@Composable
private fun SyncNoticeBanner(
  text: String,
  tone: KJStatusTone,
) {
  val bg = when (tone) {
    KJStatusTone.DANGER -> KJColors.DangerContainer
    KJStatusTone.WARNING -> KJColors.WarningContainer
    KJStatusTone.SUCCESS -> KJColors.SuccessContainer
    else -> KJColors.LightBlue
  }
  val fg = when (tone) {
    KJStatusTone.DANGER -> KJColors.Danger
    KJStatusTone.WARNING -> KJColors.Warning
    KJStatusTone.SUCCESS -> KJColors.Success
    else -> KJColors.PrimaryBlue
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(KJCornerRadius.Small))
      .background(bg)
      .padding(horizontal = KJSpacing.Md, vertical = KJSpacing.Sm),
    verticalAlignment = Alignment.Top,
  ) {
    Icon(
      imageVector = if (tone == KJStatusTone.DANGER) {
        Icons.Rounded.ErrorOutline
      } else {
        Icons.Rounded.WarningAmber
      },
      contentDescription = null,
      tint = fg,
      modifier = Modifier
        .padding(top = 1.dp)
        .size(16.dp),
    )
    Spacer(modifier = Modifier.width(KJSpacing.Sm))
    Text(
      text = text,
      style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy),
    )
  }
}

@Composable
private fun OwnerPairingDialog(
  uiState: SyncUiState,
  onPayloadChange: (String) -> Unit,
  onOpenQrScanner: () -> Unit,
  onSetManualMode: (Boolean) -> Unit,
  onManualHostChange: (String) -> Unit,
  onManualPortChange: (String) -> Unit,
  onManualBusinessIdChange: (String) -> Unit,
  onManualPublicKeyChange: (String) -> Unit,
  onManualPairingTokenChange: (String) -> Unit,
  onManualOwnerPinChange: (String) -> Unit,
  onSubmit: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = KJColors.White,
    title = {
      Text(
        text = stringResource(R.string.sync_pairing_dialog_title),
        style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
      )
    },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        if (!uiState.isPairingContractConfigured) {
          Text(
            text = stringResource(R.string.sync_pairing_contract_missing),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
          )
          Text(
            text = stringResource(R.string.sync_pairing_missing_items),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
          )
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            FilterChip(
              selected = !uiState.isManualPairingMode,
              onClick = { onSetManualMode(false) },
              label = { Text(stringResource(R.string.sync_pairing_tab_qr)) },
              modifier = Modifier.testTag("sync_pairing_tab_qr"),
            )
            FilterChip(
              selected = uiState.isManualPairingMode,
              onClick = { onSetManualMode(true) },
              label = { Text(stringResource(R.string.sync_pairing_tab_manual)) },
              modifier = Modifier.testTag("sync_pairing_tab_manual"),
            )
          }

          if (!uiState.isManualPairingMode) {
            KJSecondaryButton(
              text = stringResource(R.string.sync_action_scan_qr),
              onClick = onOpenQrScanner,
              leadingIcon = Icons.Rounded.QrCodeScanner,
              modifier = Modifier.testTag("sync_scan_qr_button"),
            )
            Text(
              text = stringResource(R.string.sync_pairing_qr_hint),
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
            )
            OutlinedTextField(
              value = uiState.pairingPayloadInput,
              onValueChange = onPayloadChange,
              label = { Text(stringResource(R.string.sync_pairing_code_label)) },
              maxLines = 3,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sync_pairing_input"),
            )
          } else {
            OutlinedTextField(
              value = uiState.manualHost,
              onValueChange = onManualHostChange,
              label = { Text(stringResource(R.string.sync_pairing_host_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sync_manual_host_input"),
            )
            OutlinedTextField(
              value = uiState.manualPort,
              onValueChange = onManualPortChange,
              label = { Text(stringResource(R.string.sync_pairing_port_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sync_manual_port_input"),
            )
            OutlinedTextField(
              value = uiState.manualBusinessId,
              onValueChange = onManualBusinessIdChange,
              label = { Text(stringResource(R.string.sync_pairing_biz_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sync_manual_biz_input"),
            )
            OutlinedTextField(
              value = uiState.manualPublicKey,
              onValueChange = onManualPublicKeyChange,
              label = { Text(stringResource(R.string.sync_pairing_pk_label)) },
              maxLines = 3,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sync_manual_pk_input"),
            )
            OutlinedTextField(
              value = uiState.manualPairingToken,
              onValueChange = onManualPairingTokenChange,
              label = { Text(stringResource(R.string.sync_pairing_token_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sync_manual_token_input"),
            )
            OutlinedTextField(
              value = uiState.manualOwnerPin,
              onValueChange = onManualOwnerPinChange,
              label = { Text(stringResource(R.string.sync_pairing_pin_label)) },
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sync_manual_pin_input"),
            )
          }

          if (!uiState.statusFeedback.isNullOrBlank() && uiState.isFeedbackError) {
            Text(
              text = uiState.statusFeedback,
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Danger),
            )
          }
        }
      }
    },
    confirmButton = {
      if (uiState.isPairingContractConfigured) {
        TextButton(
          onClick = onSubmit,
          enabled = uiState.canSubmitPairing,
          modifier = Modifier.testTag("sync_pairing_submit_button"),
        ) {
          Text(stringResource(R.string.sync_pairing_submit))
        }
      } else {
        TextButton(
          onClick = onDismiss,
          modifier = Modifier.testTag("sync_pairing_close_button"),
        ) {
          Text(stringResource(R.string.sync_pairing_understood))
        }
      }
    },
    dismissButton = if (uiState.isPairingContractConfigured) {
      {
        TextButton(onClick = onDismiss) {
          Text(stringResource(R.string.action_cancel))
        }
      }
    } else {
      null
    },
  )
}
