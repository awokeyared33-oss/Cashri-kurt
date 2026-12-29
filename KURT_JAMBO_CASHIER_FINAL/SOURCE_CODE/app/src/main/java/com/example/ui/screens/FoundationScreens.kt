package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.auth.CashierSession
import com.example.domain.cart.CartItemDraft
import com.example.ui.components.KJBrandHeader
import com.example.ui.components.KJCategoryChip
import com.example.ui.components.KJCompactTopBar
import com.example.ui.components.KJConfirmationDialog
import com.example.ui.components.KJDangerOutlineButton
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPriceText
import com.example.ui.components.KJScreenHeader
import com.example.ui.components.KJSearchField
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.components.KJSummaryCard
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles

@Composable
private fun KJFoundationScreenContainer(
  testTag: String,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag(testTag),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth)
        .verticalScroll(rememberScrollState())
        .padding(bottom = KJSpacing.BottomNavClearance),
    ) {
      content()
    }
  }
}

/**
 * Batch 1 Sales foundation shell.
 * Showcases approved brand chrome, summary card, search input, category chips, and honest empty state.
 */
@Composable
fun SalesFoundationScreen(modifier: Modifier = Modifier) {
  var previewQuery by remember { mutableStateOf("") }
  var selectedChipIndex by remember { mutableIntStateOf(0) }
  val chips = listOf(
    stringResource(R.string.sales_chip_all),
    stringResource(R.string.sales_chip_food),
    stringResource(R.string.sales_chip_drinks),
    stringResource(R.string.sales_chip_desserts),
  )

  KJFoundationScreenContainer(
    testTag = "screen_sales",
    modifier = modifier,
  ) {
    KJCompactTopBar(
      isConnected = false,
      statusLabel = stringResource(R.string.status_not_connected),
      onMenuClick = {},
    )

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg),
    ) {
      Spacer(modifier = Modifier.height(KJSpacing.Md))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column {
          Text(
            text = stringResource(R.string.sales_title),
            style = MaterialTheme.typography.titleLarge.copy(color = KJColors.DeepNavy),
          )
          Text(
            text = stringResource(R.string.brand_tagline),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryBlue),
          )
        }
        KJStatusIndicator(
          label = stringResource(R.string.status_foundation_ready),
          tone = KJStatusTone.INFO,
          showDot = true,
        )
      }

      Spacer(modifier = Modifier.height(KJSpacing.Md))
      KJSummaryCard(
        title = stringResource(R.string.sales_summary_label),
        value = stringResource(R.string.brand_name),
        subtitle = stringResource(R.string.sales_summary_subtitle),
        icon = Icons.Rounded.ShoppingBag,
      )

      Spacer(modifier = Modifier.height(KJSpacing.Md))
      KJSearchField(
        query = previewQuery,
        onQueryChange = { previewQuery = it },
        placeholder = stringResource(R.string.action_search_hint),
        onFilterClick = {},
      )

      Spacer(modifier = Modifier.height(KJSpacing.Sm))
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
      ) {
        chips.forEachIndexed { index, label ->
          KJCategoryChip(
            label = label,
            isSelected = selectedChipIndex == index,
            onClick = { selectedChipIndex = index },
            modifier = Modifier.testTag("sales_chip_$index"),
          )
        }
      }

      Spacer(modifier = Modifier.height(KJSpacing.Md))
      KJEmptyState(
        icon = Icons.Rounded.Storefront,
        badgeLabel = stringResource(R.string.status_pending_batch),
        title = stringResource(R.string.sales_empty_title),
        message = stringResource(R.string.sales_empty_message),
      )
    }
  }
}

/**
 * Batch 1 Cart foundation shell.
 */
@Composable
fun CartFoundationScreen(
  onBrowseSales: () -> Unit,
  modifier: Modifier = Modifier,
  cartItems: List<CartItemDraft> = emptyList(),
  onClearCart: () -> Unit = {},
) {
  val totalCount = cartItems.sumOf { it.quantity }
  KJFoundationScreenContainer(
    testTag = "screen_cart",
    modifier = modifier,
  ) {
    KJScreenHeader(
      title = stringResource(R.string.cart_title),
      subtitle = if (totalCount == 0) {
        stringResource(R.string.brand_name)
      } else if (totalCount == 1) {
        stringResource(R.string.cart_items_count_one)
      } else {
        stringResource(R.string.cart_items_count_many, totalCount)
      },
      trailingContent = {
        KJStatusIndicator(
          label = if (totalCount > 0) {
            totalCount.toString()
          } else {
            stringResource(R.string.status_foundation_ready)
          },
          tone = KJStatusTone.INFO,
        )
      },
    )

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg),
      verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
    ) {
      if (cartItems.isEmpty()) {
        KJEmptyState(
          icon = Icons.Rounded.ShoppingCart,
          badgeLabel = stringResource(R.string.status_pending_batch),
          title = stringResource(R.string.cart_empty_title),
          message = stringResource(R.string.cart_empty_message),
          actionLabel = stringResource(R.string.cart_button_browse),
          onActionClick = onBrowseSales,
        )
      } else {
        cartItems.forEach { item ->
          KJInfoCard(modifier = Modifier.testTag("cart_draft_item_${item.productId}")) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = item.name,
                  style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
                )
                Text(
                  text = item.categoryName,
                  style = MaterialTheme.typography.bodySmall,
                )
                Spacer(modifier = Modifier.height(KJSpacing.Xs))
                KJPriceText(
                  formattedAmount = item.formattedUnitPrice,
                  currency = item.currencyCode,
                  color = KJColors.PrimaryBlue,
                )
              }
              Spacer(modifier = Modifier.width(KJSpacing.Sm))
              KJStatusIndicator(
                label = "× ${item.quantity}",
                tone = KJStatusTone.INFO,
              )
            }
          }
        }

        KJInfoCard(backgroundColor = KJColors.LightBlue, borderColor = KJColors.Border) {
          Text(
            text = stringResource(R.string.cart_bridge_note),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.DeepNavy),
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(KJSpacing.Md),
        ) {
          KJDangerOutlineButton(
            text = stringResource(R.string.cart_clear_preview_items),
            onClick = onClearCart,
            modifier = Modifier
              .weight(1f)
              .testTag("cart_clear_button"),
          )
          KJSecondaryButton(
            text = stringResource(R.string.cart_button_browse),
            onClick = onBrowseSales,
            modifier = Modifier
              .weight(1f)
              .testTag("cart_continue_button"),
          )
        }
      }
    }
  }
}

/**
 * Batch 1 Orders / Sales History foundation shell.
 */
@Composable
fun OrdersFoundationScreen(modifier: Modifier = Modifier) {
  KJFoundationScreenContainer(
    testTag = "screen_orders",
    modifier = modifier,
  ) {
    KJScreenHeader(
      title = stringResource(R.string.orders_title),
      subtitle = stringResource(R.string.brand_name),
      trailingContent = {
        KJStatusIndicator(
          label = stringResource(R.string.status_foundation_ready),
          tone = KJStatusTone.INFO,
        )
      },
    )

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg),
    ) {
      KJEmptyState(
        icon = Icons.AutoMirrored.Rounded.ReceiptLong,
        badgeLabel = stringResource(R.string.status_pending_batch),
        title = stringResource(R.string.orders_empty_title),
        message = stringResource(R.string.orders_empty_message),
      )
    }
  }
}

/**
 * Batch 1 Owner Sync foundation shell. Shows honest disconnected status (never fakes sync).
 */
@Composable
fun SyncFoundationScreen(
  modifier: Modifier = Modifier,
  activeSession: CashierSession? = null,
) {
  KJFoundationScreenContainer(
    testTag = "screen_sync",
    modifier = modifier,
  ) {
    KJScreenHeader(
      title = stringResource(R.string.sync_title),
      subtitle = stringResource(R.string.brand_name),
      trailingContent = {
        KJStatusIndicator(
          label = stringResource(R.string.status_not_connected),
          tone = KJStatusTone.WARNING,
          showDot = true,
        )
      },
    )

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg),
      verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
    ) {
      KJInfoCard {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Box(
            modifier = Modifier
              .size(44.dp)
              .clip(CircleShape)
              .background(KJColors.WarningContainer),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.CloudOff,
              contentDescription = null,
              tint = KJColors.Warning,
              modifier = Modifier.size(22.dp),
            )
          }
          Spacer(modifier = Modifier.width(KJSpacing.Md))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.sync_status_card_title),
              style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
            )
            Text(
              text = stringResource(R.string.sync_status_disconnected),
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Warning),
            )
          }
        }
        Spacer(modifier = Modifier.height(KJSpacing.Md))
        Text(
          text = if (activeSession?.isDevelopmentSession == true) {
            stringResource(R.string.session_sync_blocked_note)
          } else {
            stringResource(R.string.sync_status_detail)
          },
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
      }

      KJEmptyState(
        icon = Icons.Rounded.Sync,
        badgeLabel = stringResource(R.string.status_pending_batch),
        title = stringResource(R.string.sync_status_disconnected),
        message = stringResource(R.string.sync_status_detail),
      )
    }
  }
}

/**
 * Profile & Brand Identity foundation screen displaying real session info and logout confirmation.
 */
@Composable
fun ProfileFoundationScreen(
  modifier: Modifier = Modifier,
  activeSession: CashierSession? = null,
  onLogoutConfirmed: (() -> Unit)? = null,
) {
  var showLogoutDialog by remember { mutableStateOf(false) }

  if (showLogoutDialog && onLogoutConfirmed != null) {
    KJConfirmationDialog(
      title = stringResource(R.string.logout_dialog_title),
      message = stringResource(R.string.logout_dialog_message),
      confirmLabel = stringResource(R.string.logout_confirm_action),
      dismissLabel = stringResource(R.string.action_cancel),
      destructive = true,
      onConfirm = {
        showLogoutDialog = false
        onLogoutConfirmed()
      },
      onDismiss = { showLogoutDialog = false },
    )
  }

  KJFoundationScreenContainer(
    testTag = "screen_profile",
    modifier = modifier,
  ) {
    KJScreenHeader(
      title = stringResource(R.string.profile_title),
      subtitle = stringResource(R.string.profile_role_label),
      trailingContent = {
        val badgeLabel = when {
          activeSession?.isDevelopmentSession == true -> stringResource(R.string.session_badge_debug)
          activeSession != null -> stringResource(R.string.session_badge_owner)
          else -> stringResource(R.string.profile_shift_inactive)
        }
        val badgeTone = when {
          activeSession?.isDevelopmentSession == true -> KJStatusTone.WARNING
          activeSession != null -> KJStatusTone.SUCCESS
          else -> KJStatusTone.NEUTRAL
        }
        KJStatusIndicator(
          label = badgeLabel,
          tone = badgeTone,
          showDot = activeSession != null,
        )
      },
    )

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = KJSpacing.Lg),
      verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
    ) {
      if (activeSession != null) {
        KJInfoCard {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Box(
              modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(KJColors.LightBlue)
                .border(1.5.dp, KJColors.Border, CircleShape),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = stringResource(R.string.cd_cashier_avatar),
                tint = KJColors.PrimaryBlue,
                modifier = Modifier.size(26.dp),
              )
            }
            Spacer(modifier = Modifier.width(KJSpacing.Md))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = activeSession.displayName,
                style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
              )
              Text(
                text = activeSession.role,
                style = MaterialTheme.typography.bodySmall,
              )
              Spacer(modifier = Modifier.height(KJSpacing.Xs))
              KJStatusIndicator(
                label = stringResource(R.string.session_id_prefix, activeSession.cashierId),
                tone = KJStatusTone.INFO,
              )
            }
          }
          if (activeSession.isDevelopmentSession) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            Text(
              text = stringResource(R.string.session_sync_blocked_note),
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Warning),
            )
          }
        }
      }

      KJInfoCard {
        Box(
          modifier = Modifier.fillMaxWidth(),
          contentAlignment = Alignment.Center,
        ) {
          KJBrandHeader(
            showCashierBadge = true,
            showTagline = true,
            logoSize = 54.dp,
          )
        }
        Spacer(modifier = Modifier.height(KJSpacing.Md))
        Text(
          text = stringResource(R.string.profile_detail_message),
          style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
        )
      }

      // Honest printer placeholder card
      KJInfoCard {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
              modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(KJCornerRadius.Small))
                .background(KJColors.LightBlue),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.Print,
                contentDescription = null,
                tint = KJColors.PrimaryBlue,
                modifier = Modifier.size(20.dp),
              )
            }
            Spacer(modifier = Modifier.width(KJSpacing.Md))
            Column {
              Text(
                text = stringResource(R.string.profile_printer_title),
                style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
              )
              Text(
                text = stringResource(R.string.profile_printer_status),
                style = MaterialTheme.typography.bodySmall,
              )
            }
          }
          KJStatusIndicator(
            label = stringResource(R.string.status_pending_batch),
            tone = KJStatusTone.NEUTRAL,
          )
        }
      }

      // Locked brand palette verification card
      KJInfoCard {
        Text(
          text = stringResource(R.string.profile_design_system_title),
          style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
        )
        Text(
          text = stringResource(R.string.profile_design_system_subtitle),
          style = MaterialTheme.typography.bodySmall,
        )
        Spacer(modifier = Modifier.height(KJSpacing.Md))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          KJColorSwatch(label = "Primary", color = KJColors.PrimaryBlue)
          KJColorSwatch(label = "Navy", color = KJColors.DeepNavy)
          KJColorSwatch(label = "Blue", color = KJColors.SecondaryBlue)
          KJColorSwatch(label = "Success", color = KJColors.Success)
          KJColorSwatch(label = "Warn", color = KJColors.Warning)
          KJColorSwatch(label = "Danger", color = KJColors.Danger)
        }
      }

      if (onLogoutConfirmed != null) {
        KJDangerOutlineButton(
          text = stringResource(R.string.logout_action),
          onClick = { showLogoutDialog = true },
          modifier = Modifier.testTag("profile_logout_button"),
        )
      }

      Text(
        text = stringResource(R.string.brand_app_version),
        style = KJTextStyles.Metadata,
        modifier = Modifier
          .align(Alignment.CenterHorizontally)
          .padding(top = KJSpacing.Xs),
      )
    }
  }
}

@Composable
private fun KJColorSwatch(
  label: String,
  color: Color,
) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Box(
      modifier = Modifier
        .size(30.dp)
        .clip(CircleShape)
        .background(color)
        .border(1.dp, KJColors.Border, CircleShape),
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
      text = label,
      style = KJTextStyles.Metadata.copy(
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        color = KJColors.SecondaryText,
      ),
      maxLines = 1,
    )
  }
}
