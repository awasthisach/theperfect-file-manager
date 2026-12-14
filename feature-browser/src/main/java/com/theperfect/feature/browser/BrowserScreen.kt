package com.theperfect.feature.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.browser.BrowserAccessMode
import com.theperfect.core.model.browser.BrowserBreadcrumb
import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.BrowserSortDirection
import com.theperfect.core.model.browser.BrowserSortField
import com.theperfect.core.model.browser.BrowserSortSpec
import com.theperfect.core.model.browser.SafTreeGrant
import com.theperfect.core.model.search.StorageVolumeDescriptor
import com.theperfect.core.model.search.StorageVolumeKind

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(
  state: BrowserUiState,
  onRequestAllFilesAccess: () -> Unit,
  onRefreshAccessStatus: () -> Unit,
  onPickSafFolder: () -> Unit,
  onOpenVolume: (StorageVolumeDescriptor) -> Unit,
  onOpenSafGrant: (SafTreeGrant) -> Unit,
  onRemoveSafGrant: (String) -> Unit,
  onOpenEntry: (BrowserEntry) -> Unit,
  onNavigateToBreadcrumb: (Int) -> Unit,
  onNavigateUp: () -> Unit,
  onChangeSortSpec: (BrowserSortSpec) -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(enabled = state.isInsideFolder) {
    onNavigateUp()
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = state.breadcrumbs.lastOrNull()?.label
              ?: stringResource(R.string.browser_screen_title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        navigationIcon = {
          if (state.isInsideFolder) {
            IconButton(
              onClick = onNavigateUp,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("browser_navigate_up_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.browser_navigate_up_cd),
              )
            }
          }
        },
        actions = {
          IconButton(
            onClick = onRefreshAccessStatus,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("browser_refresh_access_button"),
          ) {
            Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = stringResource(R.string.browser_refresh_cd),
            )
          }
        },
      )
    },
  ) { innerPadding ->
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .testTag("browser_screen"),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      if (state.isLoading) {
        item(key = "loading_indicator") {
          LinearProgressIndicator(
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 600.dp)
              .testTag("browser_loading_indicator"),
          )
        }
      }

      if (state.errorMessage != null) {
        item(key = "error_banner") {
          Card(
            colors = CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.errorContainer,
            ),
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 600.dp)
              .testTag("browser_error_banner"),
          ) {
            Text(
              text = state.errorMessage,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(14.dp),
            )
          }
        }
      }

      when (state.accessMode) {
        BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED -> {
          item(key = "manage_permission_gate") {
            AllFilesPermissionGateCard(
              onRequestAllFilesAccess = onRequestAllFilesAccess,
              onRefreshAccessStatus = onRefreshAccessStatus,
              modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .testTag("browser_manage_permission_gate"),
            )
          }
        }

        BrowserAccessMode.SAF_FALLBACK -> {
          if (!state.isInsideFolder) {
            item(key = "saf_fallback_hub") {
              SafFallbackHubCard(
                safGrants = state.safGrants,
                onPickSafFolder = onPickSafFolder,
                onOpenSafGrant = onOpenSafGrant,
                onRemoveSafGrant = onRemoveSafGrant,
                modifier = Modifier
                  .fillMaxWidth()
                  .widthIn(max = 600.dp)
                  .testTag("browser_saf_fallback_section"),
              )
            }
          }
        }

        BrowserAccessMode.MANAGE_ALL_FILES -> {
          if (!state.isInsideFolder) {
            item(key = "manage_volumes_hub") {
              ManageVolumesHubCard(
                volumes = state.volumes,
                onOpenVolume = onOpenVolume,
                modifier = Modifier
                  .fillMaxWidth()
                  .widthIn(max = 600.dp)
                  .testTag("browser_manage_volumes_section"),
              )
            }
          }
        }
      }

      if (state.isInsideFolder) {
        item(key = "breadcrumbs_and_sort") {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 600.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            BreadcrumbBar(
              breadcrumbs = state.breadcrumbs,
              onNavigateToBreadcrumb = onNavigateToBreadcrumb,
            )
            SortControlsRow(
              sortSpec = state.sortSpec,
              onChangeSortSpec = onChangeSortSpec,
            )
          }
        }

        if (state.entries.isEmpty() && !state.isLoading) {
          item(key = "empty_folder_card") {
            Card(
              colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .testTag("browser_empty_folder_card"),
            ) {
              Text(
                text = stringResource(R.string.browser_empty_folder),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
              )
            }
          }
        } else {
          itemsIndexed(
            items = state.entries,
            key = { _, entry -> entry.id },
          ) { index, entry ->
            BrowserEntryRowCard(
              entry = entry,
              onClick = { onOpenEntry(entry) },
              modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .testTag("browser_entry_row_$index"),
            )
          }
        }
      }

      // Vault contents are displayed ONLY when the Vault is explicitly unlocked.
      if (state.isVaultUnlocked) {
        item(key = "unlocked_vault_section") {
          UnlockedVaultSectionCard(
            items = state.unlockedVaultItems,
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 600.dp)
              .testTag("browser_unlocked_vault_section"),
          )
        }
      }
    }
  }
}

@Composable
private fun AllFilesPermissionGateCard(
  onRequestAllFilesAccess: () -> Unit,
  onRefreshAccessStatus: () -> Unit,
  modifier: Modifier = Modifier,
) {
  ElevatedCard(modifier = modifier) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = Icons.Default.Info,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = stringResource(R.string.browser_manage_gate_title),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      Text(
        text = stringResource(R.string.browser_manage_gate_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Button(
        onClick = onRequestAllFilesAccess,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("browser_open_all_files_settings_button"),
      ) {
        Text(text = stringResource(R.string.browser_manage_gate_open_settings))
      }
      OutlinedButton(
        onClick = onRefreshAccessStatus,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("browser_recheck_permission_button"),
      ) {
        Text(text = stringResource(R.string.browser_manage_gate_recheck))
      }
    }
  }
}

@Composable
private fun SafFallbackHubCard(
  safGrants: List<SafTreeGrant>,
  onPickSafFolder: () -> Unit,
  onOpenSafGrant: (SafTreeGrant) -> Unit,
  onRemoveSafGrant: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  ElevatedCard(modifier = modifier) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.List,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = stringResource(R.string.browser_saf_title),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      Text(
        text = stringResource(R.string.browser_saf_subtitle),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Button(
        onClick = onPickSafFolder,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("browser_pick_saf_folder_button"),
      ) {
        Icon(
          imageVector = Icons.Default.Add,
          contentDescription = null,
          modifier = Modifier.padding(end = 8.dp),
        )
        Text(text = stringResource(R.string.browser_saf_pick_button))
      }

      HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

      if (safGrants.isEmpty()) {
        Text(
          text = stringResource(R.string.browser_saf_empty_grants),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.testTag("browser_saf_empty_text"),
        )
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          safGrants.forEachIndexed { index, grant ->
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { onOpenSafGrant(grant) }
                .padding(vertical = 6.dp)
                .testTag("browser_saf_grant_row_$index"),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(
                modifier = Modifier
                  .weight(1f)
                  .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
              ) {
                Text(
                  text = grant.displayLabel,
                  style = MaterialTheme.typography.bodyLarge,
                  color = MaterialTheme.colorScheme.onSurface,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = stringResource(R.string.browser_saf_grant_subtitle),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              IconButton(
                onClick = { onRemoveSafGrant(grant.treeUriString) },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("browser_remove_saf_grant_$index"),
              ) {
                Icon(
                  imageVector = Icons.Default.Delete,
                  contentDescription = stringResource(R.string.browser_saf_remove_cd, grant.displayLabel),
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ManageVolumesHubCard(
  volumes: List<StorageVolumeDescriptor>,
  onOpenVolume: (StorageVolumeDescriptor) -> Unit,
  modifier: Modifier = Modifier,
) {
  ElevatedCard(modifier = modifier) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.List,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = stringResource(R.string.browser_manage_volumes_title),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      Text(
        text = stringResource(R.string.browser_manage_volumes_subtitle),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (volumes.isEmpty()) {
        Text(
          text = stringResource(R.string.browser_manage_no_volumes),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.testTag("browser_no_volumes_text"),
        )
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          volumes.forEachIndexed { index, volume ->
            val kindLabel = when (volume.kind) {
              StorageVolumeKind.INTERNAL -> stringResource(R.string.browser_volume_internal)
              StorageVolumeKind.REMOVABLE_SD -> stringResource(R.string.browser_volume_sd)
            }
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { onOpenVolume(volume) }
                .padding(vertical = 8.dp)
                .testTag("browser_volume_row_$index"),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(
                modifier = Modifier
                  .weight(1f)
                  .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
              ) {
                Text(
                  text = "$kindLabel (${volume.id})",
                  style = MaterialTheme.typography.bodyLarge,
                  color = MaterialTheme.colorScheme.onSurface,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = volume.rootCanonicalPath,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.browser_open_volume_cd, volume.id),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun BreadcrumbBar(
  breadcrumbs: List<BrowserBreadcrumb>,
  onNavigateToBreadcrumb: (Int) -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .testTag("browser_breadcrumbs"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    breadcrumbs.forEachIndexed { index, crumb ->
      if (index > 0) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(18.dp),
        )
      }
      TextButton(
        onClick = { onNavigateToBreadcrumb(index) },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("browser_breadcrumb_$index"),
      ) {
        Text(text = crumb.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SortControlsRow(
  sortSpec: BrowserSortSpec,
  onChangeSortSpec: (BrowserSortSpec) -> Unit,
) {
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    val options = listOf(
      BrowserSortField.NAME to R.string.browser_sort_name,
      BrowserSortField.DATE_MODIFIED to R.string.browser_sort_date,
      BrowserSortField.SIZE to R.string.browser_sort_size,
    )
    options.forEach { (field, labelRes) ->
      val selected = sortSpec.field == field
      FilterChip(
        selected = selected,
        onClick = {
          val nextDir = if (selected && sortSpec.direction == BrowserSortDirection.ASCENDING) {
            BrowserSortDirection.DESCENDING
          } else {
            BrowserSortDirection.ASCENDING
          }
          onChangeSortSpec(BrowserSortSpec(field = field, direction = nextDir))
        },
        label = { Text(text = stringResource(labelRes)) },
        leadingIcon = if (selected) {
          {
            Icon(
              imageVector = Icons.Default.Check,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          }
        } else {
          null
        },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("browser_sort_${field.name.lowercase()}"),
      )
    }
  }
}

@Composable
private fun BrowserEntryRowCard(
  entry: BrowserEntry,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  ElevatedCard(
    modifier = modifier
      .minimumInteractiveComponentSize()
      .clickable(enabled = entry.isDirectory, onClick = onClick),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(
        modifier = Modifier
          .weight(1f)
          .padding(end = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = entry.displayName,
          style = MaterialTheme.typography.bodyLarge,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        val subtitle = if (entry.isDirectory) {
          stringResource(R.string.browser_entry_folder_label)
        } else {
          val sizeText = entry.sizeBytes?.let { "$it B" } ?: stringResource(R.string.browser_size_unknown)
          "${entry.mimeType} • $sizeText"
        }
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (entry.isDirectory) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
          contentDescription = stringResource(R.string.browser_open_folder_cd, entry.displayName),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun UnlockedVaultSectionCard(
  items: List<VaultItemRecord>,
  modifier: Modifier = Modifier,
) {
  ElevatedCard(modifier = modifier) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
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
          text = stringResource(R.string.browser_unlocked_vault_title),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      Text(
        text = stringResource(R.string.browser_unlocked_vault_subtitle),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (items.isEmpty()) {
        Text(
          text = stringResource(R.string.browser_unlocked_vault_empty),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          items.forEachIndexed { index, item ->
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .testTag("browser_vault_item_row_$index"),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = item.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = "${item.mimeType} • ${item.sizeBytes} B",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }
    }
  }
}
