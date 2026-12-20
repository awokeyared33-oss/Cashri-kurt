package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.example.ui.theme.KJColors

/**
 * Approved Kurt & Jambo Login central blue organic wave / curved zigzag panel.
 *
 * Uses lightweight Compose Canvas paths with bounded wave amplitude so the asymmetric curves
 * stay crisp and proportional across 4.5-inch, 5-inch, 6-inch, and larger Android displays.
 */
@Composable
fun KJLoginWavePanel(
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.() -> Unit,
) {
  Box(
    modifier = modifier.fillMaxWidth(),
    contentAlignment = Alignment.Center,
  ) {
    Canvas(modifier = Modifier.matchParentSize()) {
      val w = size.width
      val h = size.height
      if (w <= 0f || h <= 0f) return@Canvas

      // Bounded organic wave amplitude keeps tall screens crisp instead of over-stretched
      val waveAmp = (h * 0.088f).coerceIn(26.dp.toPx(), 48.dp.toPx())
      val accentOffset = (waveAmp * 0.24f).coerceAtLeast(6.dp.toPx())

      // Subtle layered secondary-blue curve peeking behind top/bottom boundaries for depth
      val accentPath = Path().apply {
        moveTo(0f, waveAmp * 1.12f)
        cubicTo(
          x1 = w * 0.22f,
          y1 = 0f,
          x2 = w * 0.48f,
          y2 = waveAmp * 1.15f,
          x3 = w * 0.72f,
          y3 = waveAmp * 0.48f,
        )
        cubicTo(
          x1 = w * 0.86f,
          y1 = waveAmp * 0.14f,
          x2 = w * 0.94f,
          y2 = waveAmp * 0.22f,
          x3 = w,
          y3 = accentOffset * 0.25f,
        )
        lineTo(w, h - waveAmp * 0.62f)
        cubicTo(
          x1 = w * 0.82f,
          y1 = h,
          x2 = w * 0.62f,
          y2 = h - waveAmp * 1.25f,
          x3 = w * 0.34f,
          y3 = h - waveAmp * 0.48f,
        )
        cubicTo(
          x1 = w * 0.16f,
          y1 = h - waveAmp * 0.02f,
          x2 = w * 0.06f,
          y2 = h - waveAmp * 0.55f,
          x3 = 0f,
          y3 = h - accentOffset * 0.25f,
        )
        close()
      }
      drawPath(path = accentPath, color = KJColors.SecondaryBlue.copy(alpha = 0.20f))

      // Primary deep-blue organic curved-zigzag body panel
      val mainPath = Path().apply {
        // Upper asymmetric wave crest -> curved dip -> rising right sweep
        moveTo(0f, waveAmp * 0.96f)
        cubicTo(
          x1 = w * 0.18f,
          y1 = 0f,
          x2 = w * 0.36f,
          y2 = waveAmp * 0.28f,
          x3 = w * 0.52f,
          y3 = waveAmp * 0.84f,
        )
        cubicTo(
          x1 = w * 0.70f,
          y1 = waveAmp * 1.38f,
          x2 = w * 0.85f,
          y2 = waveAmp * 0.58f,
          x3 = w,
          y3 = waveAmp * 0.14f,
        )

        // Right edge descending to lower curve
        lineTo(w, h - waveAmp * 0.95f)

        // Lower asymmetric curved-zigzag return sweep
        cubicTo(
          x1 = w * 0.84f,
          y1 = h - waveAmp * 0.08f,
          x2 = w * 0.68f,
          y2 = h - waveAmp * 0.36f,
          x3 = w * 0.52f,
          y3 = h - waveAmp * 0.96f,
        )
        cubicTo(
          x1 = w * 0.34f,
          y1 = h - waveAmp * 1.48f,
          x2 = w * 0.16f,
          y2 = h - waveAmp * 0.58f,
          x3 = 0f,
          y3 = h - waveAmp * 0.16f,
        )
        close()
      }
      drawPath(path = mainPath, color = KJColors.PrimaryBlue)

      // Faint utensil watermark tucked inside the far right side (echoing approved reference)
      val watermarkColor = Color.White.copy(alpha = 0.045f)
      val strokeW = w * 0.022f
      val forkX = w * 0.90f
      drawLine(
        color = watermarkColor,
        start = Offset(forkX, h * 0.36f),
        end = Offset(forkX, h * 0.56f),
        strokeWidth = strokeW,
        cap = StrokeCap.Round,
      )
      drawRoundRect(
        color = watermarkColor,
        topLeft = Offset(forkX - w * 0.036f, h * 0.33f),
        size = Size(w * 0.072f, h * 0.055f),
        cornerRadius = CornerRadius(w * 0.02f, w * 0.02f),
      )
      drawOval(
        color = watermarkColor,
        topLeft = Offset(w * 0.93f, h * 0.47f),
        size = Size(w * 0.11f, h * 0.13f),
      )
    }

    content()
  }
}
