package com.example.ui.screens

import android.app.DatePickerDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.domain.history.TransactionDateBoundary
import com.example.domain.history.TransactionDateFormatter
import com.example.domain.reporting.ReportExportFormat
import com.example.domain.reporting.ReportExportType
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJSecondaryButton
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import com.example.ui.theme.ManropeFontFamily
import java.util.Calendar

@Composable
internal fun ReportExportDialog(
  periodLabel: String,
  isExporting: Boolean,
  onSaveToDevice: (ReportExportType, ReportExportFormat) -> Unit,
  onShare: (ReportExportType, ReportExportFormat) -> Unit,
  onDismiss: () -> Unit,
) {
  var selectedType by remember { mutableStateOf(ReportExportType.SALES_SUMMARY) }
  var selectedFormat by remember { mutableStateOf(ReportExportFormat.CSV) }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg)
        .testTag("reports_export_dialog"),
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      border = BorderStroke(1.dp, KJColors.Border),
      shadowElevation = 8.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 540.dp)
          .verticalScroll(rememberScrollState())
          .padding(KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.reports_export_title),
              fontFamily = ManropeFontFamily,
              fontWeight = FontWeight.Bold,
              fontSize = 18.sp,
              color = KJColors.DeepNavy,
            )
            Text(
              text = stringResource(R.string.reports_export_period_label, periodLabel),
              style = KJTextStyles.Metadata,
            )
          }
          IconButton(onClick = onDismiss) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.action_cancel),
              tint = KJColors.SecondaryText,
            )
          }
        }

        Text(
          text = stringResource(R.string.reports_export_type_label),
          style = MaterialTheme.typography.titleSmall.copy(color = KJColors.MainText),
        )
        Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Xs)) {
          ReportExportType.entries.forEach { type ->
            val isSelected = selectedType == type
            Surface(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(KJCornerRadius.Small))
                .clickable { selectedType = type }
                .testTag("reports_export_type_${type.fileSlug}"),
              shape = RoundedCornerShape(KJCornerRadius.Small),
              color = if (isSelected) KJColors.LightBlue else KJColors.Background,
              border = BorderStroke(
                width = 1.dp,
                color = if (isSelected) KJColors.PrimaryBlue else KJColors.Border,
              ),
            ) {
              Text(
                text = type.displayLabel,
                style = MaterialTheme.typography.bodyMedium.copy(
                  color = if (isSelected) KJColors.PrimaryBlue else KJColors.MainText,
                  fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
              )
            }
          }
        }

        HorizontalDivider(color = KJColors.SubtleDivider)

        Text(
          text = stringResource(R.string.reports_export_format_label),
          style = MaterialTheme.typography.titleSmall.copy(color = KJColors.MainText),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          ReportExportFormat.entries.forEach { format ->
            KJCategoryChip(
              label = format.displayLabel,
              isSelected = selectedFormat == format,
              onClick = { selectedFormat = format },
              modifier = Modifier
                .weight(1f)
                .testTag("reports_export_format_${format.extension}"),
            )
          }
        }

        Text(
          text = stringResource(R.string.reports_export_security_note),
          style = KJTextStyles.Metadata.copy(color = KJColors.SecondaryText),
        )

        Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
          KJPrimaryButton(
            text = stringResource(R.string.reports_export_save_action),
            onClick = { onSaveToDevice(selectedType, selectedFormat) },
            enabled = !isExporting,
            leadingIcon = Icons.Rounded.Download,
            modifier = Modifier.testTag("reports_export_save_button"),
          )
          KJSecondaryButton(
            text = stringResource(R.string.reports_export_share_action),
            onClick = { onShare(selectedType, selectedFormat) },
            enabled = !isExporting,
            leadingIcon = Icons.Rounded.Share,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("reports_export_share_button"),
          )
        }
      }
    }
  }
}

@Composable
internal fun ReportsCustomDateDialog(
  initialStartEpochMs: Long,
  initialEndEpochMs: Long,
  validationError: String?,
  onApply: (Long?, Long?) -> Boolean,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  var startEpochMs by remember(initialStartEpochMs) {
    mutableLongStateOf(TransactionDateBoundary.startOfLocalDay(initialStartEpochMs))
  }
  var endEpochMs by remember(initialEndEpochMs) {
    mutableLongStateOf(TransactionDateBoundary.startOfLocalDay(initialEndEpochMs))
  }

  val openPicker: (Long, (Long) -> Unit) -> Unit = { currentEpoch, onPicked ->
    val cal = Calendar.getInstance().apply { timeInMillis = currentEpoch }
    DatePickerDialog(
      context,
      { _, year, month, dayOfMonth ->
        onPicked(TransactionDateBoundary.localDayEpochMs(year, month, dayOfMonth))
      },
      cal.get(Calendar.YEAR),
      cal.get(Calendar.MONTH),
      cal.get(Calendar.DAY_OF_MONTH),
    ).show()
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg)
        .testTag("reports_custom_date_dialog"),
      shape = RoundedCornerShape(KJCornerRadius.CardLarge),
      color = KJColors.White,
      border = BorderStroke(1.dp, KJColors.Border),
      shadowElevation = 8.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        Text(
          text = stringResource(R.string.history_custom_date_title),
          fontFamily = ManropeFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 18.sp,
          color = KJColors.DeepNavy,
        )

        ReportDatePickerField(
          label = stringResource(R.string.history_custom_date_start),
          value = TransactionDateFormatter.formatShortDate(startEpochMs),
          onClick = { openPicker(startEpochMs) { startEpochMs = it } },
          modifier = Modifier.testTag("reports_custom_start_button"),
        )
        ReportDatePickerField(
          label = stringResource(R.string.history_custom_date_end),
          value = TransactionDateFormatter.formatShortDate(endEpochMs),
          onClick = { openPicker(endEpochMs) { endEpochMs = it } },
          modifier = Modifier.testTag("reports_custom_end_button"),
        )

        Text(
          text = stringResource(R.string.history_custom_date_inclusive_note),
          style = KJTextStyles.Metadata,
        )

        if (!validationError.isNullOrBlank()) {
          Surface(
            color = KJColors.DangerContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = validationError,
              style = MaterialTheme.typography.bodySmall.copy(
                color = KJColors.Danger,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSecondaryButton(
            text = stringResource(R.string.action_cancel),
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
          )
          KJPrimaryButton(
            text = stringResource(R.string.history_custom_date_apply),
            onClick = { onApply(startEpochMs, endEpochMs) },
            modifier = Modifier
              .weight(1f)
              .testTag("reports_custom_apply_button"),
          )
        }
      }
    }
  }
}

@Composable
private fun ReportDatePickerField(
  label: String,
  value: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(KJCornerRadius.Input))
      .clickable(onClick = onClick),
    shape = RoundedCornerShape(KJCornerRadius.Input),
    color = KJColors.Background,
    border = BorderStroke(1.dp, KJColors.Border),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Md, vertical = 14.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column {
        Text(text = label, style = KJTextStyles.Metadata)
        Text(
          text = value,
          style = MaterialTheme.typography.bodyMedium.copy(
            color = KJColors.DeepNavy,
            fontWeight = FontWeight.SemiBold,
          ),
        )
      }
      Icon(
        imageVector = Icons.Rounded.CalendarToday,
        contentDescription = stringResource(R.string.history_custom_date_pick),
        tint = KJColors.PrimaryBlue,
        modifier = Modifier.size(18.dp),
      )
    }
  }
}
