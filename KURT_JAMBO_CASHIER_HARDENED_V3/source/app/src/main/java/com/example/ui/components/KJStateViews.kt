package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJIconSize
import com.example.ui.theme.KJSpacing

/**
 * Reusable Kurt & Jambo loading indicator state.
 */
@Composable
fun KJLoadingIndicator(
  modifier: Modifier = Modifier,
  message: String = stringResource(R.string.label_loading),
) {
  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(KJSpacing.Xxl),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    CircularProgressIndicator(
      color = KJColors.PrimaryBlue,
      trackColor = KJColors.LightBlue,
      strokeWidth = 3.dp,
      modifier = Modifier.size(34.dp),
    )
    Spacer(modifier = Modifier.height(KJSpacing.Md))
    Text(
      text = message,
      style = MaterialTheme.typography.bodySmall,
      textAlign = TextAlign.Center,
    )
  }
}

/**
 * Reusable compact empty state card using the approved light-blue circular icon treatment.
 */
@Composable
fun KJEmptyState(
  icon: ImageVector,
  title: String,
  message: String,
  modifier: Modifier = Modifier,
  badgeLabel: String? = null,
  actionLabel: String? = null,
  onActionClick: (() -> Unit)? = null,
) {
  KJInfoCard(modifier = modifier) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = KJSpacing.Md),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Box(
        modifier = Modifier
          .size(64.dp)
          .clip(CircleShape)
          .background(KJColors.LightBlue),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = KJColors.PrimaryBlue,
          modifier = Modifier.size(KJIconSize.Large),
        )
      }
      if (!badgeLabel.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(KJSpacing.Md))
        KJStatusIndicator(label = badgeLabel, tone = KJStatusTone.INFO, showDot = true)
      }
      Spacer(modifier = Modifier.height(KJSpacing.Md))
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
        textAlign = TextAlign.Center,
      )
      Spacer(modifier = Modifier.height(KJSpacing.Xs))
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        textAlign = TextAlign.Center,
      )
      if (!actionLabel.isNullOrBlank() && onActionClick != null) {
        Spacer(modifier = Modifier.height(KJSpacing.Lg))
        KJSecondaryButton(
          text = actionLabel,
          onClick = onActionClick,
        )
      }
    }
  }
}

/**
 * Reusable error presentation state with clear recovery button.
 */
@Composable
fun KJErrorState(
  title: String,
  message: String,
  modifier: Modifier = Modifier,
  retryLabel: String = stringResource(R.string.action_retry),
  onRetry: (() -> Unit)? = null,
) {
  KJInfoCard(
    modifier = modifier,
    borderColor = KJColors.DangerContainer,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = KJSpacing.Sm),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Box(
        modifier = Modifier
          .size(56.dp)
          .clip(CircleShape)
          .background(KJColors.DangerContainer),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.ErrorOutline,
          contentDescription = null,
          tint = KJColors.Danger,
          modifier = Modifier.size(KJIconSize.Large),
        )
      }
      Spacer(modifier = Modifier.height(KJSpacing.Md))
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(color = KJColors.MainText),
        textAlign = TextAlign.Center,
      )
      Spacer(modifier = Modifier.height(KJSpacing.Xs))
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        textAlign = TextAlign.Center,
      )
      if (onRetry != null) {
        Spacer(modifier = Modifier.height(KJSpacing.Lg))
        KJSecondaryButton(text = retryLabel, onClick = onRetry)
      }
    }
  }
}
