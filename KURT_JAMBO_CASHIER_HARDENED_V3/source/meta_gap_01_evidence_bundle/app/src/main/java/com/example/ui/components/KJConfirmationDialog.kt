package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing

/**
 * Reusable Kurt & Jambo rounded confirmation dialog matching the brand design system.
 */
@Composable
fun KJConfirmationDialog(
  title: String,
  message: String,
  confirmLabel: String,
  dismissLabel: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  destructive: Boolean = false,
) {
  Dialog(onDismissRequest = onDismiss) {
    Surface(
      shape = RoundedCornerShape(KJCornerRadius.Dialog),
      color = KJColors.White,
      shadowElevation = 8.dp,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("kj_confirmation_dialog"),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(KJSpacing.Xl),
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Sm))
        Text(
          text = message,
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
        Spacer(modifier = Modifier.height(KJSpacing.Xl))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
        ) {
          KJSecondaryButton(
            text = dismissLabel,
            onClick = onDismiss,
            modifier = Modifier
              .weight(1f)
              .testTag("dialog_dismiss_button"),
          )
          if (destructive) {
            KJDangerOutlineButton(
              text = confirmLabel,
              onClick = onConfirm,
              modifier = Modifier
                .weight(1f)
                .testTag("dialog_confirm_button"),
            )
          } else {
            KJPrimaryButton(
              text = confirmLabel,
              onClick = onConfirm,
              modifier = Modifier
                .weight(1f)
                .testTag("dialog_confirm_button"),
            )
          }
        }
      }
    }
  }
}
