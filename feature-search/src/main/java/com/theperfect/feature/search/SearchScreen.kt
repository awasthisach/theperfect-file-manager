package com.theperfect.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.EmbeddingModelReadiness
import com.theperfect.core.model.search.IndexPauseReason
import com.theperfect.core.model.search.IndexRunStatus
import com.theperfect.core.model.search.SearchMatchType
import com.theperfect.core.model.search.SearchReadinessState
import com.theperfect.core.model.search.UnifiedSearchResultItem
import java.util.Locale

/**
 * Phase S4 & S5 Local File Search & Index Control screen (Jetpack Compose, Material 3).
 *
 * Enforces:
 * - Honest readiness states (Indexing progress, Ready, Partially ready, LICENSE_UNVERIFIED_STOP, NOT_SUPPORTED).
 * - Disabled vector/semantic search toggle with explicit reason whenever no verified model is READY.
 * - Zero OD-12 prohibited marketing claims; UI strictly reflects active local behavior.
 * - Edge-to-edge safe drawing insets and >= 48dp touch targets.
 */
@Composable
fun SearchScreen(
  state: SearchUiState,
  onQueryChanged: (String) -> Unit,
  onSubmitSearch: () -> Unit,
  onToggleSemanticMode: (Boolean) -> Unit,
  onStartOrResumeIndexing: () -> Unit,
  onPauseIndexing: () -> Unit,
  onAddExcludedFolder: (String) -> Unit,
  onRemoveExcludedFolder: (String) -> Unit,
  onDeleteEntireIndex: () -> Unit,
  onRequestAllFilesAccess: () -> Unit = {},
  onRefreshAllFilesAccess: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  var showDeleteConfirmation by remember { mutableStateOf(false) }
  var excludedFolderDraft by remember { mutableStateOf("") }

  if (showDeleteConfirmation) {
    AlertDialog(
      onDismissRequest = { showDeleteConfirmation = false },
      title = { Text(text = stringResource(R.string.search_delete_dialog_title)) },
      text = { Text(text = stringResource(R.string.search_delete_dialog_body)) },
      confirmButton = {
        Button(
          onClick = {
            showDeleteConfirmation = false
            onDeleteEntireIndex()
          },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("confirm_delete_index_button"),
        ) {
          Text(text = stringResource(R.string.search_delete_dialog_confirm))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { showDeleteConfirmation = false },
          modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
          Text(text = stringResource(R.string.search_delete_dialog_cancel))
        }
      },
    )
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
  ) { innerPadding ->
    if (state.requiresAllFilesAccessPermission) {
      AllFilesAccessGateScreen(
        status = state.allFilesAccessStatus,
        onOpenAllFilesAccessSettings = onRequestAllFilesAccess,
        onRecheckPermission = onRefreshAllFilesAccess,
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding),
      )
      return@Scaffold
    }

    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .widthIn(max = 720.dp)
        .testTag("search_results_list"),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item(key = "header") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.search_screen_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = stringResource(R.string.search_screen_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      item(key = "readiness_card") {
        ReadinessStatusCard(state = state)
      }

      item(key = "search_box") {
        SearchInputSection(
          state = state,
          onQueryChanged = onQueryChanged,
          onSubmitSearch = onSubmitSearch,
          onToggleSemanticMode = onToggleSemanticMode,
        )
      }

      if (state.errorMessage != null) {
        item(key = "error_banner") {
          ErrorBanner(message = state.errorMessage)
        }
      }

      item(key = "index_controls") {
        IndexControlsCard(
          state = state,
          excludedFolderDraft = excludedFolderDraft,
          onExcludedFolderDraftChange = { excludedFolderDraft = it },
          onStartOrResumeIndexing = onStartOrResumeIndexing,
          onPauseIndexing = onPauseIndexing,
          onAddExcludedFolder = {
            if (excludedFolderDraft.isNotBlank()) {
              onAddExcludedFolder(excludedFolderDraft)
              excludedFolderDraft = ""
            }
          },
          onRemoveExcludedFolder = onRemoveExcludedFolder,
          onRequestDeleteIndex = { showDeleteConfirmation = true },
        )
      }

      if (state.isSearching) {
        item(key = "searching_indicator") {
          LinearProgressIndicator(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("search_loading_indicator"),
          )
        }
      }

      if (state.results.isNotEmpty()) {
        items(
          items = state.results,
          key = { "${it.canonicalPath}_${it.matchType.name}" },
        ) { item ->
          SearchResultCard(item = item)
        }
      } else if (state.hasSearched && !state.isSearching) {
        item(key = "empty_results") {
          EmptySearchStateCard(
            title = stringResource(R.string.search_empty_results_title),
            subtitle = stringResource(R.string.search_empty_results_subtitle),
          )
        }
      } else {
        item(key = "initial_prompt") {
          EmptySearchStateCard(
            title = stringResource(R.string.search_screen_title),
            subtitle = stringResource(R.string.search_initial_prompt),
          )
        }
      }
    }
  }
}

@Composable
private fun AllFilesAccessGateScreen(
  status: AllFilesAccessStatus,
  onOpenAllFilesAccessSettings: () -> Unit,
  onRecheckPermission: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val isSupported = status == AllFilesAccessStatus.REQUIRED
  Column(
    modifier = modifier
      .padding(horizontal = 20.dp, vertical = 24.dp)
      .widthIn(max = 600.dp)
      .testTag("all_files_access_gate_screen"),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    ElevatedCard(
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = if (isSupported) Icons.Default.Lock else Icons.Default.Warning,
            contentDescription = stringResource(R.string.all_files_access_icon_cd),
            tint = if (isSupported) {
              MaterialTheme.colorScheme.primary
            } else {
              MaterialTheme.colorScheme.error
            },
            modifier = Modifier.size(24.dp),
          )
          Text(
            text = stringResource(
              if (isSupported) {
                R.string.all_files_access_title
              } else {
                R.string.all_files_access_not_supported_title
              },
            ),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }

        Text(
          text = stringResource(
            if (isSupported) {
              R.string.all_files_access_reason
            } else {
              R.string.all_files_access_not_supported_body
            },
          ),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (isSupported) {
          Text(
            text = stringResource(R.string.all_files_access_personal_use_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          Button(
            onClick = onOpenAllFilesAccessSettings,
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("open_all_files_access_settings_button"),
          ) {
            Text(text = stringResource(R.string.all_files_access_grant_button))
          }

          OutlinedButton(
            onClick = onRecheckPermission,
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("recheck_all_files_access_button"),
          ) {
            Text(text = stringResource(R.string.all_files_access_recheck_button))
          }
        }
      }
    }
  }
}

@Composable
private fun ReadinessStatusCard(state: SearchUiState) {
  val containerColor = when {
    state.pauseReason != IndexPauseReason.NONE -> MaterialTheme.colorScheme.tertiaryContainer
    state.readinessState == SearchReadinessState.READY -> MaterialTheme.colorScheme.primaryContainer
    state.readinessState == SearchReadinessState.INDEXING -> MaterialTheme.colorScheme.secondaryContainer
    state.readinessState == SearchReadinessState.NOT_SUPPORTED -> MaterialTheme.colorScheme.errorContainer
    else -> MaterialTheme.colorScheme.surfaceVariant
  }

  val contentColor = when {
    state.pauseReason != IndexPauseReason.NONE -> MaterialTheme.colorScheme.onTertiaryContainer
    state.readinessState == SearchReadinessState.READY -> MaterialTheme.colorScheme.onPrimaryContainer
    state.readinessState == SearchReadinessState.INDEXING -> MaterialTheme.colorScheme.onSecondaryContainer
    state.readinessState == SearchReadinessState.NOT_SUPPORTED -> MaterialTheme.colorScheme.onErrorContainer
    else -> MaterialTheme.colorScheme.onSurfaceVariant
  }

  val statusIcon = when {
    state.modelReadiness == EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP -> Icons.Default.Lock
    state.readinessState == SearchReadinessState.READY -> Icons.Default.CheckCircle
    state.readinessState == SearchReadinessState.INDEXING -> Icons.Default.Refresh
    state.readinessState == SearchReadinessState.NOT_SUPPORTED -> Icons.Default.Warning
    else -> Icons.Default.Info
  }

  val primaryStatusText = when (state.readinessState) {
    SearchReadinessState.INDEXING -> pluralStringResource(
      R.plurals.search_readiness_indexing,
      state.totalFilesCount,
      state.processedFilesCount,
      state.totalFilesCount,
    )
    SearchReadinessState.READY -> pluralStringResource(
      R.plurals.search_readiness_ready,
      state.indexedFileCount,
      state.indexedFileCount,
    )
    SearchReadinessState.PARTIALLY_READY -> pluralStringResource(
      R.plurals.search_readiness_partially_ready,
      state.skippedFileCount,
      state.indexedFileCount,
      state.skippedFileCount,
    )
    SearchReadinessState.NOT_SUPPORTED -> stringResource(R.string.search_readiness_not_supported)
  }

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("readiness_status_card"),
    colors = CardDefaults.cardColors(
      containerColor = containerColor,
      contentColor = contentColor,
    ),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = statusIcon,
          contentDescription = stringResource(R.string.search_status_icon_cd),
          modifier = Modifier.size(20.dp),
        )
        Text(
          text = primaryStatusText,
          style = MaterialTheme.typography.titleSmall,
        )
      }

      if (state.readinessState == SearchReadinessState.INDEXING && state.totalFilesCount > 0) {
        val progress = (state.processedFilesCount.toFloat() / state.totalFilesCount.toFloat())
          .coerceIn(0f, 1f)
        LinearProgressIndicator(
          progress = { progress },
          modifier = Modifier.fillMaxWidth(),
        )
      }

      val pauseText = when (state.pauseReason) {
        IndexPauseReason.LOW_BATTERY -> stringResource(R.string.search_pause_low_battery)
        IndexPauseReason.THERMAL_PRESSURE -> stringResource(R.string.search_pause_thermal)
        IndexPauseReason.USER_REQUESTED -> stringResource(R.string.search_pause_user)
        IndexPauseReason.NONE -> null
      }
      if (pauseText != null) {
        Text(
          text = pauseText,
          style = MaterialTheme.typography.labelLarge,
          modifier = Modifier.testTag("pause_reason_label"),
        )
      }

      val modelNotice = when (state.modelReadiness) {
        EmbeddingModelReadiness.READY -> stringResource(R.string.search_semantic_active_note)
        EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP ->
          stringResource(R.string.search_semantic_disabled_license_stop)
        EmbeddingModelReadiness.MODEL_ASSET_MISSING ->
          stringResource(R.string.search_semantic_disabled_model_missing)
        EmbeddingModelReadiness.FAILED ->
          stringResource(R.string.search_semantic_disabled_failed)
        EmbeddingModelReadiness.NOT_SUPPORTED ->
          stringResource(R.string.search_semantic_disabled_not_supported)
      }
      Text(
        text = modelNotice,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("semantic_disabled_reason_banner"),
      )
    }
  }
}

@Composable
private fun SearchInputSection(
  state: SearchUiState,
  onQueryChanged: (String) -> Unit,
  onSubmitSearch: () -> Unit,
  onToggleSemanticMode: (Boolean) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedTextField(
      value = state.query,
      onValueChange = onQueryChanged,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("search_query_input"),
      label = { Text(text = stringResource(R.string.search_input_label)) },
      placeholder = { Text(text = stringResource(R.string.search_input_placeholder)) },
      singleLine = true,
      leadingIcon = {
        Icon(
          imageVector = Icons.Default.Search,
          contentDescription = null,
        )
      },
      trailingIcon = {
        if (state.query.isNotEmpty()) {
          IconButton(
            onClick = { onQueryChanged("") },
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Icon(
              imageVector = Icons.Default.Close,
              contentDescription = stringResource(R.string.search_action_clear_cd),
            )
          }
        }
      },
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
    )

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      FilterChip(
        selected = state.useSemanticMode && state.isSemanticSearchEnabled,
        onClick = { onToggleSemanticMode(!state.useSemanticMode) },
        enabled = state.isSemanticSearchEnabled,
        label = { Text(text = stringResource(R.string.search_semantic_button_label)) },
        leadingIcon = {
          Icon(
            imageVector = if (state.isSemanticSearchEnabled) Icons.Default.Search else Icons.Default.Lock,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
        },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("semantic_search_toggle"),
      )

      Spacer(modifier = Modifier.weight(1f))

      Button(
        onClick = onSubmitSearch,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("search_submit_button"),
      ) {
        Text(text = stringResource(R.string.search_action_submit))
      }
    }
  }
}

@Composable
private fun IndexControlsCard(
  state: SearchUiState,
  excludedFolderDraft: String,
  onExcludedFolderDraftChange: (String) -> Unit,
  onStartOrResumeIndexing: () -> Unit,
  onPauseIndexing: () -> Unit,
  onAddExcludedFolder: () -> Unit,
  onRemoveExcludedFolder: (String) -> Unit,
  onRequestDeleteIndex: () -> Unit,
) {
  ElevatedCard(modifier = Modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = stringResource(R.string.search_controls_title),
        style = MaterialTheme.typography.titleMedium,
      )

      if (!state.isIndexStoreWired) {
        Text(
          text = stringResource(R.string.search_indexing_unavailable_notice),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.testTag("indexing_unavailable_notice"),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilledTonalButton(
          onClick = onStartOrResumeIndexing,
          enabled = state.isStartOrResumeEnabled,
          modifier = Modifier
            .weight(1f)
            .minimumInteractiveComponentSize()
            .testTag("index_start_resume_button"),
        ) {
          Icon(
            imageVector = Icons.Default.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = stringResource(R.string.search_action_start_resume),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        OutlinedButton(
          onClick = onPauseIndexing,
          enabled = state.isPauseEnabled,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("index_pause_button"),
        ) {
          Text(text = stringResource(R.string.search_action_pause))
        }
      }

      OutlinedButton(
        onClick = onRequestDeleteIndex,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("index_delete_button"),
      ) {
        Icon(
          imageVector = Icons.Default.Delete,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = stringResource(R.string.search_action_delete_index),
          modifier = Modifier.padding(start = 6.dp),
        )
      }

      HorizontalDivider()

      Text(
        text = stringResource(R.string.search_excluded_folders_title),
        style = MaterialTheme.typography.titleSmall,
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        OutlinedTextField(
          value = excludedFolderDraft,
          onValueChange = onExcludedFolderDraftChange,
          modifier = Modifier
            .weight(1f)
            .testTag("excluded_folder_input"),
          label = { Text(text = stringResource(R.string.search_excluded_folder_input_label)) },
          singleLine = true,
        )
        FilledTonalButton(
          onClick = onAddExcludedFolder,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("excluded_folder_add_button"),
        ) {
          Icon(
            imageVector = Icons.Default.Add,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Text(text = stringResource(R.string.search_excluded_folder_add))
        }
      }

      if (state.excludedFolders.isEmpty()) {
        Text(
          text = stringResource(R.string.search_excluded_folders_empty),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          state.excludedFolders.forEach { folder ->
            Surface(
              color = MaterialTheme.colorScheme.surfaceVariant,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = folder,
                  style = MaterialTheme.typography.bodySmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                IconButton(
                  onClick = { onRemoveExcludedFolder(folder) },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                  Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.search_excluded_folder_remove_cd),
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SearchResultCard(item: UnifiedSearchResultItem) {
  val matchLabel = when (item.matchType) {
    SearchMatchType.FILENAME -> stringResource(R.string.search_match_type_filename)
    SearchMatchType.OCR_TEXT -> stringResource(R.string.search_match_type_ocr)
    SearchMatchType.TEXT_EMBEDDING -> stringResource(R.string.search_match_type_text_vector)
    SearchMatchType.IMAGE_EMBEDDING -> stringResource(R.string.search_match_type_image_vector)
  }

  ElevatedCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("search_result_card"),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = item.displayName,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        AssistChip(
          onClick = {},
          label = {
            val scoreSuffix = item.score?.let {
              String.format(Locale.ROOT, " (%.2f)", it)
            }.orEmpty()
            Text(text = "$matchLabel$scoreSuffix")
          },
        )
      }

      Text(
        text = item.canonicalPath,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )

      if (!item.matchedSnippet.isNullOrBlank()) {
        Text(
          text = item.matchedSnippet.orEmpty(),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun ErrorBanner(message: String) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("search_error_banner"),
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.errorContainer,
      contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ),
  ) {
    Row(
      modifier = Modifier.padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
        imageVector = Icons.Default.Warning,
        contentDescription = stringResource(R.string.search_error_icon_cd),
      )
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
}

@Composable
private fun EmptySearchStateCard(
  title: String,
  subtitle: String,
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("search_empty_state"),
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
        imageVector = Icons.Default.Search,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(28.dp),
      )
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Preview(showBackground = true)
@Composable
private fun SearchScreenLicenseStoppedPreview() {
  MaterialTheme {
    SearchScreen(
      state = SearchUiState(
        query = "receipt",
        readinessState = SearchReadinessState.PARTIALLY_READY,
        modelReadiness = EmbeddingModelReadiness.LICENSE_UNVERIFIED_STOP,
        indexedFileCount = 12,
        skippedFileCount = 2,
        results = listOf(
          UnifiedSearchResultItem(
            canonicalPath = "/storage/emulated/0/DCIM/receipt_2026.png",
            displayName = "receipt_2026.png",
            mimeType = "image/png",
            matchType = SearchMatchType.OCR_TEXT,
            matchedSnippet = "INVOICE TOTAL 4200 | रसीद संख्या 108",
          )
        ),
        hasSearched = true,
      ),
      onQueryChanged = {},
      onSubmitSearch = {},
      onToggleSemanticMode = {},
      onStartOrResumeIndexing = {},
      onPauseIndexing = {},
      onAddExcludedFolder = {},
      onRemoveExcludedFolder = {},
      onDeleteEntireIndex = {},
    )
  }
}
