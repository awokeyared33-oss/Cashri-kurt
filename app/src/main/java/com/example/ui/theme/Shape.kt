package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Approved Kurt & Jambo shape language:
 * - Main cards: 14–18dp
 * - Buttons: 12–14dp
 * - Search & Inputs: 14dp / pill
 * - Chips: full pill
 */
object KJCornerRadius {
  val XSmall = 8.dp
  val Small = 10.dp
  val Button = 12.dp
  val Input = 14.dp
  val Card = 16.dp
  val CardLarge = 18.dp
  val NavTray = 24.dp
  val Dialog = 20.dp
  val Pill = 999.dp
}

val KJShapes = Shapes(
  extraSmall = RoundedCornerShape(KJCornerRadius.XSmall),
  small = RoundedCornerShape(KJCornerRadius.Small),
  medium = RoundedCornerShape(KJCornerRadius.Button),
  large = RoundedCornerShape(KJCornerRadius.Card),
  extraLarge = RoundedCornerShape(KJCornerRadius.CardLarge),
)
