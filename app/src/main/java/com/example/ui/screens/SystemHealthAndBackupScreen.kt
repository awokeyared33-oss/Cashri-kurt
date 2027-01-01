package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.backup.BackupExportResult
import com.example.data.backup.BackupHistoryEntry
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.BackupRotationManager
import com.example.data.backup.BackupVerifyResult
import com.example.data.backup.ExportedFinancialConfig
import com.example.data.backup.FullBackupArchiveV3
import com.example.data.backup.PortableBackupManager
import com.example.data.diagnostics.SystemHealthDiagnosticsProvider
import com.example.data.diagnostics.SystemHealthSnapshot
import com.example.data.local.DatabaseMaintenanceManager
import com.example.data.local.KurtJamboDatabase
import com.example.data.local.SecurityAuditLogger
import com.example.data.qr.KjQrOrderingDatabase
import com.example.data.security.FinancialConfigStorage
import java.io.File
import java.util.UUID
import com.example.ui.components.KJConfirmationDialog
import com.example.ui.components.KJInfoCard
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJScreenHeader
import com.example.ui.components.KJSecondaryButton
import com.example.ui.components.KJStatusIndicator
import com.example.ui.components.KJStatusTone
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.example.ui.theme.KJTextStyles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class BackupDialogMode {
  EXPORT,
  VERIFY,
  RESTORE,
}

/**
 * Offline-first System Health, Diagnostics & Encrypted Backup/Restore screen.
 * Uses Android Storage Access Framework (SAF) — zero broad storage permissions required.
 */
@Composable
fun SystemHealthAndBackupScreen(
  businessId: String?,
  ownerPaired: Boolean,
  lastSyncAttemptEpochMs: Long?,
  diagnosticsProvider: SystemHealthDiagnosticsProvider?,
  maintenanceManager: DatabaseMaintenanceManager?,
  backupManager: PortableBackupManager?,
  backupRotationManager: BackupRotationManager?,
  onBack: () -> Unit,
  onDatabaseRestored: () -> Unit,
  modifier: Modifier = Modifier,
  mainDbFile: File? = null,
  qrDbFile: File? = null,
  productImagesDir: File? = null,
  backupStagingDir: File? = null,
  financialConfigStorage: FinancialConfigStorage? = null,
  auditLogger: SecurityAuditLogger? = null,
  actorStaffId: String = "CASHIER",
  actorRole: String = "CASHIER",
  actorName: String = "Cashier",
) {
  val useV3Archive = mainDbFile != null && qrDbFile != null && productImagesDir != null && backupStagingDir != null
  BackHandler(onBack = onBack)

  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var snapshot by remember { mutableStateOf<SystemHealthSnapshot?>(null) }
  var backupHistory by remember { mutableStateOf<List<BackupHistoryEntry>>(emptyList()) }
  var isBusy by remember { mutableStateOf(false) }
  var progressPercent by remember { mutableIntStateOf(0) }
  var progressStage by remember { mutableStateOf("") }
  var statusMessage by remember { mutableStateOf<String?>(null) }
  var isStatusError by remember { mutableStateOf(false) }

  var pendingDialogMode by remember { mutableStateOf<BackupDialogMode?>(null) }
  var pendingUri by remember { mutableStateOf<Uri?>(null) }
  var pendingRestoreConfirm by remember { mutableStateOf(false) }
  var passphraseText by remember { mutableStateOf("") }
  var confirmPassphraseText by remember { mutableStateOf("") }
  var dialogError by remember { mutableStateOf<String?>(null) }

  fun postProgress(pct: Int, stage: String) {
    scope.launch(Dispatchers.Main.immediate) {
      progressPercent = pct
      progressStage = stage
    }
  }

  suspend fun refreshHealth() {
    snapshot = diagnosticsProvider?.collectSnapshot(
      businessId = businessId,
      ownerPaired = ownerPaired,
      lastSyncAttemptEpochMs = lastSyncAttemptEpochMs,
    )
    backupHistory = backupRotationManager?.listHistory().orEmpty()
  }

  LaunchedEffect(businessId, ownerPaired, lastSyncAttemptEpochMs) {
    refreshHealth()
  }

  val exportBackupLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
  ) { uri ->
    if (uri != null) {
      pendingUri = uri
      passphraseText = ""
      confirmPassphraseText = ""
      dialogError = null
      pendingDialogMode = BackupDialogMode.EXPORT
    }
  }

  val verifyBackupLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      pendingUri = uri
      passphraseText = ""
      dialogError = null
      pendingDialogMode = BackupDialogMode.VERIFY
    }
  }

  val restoreBackupLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      pendingUri = uri
      passphraseText = ""
      dialogError = null
      pendingDialogMode = BackupDialogMode.RESTORE
    }
  }

  val exportDiagnosticsLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json"),
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch {
      isBusy = true
      progressStage = "Exporting redacted diagnostics…"
      progressPercent = 50
      val ok = runCatching {
        val current = diagnosticsProvider?.collectSnapshot(
          businessId = businessId,
          ownerPaired = ownerPaired,
          lastSyncAttemptEpochMs = lastSyncAttemptEpochMs,
        ) ?: return@runCatching false
        val json = current.toRedactedJsonString()
        withContext(Dispatchers.IO) {
          context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
          } ?: error("Unable to open selected destination.")
        }
        true
      }.getOrDefault(false)
      isBusy = false
      statusMessage = if (ok) {
        "Redacted diagnostic report exported safely."
      } else {
        "Unable to export diagnostic report."
      }
      isStatusError = !ok
    }
  }

  fun clearDialog() {
    pendingDialogMode = null
    pendingUri = null
    pendingRestoreConfirm = false
    passphraseText = ""
    confirmPassphraseText = ""
    dialogError = null
  }

  if (pendingRestoreConfirm && pendingUri != null) {
    KJConfirmationDialog(
      title = "Restore Encrypted Backup?",
      message = "Restoring replaces the current local database after verifying the backup and saving a safety copy of your existing data. On a new device, Owner LAN pairing must be re-established afterwards.",
      confirmLabel = "Restore Now",
      dismissLabel = "Cancel",
      destructive = true,
      onConfirm = {
        val uri = pendingUri
        val passChars = passphraseText.toCharArray()
        clearDialog()
        if (uri != null && (useV3Archive || backupManager != null)) {
          scope.launch {
            isBusy = true
            progressPercent = 5
            progressStage = if (useV3Archive) "Opening v3 full backup archive…" else "Opening backup file…"
            val result = try {
              if (useV3Archive && mainDbFile != null && qrDbFile != null && productImagesDir != null && backupStagingDir != null) {
                val v3Stream = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
                val v3Res = if (v3Stream == null) {
                  BackupRestoreResult.Failed("Unable to open selected backup file.", true)
                } else {
                  v3Stream.use { input ->
                    FullBackupArchiveV3.restoreEncryptedV3(
                      inputStream = input,
                      passphrase = passChars,
                      stagingDir = backupStagingDir,
                      mainDbFile = mainDbFile,
                      qrDbFile = qrDbFile,
                      productImagesDir = productImagesDir,
                      expectedBusinessId = businessId,
                      closeMainDb = { KurtJamboDatabase.closeAndResetInstanceForRestore() },
                      reopenMainDb = { KurtJamboDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                      closeQrDb = { KjQrOrderingDatabase.closeAndResetInstanceForRestore() },
                      reopenQrDb = { KjQrOrderingDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                      onFinancialConfigRestored = { cfg -> financialConfigStorage?.save(cfg) },
                    )
                  }
                }
                if (v3Res is BackupRestoreResult.Failed && v3Res.userMessage.contains("Not a v3 multi-artifact archive", ignoreCase = true) && backupManager != null) {
                  val fallbackStream = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
                  if (fallbackStream == null) {
                    v3Res
                  } else {
                    fallbackStream.use { input ->
                      backupManager.restoreBackup(
                        inputStream = input,
                        passphrase = passChars,
                        closeLiveDatabase = { KurtJamboDatabase.closeAndResetInstanceForRestore() },
                        reopenAndVerifyDatabase = { KurtJamboDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                        liveWritableDatabaseProvider = { KurtJamboDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                        onProgress = { pct, stage -> postProgress(pct, stage) },
                      )
                    }
                  }
                } else {
                  v3Res
                }
              } else if (backupManager != null) {
                val stream = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
                if (stream == null) {
                  BackupRestoreResult.Failed("Unable to open selected backup file.", true)
                } else {
                  stream.use { input ->
                    backupManager.restoreBackup(
                      inputStream = input,
                      passphrase = passChars,
                      closeLiveDatabase = { KurtJamboDatabase.closeAndResetInstanceForRestore() },
                      reopenAndVerifyDatabase = { KurtJamboDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                      liveWritableDatabaseProvider = { KurtJamboDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                      onProgress = { pct, stage -> postProgress(pct, stage) },
                    )
                  }
                }
              } else {
                BackupRestoreResult.Failed("Backup manager is not configured.", true)
              }
            } finally {
              passChars.fill('\u0000')
            }
            isBusy = false
            when (result) {
              is BackupRestoreResult.Success -> {
                auditLogger?.record(
                  businessId = result.manifest.businessId ?: businessId.orEmpty(),
                  actorStaffId = actorStaffId,
                  actorRole = actorRole,
                  actorName = actorName,
                  deviceId = "LOCAL",
                  actionType = "BACKUP_RESTORE",
                  outcome = "SUCCESS",
                  sourceEntityType = "BACKUP_V${result.manifest.formatVersion}",
                  details = "Restored archive format v${result.manifest.formatVersion} (schema v${result.manifest.dbSchemaVersion})",
                )
                statusMessage = "Full backup restored and verified (v${result.manifest.formatVersion}). Re-pair with Owner if using a different device."
                isStatusError = false
                onDatabaseRestored()
                refreshHealth()
              }
              is BackupRestoreResult.Failed -> {
                auditLogger?.record(
                  businessId = businessId.orEmpty(),
                  actorStaffId = actorStaffId,
                  actorRole = actorRole,
                  actorName = actorName,
                  deviceId = "LOCAL",
                  actionType = "BACKUP_RESTORE",
                  outcome = "DENIED",
                  sourceEntityType = "BACKUP",
                  details = result.userMessage.take(200),
                )
                statusMessage = result.userMessage
                isStatusError = true
                when {
                  result.recoveryRequired || !result.originalDatabasePreserved -> Unit
                  result.liveDatabaseClosed -> onDatabaseRestored()
                  else -> refreshHealth()
                }
              }
            }
          }
        } else {
          passChars.fill('\u0000')
        }
      },
      onDismiss = { clearDialog() },
    )
  }

  pendingDialogMode?.let { mode ->
    if (!pendingRestoreConfirm) {
      val title = when (mode) {
        BackupDialogMode.EXPORT -> "Create Encrypted Backup"
        BackupDialogMode.VERIFY -> "Verify Encrypted Backup"
        BackupDialogMode.RESTORE -> "Unlock Backup to Restore"
      }
      val confirmText = when (mode) {
        BackupDialogMode.EXPORT -> "Encrypt & Save"
        BackupDialogMode.VERIFY -> "Verify"
        BackupDialogMode.RESTORE -> "Continue"
      }
      AlertDialog(
        onDismissRequest = { clearDialog() },
        containerColor = KJColors.White,
        title = {
          Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(color = KJColors.DeepNavy),
          )
        },
        text = {
          Column(verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm)) {
            if (mode == BackupDialogMode.EXPORT) {
              Text(
                text = "Store this passphrase safely. A lost passphrase cannot be recovered. Device Keystore keys, PINs, and Owner pairing tokens are never exported.",
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
              )
            } else {
              Text(
                text = "Enter the passphrase used when this encrypted backup was created.",
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
              )
            }
            OutlinedTextField(
              value = passphraseText,
              onValueChange = {
                passphraseText = it
                dialogError = null
              },
              label = { Text("Backup passphrase") },
              singleLine = true,
              visualTransformation = PasswordVisualTransformation(),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("backup_passphrase_input"),
            )
            if (mode == BackupDialogMode.EXPORT) {
              OutlinedTextField(
                value = confirmPassphraseText,
                onValueChange = {
                  confirmPassphraseText = it
                  dialogError = null
                },
                label = { Text("Confirm passphrase") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("backup_passphrase_confirm_input"),
              )
            }
            dialogError?.let { err ->
              Text(
                text = err,
                style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Danger),
              )
            }
          }
        },
        confirmButton = {
          TextButton(
            onClick = {
              val uri = pendingUri ?: return@TextButton
              when (mode) {
                BackupDialogMode.EXPORT -> {
                  if (passphraseText.length < PortableBackupManager.MIN_PASSPHRASE_LENGTH) {
                    dialogError = "Passphrase must be at least ${PortableBackupManager.MIN_PASSPHRASE_LENGTH} characters."
                    return@TextButton
                  }
                  if (passphraseText != confirmPassphraseText) {
                    dialogError = "Passphrases do not match."
                    return@TextButton
                  }
                  val passChars = passphraseText.toCharArray()
                  clearDialog()
                  if (useV3Archive || backupManager != null) {
                    scope.launch {
                      isBusy = true
                      progressPercent = 10
                      progressStage = if (useV3Archive) "Creating full v3 encrypted archive (POS + QR + images)…" else "Starting encrypted backup…"
                      val res = try {
                        val out = withContext(Dispatchers.IO) {
                          context.contentResolver.openOutputStream(uri)
                        }
                        if (out == null) {
                          BackupExportResult.Failed("Unable to open selected backup destination.")
                        } else if (useV3Archive && mainDbFile != null && qrDbFile != null && productImagesDir != null && backupStagingDir != null) {
                          val exportedFin = businessId?.takeIf { it.isNotBlank() }?.let { biz ->
                            financialConfigStorage?.load(biz)?.let { ExportedFinancialConfig.fromDomain(it) }
                          }
                          out.use { stream ->
                            FullBackupArchiveV3.exportEncryptedV3(
                              outputStream = stream,
                              passphrase = passChars,
                              businessId = businessId,
                              mainDbFile = mainDbFile,
                              qrDbFile = qrDbFile,
                              productImagesDir = productImagesDir,
                              stagingDir = backupStagingDir,
                              mainDbProvider = { KurtJamboDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                              qrDbProvider = { KjQrOrderingDatabase.getInstance(context.applicationContext).openHelper.writableDatabase },
                              exportedFinancialConfig = exportedFin,
                            )
                          }
                        } else if (backupManager != null) {
                          out.use { stream ->
                            backupManager.exportBackup(
                              outputStream = stream,
                              passphrase = passChars,
                              businessId = businessId,
                              locationLabel = "External SAF Backup",
                              isExternalSaf = true,
                              writableDatabaseProvider = {
                                KurtJamboDatabase.getInstance(context.applicationContext).openHelper.writableDatabase
                              },
                              onProgress = { pct, stage -> postProgress(pct, stage) },
                            )
                          }
                        } else {
                          BackupExportResult.Failed("Backup manager is not configured.")
                        }
                      } finally {
                        passChars.fill('\u0000')
                      }
                      isBusy = false
                      when (res) {
                        is BackupExportResult.Success -> {
                          if (res.manifest.formatVersion == 3) {
                            backupRotationManager?.recordBackup(
                              BackupHistoryEntry(
                                backupId = "v3_${UUID.randomUUID()}",
                                createdAtEpochMs = res.manifest.createdAtEpochMs,
                                fileSizeBytes = res.totalEncryptedBytes,
                                dbSchemaVersion = res.manifest.dbSchemaVersion,
                                businessId = res.manifest.businessId,
                                locationLabel = "Full V3 Archive (POS+QR+Images)",
                                isExternalSaf = true,
                                verified = true,
                              ),
                            )
                          }
                          auditLogger?.record(
                            businessId = businessId.orEmpty(),
                            actorStaffId = actorStaffId,
                            actorRole = actorRole,
                            actorName = actorName,
                            deviceId = "LOCAL",
                            actionType = "BACKUP_EXPORT",
                            outcome = "SUCCESS",
                            sourceEntityType = "BACKUP_V${res.manifest.formatVersion}",
                            details = "Exported ${res.totalEncryptedBytes} bytes (schema v${res.manifest.dbSchemaVersion})",
                          )
                          val label = if (res.manifest.formatVersion == 3) {
                            "Full v3 backup (POS + QR + images)"
                          } else {
                            "Encrypted backup"
                          }
                          statusMessage = "$label saved (${formatBytes(res.totalEncryptedBytes)})."
                          isStatusError = false
                          refreshHealth()
                        }
                        is BackupExportResult.Failed -> {
                          statusMessage = res.userMessage
                          isStatusError = true
                        }
                      }
                    }
                  } else {
                    passChars.fill('\u0000')
                  }
                }
                BackupDialogMode.VERIFY -> {
                  if (passphraseText.isEmpty()) {
                    dialogError = "Enter your backup passphrase."
                    return@TextButton
                  }
                  val passChars = passphraseText.toCharArray()
                  clearDialog()
                  if (useV3Archive || backupManager != null) {
                    scope.launch {
                      isBusy = true
                      progressPercent = 10
                      progressStage = "Verifying backup integrity…"
                      val res = try {
                        if (useV3Archive && backupStagingDir != null) {
                          val input = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
                          val v3Res = if (input == null) {
                            BackupVerifyResult.Invalid("Unable to open selected backup file.")
                          } else {
                            input.use { stream ->
                              FullBackupArchiveV3.verifyEncryptedV3(
                                inputStream = stream,
                                passphrase = passChars,
                                stagingDir = backupStagingDir,
                                expectedBusinessId = businessId,
                              )
                            }
                          }
                          if (v3Res is BackupVerifyResult.Invalid && v3Res.userMessage.contains("Expected v3 multi-artifact archive", ignoreCase = true) && backupManager != null) {
                            val fallback = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
                            if (fallback == null) v3Res else fallback.use { s ->
                              backupManager.verifyBackup(s, passChars) { pct, stage -> postProgress(pct, stage) }
                            }
                          } else {
                            v3Res
                          }
                        } else if (backupManager != null) {
                          val input = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
                          if (input == null) {
                            BackupVerifyResult.Invalid("Unable to open selected backup file.")
                          } else {
                            input.use { stream ->
                              backupManager.verifyBackup(stream, passChars) { pct, stage -> postProgress(pct, stage) }
                            }
                          }
                        } else {
                          BackupVerifyResult.Invalid("Backup manager is not configured.")
                        }
                      } finally {
                        passChars.fill('\u0000')
                      }
                      isBusy = false
                      when (res) {
                        is BackupVerifyResult.Valid -> {
                          val salesCount = res.tableRowCounts["sales"] ?: 0L
                          val qrOrders = res.tableRowCounts["qr.qr_customer_orders"]
                          val extra = if (qrOrders != null) ", $qrOrders QR orders" else ""
                          statusMessage = "Backup v${res.manifest.formatVersion} verified OK (schema v${res.manifest.dbSchemaVersion}, $salesCount sales$extra)."
                          isStatusError = false
                        }
                        is BackupVerifyResult.Invalid -> {
                          statusMessage = res.userMessage
                          isStatusError = true
                        }
                      }
                    }
                  } else {
                    passChars.fill('\u0000')
                  }
                }
                BackupDialogMode.RESTORE -> {
                  if (passphraseText.isEmpty()) {
                    dialogError = "Enter your backup passphrase."
                    return@TextButton
                  }
                  pendingRestoreConfirm = true
                }
              }
            },
            modifier = Modifier.testTag("backup_dialog_confirm_button"),
          ) {
            Text(confirmText)
          }
        },
        dismissButton = {
          TextButton(onClick = { clearDialog() }) {
            Text("Cancel")
          }
        },
      )
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(KJColors.Background)
      .testTag("screen_system_health"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = KJSpacing.ContentMaxWidth)
        .verticalScroll(rememberScrollState())
        .padding(bottom = KJSpacing.Xl),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = KJSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.testTag("system_health_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = KJColors.DeepNavy,
          )
        }
        KJScreenHeader(
          title = "System Health & Backup",
          subtitle = "Offline diagnostics and encrypted portable backups",
          modifier = Modifier.weight(1f),
        )
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        if (isBusy) {
          KJInfoCard {
            Text(
              text = progressStage.ifBlank { "Working…" },
              style = MaterialTheme.typography.bodyMedium.copy(color = KJColors.DeepNavy, fontWeight = FontWeight.SemiBold),
            )
            Spacer(modifier = Modifier.height(KJSpacing.Sm))
            LinearProgressIndicator(
              progress = { (progressPercent.coerceIn(0, 100)) / 100f },
              modifier = Modifier.fillMaxWidth(),
              color = KJColors.PrimaryBlue,
            )
          }
        }

        statusMessage?.let { msg ->
          Surface(
            color = if (isStatusError) KJColors.DangerContainer else KJColors.SuccessContainer,
            shape = RoundedCornerShape(KJCornerRadius.Small),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("system_health_status_banner"),
          ) {
            Text(
              text = msg,
              style = MaterialTheme.typography.bodySmall.copy(
                color = if (isStatusError) KJColors.Danger else KJColors.DeepNavy,
                fontWeight = FontWeight.Medium,
              ),
              modifier = Modifier.padding(12.dp),
            )
          }
        }

        // Health Summary Card
        KJInfoCard(modifier = Modifier.testTag("system_health_summary_card")) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
              imageVector = Icons.Rounded.HealthAndSafety,
              contentDescription = null,
              tint = if (snapshot?.dbHealthy == false) KJColors.Danger else KJColors.Success,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            Text(
              text = "Database & Storage Health",
              style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
              modifier = Modifier.weight(1f),
            )
            KJStatusIndicator(
              label = if (snapshot?.dbHealthy == false) "Check Needed" else "Healthy",
              tone = if (snapshot?.dbHealthy == false) KJStatusTone.DANGER else KJStatusTone.SUCCESS,
            )
          }
          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          HorizontalDivider(color = KJColors.Border)
          Spacer(modifier = Modifier.height(KJSpacing.Sm))

          val s = snapshot
          HealthRow("Schema Version", s?.let { "v${it.dbSchemaVersion}" } ?: "Loading…")
          HealthRow("Database / WAL", s?.let { "${formatBytes(it.dbSizeBytes)} / ${formatBytes(it.walSizeBytes)}" } ?: "—")
          if (s?.qrDbSchemaVersion != null) {
            val qrHealthLabel = if (s.qrDbHealthy == false) "Check Needed" else "Healthy"
            HealthRow("QR Database", "v${s.qrDbSchemaVersion} • $qrHealthLabel (${formatBytes(s.qrDbSizeBytes)})")
          }
          s?.reconciliationSummary?.let { recon ->
            HealthRow("Reconciliation", recon)
          }
          if (s != null && (s.cachedImageFileCount > 0 || s.cachedImageBytes > 0L)) {
            HealthRow("Cached Images", "${s.cachedImageFileCount} files • ${formatBytes(s.cachedImageBytes)}")
          }
          if (s != null && s.deniedSecurityAuditCount > 0) {
            HealthRow("Security Denials", "${s.deniedSecurityAuditCount} logged")
          }
          HealthRow("Available Storage", s?.let { formatBytes(it.availableStorageBytes) } ?: "—")
          HealthRow("Owner Sync Outbox", s?.let { "${it.pendingOutboxCount} pending • ${it.failedOutboxCount} failed" } ?: "—")
          HealthRow("Owner Pairing", if (s?.ownerPaired == true) "Paired" else "Not paired")
          HealthRow("Recovery Gate", s?.recoveryGateState ?: "IDLE")

          Spacer(modifier = Modifier.height(KJSpacing.Md))
          KJSecondaryButton(
            text = "Run Safe Maintenance",
            onClick = {
              val mgr = maintenanceManager ?: return@KJSecondaryButton
              scope.launch {
                isBusy = true
                progressPercent = 40
                progressStage = "Running safe SQLite maintenance…"
                val report = mgr.runMaintenancePass(allowVacuum = true, useTruncateCheckpoint = false)
                isBusy = false
                statusMessage = if (report.wasDeferred) {
                  report.deferredReason
                } else {
                  "Maintenance finished: quick_check=${report.quickCheckDetail}, WAL=${formatBytes(report.walSizeBytes)}, pruned=${report.prunedSyncedOutboxRows}, temps=${report.deletedTempFiles}."
                }
                isStatusError = !report.quickCheckHealthy
                refreshHealth()
              }
            },
            enabled = !isBusy && maintenanceManager != null,
            leadingIcon = Icons.Rounded.Build,
            modifier = Modifier.testTag("run_maintenance_button"),
          )
        }

        // Encrypted Backup & Restore Card
        KJInfoCard(modifier = Modifier.testTag("system_backup_actions_card")) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
              imageVector = Icons.Rounded.Backup,
              contentDescription = null,
              tint = KJColors.PrimaryBlue,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(KJSpacing.Sm))
            Text(
              text = "Encrypted Portable Backups",
              style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
            )
          }
          Spacer(modifier = Modifier.height(KJSpacing.Xs))
          Text(
            text = if (useV3Archive) {
              "Full v3 backups encrypt BOTH databases (POS + QR/CMS), customers, and product images with PBKDF2-HMAC-SHA256 + AES-256-GCM. Keys, PINs, and Owner tokens are excluded."
            } else {
              "Backups are encrypted with your passphrase (PBKDF2-HMAC-SHA256 + AES-256-GCM) and saved via Android file picker without cloud access."
            },
            style = KJTextStyles.Metadata,
          )
          Spacer(modifier = Modifier.height(KJSpacing.Md))
          KJPrimaryButton(
            text = if (useV3Archive) "Create Full V3 Backup" else "Create Encrypted Backup",
            onClick = {
              val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
              exportBackupLauncher.launch("kj_cashier_v3_backup_$stamp.kjbak")
            },
            enabled = !isBusy && (useV3Archive || backupManager != null),
            leadingIcon = Icons.Rounded.Backup,
            modifier = Modifier.testTag("create_backup_button"),
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          KJSecondaryButton(
            text = "Verify Backup File",
            onClick = { verifyBackupLauncher.launch(arrayOf("*/*")) },
            enabled = !isBusy && (useV3Archive || backupManager != null),
            leadingIcon = Icons.Rounded.VerifiedUser,
            modifier = Modifier.testTag("verify_backup_button"),
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          KJSecondaryButton(
            text = "Restore from Backup",
            onClick = { restoreBackupLauncher.launch(arrayOf("*/*")) },
            enabled = !isBusy && (useV3Archive || backupManager != null),
            leadingIcon = Icons.Rounded.Restore,
            modifier = Modifier.testTag("restore_backup_button"),
          )
        }

        // Backup History Card
        KJInfoCard(modifier = Modifier.testTag("backup_history_card")) {
          Text(
            text = "Backup History",
            style = MaterialTheme.typography.titleSmall.copy(color = KJColors.DeepNavy),
          )
          Spacer(modifier = Modifier.height(KJSpacing.Sm))
          if (backupHistory.isEmpty()) {
            Text(
              text = "No verified backups recorded on this device yet.",
              style = KJTextStyles.Metadata,
            )
          } else {
            backupHistory.take(5).forEachIndexed { index, entry ->
              if (index > 0) {
                HorizontalDivider(
                  color = KJColors.Border,
                  modifier = Modifier.padding(vertical = KJSpacing.Xs),
                )
              }
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = "${entry.locationLabel} • v${entry.dbSchemaVersion}",
                    style = MaterialTheme.typography.bodySmall.copy(
                      color = KJColors.DeepNavy,
                      fontWeight = FontWeight.SemiBold,
                    ),
                  )
                  Text(
                    text = "${formatTimestamp(entry.createdAtEpochMs)} • ${formatBytes(entry.fileSizeBytes)}",
                    style = KJTextStyles.Metadata,
                  )
                }
                KJStatusIndicator(
                  label = if (entry.verified) "Verified" else "Unverified",
                  tone = if (entry.verified) KJStatusTone.SUCCESS else KJStatusTone.WARNING,
                )
              }
            }
          }
        }

        // Redacted Diagnostics Export
        KJInfoCard {
          KJSecondaryButton(
            text = "Export Redacted Diagnostics",
            onClick = {
              val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
              exportDiagnosticsLauncher.launch("kj_cashier_diagnostics_$stamp.json")
            },
            enabled = !isBusy && diagnosticsProvider != null,
            leadingIcon = Icons.Rounded.Description,
            modifier = Modifier.testTag("export_diagnostics_button"),
          )
        }
      }
    }
  }
}

@Composable
private fun HealthRow(label: String, value: String) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 3.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.copy(
        color = KJColors.DeepNavy,
        fontWeight = FontWeight.SemiBold,
      ),
    )
  }
}

private fun formatBytes(bytes: Long): String {
  if (bytes < 0L) return "Unknown"
  return when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(Locale.US, bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(Locale.US, bytes / 1024.0)
    else -> "$bytes B"
  }
}

private fun formatTimestamp(epochMs: Long): String =
  SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
