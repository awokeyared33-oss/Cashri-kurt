package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJElevation
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.ManropeFontFamily

/**
 * Clean white rounded container card with subtle 1dp border (#E8ECF3) and restrained elevation.
 */
@Composable
fun KJInfoCard(
  modifier: Modifier = Modifier,
  backgroundColor: Color = KJColors.White,
  borderColor: Color = KJColors.Border,
  content: @Composable ColumnScope.() -> Unit,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(KJCornerRadius.Card),
    color = backgroundColor,
    border = BorderStroke(1.dp, borderColor),
    shadowElevation = KJElevation.Subtle,
  ) {
    Column(
      modifier = Modifier.padding(KJSpacing.Lg),
      content = content,
    )
  }
}

/**
 * Compact blue hero summary card matching "Today's Sales" & "Total Amount" in the approved design.
 * Uses subtle brand blue tone transition (#173A8A -> #3159B7) with clean white iconography.
 */
@Composable
fun KJSummaryCard(
  title: String,
  value: String,
  icon: ImageVector,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  trailingContent: @Composable (() -> Unit)? = null,
) {
  Box(
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(KJCornerRadius.CardLarge))
      .background(
        brush = Brush.horizontalGradient(
          colors = listOf(KJColors.PrimaryBlue, KJColors.SecondaryBlue),
        ),
      )
      .padding(horizontal = KJSpacing.Lg, vertical = 14.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.weight(1f),
      ) {
        Box(
          modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(KJCornerRadius.Small))
            .background(Color(0x28FFFFFF)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = KJColors.White,
            modifier = Modifier.size(24.dp),
          )
        }
        Spacer(modifier = Modifier.width(KJSpacing.Md))
        Column {
          Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(
              color = KJColors.LightBlue,
              fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
          )
          Spacer(modifier = Modifier.size(2.dp))
          Text(
            text = value,
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            color = KJColors.White,
            maxLines = 1,
          )
          if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.size(2.dp))
            Text(
              text = subtitle,
              style = MaterialTheme.typography.labelSmall.copy(
                color = Color(0xCCFFFFFF),
              ),
              maxLines = 1,
            )
          }
        }
      }
      if (trailingContent != null) {
        Spacer(modifier = Modifier.width(KJSpacing.Sm))
        trailingContent()
      }
    }
  }
}
