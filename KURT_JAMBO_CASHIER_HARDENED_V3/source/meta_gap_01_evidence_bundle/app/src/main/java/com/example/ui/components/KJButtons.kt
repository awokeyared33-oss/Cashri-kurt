package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJIconSize
import com.example.ui.theme.KJSpacing

/**
 * Primary Kurt & Jambo action button (#173A8A filled, 12dp radius, 48dp minimum touch target).
 */
@Composable
fun KJPrimaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  leadingIcon: ImageVector? = null,
  trailingIcon: ImageVector? = null,
) {
  Button(
    onClick = onClick,
    enabled = enabled,
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = KJSpacing.MinTouchTarget),
    shape = RoundedCornerShape(KJCornerRadius.Button),
    colors = ButtonDefaults.buttonColors(
      containerColor = KJColors.PrimaryBlue,
      contentColor = KJColors.White,
      disabledContainerColor = KJColors.DisabledBlue,
      disabledContentColor = KJColors.White,
    ),
    elevation = ButtonDefaults.buttonElevation(
      defaultElevation = 0.dp,
      pressedElevation = 1.dp,
    ),
    contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = 12.dp),
  ) {
    if (leadingIcon != null) {
      Icon(
        imageVector = leadingIcon,
        contentDescription = null,
        modifier = Modifier.size(KJIconSize.Small),
      )
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
    }
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge.copy(color = KJColors.White),
      maxLines = 1,
    )
    if (trailingIcon != null) {
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
      Icon(
        imageVector = trailingIcon,
        contentDescription = null,
        modifier = Modifier.size(KJIconSize.Small),
      )
    }
  }
}

/**
 * Secondary outlined button matching "Continue Shopping" / "Test Print" in the approved design.
 */
@Composable
fun KJSecondaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  leadingIcon: ImageVector? = null,
) {
  OutlinedButton(
    onClick = onClick,
    enabled = enabled,
    modifier = modifier.heightIn(min = KJSpacing.MinTouchTarget),
    shape = RoundedCornerShape(KJCornerRadius.Button),
    border = BorderStroke(
      width = 1.25.dp,
      color = if (enabled) KJColors.PrimaryBlue else KJColors.Border,
    ),
    colors = ButtonDefaults.outlinedButtonColors(
      containerColor = KJColors.White,
      contentColor = KJColors.PrimaryBlue,
      disabledContentColor = KJColors.SecondaryText,
    ),
    contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = 12.dp),
  ) {
    if (leadingIcon != null) {
      Icon(
        imageVector = leadingIcon,
        contentDescription = null,
        modifier = Modifier.size(KJIconSize.Small),
      )
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
    }
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge.copy(
        color = if (enabled) KJColors.PrimaryBlue else KJColors.SecondaryText,
      ),
      maxLines = 1,
    )
  }
}

/**
 * Destructive/cancel outlined button matching "Cancel" on the approved Checkout screen.
 */
@Composable
fun KJDangerOutlineButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
) {
  OutlinedButton(
    onClick = onClick,
    enabled = enabled,
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = KJSpacing.MinTouchTarget),
    shape = RoundedCornerShape(KJCornerRadius.Button),
    border = BorderStroke(1.25.dp, if (enabled) KJColors.Danger else KJColors.Border),
    colors = ButtonDefaults.outlinedButtonColors(
      containerColor = KJColors.White,
      contentColor = KJColors.Danger,
    ),
    contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = 12.dp),
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge.copy(
        color = if (enabled) KJColors.Danger else KJColors.SecondaryText,
      ),
      maxLines = 1,
    )
  }
}
