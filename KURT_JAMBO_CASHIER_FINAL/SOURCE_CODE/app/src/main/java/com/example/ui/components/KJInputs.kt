package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJIconSize
import com.example.ui.theme.KJSpacing

/**
 * Compact rounded white search field matching the approved Sales & History screens.
 */
@Composable
fun KJSearchField(
  query: String,
  onQueryChange: (String) -> Unit,
  placeholder: String,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  isFilterActive: Boolean = false,
  onFilterClick: (() -> Unit)? = null,
) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = KJSpacing.MinTouchTarget),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
  ) {
    Row(
      modifier = Modifier
        .weight(1f)
        .heightIn(min = KJSpacing.MinTouchTarget)
        .clip(RoundedCornerShape(KJCornerRadius.Input))
        .background(KJColors.White)
        .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Input))
        .padding(start = KJSpacing.Md, end = if (query.isNotEmpty()) 0.dp else KJSpacing.Md),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Rounded.Search,
        contentDescription = stringResource(R.string.cd_search_icon),
        tint = KJColors.PrimaryBlue,
        modifier = Modifier.size(KJIconSize.Small),
      )
      Spacer(modifier = Modifier.width(KJSpacing.Sm))
      BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        enabled = enabled,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = KJColors.MainText),
        cursorBrush = SolidColor(KJColors.PrimaryBlue),
        modifier = Modifier
          .weight(1f)
          .testTag("search_input"),
        decorationBox = { innerTextField ->
          if (query.isEmpty()) {
            Text(
              text = placeholder,
              style = MaterialTheme.typography.bodyMedium.copy(color = KJColors.SecondaryText),
              maxLines = 1,
            )
          }
          innerTextField()
        },
      )
      if (query.isNotEmpty()) {
        IconButton(
          onClick = { onQueryChange("") },
          enabled = enabled,
          modifier = Modifier.testTag("search_clear_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.cd_clear_search),
            tint = KJColors.SecondaryText,
            modifier = Modifier.size(18.dp),
          )
        }
      }
    }

    if (onFilterClick != null) {
      val filterBg = if (isFilterActive) KJColors.PrimaryBlue else KJColors.White
      val filterTint = if (isFilterActive) KJColors.White else KJColors.PrimaryBlue
      val filterBorder = if (isFilterActive) KJColors.PrimaryBlue else KJColors.Border
      IconButton(
        onClick = onFilterClick,
        enabled = enabled,
        modifier = Modifier
          .clip(RoundedCornerShape(KJCornerRadius.Input))
          .background(filterBg)
          .border(1.dp, filterBorder, RoundedCornerShape(KJCornerRadius.Input))
          .testTag("search_filter_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Tune,
          contentDescription = stringResource(R.string.cd_filter_button),
          tint = filterTint,
          modifier = Modifier.size(KJIconSize.Small),
        )
      }
    }
  }
}
