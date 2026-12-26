package com.theperfectfilemanager

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.security.VaultLockoutStatus
import com.theperfect.core.model.security.VaultRecoveryReason
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.security.PassphrasePolicy
import com.theperfect.feature.vault.VaultDecryptedItemPreview
import com.theperfect.feature.vault.VaultUiError
import com.theperfect.feature.vault.VaultUiState

@Composable
fun VaultScreen(
  state: VaultUiState,
  onSetupPassphrase: (passphrase: CharArray, confirmPassphrase: CharArray) -> Unit,
  onUnlockWithPassphrase: (passphrase: CharArray) -> Unit,
  onRefreshLockoutStatus: () -> Unit,
  onLockVault: () -> Unit,
  onAddEncryptedNote: (title: String, content: String) -> Unit,
  onOpenItem: (VaultItemRecord) -> Unit,
  onDeleteItem: (VaultItemRecord) -> Unit,
  onClosePreview: () -> Unit,
  onClearError: () -> Unit,
  modifier: Modifier = Modifier,
  onUnlockWithBiometric: () -> Unit = {},
  onEnableBiometric: () -> Unit = {},
  onWipeVault: () -> Unit = {},
) {
  Box(
    modifier = modifier
      .fillMaxSize()
      .testTag("vault_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    when (val vaultState = state.vaultState) {
      VaultState.Uninitialized -> {
        VaultSetupContent(
          isBusy = state.isBusy,
          error = state.error,
          onSetupPassphrase = onSetupPassphrase,
          onClearError = onClearError,
        )
      }
      is VaultState.Locked -> {
        VaultLockedContent(
          lockoutStatus = vaultState.lockoutStatus,
          isBusy = state.isBusy,
          error = state.error,
          onUnlockWithPassphrase = onUnlockWithPassphrase,
          onRefreshLockoutStatus = onRefreshLockoutStatus,
          onClearError = onClearError,
          hasKeystoreWrap = vaultState.hasKeystoreWrap,
          onUnlockWithBiometric = onUnlockWithBiometric,
        )
      }
      is VaultState.Unlocked -> {
        VaultUnlockedContent(
          items = state.items,
          decryptedPreview = state.decryptedPreview,
          isBusy = state.isBusy,
          error = state.error,
          onLockVault = onLockVault,
          onAddEncryptedNote = onAddEncryptedNote,
          onOpenItem = onOpenItem,
          onDeleteItem = onDeleteItem,
          onClosePreview = onClosePreview,
          onClearError = onClearError,
          onEnableBiometric = onEnableBiometric,
          onWipeVault = onWipeVault,
        )
      }
      is VaultState.RecoveryRequired -> {
        VaultRecoveryContent(reason = vaultState.reason)
      }
    }
  }
}

@Composable
private fun VaultSetupContent(
  isBusy: Boolean,
  error: VaultUiError?,
  onSetupPassphrase: (CharArray, CharArray) -> Unit,
  onClearError: () -> Unit,
) {
  var passphrase by remember { mutableStateOf("") }
  var confirmPassphrase by remember { mutableStateOf("") }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .widthIn(max = 600.dp)
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 24.dp, vertical = 24.dp)
      .testTag("vault_setup_view"),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Surface(
      shape = MaterialTheme.shapes.large,
      color = MaterialTheme.colorScheme.primaryContainer,
      modifier = Modifier.size(56.dp),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = Icons.Default.Lock,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onPrimaryContainer,
          modifier = Modifier.size(28.dp),
        )
      }
    }

    Text(
      text = stringResource(R.string.vault_setup_title),
      style = MaterialTheme.typography.headlineSmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
    Text(
      text = stringResource(R.string.vault_setup_subtitle),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Card(
      colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
      ),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        modifier = Modifier.padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
      ) {
        Icon(
          imageVector = Icons.Default.Info,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = stringResource(R.string.vault_passphrase_rules),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    OutlinedTextField(
      value = passphrase,
      onValueChange = {
        passphrase = it
        if (error != null) onClearError()
      },
      label = { Text(stringResource(R.string.vault_passphrase_label)) },
      singleLine = true,
      enabled = !isBusy,
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(
        keyboardType = KeyboardType.Password,
        autoCorrectEnabled = false,
      ),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("vault_setup_passphrase_input"),
    )

    OutlinedTextField(
      value = confirmPassphrase,
      onValueChange = {
        confirmPassphrase = it
        if (error != null) onClearError()
      },
      label = { Text(stringResource(R.string.vault_confirm_passphrase_label)) },
      singleLine = true,
      enabled = !isBusy,
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(
        keyboardType = KeyboardType.Password,
        autoCorrectEnabled = false,
      ),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("vault_setup_confirm_input"),
    )

    if (error != null) {
      VaultErrorBanner(error = error)
    }

    Button(
      onClick = {
        val passChars = passphrase.toCharArray()
        val confirmChars = confirmPassphrase.toCharArray()
        passphrase = ""
        confirmPassphrase = ""
        onSetupPassphrase(passChars, confirmChars)
      },
      enabled = !isBusy && passphrase.isNotEmpty() && confirmPassphrase.isNotEmpty(),
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("vault_setup_submit_button"),
    ) {
      if (isBusy) {
        CircularProgressIndicator(
          modifier = Modifier.size(18.dp),
          strokeWidth = 2.dp,
        )
        Spacer(modifier = Modifier.width(8.dp))
      }
      Text(text = stringResource(R.string.vault_setup_action))
    }
  }
}

@Composable
private fun VaultLockedContent(
  lockoutStatus: VaultLockoutStatus,
  isBusy: Boolean,
  error: VaultUiError?,
  onUnlockWithPassphrase: (CharArray) -> Unit,
  onRefreshLockoutStatus: () -> Unit,
  onClearError: () -> Unit,
  hasKeystoreWrap: Boolean,
  onUnlockWithBiometric: () -> Unit,
) {
  var passphrase by remember { mutableStateOf("") }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .widthIn(max = 600.dp)
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 24.dp, vertical = 24.dp)
      .testTag("vault_locked_view"),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Surface(
      shape = MaterialTheme.shapes.large,
      color = MaterialTheme.colorScheme.secondaryContainer,
      modifier = Modifier.size(56.dp),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = Icons.Default.Lock,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.size(28.dp),
        )
      }
    }

    Text(
      text = stringResource(R.string.vault_locked_title),
      style = MaterialTheme.typography.headlineSmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
    Text(
      text = stringResource(R.string.vault_locked_subtitle),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (lockoutStatus.failedAttempts > 0 || lockoutStatus.isLockedOut) {
      VaultLockoutBanner(
        lockoutStatus = lockoutStatus,
        onRefreshLockoutStatus = onRefreshLockoutStatus,
      )
    }

    OutlinedTextField(
      value = passphrase,
      onValueChange = {
        passphrase = it
        if (error != null) onClearError()
      },
      label = { Text(stringResource(R.string.vault_passphrase_label)) },
      singleLine = true,
      enabled = !isBusy && !lockoutStatus.isLockedOut,
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(
        keyboardType = KeyboardType.Password,
        autoCorrectEnabled = false,
      ),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("vault_unlock_passphrase_input"),
    )

    if (error != null) {
      VaultErrorBanner(error = error)
    }

    Button(
      onClick = {
        val passChars = passphrase.toCharArray()
        passphrase = ""
        onUnlockWithPassphrase(passChars)
      },
      enabled = !isBusy && !lockoutStatus.isLockedOut && passphrase.isNotEmpty(),
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("vault_unlock_submit_button"),
    ) {
      if (isBusy) {
        CircularProgressIndicator(
          modifier = Modifier.size(18.dp),
          strokeWidth = 2.dp,
        )
        Spacer(modifier = Modifier.width(8.dp))
      }
      Text(text = stringResource(R.string.vault_unlock_action))
    }

    if (hasKeystoreWrap) {
      OutlinedButton(
        onClick = onUnlockWithBiometric,
        enabled = !isBusy && !lockoutStatus.isLockedOut,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("vault_unlock_biometric_button"),
      ) {
        Text(text = stringResource(R.string.vault_unlock_biometric_action))
      }
    }
  }
}

@Composable
private fun VaultLockoutBanner(
  lockoutStatus: VaultLockoutStatus,
  onRefreshLockoutStatus: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(
      containerColor = if (lockoutStatus.isLockedOut) {
        MaterialTheme.colorScheme.errorContainer
      } else {
        MaterialTheme.colorScheme.surfaceVariant
      },
    ),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("vault_lockout_banner"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          imageVector = Icons.Default.Warning,
          contentDescription = null,
          tint = if (lockoutStatus.isLockedOut) {
            MaterialTheme.colorScheme.onErrorContainer
          } else {
            MaterialTheme.colorScheme.primary
          },
        )
        Text(
          text = stringResource(R.string.vault_lockout_attempts, lockoutStatus.failedAttempts),
          style = MaterialTheme.typography.titleSmall,
          color = if (lockoutStatus.isLockedOut) {
            MaterialTheme.colorScheme.onErrorContainer
          } else {
            MaterialTheme.colorScheme.onSurfaceVariant
          },
        )
      }

      if (lockoutStatus.isLockedOut) {
        Text(
          text = formatCooldownMessage(lockoutStatus.remainingLockoutMs),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onErrorContainer,
        )
        OutlinedButton(
          onClick = onRefreshLockoutStatus,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("vault_refresh_lockout_button"),
        ) {
          Icon(
            imageVector = Icons.Default.Refresh,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(text = stringResource(R.string.vault_refresh_lockout_action))
        }
      }

      Text(
        text = stringResource(R.string.vault_lockout_persisted_hint),
        style = MaterialTheme.typography.bodySmall,
        color = if (lockoutStatus.isLockedOut) {
          MaterialTheme.colorScheme.onErrorContainer
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
      )
    }
  }
}

@Composable
private fun VaultUnlockedContent(
  items: List<VaultItemRecord>,
  decryptedPreview: VaultDecryptedItemPreview?,
  isBusy: Boolean,
  error: VaultUiError?,
  onLockVault: () -> Unit,
  onAddEncryptedNote: (String, String) -> Unit,
  onOpenItem: (VaultItemRecord) -> Unit,
  onDeleteItem: (VaultItemRecord) -> Unit,
  onClosePreview: () -> Unit,
  onClearError: () -> Unit,
  onEnableBiometric: () -> Unit,
  onWipeVault: () -> Unit,
) {
  var showAddNoteDialog by remember { mutableStateOf(false) }
  var showWipeDialog by remember { mutableStateOf(false) }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .widthIn(max = 600.dp)
      .padding(horizontal = 16.dp, vertical = 16.dp)
      .testTag("vault_unlocked_view"),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          text = stringResource(R.string.vault_unlocked_title),
          style = MaterialTheme.typography.titleLarge,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = stringResource(R.string.vault_unlocked_subtitle),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Button(
            onClick = {
              if (error != null) onClearError()
              showAddNoteDialog = true
            },
            enabled = !isBusy,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("vault_add_item_button"),
          ) {
            Icon(
              imageVector = Icons.Default.Add,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.vault_add_note_action))
          }

          FilledTonalButton(
            onClick = onLockVault,
            enabled = !isBusy,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("vault_lock_button"),
          ) {
            Icon(
              imageVector = Icons.Default.Lock,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.vault_lock_action))
          }
        }
      }
    }

    OutlinedButton(
      onClick = onEnableBiometric,
      enabled = !isBusy,
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("vault_enable_biometric_button"),
    ) {
      Text(text = stringResource(R.string.vault_enable_biometric_action))
    }

    OutlinedButton(
      onClick = { showWipeDialog = true },
      enabled = !isBusy,
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("vault_wipe_button"),
    ) {
      Text(
        text = stringResource(R.string.vault_wipe_action),
        color = MaterialTheme.colorScheme.error,
      )
    }

    if (error != null) {
      VaultErrorBanner(error = error)
    }

    if (items.isEmpty()) {
      Card(
        colors = CardDefaults.cardColors(
          containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("vault_empty_state"),
      ) {
        Column(
          modifier = Modifier.padding(24.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = stringResource(R.string.vault_empty_items_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = stringResource(R.string.vault_empty_items_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f)
          .testTag("vault_items_list"),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(items = items, key = { it.id }) { item ->
          VaultItemCard(
            item = item,
            enabled = !isBusy,
            onOpen = { onOpenItem(item) },
            onDelete = { onDeleteItem(item) },
          )
        }
      }
    }
  }

  if (showAddNoteDialog) {
    AddEncryptedNoteDialog(
      onDismiss = { showAddNoteDialog = false },
      onSave = { title, content ->
        showAddNoteDialog = false
        onAddEncryptedNote(title, content)
      },
    )
  }

  if (showWipeDialog) {
    AlertDialog(
      onDismissRequest = { showWipeDialog = false },
      title = { Text(text = stringResource(R.string.vault_wipe_dialog_title)) },
      text = { Text(text = stringResource(R.string.vault_wipe_dialog_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            showWipeDialog = false
            onWipeVault()
          },
          modifier = Modifier.testTag("vault_wipe_confirm_button"),
        ) {
          Text(text = stringResource(R.string.vault_wipe_confirm), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { showWipeDialog = false }) {
          Text(text = stringResource(R.string.vault_cancel_action))
        }
      },
      modifier = Modifier.testTag("vault_wipe_dialog"),
    )
  }

  if (decryptedPreview != null) {
    AlertDialog(
      onDismissRequest = onClosePreview,
      properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
      title = { Text(text = decryptedPreview.displayName) },
      text = {
        Text(
          text = decryptedPreview.contentText,
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.testTag("vault_preview_content"),
        )
      },
      confirmButton = {
        TextButton(
          onClick = onClosePreview,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("vault_preview_close_button"),
        ) {
          Text(text = stringResource(R.string.vault_close_action))
        }
      },
      modifier = Modifier.testTag("vault_preview_dialog"),
    )
  }
}

@Composable
private fun VaultItemCard(
  item: VaultItemRecord,
  enabled: Boolean,
  onOpen: () -> Unit,
  onDelete: () -> Unit,
) {
  ElevatedCard(
    onClick = onOpen,
    enabled = enabled,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("vault_item_card_${item.id}"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = item.displayName,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = stringResource(
            R.string.vault_item_meta,
            item.mimeType,
            item.sizeBytes,
            item.contentSha256.take(12),
          ),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      IconButton(
        onClick = onDelete,
        enabled = enabled,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("vault_item_delete_${item.id}"),
      ) {
        Icon(
          imageVector = Icons.Default.Delete,
          contentDescription = stringResource(R.string.vault_item_delete_cd),
          tint = MaterialTheme.colorScheme.error,
        )
      }
    }
  }
}

@Composable
private fun AddEncryptedNoteDialog(
  onDismiss: () -> Unit,
  onSave: (title: String, content: String) -> Unit,
) {
  var title by remember { mutableStateOf("") }
  var content by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = {
      title = ""
      content = ""
      onDismiss()
    },
    properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    title = { Text(text = stringResource(R.string.vault_add_note_dialog_title)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          label = { Text(stringResource(R.string.vault_note_title_label)) },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_note_title_input"),
        )
        OutlinedTextField(
          value = content,
          onValueChange = { content = it },
          label = { Text(stringResource(R.string.vault_note_content_label)) },
          minLines = 3,
          maxLines = 6,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_note_content_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val submittedTitle = title
          val submittedContent = content
          title = ""
          content = ""
          onSave(submittedTitle, submittedContent)
        },
        enabled = title.isNotBlank() && content.isNotBlank(),
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("vault_note_save_button"),
      ) {
        Text(text = stringResource(R.string.vault_save_encrypted_action))
      }
    },
    dismissButton = {
      TextButton(
        onClick = {
          title = ""
          content = ""
          onDismiss()
        },
        modifier = Modifier.minimumInteractiveComponentSize(),
      ) {
        Text(text = stringResource(R.string.vault_cancel_action))
      }
    },
    modifier = Modifier.testTag("vault_add_note_dialog"),
  )
}

@Composable
private fun VaultRecoveryContent(
  reason: VaultRecoveryReason,
) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .widthIn(max = 600.dp)
      .padding(24.dp)
      .testTag("vault_recovery_card"),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Card(
      colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.errorContainer,
      ),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Default.Warning,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onErrorContainer,
          modifier = Modifier.size(32.dp),
        )
        Text(
          text = stringResource(R.string.vault_recovery_title),
          style = MaterialTheme.typography.titleLarge,
          color = MaterialTheme.colorScheme.onErrorContainer,
        )
        val detail = when (reason) {
          VaultRecoveryReason.KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE ->
            stringResource(R.string.vault_recovery_keystore_invalidated)
          VaultRecoveryReason.CORRUPTED_KEY_ENVELOPE ->
            stringResource(R.string.vault_recovery_corrupted_envelope)
          VaultRecoveryReason.RESTORE_RECOVERY_REQUIRED ->
            stringResource(R.string.vault_recovery_restore_required)
        }
        Text(
          text = detail,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onErrorContainer,
        )
      }
    }
    Spacer(modifier = Modifier.height(12.dp))
  }
}

@Composable
private fun VaultErrorBanner(
  error: VaultUiError,
) {
  val message = when (error) {
    VaultUiError.PassphraseMismatch -> stringResource(R.string.vault_error_passphrase_mismatch)
    is VaultUiError.WeakPassphrase -> when (error.reasonCode) {
      PassphrasePolicy.REASON_BLANK -> stringResource(R.string.vault_error_weak_blank)
      PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN -> stringResource(R.string.vault_error_weak_digits_pin)
      PassphrasePolicy.REASON_TOO_SHORT -> stringResource(R.string.vault_error_weak_too_short)
      PassphrasePolicy.REASON_LOW_VARIETY -> stringResource(R.string.vault_error_weak_low_variety)
      PassphrasePolicy.REASON_EXCESSIVE_REPETITION -> stringResource(R.string.vault_error_weak_repetition)
      PassphrasePolicy.REASON_SEQUENTIAL_CHARS -> stringResource(R.string.vault_error_weak_sequential)
      else -> stringResource(R.string.vault_passphrase_rules)
    }
    is VaultUiError.InvalidPassphrase -> stringResource(
      R.string.vault_error_invalid_passphrase,
      error.failedAttempts,
    )
    is VaultUiError.LockedOut -> formatCooldownMessage(error.remainingLockoutMs)
    VaultUiError.KeystoreInvalidated -> stringResource(R.string.vault_error_keystore_invalidated)
    is VaultUiError.HardwareBiometricLockout -> stringResource(R.string.vault_error_hardware_lockout)
    VaultUiError.EmptyItemTitle -> stringResource(R.string.vault_error_empty_title)
    VaultUiError.EmptyItemContent -> stringResource(R.string.vault_error_empty_content)
    VaultUiError.VaultLocked -> stringResource(R.string.vault_error_vault_locked)
    VaultUiError.TamperDetected -> stringResource(R.string.vault_error_tamper_detected)
    VaultUiError.BlobNotFound -> stringResource(R.string.vault_error_blob_not_found)
    VaultUiError.OperationFailed -> stringResource(R.string.vault_error_operation_failed)
  }

  Card(
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.errorContainer,
    ),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("vault_error_banner"),
  ) {
    Text(
      text = message,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onErrorContainer,
      modifier = Modifier.padding(16.dp),
    )
  }
}

@Composable
private fun formatCooldownMessage(remainingLockoutMs: Long): String {
  val totalSeconds = ((remainingLockoutMs + 999L) / 1000L).coerceAtLeast(1L)
  val minutes = totalSeconds / 60L
  val seconds = totalSeconds % 60L
  return if (minutes > 0L) {
    stringResource(R.string.vault_lockout_cooldown_minutes, minutes, seconds)
  } else {
    stringResource(R.string.vault_lockout_cooldown_seconds, totalSeconds)
  }
}
