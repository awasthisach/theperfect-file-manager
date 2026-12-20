package com.theperfect.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  state: SettingsUiState,
  onSelectAutoLockTimeout: (VaultAutoLockTimeout) -> Unit,
  onDeleteEntireIndex: () -> Unit,
  onAddExcludedFolder: (String) -> Unit,
  onRemoveExcludedFolder: (String) -> Unit,
  onOpenPrivacy: () -> Unit,
  onCreateBackup: () -> Unit = {},
  onRestoreBackup: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  var showDeleteConfirmation by rememberSaveable { mutableStateOf(false) }
  var folderInput by rememberSaveable { mutableStateOf("") }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        title = {
          Text(text = stringResource(R.string.settings_screen_title))
        },
      )
    },
  ) { innerPadding ->
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .testTag("settings_screen"),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      if (state.statusMessage != null) {
        item(key = "status_banner") {
          StatusFeedbackCard(
            message = formatStatusMessage(state.statusMessage),
            isError = false,
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 600.dp)
              .testTag("settings_status_banner"),
          )
        }
      }

      if (state.errorMessage != null) {
        item(key = "error_banner") {
          StatusFeedbackCard(
            message = state.errorMessage,
            isError = true,
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 600.dp)
              .testTag("settings_error_banner"),
          )
        }
      }

      item(key = "vault_backup_card") {
        ElevatedCard(
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .testTag("settings_backup_card"),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = stringResource(R.string.settings_backup_title),
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = stringResource(R.string.settings_backup_body),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              TextButton(
                onClick = onCreateBackup,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("settings_backup_button"),
              ) {
                Text(text = stringResource(R.string.settings_backup_button))
              }
              OutlinedButton(
                onClick = onRestoreBackup,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("settings_restore_backup_button"),
              ) {
                Text(text = stringResource(R.string.settings_restore_backup_button))
              }
            }
          }
        }
      }
      item(key = "vault_auto_lock_card") {
        ElevatedCard(
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .testTag("settings_autolock_card"),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
              )
              Text(
                text = stringResource(R.string.settings_vault_autolock_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }

            Text(
              text = stringResource(R.string.settings_vault_autolock_subtitle),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              VaultAutoLockTimeout.entries.forEach { option ->
                val selected = state.selectedAutoLockTimeout == option
                FilterChip(
                  selected = selected,
                  onClick = { onSelectAutoLockTimeout(option) },
                  label = {
                    Text(text = stringResource(R.string.settings_timeout_minutes_label, option.minutes))
                  },
                  leadingIcon = if (selected) {
                    {
                      Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                      )
                    }
                  } else {
                    null
                  },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("timeout_option_${option.minutes}m"),
                )
              }
            }
          }
        }
      }

      item(key = "index_maintenance_card") {
        ElevatedCard(
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .testTag("settings_index_card"),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = stringResource(R.string.settings_index_title),
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
              text = stringResource(R.string.settings_index_subtitle),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!state.isIndexStoreWired) {
              Card(
                colors = CardDefaults.cardColors(
                  containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("settings_index_unwired_notice"),
              ) {
                Text(
                  text = stringResource(R.string.settings_index_unwired_notice),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSecondaryContainer,
                  modifier = Modifier.padding(12.dp),
                )
              }
            }

            Button(
              onClick = { showDeleteConfirmation = true },
              enabled = state.isIndexMaintenanceEnabled,
              colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("settings_delete_entire_index_button"),
            ) {
              Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp),
              )
              Text(text = stringResource(R.string.settings_delete_index_button))
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text(
              text = stringResource(R.string.settings_exclusions_title),
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
              text = stringResource(R.string.settings_exclusions_subtitle),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
              value = folderInput,
              onValueChange = { folderInput = it },
              label = { Text(text = stringResource(R.string.settings_exclusions_input_label)) },
              placeholder = { Text(text = stringResource(R.string.settings_exclusions_input_placeholder)) },
              singleLine = true,
              enabled = state.isIndexMaintenanceEnabled,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_exclude_folder_input"),
            )

            OutlinedButton(
              onClick = {
                val trimmed = folderInput.trim()
                if (trimmed.isNotEmpty()) {
                  onAddExcludedFolder(trimmed)
                  folderInput = ""
                }
              },
              enabled = state.isIndexMaintenanceEnabled && folderInput.isNotBlank(),
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("settings_add_excluded_folder_button"),
            ) {
              Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp),
              )
              Text(text = stringResource(R.string.settings_exclusions_add_button))
            }

            if (state.excludedFolders.isEmpty()) {
              Text(
                text = stringResource(R.string.settings_exclusions_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_exclusions_empty_text"),
              )
            } else {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.excludedFolders.forEachIndexed { index, path ->
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("settings_excluded_folder_row_$index"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Text(
                      text = path,
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.onSurface,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    )
                    IconButton(
                      onClick = { onRemoveExcludedFolder(path) },
                      enabled = state.isIndexMaintenanceEnabled,
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("settings_remove_excluded_folder_$index"),
                    ) {
                      Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(
                          R.string.settings_exclusions_remove_cd,
                          path,
                        ),
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }

      item(key = "privacy_entry_card") {
        ElevatedCard(
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .minimumInteractiveComponentSize()
            .clickable(onClick = onOpenPrivacy)
            .testTag("open_privacy_screen_button"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
              )
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                  text = stringResource(R.string.settings_privacy_card_title),
                  style = MaterialTheme.typography.titleMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = stringResource(R.string.settings_privacy_card_subtitle),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            Icon(
              imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
              contentDescription = stringResource(R.string.settings_privacy_open_cd),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }
  }

  if (showDeleteConfirmation) {
    AlertDialog(
      onDismissRequest = { showDeleteConfirmation = false },
      modifier = Modifier.testTag("confirm_delete_entire_index_dialog"),
      icon = {
        Icon(
          imageVector = Icons.Default.Warning,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.error,
        )
      },
      title = {
        Text(text = stringResource(R.string.settings_delete_index_dialog_title))
      },
      text = {
        Text(text = stringResource(R.string.settings_delete_index_dialog_body))
      },
      confirmButton = {
        Button(
          onClick = {
            showDeleteConfirmation = false
            onDeleteEntireIndex()
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
          ),
          modifier = Modifier.testTag("confirm_delete_entire_index_button"),
        ) {
          Text(text = stringResource(R.string.settings_delete_index_confirm))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { showDeleteConfirmation = false },
          modifier = Modifier.testTag("cancel_delete_entire_index_button"),
        ) {
          Text(text = stringResource(R.string.settings_cancel))
        }
      },
    )
  }
}

@Composable
private fun StatusFeedbackCard(
  message: String,
  isError: Boolean,
  modifier: Modifier = Modifier,
) {
  val containerColor = if (isError) {
    MaterialTheme.colorScheme.errorContainer
  } else {
    MaterialTheme.colorScheme.primaryContainer
  }
  val contentColor = if (isError) {
    MaterialTheme.colorScheme.onErrorContainer
  } else {
    MaterialTheme.colorScheme.onPrimaryContainer
  }
  Card(
    colors = CardDefaults.cardColors(containerColor = containerColor),
    modifier = modifier,
  ) {
    Text(
      text = message,
      style = MaterialTheme.typography.bodyMedium,
      color = contentColor,
      modifier = Modifier.padding(14.dp),
    )
  }
}

@Composable
private fun formatStatusMessage(message: SettingsStatusMessage): String = when (message) {
  is SettingsStatusMessage.AutoLockUpdated -> if (message.lockedImmediately) {
    stringResource(R.string.settings_status_autolock_locked_now, message.minutes)
  } else {
    stringResource(R.string.settings_status_autolock_updated, message.minutes)
  }
  SettingsStatusMessage.EntireIndexDeleted ->
    stringResource(R.string.settings_status_index_deleted)
  is SettingsStatusMessage.ExcludedFolderAdded ->
    stringResource(R.string.settings_status_folder_added, message.folderPath)
  is SettingsStatusMessage.ExcludedFolderRemoved ->
    stringResource(R.string.settings_status_folder_removed, message.folderPath)
}
