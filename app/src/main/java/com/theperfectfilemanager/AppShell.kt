package com.theperfectfilemanager

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.theperfect.core.model.search.EmbeddingIndexStore
import com.theperfect.core.model.search.EmbeddingModality
import com.theperfect.core.model.search.EmbeddingVectorRecord
import com.theperfect.core.model.search.ExcludedFolderRecord
import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.FileInventoryStore
import com.theperfect.core.model.search.IndexCheckpointRecord
import com.theperfect.core.model.search.IndexControlStore
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.InventoryEnumerationResult
import com.theperfect.core.model.search.OcrTextRecord
import com.theperfect.core.model.search.OcrTextStore
import com.theperfect.core.search.LocalFileSearchCoordinator
import com.theperfect.core.search.ResumableIndexController
import com.theperfect.feature.search.SearchScreen
import com.theperfect.feature.search.SearchUiViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

object AppShellRoutes {
  const val SEARCH: String = "search"
  const val VAULT: String = "vault"
  const val START_DESTINATION: String = SEARCH
}

enum class AppDestination(
  val route: String,
  @StringRes val labelResId: Int,
  val icon: ImageVector,
) {
  SEARCH(
    route = AppShellRoutes.SEARCH,
    labelResId = R.string.nav_search,
    icon = Icons.Default.Search,
  ),
  VAULT(
    route = AppShellRoutes.VAULT,
    labelResId = R.string.nav_vault,
    icon = Icons.Default.Lock,
  ),
}

@Composable
fun ThePerfectAppShell(
  searchViewModel: SearchUiViewModel,
  modifier: Modifier = Modifier,
) {
  val navController = rememberNavController()
  val navBackStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = navBackStackEntry?.destination
  val scope = rememberCoroutineScope()

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    bottomBar = {
      NavigationBar(modifier = Modifier.testTag("app_bottom_nav")) {
        AppDestination.entries.forEach { destination ->
          val selected = currentDestination?.hierarchy?.any { it.route == destination.route } == true
          val label = stringResource(destination.labelResId)
          NavigationBarItem(
            selected = selected,
            onClick = {
              navController.navigate(destination.route) {
                popUpTo(navController.graph.findStartDestination().id) {
                  saveState = true
                }
                launchSingleTop = true
                restoreState = true
              }
            },
            icon = {
              Icon(
                imageVector = destination.icon,
                contentDescription = label,
              )
            },
            label = { Text(text = label) },
            modifier = Modifier.testTag("nav_tab_${destination.route}"),
          )
        }
      }
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .consumeWindowInsets(innerPadding),
    ) {
      NavHost(
        navController = navController,
        startDestination = AppShellRoutes.START_DESTINATION,
        modifier = Modifier.fillMaxSize(),
      ) {
        composable(route = AppShellRoutes.SEARCH) {
          val searchState by searchViewModel.uiState.collectAsState()
          SearchScreen(
            state = searchState,
            onQueryChanged = searchViewModel::onQueryChanged,
            onSubmitSearch = { scope.launch { searchViewModel.submitSearch() } },
            onToggleSemanticMode = searchViewModel::setSemanticMode,
            onStartOrResumeIndexing = { scope.launch { searchViewModel.startOrResumeIndexing() } },
            onPauseIndexing = searchViewModel::requestPauseIndexing,
            onAddExcludedFolder = { path -> scope.launch { searchViewModel.addExcludedFolder(path) } },
            onRemoveExcludedFolder = { path -> scope.launch { searchViewModel.removeExcludedFolder(path) } },
            onDeleteEntireIndex = { scope.launch { searchViewModel.deleteEntireIndex() } },
          )
        }

        composable(route = AppShellRoutes.VAULT) {
          VaultPlaceholderDestination()
        }
      }
    }
  }
}

@Composable
private fun VaultPlaceholderDestination() {
  val context = LocalContext.current
  DisposableEffect(context) {
    // Precaution for when the vault shows content: enable FLAG_SECURE only while
    // the Vault destination is active, and clear it when navigating away.
    val window = context.findActivity()?.window
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    onDispose {
      window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(horizontal = 24.dp, vertical = 32.dp)
      .testTag("vault_placeholder_screen"),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(
      imageVector = Icons.Default.Lock,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.primary,
      modifier = Modifier.size(48.dp),
    )
    Text(
      text = stringResource(R.string.vault_screen_title),
      style = MaterialTheme.typography.headlineSmall,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(top = 16.dp),
    )
    Text(
      text = stringResource(R.string.vault_placeholder_message),
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
      modifier = Modifier
        .padding(top = 8.dp)
        .testTag("vault_placeholder_message"),
    )
  }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

/**
 * Builds [SearchUiViewModel] for Phase A Step 1 (shell and navigation only) without wiring
 * any real index database or filesystem scanner. Readiness logic in [SearchUiViewModel] and
 * [LocalFileSearchCoordinator] remains unchanged.
 */
internal fun createUnwiredSearchViewModel(): SearchUiViewModel {
  val fileInventoryStore = UnwiredFileInventoryStore()
  val ocrTextStore = UnwiredOcrTextStore()
  val embeddingIndexStore = UnwiredEmbeddingIndexStore()
  val indexControlStore = UnwiredIndexControlStore()
  val enumerator = FileInventoryEnumerator { _, _ ->
    InventoryEnumerationResult(
      discoveredFiles = emptyList(),
      skippedFiles = emptyList(),
      mountedVolumeIds = emptySet(),
    )
  }

  val coordinator = LocalFileSearchCoordinator(
    fileInventoryStore = fileInventoryStore,
    ocrTextStore = ocrTextStore,
    embeddingIndexStore = embeddingIndexStore,
  )
  val indexController = ResumableIndexController(
    enumerator = enumerator,
    fileInventoryStore = fileInventoryStore,
    ocrTextStore = ocrTextStore,
    embeddingIndexStore = embeddingIndexStore,
    indexControlStore = indexControlStore,
  )

  return SearchUiViewModel(
    searchCoordinator = coordinator,
    indexController = indexController,
    indexControlStore = indexControlStore,
    basePolicyProvider = { IndexScanPolicy(vaultRootPaths = emptySet()) },
    isIndexStoreWired = false,
  )
}

private class UnwiredFileInventoryStore : FileInventoryStore {
  override fun observeIndexedFiles(): Flow<List<IndexedFileMetadata>> = emptyFlow()
  override suspend fun getAllIndexedFiles(): List<IndexedFileMetadata> = emptyList()
  override suspend fun countIndexedFiles(): Int = 0
  override suspend fun getIndexedFilesByPaths(canonicalPaths: Collection<String>): List<IndexedFileMetadata> = emptyList()
  override suspend fun searchByDisplayName(
    query: String,
    limit: Int,
    afterCanonicalPath: String,
  ): List<IndexedFileMetadata> = emptyList()
  override suspend fun upsertFile(record: IndexedFileMetadata) = Unit
  override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
  override suspend fun deleteAll() = Unit
}

private class UnwiredOcrTextStore : OcrTextStore {
  override fun observeAllOcrRecords(): Flow<List<OcrTextRecord>> = emptyFlow()
  override suspend fun getOcrRecord(canonicalPath: String): OcrTextRecord? = null
  override suspend fun getAllOcrRecords(): List<OcrTextRecord> = emptyList()
  override suspend fun searchReadyByExtractedText(
    query: String,
    limit: Int,
    afterCanonicalPath: String,
  ): List<OcrTextRecord> = emptyList()
  override suspend fun upsertOcrRecord(record: OcrTextRecord) = Unit
  override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
  override suspend fun deleteAll() = Unit
}

private class UnwiredEmbeddingIndexStore : EmbeddingIndexStore {
  override fun observeEmbeddingCount(): Flow<Int> = emptyFlow()
  override suspend fun getEmbeddingsForFile(canonicalPath: String): List<EmbeddingVectorRecord> = emptyList()
  override suspend fun getEmbeddingsByModality(modality: EmbeddingModality): List<EmbeddingVectorRecord> = emptyList()
  override suspend fun getAllEmbeddings(): List<EmbeddingVectorRecord> = emptyList()
  override suspend fun countEmbeddedFiles(): Int = 0
  override suspend fun replaceEmbeddingsForFile(
    canonicalPath: String,
    modality: EmbeddingModality,
    records: List<EmbeddingVectorRecord>,
  ) = Unit
  override suspend fun deleteByCanonicalPath(canonicalPath: String) = Unit
  override suspend fun deleteAll() = Unit
}

private class UnwiredIndexControlStore : IndexControlStore {
  override fun observeCheckpoint(): Flow<IndexCheckpointRecord?> = emptyFlow()
  override suspend fun getCheckpoint(): IndexCheckpointRecord? = null
  override suspend fun saveCheckpoint(record: IndexCheckpointRecord) = Unit
  override suspend fun clearCheckpoint() = Unit
  override fun observeExcludedFolders(): Flow<List<ExcludedFolderRecord>> = emptyFlow()
  override suspend fun getExcludedFolders(): List<ExcludedFolderRecord> = emptyList()
  override suspend fun addExcludedFolder(record: ExcludedFolderRecord) = Unit
  override suspend fun removeExcludedFolder(canonicalPath: String) = Unit
}
