package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.example.domain.auth.LoginConnectionState
import com.example.domain.auth.LoginValidationError
import com.example.domain.auth.SessionMessage
import com.example.ui.auth.LoginAuthError
import com.example.ui.auth.LoginUiState
import com.example.ui.components.KJBrandHeader
import com.example.ui.components.KJLoginWavePanel
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import com.example.ui.theme.ManropeFontFamily

/**
 * Approved Kurt & Jambo Cashier Login Screen.
 * Reproduces the white top logo area, large asymmetrical blue organic curved-zigzag panel,
 * rounded white inputs, secondary-blue login CTA, honest connection indicator, and white footer.
 */
@Composable
fun LoginScreen(
  uiState: LoginUiState,
  onCashierIdChange: (String) -> Unit,
  onPinChange: (String) -> Unit,
  onTogglePinVisibility: () -> Unit,
  onSubmitLogin: () -> Unit,
  onDebugPreviewAccess: () -> Unit,
  modifier: Modifier = Modifier,
  sessionNotice: SessionMessage? = null,
  showDebugQuickAccess: Boolean = BuildConfig.DEBUG,
) {
  val focusManager = LocalFocusManager.current

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.White)
      .windowInsetsPadding(WindowInsets.systemBars)
      .imePadding()
      .testTag("screen_login"),
    contentAlignment = Alignment.TopCenter,
  ) {
    // Proportional targets adapted safely to short/compact viewports without clipping:
    // upper white ~19%, blue wave panel ~64%, white footer ~14%
    val upperMinHeight = (maxHeight * 0.19f).coerceIn(104.dp, 168.dp)
    val waveMinHeight = (maxHeight * 0.64f).coerceIn(396.dp, 620.dp)
    val footerMinHeight = (maxHeight * 0.14f).coerceIn(68.dp, 128.dp)
    val isCompactHeight = maxHeight < 640.dp

    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth)
        .verticalScroll(rememberScrollState()),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      // Upper white brand header (~18–23%)
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = upperMinHeight)
          .padding(
            top = if (isCompactHeight) KJSpacing.Sm else KJSpacing.Md,
            bottom = if (isCompactHeight) KJSpacing.Xs else KJSpacing.Sm,
          )
          .testTag("login_upper_header"),
        contentAlignment = Alignment.Center,
      ) {
        KJBrandHeader(
          showCashierBadge = false,
          showTagline = false,
          logoSize = 56.dp,
        )
      }

      // Main deep-blue organic curved-zigzag section (~55–65%)
      KJLoginWavePanel(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = waveMinHeight)
          .testTag("login_wave_panel"),
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(
              start = KJSpacing.Xxl,
              end = KJSpacing.Xxl,
              top = if (isCompactHeight) 34.dp else 56.dp,
              bottom = if (isCompactHeight) 32.dp else 56.dp,
            ),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = stringResource(R.string.brand_name),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 22.sp,
            color = KJColors.White,
            textAlign = TextAlign.Center,
          )
          Text(
            text = stringResource(R.string.brand_role_cashier),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            letterSpacing = 1.6.sp,
            color = KJColors.White,
            textAlign = TextAlign.Center,
          )

          Spacer(modifier = Modifier.height(KJSpacing.Md))

          Text(
            text = stringResource(R.string.login_welcome_back),
            fontFamily = ManropeFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            color = KJColors.White,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = stringResource(R.string.login_subtitle),
            style = MaterialTheme.typography.bodySmall.copy(
              color = Color(0xFFDCE6FB),
              fontSize = 13.sp,
            ),
            textAlign = TextAlign.Center,
          )

          // Session expired / invalid notice or authentication failure banner
          val bannerText = when {
            uiState.authError != null -> authErrorMessage(uiState.authError)
            sessionNotice == SessionMessage.SESSION_EXPIRED -> stringResource(R.string.login_session_expired)
            sessionNotice == SessionMessage.SESSION_INVALID -> stringResource(R.string.login_session_invalid)
            else -> null
          }
          if (bannerText != null) {
            Spacer(modifier = Modifier.height(KJSpacing.Md))
            val isWarning = uiState.authError == LoginAuthError.AUTH_UNAVAILABLE ||
              uiState.authError == LoginAuthError.CONNECTION_UNAVAILABLE ||
              sessionNotice == SessionMessage.SESSION_EXPIRED
            Surface(
              color = if (isWarning) Color(0x33E9A23B) else Color(0x33E05252),
              shape = RoundedCornerShape(KJCornerRadius.Small),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("login_feedback_banner"),
            ) {
              Text(
                text = bannerText,
                style = MaterialTheme.typography.bodySmall.copy(
                  color = KJColors.White,
                  fontWeight = FontWeight.Medium,
                ),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = KJSpacing.Md, vertical = KJSpacing.Sm),
              )
            }
          }

          Spacer(modifier = Modifier.height(KJSpacing.Xl))

          // Cashier ID field
          KJLoginInputField(
            value = uiState.cashierId,
            onValueChange = onCashierIdChange,
            placeholder = stringResource(R.string.login_cashier_id_hint),
            leadingIcon = Icons.Rounded.Person,
            leadingIconContentDesc = stringResource(R.string.login_cashier_id_cd),
            enabled = !uiState.isSubmitting,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Ascii,
              imeAction = ImeAction.Next,
            ),
            modifier = Modifier.testTag("login_cashier_id_input"),
          )
          if (uiState.cashierIdError != null) {
            Text(
              text = validationErrorMessage(uiState.cashierIdError),
              style = MaterialTheme.typography.labelSmall.copy(
                color = Color(0xFFFFCACA),
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, top = 4.dp)
                .testTag("login_cashier_id_error"),
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Md))

          // Masked PIN field with visibility toggle
          KJLoginInputField(
            value = uiState.pin,
            onValueChange = onPinChange,
            placeholder = stringResource(R.string.login_pin_hint),
            leadingIcon = Icons.Rounded.Lock,
            leadingIconContentDesc = stringResource(R.string.login_pin_cd),
            enabled = !uiState.isSubmitting,
            visualTransformation = if (uiState.isPinVisible) {
              VisualTransformation.None
            } else {
              PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.NumberPassword,
              imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
              onDone = {
                focusManager.clearFocus()
                onSubmitLogin()
              },
            ),
            trailingContent = {
              IconButton(
                onClick = onTogglePinVisibility,
                enabled = !uiState.isSubmitting,
                modifier = Modifier.testTag("login_pin_visibility_toggle"),
              ) {
                Icon(
                  imageVector = if (uiState.isPinVisible) {
                    Icons.Rounded.VisibilityOff
                  } else {
                    Icons.Rounded.Visibility
                  },
                  contentDescription = stringResource(
                    if (uiState.isPinVisible) R.string.login_hide_pin_cd else R.string.login_show_pin_cd,
                  ),
                  tint = KJColors.SecondaryText,
                  modifier = Modifier.size(20.dp),
                )
              }
            },
            modifier = Modifier.testTag("login_pin_input"),
          )
          if (uiState.pinError != null) {
            Text(
              text = validationErrorMessage(uiState.pinError),
              style = MaterialTheme.typography.labelSmall.copy(
                color = Color(0xFFFFCACA),
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, top = 4.dp)
                .testTag("login_pin_error"),
            )
          }

          Spacer(modifier = Modifier.height(KJSpacing.Xl))

          // Primary Login button
          Button(
            onClick = {
              focusManager.clearFocus()
              onSubmitLogin()
            },
            enabled = !uiState.isSubmitting,
            shape = RoundedCornerShape(KJCornerRadius.Button),
            colors = ButtonDefaults.buttonColors(
              containerColor = KJColors.SecondaryBlue,
              contentColor = KJColors.White,
              disabledContainerColor = KJColors.SecondaryBlue.copy(alpha = 0.55f),
              disabledContentColor = KJColors.White.copy(alpha = 0.85f),
            ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            contentPadding = PaddingValues(horizontal = KJSpacing.Lg, vertical = 12.dp),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 50.dp)
              .testTag("login_submit_button"),
          ) {
            if (uiState.isSubmitting) {
              CircularProgressIndicator(
                color = KJColors.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier
                  .size(20.dp)
                  .testTag("login_loading_indicator"),
              )
              Spacer(modifier = Modifier.width(KJSpacing.Sm))
              Text(
                text = stringResource(R.string.login_signing_in),
                style = MaterialTheme.typography.labelLarge.copy(color = KJColors.White),
              )
            } else {
              Spacer(modifier = Modifier.width(20.dp))
              Text(
                text = stringResource(R.string.login_action),
                style = MaterialTheme.typography.labelLarge.copy(
                  color = KJColors.White,
                  fontSize = 16.sp,
                ),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
              )
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = KJColors.White,
                modifier = Modifier.size(20.dp),
              )
            }
          }

          Spacer(modifier = Modifier.height(KJSpacing.Lg))

          // Honest connection / authentication availability indicator
          val (dotColor, statusText) = when (uiState.connectionState) {
            LoginConnectionState.CONNECTED ->
              KJColors.Success to stringResource(R.string.login_status_connected)
            LoginConnectionState.CONNECTION_UNAVAILABLE ->
              KJColors.Danger to stringResource(R.string.login_status_connection_unavailable)
            LoginConnectionState.AUTH_NOT_CONFIGURED ->
              KJColors.Warning to stringResource(R.string.login_status_auth_unavailable)
          }
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.testTag("login_connection_status"),
          ) {
            Box(
              modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(KJCornerRadius.Pill))
                .background(dotColor),
            )
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            Text(
              text = statusText,
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
              ),
              maxLines = 1,
            )
          }
        }
      }

      // Bottom white footer (~12–20%) with version, security notice, and discreet debug-only access
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = footerMinHeight)
          .padding(horizontal = KJSpacing.Lg, vertical = KJSpacing.Sm)
          .testTag("login_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Text(
          text = stringResource(R.string.login_footer_version, BuildConfig.VERSION_NAME),
          style = KJTextStyles.Metadata.copy(
            fontSize = 11.sp,
            color = KJColors.SecondaryText,
          ),
          textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = stringResource(R.string.login_footer_security),
          style = KJTextStyles.Metadata.copy(
            fontSize = 10.sp,
            color = KJColors.SecondaryText,
          ),
          textAlign = TextAlign.Center,
        )
        if (showDebugQuickAccess) {
          Spacer(modifier = Modifier.height(KJSpacing.Xs))
          TextButton(
            onClick = onDebugPreviewAccess,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier
              .heightIn(min = KJSpacing.MinTouchTarget)
              .testTag("login_debug_preview_button"),
          ) {
            Text(
              text = stringResource(R.string.login_debug_preview_access),
              style = MaterialTheme.typography.labelSmall.copy(
                color = KJColors.SecondaryBlue,
                fontWeight = FontWeight.SemiBold,
              ),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun KJLoginInputField(
  value: String,
  onValueChange: (String) -> Unit,
  placeholder: String,
  leadingIcon: ImageVector,
  leadingIconContentDesc: String,
  enabled: Boolean,
  modifier: Modifier = Modifier,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
  trailingContent: @Composable (() -> Unit)? = null,
) {
  Surface(
    shape = RoundedCornerShape(KJCornerRadius.Input),
    color = KJColors.White,
    shadowElevation = 2.dp,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 50.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = KJSpacing.Md, end = if (trailingContent != null) 2.dp else KJSpacing.Md),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = leadingIcon,
        contentDescription = leadingIconContentDesc,
        tint = KJColors.PrimaryBlue,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(KJSpacing.Sm + 2.dp))
      Box(
        modifier = Modifier
          .weight(1f)
          .heightIn(min = 48.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        BasicTextField(
          value = value,
          onValueChange = onValueChange,
          enabled = enabled,
          singleLine = true,
          visualTransformation = visualTransformation,
          keyboardOptions = keyboardOptions,
          keyboardActions = keyboardActions,
          textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = KJColors.MainText,
            fontSize = 15.sp,
          ),
          cursorBrush = SolidColor(KJColors.PrimaryBlue),
          modifier = modifier.fillMaxWidth(),
          decorationBox = { innerTextField ->
            if (value.isEmpty()) {
              Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium.copy(
                  color = KJColors.SecondaryText,
                  fontSize = 14.sp,
                ),
                maxLines = 1,
              )
            }
            innerTextField()
          },
        )
      }
      if (trailingContent != null) {
        trailingContent()
      }
    }
  }
}

@Composable
private fun validationErrorMessage(error: LoginValidationError): String =
  when (error) {
    LoginValidationError.EMPTY_CASHIER_ID -> stringResource(R.string.login_error_empty_cashier_id)
    LoginValidationError.INVALID_CASHIER_ID -> stringResource(R.string.login_error_invalid_cashier_id)
    LoginValidationError.EMPTY_PIN -> stringResource(R.string.login_error_empty_pin)
    LoginValidationError.PIN_NOT_NUMERIC -> stringResource(R.string.login_error_pin_numeric)
    LoginValidationError.PIN_TOO_SHORT -> stringResource(R.string.login_error_pin_short)
    LoginValidationError.PIN_TOO_LONG -> stringResource(R.string.login_error_pin_long)
  }

@Composable
private fun authErrorMessage(error: LoginAuthError): String =
  when (error) {
    LoginAuthError.INVALID_CREDENTIALS -> stringResource(R.string.login_error_invalid_credentials)
    LoginAuthError.ACCOUNT_UNAVAILABLE -> stringResource(R.string.login_error_account_unavailable)
    LoginAuthError.CONNECTION_UNAVAILABLE -> stringResource(R.string.login_error_connection_unavailable)
    LoginAuthError.AUTH_UNAVAILABLE -> stringResource(R.string.login_error_auth_unavailable)
  }
