package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val KJLightColorScheme = lightColorScheme(
  primary = KJColors.PrimaryBlue,
  onPrimary = KJColors.White,
  primaryContainer = KJColors.LightBlue,
  onPrimaryContainer = KJColors.DeepNavy,
  secondary = KJColors.SecondaryBlue,
  onSecondary = KJColors.White,
  secondaryContainer = KJColors.LightBlue,
  onSecondaryContainer = KJColors.PrimaryBlue,
  tertiary = KJColors.Success,
  onTertiary = KJColors.White,
  tertiaryContainer = KJColors.SuccessContainer,
  onTertiaryContainer = KJColors.MainText,
  background = KJColors.Background,
  onBackground = KJColors.MainText,
  surface = KJColors.White,
  onSurface = KJColors.MainText,
  surfaceVariant = KJColors.LightBlue,
  onSurfaceVariant = KJColors.SecondaryText,
  surfaceContainerLowest = KJColors.White,
  surfaceContainerLow = KJColors.Background,
  surfaceContainer = KJColors.White,
  surfaceContainerHigh = KJColors.LightBlue,
  surfaceContainerHighest = KJColors.Border,
  outline = KJColors.Border,
  outlineVariant = KJColors.SubtleDivider,
  error = KJColors.Danger,
  onError = KJColors.White,
  errorContainer = KJColors.DangerContainer,
  onErrorContainer = KJColors.Danger,
)

/**
 * Kurt & Jambo Cashier brand theme.
 *
 * Intentionally ignores Android dynamic wallpaper colors and system dark theme so the approved
 * blue-and-white restaurant POS identity remains identical across every device and OS setting.
 */
@Composable
fun KurtJamboCashierTheme(
  content: @Composable () -> Unit,
) {
  MaterialTheme(
    colorScheme = KJLightColorScheme,
    typography = KJTypography,
    shapes = KJShapes,
    content = content,
  )
}
