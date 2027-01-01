package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.reporting.ReportPeriodBucket
import com.example.domain.reporting.ReportingMath
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles

/**
 * Ultra-lightweight native Compose bar chart using plain Boxes (zero external chart libraries,
 * zero heavy allocations, no animations, safe on 2 GB RAM devices).
 * Every bar exposes an accessible contentDescription containing period label, value, and count.
 */
@Composable
fun KJLightweightBarChart(
  buckets: List<ReportPeriodBucket>,
  modifier: Modifier = Modifier,
) {
  val maxGross = remember(buckets) {
    buckets.maxOfOrNull { it.grossSalesMinor } ?: 0L
  }
  if (buckets.isEmpty() || maxGross <= 0L) return

  val maxBarHeightDp = 96.dp

  Row(
    modifier = modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .padding(vertical = KJSpacing.Xs),
    horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
    verticalAlignment = Alignment.Bottom,
  ) {
    buckets.forEach { bucket ->
      val ratioBps = ReportingMath.ratioBasisPoints(bucket.grossSalesMinor, maxGross)
      val barHeightFraction = (ratioBps.coerceAtLeast(400)).toFloat() / 10_000f
      val barHeight = maxBarHeightDp * barHeightFraction
      val cd = "${bucket.label}: ${bucket.formattedGrossSales} ${bucket.currencyConfig.code}, ${bucket.transactionCount} transactions"

      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
          .width(56.dp)
          .semantics(mergeDescendants = true) { contentDescription = cd },
      ) {
        Text(
          text = bucket.formattedGrossSales,
          style = MaterialTheme.typography.labelSmall.copy(
            color = KJColors.DeepNavy,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box(
          modifier = Modifier
            .width(26.dp)
            .height(maxBarHeightDp),
          contentAlignment = Alignment.BottomCenter,
        ) {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .height(maxBarHeightDp)
              .clip(RoundedCornerShape(topStart = KJCornerRadius.Small, topEnd = KJCornerRadius.Small))
              .background(KJColors.LightBlue),
          )
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .height(barHeight)
              .clip(RoundedCornerShape(topStart = KJCornerRadius.Small, topEnd = KJCornerRadius.Small))
              .background(KJColors.PrimaryBlue),
          )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = bucket.label,
          style = KJTextStyles.Metadata.copy(
            color = KJColors.SecondaryText,
            fontSize = 10.sp,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "${bucket.transactionCount} tx",
          style = KJTextStyles.Metadata.copy(
            color = KJColors.SecondaryText,
            fontSize = 9.sp,
          ),
          maxLines = 1,
        )
      }
    }
  }
}
