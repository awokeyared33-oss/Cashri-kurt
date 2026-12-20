package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.ManropeFontFamily

/**
 * Compact, accessible quantity stepper with guaranteed 48dp touch targets around crisp 30dp circles.
 * Used consistently across Product Details, Quick Preview, and Cart line rows.
 */
@Composable
fun KJQuantityStepper(
  quantity: Int,
  onDecrease: () -> Unit,
  onIncrease: () -> Unit,
  modifier: Modifier = Modifier,
  decreaseEnabled: Boolean = true,
  increaseEnabled: Boolean = true,
  compact: Boolean = false,
  decreaseTestTag: String? = null,
  increaseTestTag: String? = null,
  valueTestTag: String? = null,
) {
  val visualCircleSize = if (compact) 28.dp else 34.dp
  val iconSize = if (compact) 16.dp else 18.dp
  val decreaseCd = stringResource(R.string.cd_decrease_quantity)
  val increaseCd = stringResource(R.string.cd_increase_quantity)

  Row(
    modifier = modifier
      .clip(RoundedCornerShape(KJCornerRadius.Pill))
      .background(KJColors.Background)
      .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Pill)),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center,
  ) {
    Box(
      modifier = Modifier
        .minimumInteractiveComponentSize()
        .size(KJSpacing.MinTouchTarget)
        .clip(CircleShape)
        .clickable(
          enabled = decreaseEnabled,
          role = Role.Button,
          onClick = onDecrease,
        )
        .semantics { contentDescription = decreaseCd }
        .then(if (decreaseTestTag != null) Modifier.testTag(decreaseTestTag) else Modifier),
      contentAlignment = Alignment.Center,
    ) {
      Box(
        modifier = Modifier
          .size(visualCircleSize)
          .clip(CircleShape)
          .background(if (decreaseEnabled) KJColors.White else KJColors.Background)
          .border(
            width = 1.dp,
            color = if (decreaseEnabled) KJColors.PrimaryBlue.copy(alpha = 0.28f) else KJColors.Border,
            shape = CircleShape,
          ),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.Remove,
          contentDescription = null,
          tint = if (decreaseEnabled) KJColors.PrimaryBlue else KJColors.SecondaryText.copy(alpha = 0.5f),
          modifier = Modifier.size(iconSize),
        )
      }
    }

    Text(
      text = quantity.toString(),
      fontFamily = ManropeFontFamily,
      fontWeight = FontWeight.Bold,
      fontSize = if (compact) 14.sp else 16.sp,
      color = KJColors.DeepNavy,
      textAlign = TextAlign.Center,
      modifier = Modifier
        .widthIn(min = if (compact) 24.dp else 32.dp)
        .then(if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier),
      maxLines = 1,
    )

    Box(
      modifier = Modifier
        .minimumInteractiveComponentSize()
        .size(KJSpacing.MinTouchTarget)
        .clip(CircleShape)
        .clickable(
          enabled = increaseEnabled,
          role = Role.Button,
          onClick = onIncrease,
        )
        .semantics { contentDescription = increaseCd }
        .then(if (increaseTestTag != null) Modifier.testTag(increaseTestTag) else Modifier),
      contentAlignment = Alignment.Center,
    ) {
      Box(
        modifier = Modifier
          .size(visualCircleSize)
          .clip(CircleShape)
          .background(if (increaseEnabled) KJColors.PrimaryBlue else KJColors.Border),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.Add,
          contentDescription = null,
          tint = if (increaseEnabled) KJColors.White else KJColors.SecondaryText,
          modifier = Modifier.size(iconSize),
        )
      }
    }
  }
}
