package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.ManropeFontFamily

/**
 * Lightweight vector-drawn Kurt & Jambo Restaurant emblem:
 * chef hat over crossed cutlery silhouette framed by an open blue-to-amber circular arc.
 */
@Composable
fun KJBrandLogo(
  modifier: Modifier = Modifier,
  size: Dp = 64.dp,
  onDarkBackground: Boolean = false,
) {
  val logoDesc = stringResource(R.string.brand_logo_cd)
  val primaryStroke = if (onDarkBackground) KJColors.White else KJColors.PrimaryBlue
  val arcBrush = if (onDarkBackground) {
    Brush.sweepGradient(
      colors = listOf(KJColors.White, KJColors.Warning, KJColors.White),
    )
  } else {
    Brush.linearGradient(
      colors = listOf(KJColors.PrimaryBlue, KJColors.SecondaryBlue, KJColors.Warning),
    )
  }

  Canvas(
    modifier = modifier
      .size(size)
      .semantics { contentDescription = logoDesc },
  ) {
    val w = this.size.width
    val h = this.size.height
    val strokeW = w * 0.055f

    // Open sweeping circular arc (blue transitioning to warm amber accent at base)
    drawArc(
      brush = arcBrush,
      startAngle = 148f,
      sweepAngle = 248f,
      useCenter = false,
      topLeft = Offset(w * 0.09f, h * 0.14f),
      size = Size(w * 0.82f, h * 0.78f),
      style = Stroke(width = strokeW * 1.15f, cap = StrokeCap.Round),
    )

    // Chef hat silhouette outline (centered top)
    val hatPath = Path().apply {
      moveTo(w * 0.34f, h * 0.44f)
      lineTo(w * 0.34f, h * 0.36f)
      cubicTo(w * 0.22f, h * 0.35f, w * 0.23f, h * 0.18f, w * 0.37f, h * 0.19f)
      cubicTo(w * 0.40f, h * 0.07f, w * 0.60f, h * 0.07f, w * 0.63f, h * 0.19f)
      cubicTo(w * 0.77f, h * 0.18f, w * 0.78f, h * 0.35f, w * 0.66f, h * 0.36f)
      lineTo(w * 0.66f, h * 0.44f)
      close()
    }
    drawPath(
      path = hatPath,
      color = if (onDarkBackground) Color.Transparent else KJColors.White,
    )
    drawPath(
      path = hatPath,
      color = primaryStroke,
      style = Stroke(
        width = strokeW * 0.72f,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round,
      ),
    )
    // Hat band horizontal detail line
    drawLine(
      color = primaryStroke,
      start = Offset(w * 0.35f, h * 0.38f),
      end = Offset(w * 0.65f, h * 0.38f),
      strokeWidth = strokeW * 0.55f,
      cap = StrokeCap.Round,
    )

    // Fork (left utensil)
    val forkX = w * 0.415f
    drawLine(
      color = primaryStroke,
      start = Offset(forkX, h * 0.54f),
      end = Offset(forkX, h * 0.77f),
      strokeWidth = strokeW * 0.95f,
      cap = StrokeCap.Round,
    )
    val tines = listOf(-0.042f, -0.014f, 0.014f, 0.042f)
    tines.forEach { dx ->
      drawLine(
        color = primaryStroke,
        start = Offset(w * (0.415f + dx), h * 0.49f),
        end = Offset(w * (0.415f + dx), h * 0.56f),
        strokeWidth = strokeW * 0.45f,
        cap = StrokeCap.Round,
      )
    }
    drawRoundRect(
      color = primaryStroke,
      topLeft = Offset(w * 0.367f, h * 0.545f),
      size = Size(w * 0.096f, h * 0.045f),
      cornerRadius = CornerRadius(w * 0.03f, w * 0.03f),
    )

    // Spoon (right utensil)
    val spoonX = w * 0.585f
    drawLine(
      color = primaryStroke,
      start = Offset(spoonX, h * 0.60f),
      end = Offset(spoonX, h * 0.77f),
      strokeWidth = strokeW * 0.95f,
      cap = StrokeCap.Round,
    )
    drawOval(
      color = primaryStroke,
      topLeft = Offset(w * 0.525f, h * 0.485f),
      size = Size(w * 0.12f, h * 0.15f),
    )
  }
}

/**
 * Full centered Kurt & Jambo brand lockup for splash/login/brand headers.
 */
@Composable
fun KJBrandHeader(
  modifier: Modifier = Modifier,
  showCashierBadge: Boolean = true,
  showTagline: Boolean = false,
  logoSize: Dp = 64.dp,
) {
  Column(
    modifier = modifier,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    KJBrandLogo(size = logoSize)
    Spacer(modifier = Modifier.size(KJSpacing.Sm))
    Text(
      text = stringResource(R.string.brand_name),
      fontFamily = ManropeFontFamily,
      fontWeight = FontWeight.Bold,
      fontSize = 21.sp,
      letterSpacing = (-0.2).sp,
      color = KJColors.DeepNavy,
    )
    Text(
      text = stringResource(R.string.brand_restaurant),
      fontFamily = ManropeFontFamily,
      fontWeight = FontWeight.Medium,
      fontSize = 12.sp,
      letterSpacing = 0.8.sp,
      color = KJColors.PrimaryBlue,
    )
    if (showCashierBadge) {
      Spacer(modifier = Modifier.size(KJSpacing.Sm))
      Box(
        modifier = Modifier
          .background(KJColors.PrimaryBlue, RoundedCornerShape(KJCornerRadius.Pill))
          .padding(horizontal = 16.dp, vertical = 4.dp),
      ) {
        Text(
          text = stringResource(R.string.brand_role_cashier),
          fontFamily = ManropeFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 11.sp,
          letterSpacing = 1.6.sp,
          color = KJColors.White,
        )
      }
    }
    if (showTagline) {
      Spacer(modifier = Modifier.size(KJSpacing.Sm))
      Text(
        text = stringResource(R.string.brand_tagline),
        fontFamily = ManropeFontFamily,
        fontWeight = FontWeight.Medium,
        fontStyle = FontStyle.Italic,
        fontSize = 12.sp,
        color = KJColors.SecondaryBlue,
      )
    }
  }
}

/**
 * Compact white top bar header matching the approved Sales screen layout.
 */
@Composable
fun KJCompactTopBar(
  isConnected: Boolean,
  statusLabel: String,
  modifier: Modifier = Modifier,
  onMenuClick: (() -> Unit)? = null,
  onAvatarClick: (() -> Unit)? = null,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    color = KJColors.White,
    shadowElevation = 0.dp,
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Sm, vertical = KJSpacing.Xs),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.weight(1f),
      ) {
        if (onMenuClick != null) {
          IconButton(
            onClick = onMenuClick,
            modifier = Modifier.testTag("top_bar_menu_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Menu,
              contentDescription = stringResource(R.string.cd_menu_button),
              tint = KJColors.DeepNavy,
              modifier = Modifier.size(24.dp),
            )
          }
        } else {
          Spacer(modifier = Modifier.width(KJSpacing.Sm))
        }
        KJBrandLogo(size = 30.dp)
        Spacer(modifier = Modifier.width(KJSpacing.Sm))
        Column {
          Text(
            text = stringResource(R.string.brand_name),
            style = MaterialTheme.typography.titleSmall.copy(
              fontFamily = ManropeFontFamily,
              fontWeight = FontWeight.Bold,
              color = KJColors.DeepNavy,
            ),
            maxLines = 1,
          )
          Text(
            text = stringResource(R.string.brand_restaurant),
            style = MaterialTheme.typography.labelSmall.copy(
              fontSize = 10.sp,
              color = KJColors.SecondaryText,
            ),
            maxLines = 1,
          )
        }
      }

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        KJConnectionDot(isConnected = isConnected, label = statusLabel)
        Box(
          modifier = Modifier
            .padding(end = KJSpacing.Xs)
            .minimumInteractiveComponentSize()
            .size(34.dp)
            .clip(CircleShape)
            .background(KJColors.LightBlue)
            .border(1.5.dp, KJColors.Border, CircleShape)
            .then(
              if (onAvatarClick != null) {
                Modifier.clickable(role = Role.Button, onClick = onAvatarClick)
              } else {
                Modifier
              },
            )
            .testTag("top_bar_avatar"),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Person,
            contentDescription = stringResource(R.string.cd_cashier_avatar),
            tint = KJColors.PrimaryBlue,
            modifier = Modifier.size(20.dp),
          )
        }
      }
    }
  }
}

/**
 * Simple titled top header matching Cart / Orders / Profile screens in the approved reference.
 */
@Composable
fun KJScreenHeader(
  title: String,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  trailingContent: @Composable (() -> Unit)? = null,
) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Md),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleLarge.copy(color = KJColors.DeepNavy),
        maxLines = 1,
      )
      if (!subtitle.isNullOrBlank()) {
        Spacer(modifier = Modifier.size(2.dp))
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          maxLines = 1,
        )
      }
    }
    if (trailingContent != null) {
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
      trailingContent()
    }
  }
}
