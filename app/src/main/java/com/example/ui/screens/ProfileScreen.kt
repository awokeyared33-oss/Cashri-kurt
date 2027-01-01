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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.domain.staff.ProtectedOperation
import com.example.domain.staff.ShiftStatus
import com.example.domain.staff.ShiftSummary
import com.example.domain.staff.ShiftTimeFormatter
import com.example.domain.sync.BusinessVerificationStatus
import com.example.domain.sync.OwnerConnectionStatus
import com.example.ui.components.KJBrandHeader
import com.example.ui.components.KJConfirmationDialog
import com.example.ui.components.KJDangerOutlineButton
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJScreenHeader
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.profile.ProfileUiState
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles

/**
 * Upgraded Batch 8 Profile screen.
 * Preserves locked Kurt & Jambo visual identity, `screen_profile` testTag, and `CASHIER` badge.
 * Displays real session/business/connection status, shift operations & bounded shift history,
 * fail-closed protected operations summary, Switch Cashier, and Logout.
 */
@Composable
fun ProfileScreen(
  uiState: ProfileUiState,
  onStartShift: () -> Unit,
  onRequestEndShift: () -> Unit,
  onDismissEndShiftDialog: () -> Unit,
  onConfirmEndShift: () -> Unit,
  onOpenPermissionsDialog: () -> Unit,
  onDismissPermissionsDialog: () -> Unit,
  onRequestSwitchCashier: () -> Unit,
  onDismissSwitchCashierDialog: () -> Unit,
  onConfirmSwitchCashier: () -> Unit,
  onRequestLogout: () -> Unit,
  onDismissLogoutDialog: () -> Unit,
  onConfirmLogout: () -> Unit,
  modifier: Modifier = Modifier,
  onOpenReports: (() -> Unit)? = null,
  onOpenSystemHealth: (() -> Unit)? = null,
  onOpenQrOrdering: (() -> Unit)? = null,
  onOpenOperations: (() -> Unit)? = null,
  pendingQrOrdersCount: Int = 0,
) {
  val session = uiState.activeSession

  if (uiState.isEndShiftDialogVisible && uiState.activeShiftSummary != null) {
    KJConfirmationDialog(
      title = stringResource(R.string.shift_end_dialog_title),
      message = stringResource(
        R.string.shift_end_dialog_message,
        uiState.activeShiftSummary.shift.localReference,
      ),
      confirmLabel = stringResource(R.string.shift_action_end),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = true,
      onConfirm = onConfirmEndShift,
      onDismiss = onDismissEndShiftDialog,
    )
  }

  if (uiState.isSwitchCashierDialogVisible) {
    KJConfirmationDialog(
      title = stringResource(R.string.profile_switch_dialog_title),
      message = if (uiState.activeShiftSummary != null) {
        stringResource(R.string.profile_switch_dialog_message_open_shift)
      } else {
        stringResource(R.string.profile_switch_dialog_message)
      },
      confirmLabel = stringResource(R.string.profile_switch_confirm),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = false,
      onConfirm = onConfirmSwitchCashier,
      onDismiss = onDismissSwitchCashierDialog,
    )
  }

  if (uiState.isLogoutDialogVisible) {
    KJConfirmationDialog(
      title = stringResource(R.string.logout_dialog_title),
      message = stringResource(R.string.logout_dialog_message),
      confirmLabel = stringResource(R.string.logout_confirm_action),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = true,
      onConfirm = onConfirmLogout,
      onDismiss = onDismissLogoutDialog,
    )
  }

  if (uiState.isPermissionsDialogVisible) {
    ProtectedOperationsDialog(onDismiss = onDismissPermissionsDialog)
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_profile"),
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
        title = stringResource(R.string.profile_screen_title),
        subtitle = stringResource(R.string.profile_role_label),
        trailingContent = {
          val badgeLabel = when {
            session?.isDevelopmentSession == true -> stringResource(R.string.session_badge_debug)
            session != null -> stringResource(R.string.session_badge_owner)
            else -> stringResource(R.string.profile_shift_inactive)
          }
          val badgeTone = when {
            session?.isDevelopmentSession == true -> KJStatusTone.WARNING
            session != null -> KJStatusTone.SUCCESS
            else -> KJStatusTone.NEUTRAL
          }
          KJStatusIndicator(
            label = badgeLabel,
            tone = badgeTone,
            showDot = session != null,
          )
        },
      )

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        // Brand & Cashier Identity Card (keeps CASHIER badge immediately visible)
        KJInfoCard(modifier = Modifier.testTag("profile_identity_card")) {
          Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterStart,
          ) {
            KJBrandHeader(
              showCashierBadge = true,
              showTagline = false,
              logoSize = 42.dp,
            )
          }

          if (session != null) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            HorizontalDivider(color = KJColors.Border)
            Spacer(modifier = Modifier.height(KJSpacing.Md))

            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Box(
                modifier = Modifier
                  .size(46.dp)
                  .clip(CircleShape)
                  .background(KJColors.LightBlue)
                  .border(1.dp, KJColors.Border, CircleShape),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Person,
                  contentDescription = stringResource(R.string.cd_cashier_avatar),
                  tint = KJColors.PrimaryBlue,
                  modifier = Modifier.size(24.dp),
                )
              }
              Spacer(modifier = Modifier.width(KJSpacing.Md))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = session.displayName,
                  style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
                  modifier = Modifier.testTag("profile_cashier_name"),
                )
                Text(
                  text = session.role,
                  style = MaterialTheme.typography.bodySmall,
                )
                Spacer(modifier = Modifier.height(KJSpacing.Xs))
                KJStatusIndicator(
                  label = stringResource(R.string.session_id_prefix, session.cashierId),
                  tone = KJStatusTone.INFO,
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(KJSpacing.Md))
          HorizontalDivider(color = KJColors.Border)
          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          ProfileMetaRow(
            label = stringResource(R.string.profile_business_label),
            value = uiState.pairedBusinessName
              ?: session?.businessId?.takeIf { it.isNotBlank() }
              ?: stringResource(R.string.profile_business_unassigned),
            valueColor = KJColors.DeepNavy,
          )
          Spacer(modifier = Modifier.height(KJSpacing.Xs))
          ProfileMetaRow(
            label = stringResource(R.string.sync_business_verification_label),
            value = when (uiState.businessVerificationStatus) {
              BusinessVerificationStatus.VERIFIED -> stringResource(R.string.sync_ver_verified)
              BusinessVerificationStatus.MISMATCH_FAILED -> stringResource(R.string.sync_ver_failed)
              BusinessVerificationStatus.UNVERIFIED -> stringResource(R.string.sync_ver_unverified)
            },
            valueColor = when (uiState.businessVerificationStatus) {
              BusinessVerificationStatus.VERIFIED -> KJColors.Success
              BusinessVerificationStatus.MISMATCH_FAILED -> KJColors.Danger
              BusinessVerificationStatus.UNVERIFIED -> KJColors.SecondaryText
            },
          )
          Spacer(modifier = Modifier.height(KJSpacing.Xs))
          ProfileMetaRow(
            label = stringResource(R.string.profile_connection_label),
            value = uiState.ownerConnectionStatus.displayLabel,
            valueColor = when (uiState.ownerConnectionStatus) {
              OwnerConnectionStatus.CONNECTED -> KJColors.Success
              OwnerConnectionStatus.AUTH_EXPIRED,
              OwnerConnectionStatus.BUSINESS_VERIFICATION_FAILED,
              OwnerConnectionStatus.PAIRING_REJECTED,
              -> KJColors.Danger
              else -> KJColors.Warning
            },
          )

          if (uiState.isDebugPreview) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            Text(
              text = stringResource(R.string.session_sync_blocked_note),
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Warning),
            )
          }
        }

        // Shift Operations Card
        KJInfoCard(modifier = Modifier.testTag("profile_shift_card")) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Box(
                modifier = Modifier
                  .size(38.dp)
                  .clip(RoundedCornerShape(KJCornerRadius.Small))
                  .background(KJColors.LightBlue),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Schedule,
                  contentDescription = null,
                  tint = KJColors.PrimaryBlue,
                  modifier = Modifier.size(20.dp),
                )
              }
              Spacer(modifier = Modifier.width(KJSpacing.Md))
              Column {
                Text(
                  text = stringResource(R.string.shift_card_title),
                  style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                )
                Text(
                  text = uiState.activeShiftSummary?.shift?.localReference
                    ?: stringResource(R.string.shift_none_active),
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
            KJStatusIndicator(
              label = if (uiState.activeShiftSummary != null) {
                stringResource(R.string.shift_badge_open)
              } else {
                stringResource(R.string.shift_badge_closed)
              },
              tone = if (uiState.activeShiftSummary != null) KJStatusTone.SUCCESS else KJStatusTone.NEUTRAL,
              showDot = true,
            )
          }

          val activeSummary = uiState.activeShiftSummary
          if (activeSummary != null) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            ProfileMetaRow(
              label = stringResource(R.string.shift_started_label),
              value = ShiftTimeFormatter.formatLocalDateTime(activeSummary.shift.startedAtEpochMs),
              valueColor = KJColors.MainText,
            )
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
            ) {
              ShiftMetricPill(
                label = stringResource(R.string.shift_metric_sales),
                value = "${activeSummary.formattedCashSales} ${activeSummary.currencyConfig.code}",
                modifier = Modifier.weight(1f),
              )
              ShiftMetricPill(
                label = stringResource(R.string.shift_metric_txns),
                value = activeSummary.transactionCount.toString(),
                modifier = Modifier.weight(0.6f),
              )
            }
            Spacer(modifier = Modifier.height(KJSpacing.Xs))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
            ) {
              ShiftMetricPill(
                label = stringResource(R.string.sync_count_pending),
                value = activeSummary.pendingSyncCount.toString(),
                modifier = Modifier.weight(1f),
              )
              ShiftMetricPill(
                label = stringResource(R.string.sync_count_synced),
                value = activeSummary.syncedCount.toString(),
                modifier = Modifier.weight(1f),
              )
            }
          }

          if (!uiState.statusFeedback.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            Text(
              text = uiState.statusFeedback,
              style = MaterialTheme.typography.bodySmall.copy(
                color = if (uiState.isFeedbackError) KJColors.Danger else KJColors.Success,
                fontWeight = FontWeight.Medium,
              ),
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Md))
          if (activeSummary == null) {
            KJPrimaryButton(
              text = stringResource(R.string.shift_action_start),
              onClick = onStartShift,
              enabled = uiState.canStartShift,
              leadingIcon = Icons.Rounded.PlayArrow,
              modifier = Modifier.testTag("profile_start_shift_button"),
            )
          } else {
            KJDangerOutlineButton(
              text = stringResource(R.string.shift_action_end),
              onClick = onRequestEndShift,
              enabled = uiState.canEndShift,
              modifier = Modifier.testTag("profile_end_shift_button"),
            )
          }
          Spacer(modifier = Modifier.height(KJSpacing.Xs))
          Text(
            text = stringResource(R.string.shift_policy_note),
            style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
          )
        }

        // Recent Shift History Card (bounded to 5 entries)
        if (uiState.recentShifts.isNotEmpty()) {
          KJInfoCard(modifier = Modifier.testTag("profile_shift_history_card")) {
            Text(
              text = stringResource(R.string.shift_history_title),
              style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
            )
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            uiState.recentShifts.forEachIndexed { index, summary ->
              if (index > 0) {
                HorizontalDivider(
                  color = KJColors.Border,
                  modifier = Modifier.padding(vertical = KJSpacing.Sm),
                )
              }
              ShiftHistoryItemRow(summary = summary)
            }
          }
        }

        if (onOpenQrOrdering != null) {
          KJInfoCard(modifier = Modifier.testTag("profile_qr_ordering_card")) {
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
                    .size(38.dp)
                    .clip(RoundedCornerShape(KJCornerRadius.Small))
                    .background(if (pendingQrOrdersCount > 0) KJColors.WarningContainer else KJColors.LightBlue),
                  contentAlignment = Alignment.Center,
                ) {
                  Icon(
                    imageVector = Icons.Rounded.QrCode2,
                    contentDescription = null,
                    tint = if (pendingQrOrdersCount > 0) KJColors.Warning else KJColors.PrimaryBlue,
                    modifier = Modifier.size(20.dp),
                  )
                }
                Spacer(modifier = Modifier.width(KJSpacing.Md))
                Column {
                  Text(
                    text = stringResource(R.string.qr_entry_card_title),
                    style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                  )
                  Text(
                    text = if (pendingQrOrdersCount > 0) {
                      stringResource(R.string.qr_entry_card_subtitle_pending, pendingQrOrdersCount)
                    } else {
                      stringResource(R.string.qr_entry_card_subtitle)
                    },
                    style = MaterialTheme.typography.bodySmall,
                  )
                }
              }
              TextButton(
                onClick = onOpenQrOrdering,
                modifier = Modifier.testTag("profile_open_qr_button"),
              ) {
                Text(stringResource(R.string.qr_entry_open_action))
              }
            }
          }
        }

        if (onOpenReports != null) {
          KJInfoCard(modifier = Modifier.testTag("profile_reports_card")) {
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
                    .size(38.dp)
                    .clip(RoundedCornerShape(KJCornerRadius.Small))
                    .background(KJColors.LightBlue),
                  contentAlignment = Alignment.Center,
                ) {
                  Icon(
                    imageVector = Icons.Rounded.BarChart,
                    contentDescription = null,
                    tint = KJColors.PrimaryBlue,
                    modifier = Modifier.size(20.dp),
                  )
                }
                Spacer(modifier = Modifier.width(KJSpacing.Md))
                Column {
                  Text(
                    text = stringResource(R.string.reports_entry_card_title),
                    style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                  )
                  Text(
                    text = stringResource(R.string.reports_entry_card_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                  )
                }
              }
              TextButton(
                onClick = onOpenReports,
                modifier = Modifier.testTag("profile_open_reports_button"),
              ) {
                Text(stringResource(R.string.reports_entry_open_action))
              }
            }
          }
        }

        // Protected Operations Boundary Card (Fail-Closed)
        KJInfoCard(modifier = Modifier.testTag("profile_permissions_card")) {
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
                  .size(38.dp)
                  .clip(RoundedCornerShape(KJCornerRadius.Small))
                  .background(KJColors.WarningContainer),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Lock,
                  contentDescription = null,
                  tint = KJColors.Warning,
                  modifier = Modifier.size(20.dp),
                )
              }
              Spacer(modifier = Modifier.width(KJSpacing.Md))
              Column {
                Text(
                  text = stringResource(R.string.profile_permissions_title),
                  style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                )
                Text(
                  text = stringResource(
                    R.string.profile_permissions_subtitle,
                    uiState.restrictedOperationsCount,
                  ),
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
            TextButton(
              onClick = onOpenPermissionsDialog,
              modifier = Modifier.testTag("profile_permissions_info_button"),
            ) {
              Text(stringResource(R.string.profile_permissions_view))
            }
          }
        }

        // Honest Printer Placeholder Card
        KJInfoCard {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Box(
                modifier = Modifier
                  .size(38.dp)
                  .clip(RoundedCornerShape(KJCornerRadius.Small))
                  .background(KJColors.LightBlue),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Print,
                  contentDescription = null,
                  tint = KJColors.PrimaryBlue,
                  modifier = Modifier.size(20.dp),
                )
              }
              Spacer(modifier = Modifier.width(KJSpacing.Md))
              Column {
                Text(
                  text = stringResource(R.string.profile_printer_title),
                  style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                )
                Text(
                  text = stringResource(R.string.profile_printer_status),
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
            KJStatusIndicator(
              label = stringResource(R.string.status_pending_batch),
              tone = KJStatusTone.NEUTRAL,
            )
          }
        }

        if (onOpenOperations != null) {
          KJSecondaryButton(
            text = "Business Operations (Refunds, Transfers, Audit)",
            onClick = onOpenOperations,
            leadingIcon = Icons.Rounded.VerifiedUser,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("profile_operations_hub_button"),
          )
        }

        if (onOpenSystemHealth != null) {
          KJSecondaryButton(
            text = "System Health & Backup",
            onClick = onOpenSystemHealth,
            leadingIcon = Icons.Rounded.HealthAndSafety,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("profile_system_health_button"),
          )
        }

        if (session != null) {
          KJSecondaryButton(
            text = stringResource(R.string.profile_switch_cashier_action),
            onClick = onRequestSwitchCashier,
            leadingIcon = Icons.Rounded.SwapHoriz,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("profile_switch_cashier_button"),
          )

          KJDangerOutlineButton(
            text = stringResource(R.string.logout_action),
            onClick = onRequestLogout,
            modifier = Modifier.testTag("profile_logout_button"),
          )
        }

        Text(
          text = stringResource(R.string.login_footer_version, BuildConfig.VERSION_NAME),
          style = KJTextStyles.Metadata,
          modifier = Modifier
            .align(Alignment.CenterHorizontally)
            .padding(top = KJSpacing.Xs),
        )
      }
    }
  }
}

@Composable
private fun ProfileMetaRow(
  label: String,
  value: String,
  valueColor: Color,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
    )
    Spacer(modifier = Modifier.width(KJSpacing.Sm))
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.copy(
        color = valueColor,
        fontWeight = FontWeight.SemiBold,
      ),
    )
  }
}

@Composable
private fun ShiftMetricPill(
  label: String,
  value: String,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .clip(RoundedCornerShape(KJCornerRadius.Small))
      .background(KJColors.Background)
      .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Small))
      .padding(horizontal = KJSpacing.Sm, vertical = KJSpacing.Sm),
  ) {
    Text(
      text = label,
      style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
      maxLines = 1,
    )
    Text(
      text = value,
      style = KJTextStyles.PriceCompact.copy(color = KJColors.DeepNavy),
      maxLines = 1,
    )
  }
}

@Composable
private fun ShiftHistoryItemRow(summary: ShiftSummary) {
  val shift = summary.shift
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "${shift.cashierDisplayNameSnapshot} • ${shift.localReference}",
          style = MaterialTheme.typography.bodySmall.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.SemiBold,
          ),
        )
        val endLabel = shift.endedAtEpochMs?.let { ShiftTimeFormatter.formatLocalDateTime(it) }
          ?: stringResource(R.string.shift_status_active_short)
        Text(
          text = "${ShiftTimeFormatter.formatLocalDateTime(shift.startedAtEpochMs)} → $endLabel",
          style = KJTextStyles.Metadata,
        )
      }
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
      KJStatusIndicator(
        label = if (shift.status == ShiftStatus.OPEN) {
          stringResource(R.string.shift_badge_open)
        } else {
          stringResource(R.string.shift_badge_closed)
        },
        tone = if (shift.status == ShiftStatus.OPEN) KJStatusTone.SUCCESS else KJStatusTone.NEUTRAL,
      )
    }
    Spacer(modifier = Modifier.height(4.dp))
    Text(
      text = stringResource(
        R.string.shift_history_metrics,
        summary.transactionCount,
        summary.formattedCashSales,
        summary.currencyConfig.code,
        summary.pendingSyncCount,
        summary.syncedCount,
      ),
      style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
    )
  }
}

@Composable
private fun ProtectedOperationsDialog(onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = KJColors.White,
    title = {
      Text(
        text = stringResource(R.string.profile_permissions_dialog_title),
        style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
      )
    },
    text = {
      Column(
        modifier = Modifier
          .heightIn(max = 360.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        Text(
          text = stringResource(R.string.profile_permissions_dialog_intro),
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
        )
        ProtectedOperation.entries.forEach { op ->
          Row(verticalAlignment = Alignment.Top) {
            Icon(
              imageVector = Icons.Rounded.VerifiedUser,
              contentDescription = null,
              tint = KJColors.Warning,
              modifier = Modifier
                .padding(top = 2.dp)
                .size(14.dp),
            )
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            Column {
              Text(
                text = op.displayLabel,
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.DeepNavy,
                  fontWeight = FontWeight.SemiBold,
                ),
              )
              Text(
                text = op.missingContractReason,
                style = KJTextStyles.Metadata,
              )
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("profile_permissions_close_button"),
      ) {
        Text(stringResource(R.string.sync_pairing_understood))
      }
    },
  )
}
