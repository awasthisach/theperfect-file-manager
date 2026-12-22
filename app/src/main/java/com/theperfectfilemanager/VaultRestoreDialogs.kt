package com.theperfectfilemanager

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.theperfect.core.model.security.VaultLockoutStatus
import com.theperfect.feature.settings.R as SettingsR
import com.theperfect.feature.vault.LiveVaultAuth
import com.theperfect.feature.vault.VaultRestoreOutcome
import com.theperfect.feature.vault.VaultRestoreService
import com.theperfect.feature.vault.VaultRestoreStageResult
import com.theperfect.feature.vault.VaultUiViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface VaultRestoreDialogState {
  data object Idle : VaultRestoreDialogState
  data class VerifyPassphrase(val archiveUri: Uri) : VaultRestoreDialogState

  /** [needsLivePassphrase] true हो तो चालू vault का passphrase भी माँगा जाता है (SEC-005)। */
  data class ConfirmReplace(val blobCount: Int, val needsLivePassphrase: Boolean) : VaultRestoreDialogState

  /** passphrase भूल जाने पर अलग, स्पष्ट चेतावनी वाला मिटाकर-restore रास्ता। */
  data class ConfirmWipe(val blobCount: Int) : VaultRestoreDialogState
}

private sealed interface VaultRestoreInlineError {
  data object FileUnreadable : VaultRestoreInlineError
  data class WrongPassphrase(val failedAttempts: Int) : VaultRestoreInlineError
  data class WrongLivePassphrase(val failedAttempts: Int) : VaultRestoreInlineError
  data object CorruptedArchive : VaultRestoreInlineError
  data object FailedRolledBack : VaultRestoreInlineError
}

private class VaultRestoreField(
  val label: String,
  val tag: String,
  val value: String,
  val onChange: (String) -> Unit,
)

/**
 * Coordinates SAF backup picking, lockout checks, staged verification, explicit replacement
 * confirmation with passphrase re-entry, and swap/rollback feedback inside Settings.
 *
 * SEC-005: चालू vault मौजूद हो तो overwrite से पहले उसका passphrase माँगा जाता है।
 * passphrase भूल जाने पर अलग "सारा vault मिटाकर restore" पुष्टि-स्क्रीन दिखती है।
 */
@Composable
internal fun rememberVaultRestoreTrigger(
  restoreService: VaultRestoreService,
  vaultViewModel: VaultUiViewModel<*>,
): () -> Unit {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()

  // Resolve toast templates in Compose scope so configuration changes invalidate strings properly.
  val lockedOutTemplate = stringResource(SettingsR.string.settings_restore_locked_out)
  val successTemplate = stringResource(SettingsR.string.settings_restore_success)
  val failedRolledBackText = stringResource(SettingsR.string.settings_restore_failed_rolled_back)
  val recoveryRequiredText = stringResource(SettingsR.string.settings_restore_recovery_required)

  var dialogState by remember { mutableStateOf<VaultRestoreDialogState>(VaultRestoreDialogState.Idle) }
  var passphraseInput by remember { mutableStateOf("") }
  var livePassphraseInput by remember { mutableStateOf("") }
  var inlineError by remember { mutableStateOf<VaultRestoreInlineError?>(null) }
  var isWorking by remember { mutableStateOf(false) }

  val openBackupLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      val lockout = restoreService.checkLockout()
      if (lockout.isLockedOut) {
        val message = lockedOutTemplate.format(remainingLockoutSeconds(lockout))
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
      } else {
        passphraseInput = ""
        livePassphraseInput = ""
        inlineError = null
        dialogState = VaultRestoreDialogState.VerifyPassphrase(uri)
      }
    }
  }

  DisposableEffect(lifecycleOwner, restoreService) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP) {
        passphraseInput = ""
        livePassphraseInput = ""
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      passphraseInput = ""
      livePassphraseInput = ""
      CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        restoreService.cancelPendingRestore()
      }
    }
  }

  fun cancelAll() {
    passphraseInput = ""
    livePassphraseInput = ""
    inlineError = null
    isWorking = false
    dialogState = VaultRestoreDialogState.Idle
    scope.launch(Dispatchers.IO) {
      restoreService.cancelPendingRestore()
    }
  }

  suspend fun applyConfirmOutcome(outcome: VaultRestoreOutcome) {
    when (outcome) {
      is VaultRestoreOutcome.Success -> {
        dialogState = VaultRestoreDialogState.Idle
        vaultViewModel.refreshState()
        val message = successTemplate.format(outcome.blobCount)
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
      }
      is VaultRestoreOutcome.LockedOut -> {
        val message = lockedOutTemplate.format(remainingLockoutSeconds(outcome.lockoutStatus))
        dialogState = VaultRestoreDialogState.Idle
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        vaultViewModel.refreshState()
      }
      is VaultRestoreOutcome.InvalidPassphrase -> {
        inlineError = VaultRestoreInlineError.WrongPassphrase(outcome.lockoutStatus.failedAttempts)
        vaultViewModel.refreshState()
      }
      is VaultRestoreOutcome.InvalidLivePassphrase -> {
        inlineError = VaultRestoreInlineError.WrongLivePassphrase(outcome.lockoutStatus.failedAttempts)
        vaultViewModel.refreshState()
      }
      is VaultRestoreOutcome.FailedRolledBack -> {
        dialogState = VaultRestoreDialogState.Idle
        vaultViewModel.refreshState()
        Toast.makeText(context, failedRolledBackText, Toast.LENGTH_LONG).show()
      }
      is VaultRestoreOutcome.RecoveryRequired -> {
        dialogState = VaultRestoreDialogState.Idle
        vaultViewModel.refreshState()
        Toast.makeText(context, recoveryRequiredText, Toast.LENGTH_LONG).show()
      }
    }
  }

  val errorText = when (val err = inlineError) {
    null -> null
    VaultRestoreInlineError.FileUnreadable -> stringResource(SettingsR.string.settings_restore_file_unreadable)
    is VaultRestoreInlineError.WrongPassphrase -> stringResource(
      SettingsR.string.settings_restore_wrong_passphrase,
      err.failedAttempts,
    )
    is VaultRestoreInlineError.WrongLivePassphrase -> stringResource(
      SettingsR.string.settings_restore_wrong_live_passphrase,
      err.failedAttempts,
    )
    VaultRestoreInlineError.CorruptedArchive -> stringResource(SettingsR.string.settings_restore_corrupted)
    VaultRestoreInlineError.FailedRolledBack -> stringResource(SettingsR.string.settings_restore_failed_rolled_back)
  }

  when (val current = dialogState) {
    is VaultRestoreDialogState.Idle -> Unit

    is VaultRestoreDialogState.VerifyPassphrase -> {
      VaultRestoreFormDialog(
        title = stringResource(SettingsR.string.settings_restore_passphrase_title),
        body = stringResource(SettingsR.string.settings_restore_passphrase_body),
        fields = listOf(
          VaultRestoreField(
            label = stringResource(SettingsR.string.settings_restore_passphrase_label),
            tag = "settings_restore_passphrase_input",
            value = passphraseInput,
            onChange = { passphraseInput = it },
          ),
        ),
        confirmLabel = stringResource(SettingsR.string.settings_restore_verify_action),
        confirmTag = "settings_restore_verify_button",
        isDestructive = false,
        errorText = errorText,
        isWorking = isWorking,
        onDismiss = { if (!isWorking) cancelAll() },
        onConfirm = {
          val enteredChars = passphraseInput.toCharArray()
          passphraseInput = ""
          inlineError = null
          isWorking = true
          scope.launch {
            val result = withContext(Dispatchers.IO) {
              val stream = runCatching {
                context.contentResolver.openInputStream(current.archiveUri)
              }.getOrNull()
              if (stream == null) {
                enteredChars.fill('\u0000')
                null
              } else {
                stream.use { restoreService.stage(it, enteredChars) }
              }
            }
            isWorking = false
            when (result) {
              null -> {
                inlineError = VaultRestoreInlineError.FileUnreadable
              }
              is VaultRestoreStageResult.Verified -> {
                inlineError = null
                dialogState = VaultRestoreDialogState.ConfirmReplace(
                  blobCount = result.blobCount,
                  needsLivePassphrase = restoreService.hasLiveVault(),
                )
              }
              is VaultRestoreStageResult.LockedOut -> {
                val message = lockedOutTemplate.format(remainingLockoutSeconds(result.lockoutStatus))
                dialogState = VaultRestoreDialogState.Idle
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                vaultViewModel.refreshState()
              }
              is VaultRestoreStageResult.InvalidPassphrase -> {
                inlineError = VaultRestoreInlineError.WrongPassphrase(result.lockoutStatus.failedAttempts)
                vaultViewModel.refreshState()
              }
              is VaultRestoreStageResult.Invalid -> {
                inlineError = VaultRestoreInlineError.CorruptedArchive
              }
            }
          }
        },
      )
    }

    is VaultRestoreDialogState.ConfirmReplace -> {
      val blobCount = current.blobCount
      val needsLive = current.needsLivePassphrase
      val liveField = if (needsLive) {
        VaultRestoreField(
          label = stringResource(SettingsR.string.settings_restore_live_passphrase_label),
          tag = "settings_restore_live_input",
          value = livePassphraseInput,
          onChange = { livePassphraseInput = it },
        )
      } else {
        null
      }
      val backupField = VaultRestoreField(
        label = stringResource(SettingsR.string.settings_restore_reenter_label),
        tag = "settings_restore_reenter_input",
        value = passphraseInput,
        onChange = { passphraseInput = it },
      )
      VaultRestoreFormDialog(
        title = stringResource(SettingsR.string.settings_restore_confirm_title),
        body = stringResource(SettingsR.string.settings_restore_confirm_body, blobCount),
        fields = listOfNotNull(liveField, backupField),
        confirmLabel = stringResource(SettingsR.string.settings_restore_confirm_action),
        confirmTag = "settings_restore_confirm_button",
        isDestructive = true,
        errorText = errorText,
        isWorking = isWorking,
        onDismiss = { if (!isWorking) cancelAll() },
        onConfirm = {
          val backupChars = passphraseInput.toCharArray()
          val auth = if (needsLive) {
            LiveVaultAuth.Passphrase(livePassphraseInput.toCharArray())
          } else {
            LiveVaultAuth.ReplaceWithoutAuth
          }
          passphraseInput = ""
          livePassphraseInput = ""
          inlineError = null
          isWorking = true
          scope.launch {
            val outcome = withContext(Dispatchers.IO) {
              restoreService.confirmAndSwap(backupChars, auth)
            }
            isWorking = false
            applyConfirmOutcome(outcome)
          }
        },
        secondaryLabel = if (needsLive) stringResource(SettingsR.string.settings_restore_forgot_action) else null,
        onSecondary = if (needsLive) {
          {
            passphraseInput = ""
            livePassphraseInput = ""
            inlineError = null
            dialogState = VaultRestoreDialogState.ConfirmWipe(blobCount)
          }
        } else {
          null
        },
      )
    }

    is VaultRestoreDialogState.ConfirmWipe -> {
      VaultRestoreFormDialog(
        title = stringResource(SettingsR.string.settings_restore_wipe_title),
        body = stringResource(SettingsR.string.settings_restore_wipe_body),
        fields = listOf(
          VaultRestoreField(
            label = stringResource(SettingsR.string.settings_restore_reenter_label),
            tag = "settings_restore_wipe_input",
            value = passphraseInput,
            onChange = { passphraseInput = it },
          ),
        ),
        confirmLabel = stringResource(SettingsR.string.settings_restore_wipe_action),
        confirmTag = "settings_restore_wipe_button",
        isDestructive = true,
        errorText = errorText,
        isWorking = isWorking,
        onDismiss = { if (!isWorking) cancelAll() },
        onConfirm = {
          val backupChars = passphraseInput.toCharArray()
          passphraseInput = ""
          inlineError = null
          isWorking = true
          scope.launch {
            val outcome = withContext(Dispatchers.IO) {
              restoreService.confirmAndSwap(backupChars, LiveVaultAuth.ReplaceWithoutAuth)
            }
            isWorking = false
            applyConfirmOutcome(outcome)
          }
        },
      )
    }
  }

  return {
    val lockout = restoreService.checkLockout()
    if (lockout.isLockedOut) {
      val message = lockedOutTemplate.format(remainingLockoutSeconds(lockout))
      Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    } else {
      openBackupLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
    }
  }
}

@Composable
private fun VaultRestoreFormDialog(
  title: String,
  body: String,
  fields: List<VaultRestoreField>,
  confirmLabel: String,
  confirmTag: String,
  isDestructive: Boolean,
  errorText: String?,
  isWorking: Boolean,
  onDismiss: () -> Unit,
  onConfirm: () -> Unit,
  secondaryLabel: String? = null,
  onSecondary: (() -> Unit)? = null,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    title = { Text(text = title) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          text = body,
          style = MaterialTheme.typography.bodyMedium,
        )
        fields.forEach { field ->
          OutlinedTextField(
            value = field.value,
            onValueChange = field.onChange,
            label = { Text(text = field.label) },
            singleLine = true,
            enabled = !isWorking,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Password,
              autoCorrectEnabled = false,
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag(field.tag),
          )
        }
        if (isWorking) {
          Text(
            text = stringResource(SettingsR.string.settings_restore_working),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else if (errorText != null) {
          Text(
            text = errorText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("settings_restore_error_text"),
          )
        }
        if (secondaryLabel != null && onSecondary != null) {
          TextButton(
            onClick = onSecondary,
            enabled = !isWorking,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("settings_restore_forgot_button"),
          ) {
            Text(text = secondaryLabel)
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onConfirm,
        enabled = !isWorking && fields.all { it.value.isNotEmpty() },
        colors = if (isDestructive) {
          ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
          )
        } else {
          ButtonDefaults.buttonColors()
        },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag(confirmTag),
      ) {
        Text(text = confirmLabel)
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        enabled = !isWorking,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("settings_restore_cancel_button"),
      ) {
        Text(text = stringResource(SettingsR.string.settings_cancel))
      }
    },
  )
}

private fun remainingLockoutSeconds(status: VaultLockoutStatus): Long =
  ((status.remainingLockoutMs + 999L) / 1000L).coerceAtLeast(1L)
