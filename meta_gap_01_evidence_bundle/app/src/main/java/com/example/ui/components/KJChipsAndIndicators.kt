package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles

enum class KJStatusTone {
  INFO,
  SUCCESS,
  WARNING,
  DANGER,
  NEUTRAL,
}

/**
 * Pill-shaped category chip matching the approved Sales screen:
 * Active = Primary Blue (#173A8A) with white text; Inactive = Light Blue (#EAF1FF).
 * Uses minimumInteractiveComponentSize() so the visual chip stays compact while keeping a 48dp target.
 */
@Composable
fun KJCategoryChip(
  label: String,
  isSelected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val bgColor = if (isSelected) KJColors.PrimaryBlue else KJColors.LightBlue
  val textColor = if (isSelected) KJColors.White else KJColors.PrimaryBlue
  Box(
    modifier = modifier
      .minimumInteractiveComponentSize()
      .clip(RoundedCornerShape(KJCornerRadius.Pill))
      .background(bgColor)
      .clickable(role = Role.Tab, onClick = onClick)
      .semantics { selected = isSelected }
      .padding(horizontal = 16.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium.copy(
        color = textColor,
        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
      ),
      maxLines = 1,
    )
  }
}

/**
 * Compact semantic status badge (e.g., "Completed", "Pending Sync", "Foundation Ready").
 */
@Composable
fun KJStatusIndicator(
  label: String,
  tone: KJStatusTone,
  modifier: Modifier = Modifier,
  showDot: Boolean = false,
) {
  val (bg, fg) = when (tone) {
    KJStatusTone.SUCCESS -> KJColors.SuccessContainer to KJColors.Success
    KJStatusTone.WARNING -> KJColors.WarningContainer to KJColors.Warning
    KJStatusTone.DANGER -> KJColors.DangerContainer to KJColors.Danger
    KJStatusTone.INFO -> KJColors.LightBlue to KJColors.PrimaryBlue
    KJStatusTone.NEUTRAL -> KJColors.Background to KJColors.SecondaryText
  }
  Row(
    modifier = modifier
      .clip(RoundedCornerShape(KJCornerRadius.Pill))
      .background(bg)
      .border(
        width = if (tone == KJStatusTone.NEUTRAL) 1.dp else 0.dp,
        color = if (tone == KJStatusTone.NEUTRAL) KJColors.Border else Color.Transparent,
        shape = RoundedCornerShape(KJCornerRadius.Pill),
      )
      .padding(horizontal = 10.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center,
  ) {
    if (showDot) {
      Box(
        modifier = Modifier
          .size(6.dp)
          .clip(CircleShape)
          .background(fg),
      )
      Spacer(modifier = Modifier.width(5.dp))
    }
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall.copy(
        color = fg,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
      ),
      maxLines = 1,
    )
  }
}

/**
 * Compact inline connection dot used in top header and login status footer.
 */
@Composable
fun KJConnectionDot(
  isConnected: Boolean,
  label: String,
  modifier: Modifier = Modifier,
  onDarkBackground: Boolean = false,
) {
  val dotColor = if (isConnected) KJColors.Success else KJColors.Warning
  val textColor = when {
    onDarkBackground -> KJColors.White
    isConnected -> KJColors.Success
    else -> KJColors.SecondaryText
  }
  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier = Modifier
        .size(7.dp)
        .clip(CircleShape)
        .background(dotColor),
    )
    Spacer(modifier = Modifier.width(KJSpacing.Xs + 1.dp))
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall.copy(
        color = textColor,
        fontWeight = FontWeight.Medium,
      ),
      maxLines = 1,
    )
  }
}

/**
 * Clean tabular ETB currency text renderer. Accepts already-formatted whole/decimal string
 * so financial math stays strictly outside Compose UI.
 */
@Composable
fun KJPriceText(
  formattedAmount: String,
  modifier: Modifier = Modifier,
  currency: String = "ETB",
  color: Color = KJColors.PrimaryBlue,
  large: Boolean = false,
) {
  val style = if (large) KJTextStyles.PriceLarge else KJTextStyles.PriceMedium
  Text(
    text = "$formattedAmount $currency",
    style = style.copy(color = color),
    modifier = modifier,
    maxLines = 1,
  )
}
