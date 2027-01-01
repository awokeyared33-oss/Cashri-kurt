package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.cart.CartSnapshot
import com.example.domain.catalog.MoneyFormatter
import com.example.domain.finance.FinancialCalculationResult
import com.example.ui.components.KJEmptyState
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJSummaryCard
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJSpacing

/**
 * Honest Batch 5 Checkout entry boundary screen.
 * Preserves strict batch boundaries: zero payment processing or fake payment success in Batch 4.
 */
@Composable
fun CheckoutEntryScreen(
  snapshot: CartSnapshot,
  onBackToCart: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onBackToCart)

  val grandTotalText = when (val fin = snapshot.financialResult) {
    is FinancialCalculationResult.Success ->
      "${MoneyFormatter.formatMinorUnits(fin.breakdown.grandTotalMinor, currencyConfig = fin.breakdown.currencyConfig)} ${fin.breakdown.currencyConfig.code}"
    is FinancialCalculationResult.Failure -> "—"
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_checkout_entry"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth),
    ) {
      Surface(
        color = KJColors.White,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KJSpacing.Sm, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onBackToCart,
            modifier = Modifier.testTag("checkout_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.cd_back),
              tint = KJColors.DeepNavy,
            )
          }
          Text(
            text = stringResource(R.string.checkout_entry_title),
            style = MaterialTheme.typography.titleLarge.copy(
              color = KJColors.DeepNavy,
              fontWeight = FontWeight.Bold,
            ),
          )
        }
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        KJSummaryCard(
          title = stringResource(R.string.cart_summary_grand_total),
          value = grandTotalText,
          subtitle = stringResource(R.string.cart_header_item_many, snapshot.totalItemCount),
          icon = Icons.Rounded.Payments,
        )

        KJEmptyState(
          icon = Icons.Rounded.Payments,
          badgeLabel = stringResource(R.string.checkout_entry_badge),
          title = stringResource(R.string.checkout_entry_notice_title),
          message = stringResource(R.string.checkout_entry_notice_message),
        )

        Spacer(modifier = Modifier.height(KJSpacing.Sm))

        KJSecondaryButton(
          text = stringResource(R.string.checkout_entry_back_to_cart),
          onClick = onBackToCart,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("checkout_back_to_cart_button"),
        )
      }
    }
  }
}
