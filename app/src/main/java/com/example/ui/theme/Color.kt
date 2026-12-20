package com.example.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Official Kurt & Jambo Cashier brand palette.
 * Dynamic wallpaper colors are intentionally disabled so these colors stay exact on every device.
 */
object KJColors {
  val PrimaryBlue = Color(0xFF173A8A)
  val DeepNavy = Color(0xFF101D46)
  val SecondaryBlue = Color(0xFF3159B7)
  val LightBlue = Color(0xFFEAF1FF)
  val White = Color(0xFFFFFFFF)
  val Background = Color(0xFFF7F9FC)
  val MainText = Color(0xFF17213A)
  val SecondaryText = Color(0xFF7C8496)
  val Border = Color(0xFFE8ECF3)

  // Semantic status colors (use strictly for status indicators)
  val Success = Color(0xFF1DAD78)
  val Warning = Color(0xFFE9A23B)
  val Danger = Color(0xFFE05252)

  // Soft tinted container surfaces derived from the official semantic colors
  val SuccessContainer = Color(0xFFE6F7F0)
  val WarningContainer = Color(0xFFFDF4E4)
  val DangerContainer = Color(0xFFFCECEC)
  val NavShadow = Color(0x1A101D46)
  val SubtleDivider = Color(0xFFEEF2F7)
  val DisabledBlue = Color(0xFFA9B8DA)
}
