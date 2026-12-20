package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.ui.navigation.KJDestination
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJIconSize
import com.example.ui.theme.KJTextStyles
import kotlin.math.roundToInt

/**
 * Approved Kurt & Jambo floating white bottom navigation tray with a smooth concave curved notch
 * and an elevated circular active badge centered above the selected destination.
 *
 * Uses lightweight Canvas path shadows so it stays crisp and fast on API 24+ / 2 GB RAM devices.
 */
@Composable
fun KJCustomBottomNavigation(
  destinations: List<KJDestination>,
  selectedDestination: KJDestination,
  onSelect: (KJDestination) -> Unit,
  modifier: Modifier = Modifier,
  cartBadgeCount: Int = 0,
) {
  val selectedIndex = destinations.indexOf(selectedDestination).coerceAtLeast(0)
  val animatedIndex by animateFloatAsState(
    targetValue = selectedIndex.toFloat(),
    animationSpec = spring(
      dampingRatio = Spring.DampingRatioLowBouncy,
      stiffness = Spring.StiffnessMediumLow,
    ),
    label = "kj_nav_active_index",
  )

  val trayHeight = 64.dp
  val badgeDiameter = 50.dp
  val badgeRise = 18.dp
  val totalHeight = trayHeight + badgeRise
  val density = LocalDensity.current

  Box(
    modifier = modifier
      .fillMaxWidth()
      .navigationBarsPadding()
      .padding(horizontal = 12.dp, vertical = 8.dp),
    contentAlignment = Alignment.BottomCenter,
  ) {
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxWidth()
        .height(totalHeight),
    ) {
      val widthPx = with(density) { maxWidth.toPx() }
      val trayHeightPx = with(density) { trayHeight.toPx() }
      val badgeRisePx = with(density) { badgeRise.toPx() }
      val cornerRadiusPx = with(density) { 22.dp.toPx() }
      val notchHalfWidthPx = with(density) { 35.dp.toPx() }
      val notchDepthPx = with(density) { 22.dp.toPx() }
      val badgeSizePx = with(density) { badgeDiameter.toPx() }

      val slotWidthPx = widthPx / destinations.size.coerceAtLeast(1)
      val activeCenterXPx = slotWidthPx * (animatedIndex + 0.5f)

      // Smooth rounded tray with concave cradle notch directly beneath the raised circle
      Canvas(modifier = Modifier.fillMaxSize()) {
        val trayPath = buildNotchedTrayPath(
          width = widthPx,
          topY = badgeRisePx,
          bottomY = badgeRisePx + trayHeightPx,
          cornerRadius = cornerRadiusPx,
          notchCenterX = activeCenterXPx,
          notchHalfWidth = notchHalfWidthPx,
          notchDepth = notchDepthPx,
        )

        // Lightweight two-layer soft shadow (no heavy blur)
        drawPath(
          path = Path().apply {
            addPath(trayPath, offset = Offset(0f, with(density) { 5.dp.toPx() }))
          },
          color = Color(0x0D101D46),
        )
        drawPath(
          path = Path().apply {
            addPath(trayPath, offset = Offset(0f, with(density) { 2.dp.toPx() }))
          },
          color = Color(0x14101D46),
        )

        // Crisp white tray surface + subtle border
        drawPath(path = trayPath, color = KJColors.White)
        drawPath(
          path = trayPath,
          color = KJColors.Border,
          style = Stroke(width = with(density) { 1.dp.toPx() }),
        )
      }

      // Five evenly distributed interactive destination slots
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .height(trayHeight)
          .align(Alignment.BottomCenter),
      ) {
        destinations.forEach { destination ->
          val isSelected = destination == selectedDestination
          val label = stringResource(destination.labelRes)
          val badgeCount = if (destination == KJDestination.CART) cartBadgeCount else 0
          KJBottomNavSlot(
            label = label,
            icon = destination.icon,
            isSelected = isSelected,
            badgeCount = badgeCount,
            testTag = "nav_item_${destination.route}",
            onClick = { onSelect(destination) },
            modifier = Modifier
              .weight(1f)
              .fillMaxSize(),
          )
        }
      }

      // Elevated circular active item riding smoothly inside the curved notch
      val badgeOffsetX = (activeCenterXPx - badgeSizePx / 2f).roundToInt()
      val badgeOffsetY = (badgeRisePx - badgeSizePx * 0.36f).roundToInt()
      val activeLabel = stringResource(selectedDestination.labelRes)
      val activeBadgeCount = if (selectedDestination == KJDestination.CART) cartBadgeCount else 0
      KJRaisedNavigationItem(
        icon = selectedDestination.icon,
        contentDescription = activeLabel,
        badgeDiameter = badgeDiameter,
        badgeCount = activeBadgeCount,
        testTag = "nav_active_badge_${selectedDestination.route}",
        modifier = Modifier.offset { IntOffset(badgeOffsetX, badgeOffsetY) },
        onClick = { onSelect(selectedDestination) },
      )
    }
  }
}

/**
 * Elevated circular active navigation indicator styled directly from the Kurt & Jambo reference.
 */
@Composable
fun KJRaisedNavigationItem(
  icon: ImageVector,
  contentDescription: String,
  badgeDiameter: androidx.compose.ui.unit.Dp,
  testTag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  badgeCount: Int = 0,
) {
  Box(
    modifier = modifier
      .size(badgeDiameter)
      .testTag(testTag),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .clip(CircleShape)
        .background(KJColors.PrimaryBlue)
        .border(width = 3.dp, color = KJColors.White, shape = CircleShape)
        .clickable(
          role = Role.Tab,
          onClick = onClick,
        )
        .semantics {
          this.selected = true
          this.contentDescription = contentDescription
        },
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = KJColors.White,
        modifier = Modifier.size(KJIconSize.ActiveNav),
      )
    }

    if (badgeCount > 0) {
      KJNavCountBadge(
        count = badgeCount,
        modifier = Modifier
          .align(Alignment.TopEnd)
          .offset(x = 2.dp, y = (-2).dp)
          .testTag("nav_cart_badge_active"),
      )
    }
  }
}

@Composable
private fun KJBottomNavSlot(
  label: String,
  icon: ImageVector,
  isSelected: Boolean,
  testTag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  badgeCount: Int = 0,
) {
  val interactionSource = remember { MutableInteractionSource() }
  Column(
    modifier = modifier
      .clip(CircleShape)
      .clickable(
        interactionSource = interactionSource,
        indication = ripple(bounded = false, color = KJColors.LightBlue),
        role = Role.Tab,
        onClick = onClick,
      )
      .testTag(testTag)
      .semantics {
        selected = isSelected
        contentDescription = if (badgeCount > 0) "$label, $badgeCount" else label
      },
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    if (isSelected) {
      // Reserve vertical space for the raised badge floating above
      Spacer(modifier = Modifier.height(41.dp))
      Text(
        text = label,
        style = KJTextStyles.NavLabelActive,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    } else {
      Spacer(modifier = Modifier.height(14.dp))
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = KJColors.SecondaryText,
          modifier = Modifier.size(KJIconSize.Standard),
        )
        if (badgeCount > 0) {
          KJNavCountBadge(
            count = badgeCount,
            modifier = Modifier
              .align(Alignment.TopEnd)
              .offset(x = 9.dp, y = (-6).dp)
              .testTag("nav_cart_badge"),
          )
        }
      }
      Spacer(modifier = Modifier.height(5.dp))
      Text(
        text = label,
        style = KJTextStyles.NavLabelInactive,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun KJNavCountBadge(
  count: Int,
  modifier: Modifier = Modifier,
) {
  val displayText = if (count > 99) "99+" else count.toString()
  Box(
    modifier = modifier
      .clip(CircleShape)
      .background(KJColors.Danger)
      .border(1.5.dp, KJColors.White, CircleShape)
      .padding(horizontal = 4.dp, vertical = 1.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = displayText,
      style = KJTextStyles.NavLabelActive.copy(
        color = KJColors.White,
        fontSize = androidx.compose.ui.unit.TextUnit(9.5f, androidx.compose.ui.unit.TextUnitType.Sp),
        lineHeight = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp),
      ),
      maxLines = 1,
    )
  }
}

/**
 * Constructs a smooth rounded pill rectangle with a cubic-Bezier concave cradle centered at
 * [notchCenterX], gracefully clamping shoulders near the outer left/right tray corners.
 */
private fun buildNotchedTrayPath(
  width: Float,
  topY: Float,
  bottomY: Float,
  cornerRadius: Float,
  notchCenterX: Float,
  notchHalfWidth: Float,
  notchDepth: Float,
): Path {
  val r = cornerRadius.coerceAtMost((bottomY - topY) / 2f)
  val safeLeftLimit = r * 0.65f
  val safeRightLimit = width - r * 0.65f

  val notchStartX = (notchCenterX - notchHalfWidth).coerceIn(safeLeftLimit, safeRightLimit)
  val notchEndX = (notchCenterX + notchHalfWidth).coerceIn(safeLeftLimit, safeRightLimit)

  val leftSpan = (notchCenterX - notchStartX).coerceAtLeast(1f)
  val rightSpan = (notchEndX - notchCenterX).coerceAtLeast(1f)

  return Path().apply {
    // Start after top-left corner
    moveTo(r, topY)

    // Flat top edge leading to notch start
    if (notchStartX > r) {
      lineTo(notchStartX, topY)
    }

    // Smooth concave dip down into the center under the raised circular badge
    cubicTo(
      x1 = notchStartX + leftSpan * 0.42f,
      y1 = topY,
      x2 = notchCenterX - leftSpan * 0.46f,
      y2 = topY + notchDepth,
      x3 = notchCenterX,
      y3 = topY + notchDepth,
    )

    // Smooth concave rise out of the center up to the right tray top edge
    cubicTo(
      x1 = notchCenterX + rightSpan * 0.46f,
      y1 = topY + notchDepth,
      x2 = notchEndX - rightSpan * 0.42f,
      y2 = topY,
      x3 = notchEndX,
      y3 = topY,
    )

    // Flat top edge to top-right corner
    if (notchEndX < width - r) {
      lineTo(width - r, topY)
    }

    // Top-right corner
    quadraticTo(width, topY, width, topY + r)
    // Right edge
    lineTo(width, bottomY - r)
    // Bottom-right corner
    quadraticTo(width, bottomY, width - r, bottomY)
    // Bottom edge
    lineTo(r, bottomY)
    // Bottom-left corner
    quadraticTo(0f, bottomY, 0f, bottomY - r)
    // Left edge
    lineTo(0f, topY + r)
    // Top-left corner
    quadraticTo(0f, topY, r, topY)
    close()
  }
}
