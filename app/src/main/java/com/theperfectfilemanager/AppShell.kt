package com.theperfectfilemanager

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.theperfect.core.model.search.AllFilesAccessGate
import com.theperfect.core.model.search.AllFilesAccessStatus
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
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.search.LocalFileSearchCoordinator
import com.theperfect.core.search.ResumableIndexController
import com.theperfect.feature.browser.BrowserScreen
import com.theperfect.feature.browser.BrowserUiViewModel
import com.theperfect.feature.search.SearchScreen
import com.theperfect.feature.search.SearchUiViewModel
import com.theperfect.feature.settings.PrivacyScreen
import com.theperfect.feature.settings.SettingsScreen
import com.theperfect.feature.settings.SettingsUiViewModel
import com.theperfect.feature.vault.BiometricAuthGateway
import com.theperfect.feature.vault.VaultUiViewModel
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

object AppShellRoutes {
  const val SEARCH: String = "search"
  const val BROWSER: String = "browser"
  const val VAULT: String = "vault"
  const val SETTINGS: String = "settings"
  const val PRIVACY: String = "privacy"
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
  BROWSER(
    route = AppShellRoutes.BROWSER,
    labelResId = R.string.nav_browser,
    icon = Icons.AutoMirrored.Filled.List,
  ),
  VAULT(
    route = AppShellRoutes.VAULT,
    labelResId = R.string.nav_vault,
    icon = Icons.Default.Lock,
  ),
  SETTINGS(
    route = AppShellRoutes.SETTINGS,
    labelResId = R.string.nav_settings,
    icon = Icons.Default.Settings,
  ),
}

@Composable
fun ThePerfectAppShell(
  appGraph: AppGraph,
  browserViewModel: BrowserUiViewModel,
  vaultViewModel: VaultUiViewModel<*>,
  modifier: Modifier = Modifier,
) {
  val navController = rememberNavController()
  val navBackStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = navBackStackEntry?.destination
  val scope = rememberCoroutineScope()
  val vaultState by appGraph.vaultSessionController.state.collectAsState()
  val vaultSessionGeneration by appGraph.vaultSessionController.sessionGeneration.collectAsState()
  val isVaultUnlocked = vaultState is VaultState.Unlocked
  val activeIndexViewModels = remember(appGraph, vaultSessionGeneration, isVaultUnlocked) {
    if (!isVaultUnlocked) {
      null
    } else {
      try {
        appGraph.vaultSessionController.withUnlockedSession { session ->
          val activeSearchViewModel = appGraph.createSearchViewModel(session = session)
          val activeSettingsViewModel = appGraph.createSettingsViewModel(
            session = session,
            onIndexMutated = { activeSearchViewModel.refreshStatus() },
            sharedIndexController = activeSearchViewModel.indexController,
          )
          ActiveIndexViewModels(
            search = activeSearchViewModel,
            settings = activeSettingsViewModel,
          )
        }
      } catch (_: VaultLockedException) {
        null
      }
    }
  }
  val searchViewModel = activeIndexViewModels?.search
    ?: remember(appGraph) { createUnwiredSearchViewModel() }
  val settingsViewModel = activeIndexViewModels?.settings
    ?: remember(appGraph) { appGraph.createSettingsViewModel(session = null) }

  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val vaultViewModelState by vaultViewModel.uiState.collectAsState()
  val biometricGateway: BiometricAuthGateway? = remember(context) {
    (context.findActivity() as? FragmentActivity)?.let { AndroidBiometricAuthGateway(it) }
  }
  val isVaultRouteActive = currentDestination?.route == AppShellRoutes.VAULT

  // FLAG_SECURE is app-wide while vault content can be shown: the Vault tab (locked or unlocked)
  // and any unlocked state, because the Browser tab also lists unlocked vault items.
  // Policy from VaultWindowSecurity.kt covers the Vault route and the unlocked Browser;
  // the unlocked check above keeps FLAG_SECURE on every route while the vault is open.
  val shouldSecureWindow = isVaultUnlocked || isVaultRouteActive ||
    shouldApplyWindowFlagSecure(
      currentRoute = currentDestination?.route,
      isVaultUnlocked = isVaultUnlocked,
      hasBrowserUnlockedVaultItems = false,
    )
  DisposableEffect(context, shouldSecureWindow) {
    val window = context.findActivity()?.window
    if (shouldSecureWindow) {
      window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
      window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    onDispose {
      window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
  }

  // Runs regardless of the active tab, so the Browser never keeps stale unlocked vault items
  // after the vault is locked from another tab.
  LaunchedEffect(vaultState, vaultViewModelState.vaultState, vaultViewModelState.items) {
    syncBrowserVaultVisibility(
      browserViewModel = browserViewModel,
      controllerState = vaultState,
      vaultUiState = vaultViewModelState,
    )
  }

  LaunchedEffect(appGraph) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
      appGraph.vaultBackupExportCoordinator.discardOrphans()
    }
  }

  // Idle auto-lock is enforced on resume from background, not only when the Vault tab is shown.
  DisposableEffect(lifecycleOwner, vaultViewModel) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> scope.launch { vaultViewModel.refreshState() }
        // Lock when the app leaves the foreground, and drop any decrypted preview (AUD-02 default).
        Lifecycle.Event.ON_STOP -> {
          vaultViewModel.closeItemPreview()
          scope.launch { vaultViewModel.lock() }
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    bottomBar = {
      NavigationBar(modifier = Modifier.testTag("app_bottom_nav")) {
        AppDestination.entries.forEach { destination ->
          val selected = currentDestination?.hierarchy?.any { it.route == destination.route } == true ||
            (destination == AppDestination.SETTINGS && currentDestination?.route == AppShellRoutes.PRIVACY)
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
          val context = LocalContext.current
          val lifecycleOwner = LocalLifecycleOwner.current
          val searchState by searchViewModel.uiState.collectAsState()

          LaunchedEffect(searchViewModel) {
            searchViewModel.refreshStatus()
          }

          DisposableEffect(lifecycleOwner, searchViewModel) {
            val observer = LifecycleEventObserver { _, event ->
              if (event == Lifecycle.Event.ON_RESUME) {
                searchViewModel.refreshAllFilesAccessStatus()
              }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
              lifecycleOwner.lifecycle.removeObserver(observer)
            }
          }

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
            onRequestAllFilesAccess = { launchManageAllFilesAccessSettings(context) },
            onRefreshAllFilesAccess = { searchViewModel.refreshAllFilesAccessStatus() },
          )
        }

        composable(route = AppShellRoutes.BROWSER) {
          BrowserDestination(
            browserViewModel = browserViewModel,
          )
        }

        composable(route = AppShellRoutes.VAULT) {
          VaultDestination(
            appGraph = appGraph,
            vaultViewModel = vaultViewModel,
            biometricGateway = biometricGateway,
          )
        }

        composable(route = AppShellRoutes.SETTINGS) {
          val settingsState by settingsViewModel.uiState.collectAsState()
          LaunchedEffect(settingsViewModel) {
            settingsViewModel.loadAutoLockTimeout()
            settingsViewModel.refreshExcludedFolders()
          }
          val backupSavedText = androidx.compose.ui.res.stringResource(com.theperfect.feature.settings.R.string.settings_backup_success)
          val backupFailedText = androidx.compose.ui.res.stringResource(com.theperfect.feature.settings.R.string.settings_backup_failed)
          val backupLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"),
          ) { uri ->
            scope.launch {
              if (uri == null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                  appGraph.vaultBackupExportCoordinator.discardPending()
                }
                return@launch
              }
              val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                appGraph.vaultBackupExportCoordinator.flushPendingTo {
                  context.contentResolver.openOutputStream(uri)
                }
              }
              val ok = result is VaultBackupExportCoordinator.FlushBackupResult.Saved
              android.widget.Toast.makeText(
                context,
                if (ok) backupSavedText else backupFailedText,
                android.widget.Toast.LENGTH_LONG,
              ).show()
            }
          }
          val onRestoreBackup = rememberVaultRestoreTrigger(
            restoreService = appGraph.vaultRestoreService,
            vaultViewModel = vaultViewModel,
          )
          SettingsScreen(
            state = settingsState,
            onSelectAutoLockTimeout = { timeout -> scope.launch { settingsViewModel.selectAutoLockTimeout(timeout) } },
            onDeleteEntireIndex = { scope.launch { settingsViewModel.deleteEntireIndex() } },
            onAddExcludedFolder = { path -> scope.launch { settingsViewModel.addExcludedFolder(path) } },
            onRemoveExcludedFolder = { path -> scope.launch { settingsViewModel.removeExcludedFolder(path) } },
            onCreateBackup = {
              scope.launch {
                val stageResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                  appGraph.vaultBackupExportCoordinator.stageBackup()
                }
                when (stageResult) {
                  VaultBackupExportCoordinator.StageBackupResult.Staged -> {
                    try {
                      backupLauncher.launch("the-perfect-backup.bin")
                    } catch (_: android.content.ActivityNotFoundException) {
                      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        appGraph.vaultBackupExportCoordinator.discardPending()
                      }
                      android.widget.Toast.makeText(
                        context,
                        backupFailedText,
                        android.widget.Toast.LENGTH_LONG,
                      ).show()
                    }
                  }
                  VaultBackupExportCoordinator.StageBackupResult.Busy -> Unit
                  is VaultBackupExportCoordinator.StageBackupResult.Failed -> {
                    val message = stageResult.error.message?.takeIf {
                      stageResult.error is com.theperfect.feature.vault.VaultBackupUnavailableException
                    } ?: backupFailedText
                    android.widget.Toast.makeText(
                      context,
                      message,
                      android.widget.Toast.LENGTH_LONG,
                    ).show()
                  }
                }
              }
            },
            onRestoreBackup = onRestoreBackup,
            onOpenPrivacy = {
              navController.navigate(AppShellRoutes.PRIVACY) {
                launchSingleTop = true
              }
            },
          )
        }

        composable(route = AppShellRoutes.PRIVACY) {
          PrivacyScreen(
            onNavigateBack = { navController.popBackStack() },
          )
        }
      }
    }
  }
}

private data class ActiveIndexViewModels(
  val search: SearchUiViewModel,
  val settings: SettingsUiViewModel,
)

@Composable
private fun BrowserDestination(
  browserViewModel: BrowserUiViewModel,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val browserState by browserViewModel.uiState.collectAsState()

  val safTreePickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocumentTree(),
  ) { pickedUri: Uri? ->
    if (pickedUri != null) {
      runCatching {
        context.contentResolver.takePersistableUriPermission(
          pickedUri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
      }
      scope.launch {
        browserViewModel.onSafFolderPicked(pickedUri.toString())
      }
    }
  }

  LaunchedEffect(browserViewModel) {
    browserViewModel.refreshAccessStatus()
  }

  DisposableEffect(lifecycleOwner, browserViewModel) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        scope.launch {
          browserViewModel.refreshAccessStatus()
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  BrowserScreen(
    state = browserState,
    onRequestAllFilesAccess = { launchManageAllFilesAccessSettings(context) },
    onRefreshAccessStatus = { scope.launch { browserViewModel.refreshAccessStatus() } },
    onPickSafFolder = { safTreePickerLauncher.launch(null) },
    onOpenVolume = { volume -> scope.launch { browserViewModel.openVolume(volume) } },
    onOpenSafGrant = { grant -> scope.launch { browserViewModel.openSafGrant(grant) } },
    onRemoveSafGrant = { uriString ->
      runCatching {
        context.contentResolver.releasePersistableUriPermission(
          uriString.toUri(),
          Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
      }
      scope.launch { browserViewModel.removeSafGrant(uriString) }
    },
    onOpenEntry = { entry -> scope.launch { browserViewModel.openEntry(entry) } },
    onNavigateToBreadcrumb = { index -> scope.launch { browserViewModel.navigateToBreadcrumb(index) } },
    onNavigateUp = { scope.launch { browserViewModel.navigateUp() } },
    onChangeSortSpec = browserViewModel::setSortSpec,
  )
}

@Composable
private fun VaultDestination(
  appGraph: AppGraph,
  vaultViewModel: VaultUiViewModel<*>,
  biometricGateway: BiometricAuthGateway?,
) {
  val context = LocalContext.current
  val wipeSuccessMessage = stringResource(R.string.vault_wipe_success)
  val wipeFailedMessage = stringResource(R.string.vault_wipe_failed)
  val scope = rememberCoroutineScope()
  val vaultState by vaultViewModel.uiState.collectAsState()

  // FLAG_SECURE is owned by ThePerfectAppShell so it also covers the Browser's vault section.
  // Here we only clear any open decrypted preview when leaving the Vault tab.
  DisposableEffect(vaultViewModel) {
    onDispose {
      vaultViewModel.closeItemPreview()
    }
  }

  LaunchedEffect(vaultViewModel) {
    vaultViewModel.refreshState()
  }

  VaultScreen(
    state = vaultState,
    onSetupPassphrase = { passphrase, confirm ->
      scope.launch { vaultViewModel.setupPassphrase(passphrase, confirm) }
    },
    onUnlockWithPassphrase = { passphrase ->
      scope.launch { vaultViewModel.unlockWithPassphrase(passphrase) }
    },
    onRefreshLockoutStatus = {
      scope.launch { vaultViewModel.refreshState() }
    },
    onLockVault = {
      scope.launch { vaultViewModel.lock() }
    },
    onAddEncryptedNote = { title, content ->
      scope.launch { vaultViewModel.addEncryptedNote(title, content) }
    },
    onOpenItem = { item ->
      scope.launch { vaultViewModel.openItemPreview(item) }
    },
    onDeleteItem = { item ->
      scope.launch { vaultViewModel.deleteItem(item) }
    },
    onUnlockWithBiometric = {
      biometricGateway?.let { gateway ->
        scope.launch { vaultViewModel.unlockWithBiometric(gateway) }
      }
    },
    onEnableBiometric = {
      biometricGateway?.let { gateway ->
        scope.launch { vaultViewModel.enableBiometricForUnlockedVault(gateway) }
      }
    },
    onClosePreview = vaultViewModel::closeItemPreview,
    onClearError = vaultViewModel::clearError,
    onWipeVault = {
      scope.launch {
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          appGraph.wipeVault()
        }
        val message = if (result is VaultWipeCoordinator.Result.Success) {
          wipeSuccessMessage
        } else {
          wipeFailedMessage
        }
        android.widget.Toast.makeText(
          context,
          message,
          android.widget.Toast.LENGTH_LONG,
        ).show()
      }
    },
  )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

private fun launchManageAllFilesAccessSettings(context: Context) {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
  val packageIntent = Intent(
    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
    Uri.fromParts("package", context.packageName, null),
  ).apply {
    if (context !is Activity) {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  }
  val launchedPackageIntent = runCatching {
    context.startActivity(packageIntent)
  }.isSuccess
  if (!launchedPackageIntent) {
    val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
      if (context !is Activity) {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    }
    runCatching { context.startActivity(fallbackIntent) }
  }
}

/**
 * Fallback [SearchUiViewModel] builder used when the four real encrypted Room index stores are
 * not yet available (for example, before Vault unlock supplies an open session in B2). Keeps
 * `isIndexStoreWired = false` so indexing controls remain honestly disabled.
 */
internal fun createUnwiredSearchViewModel(
  allFilesAccessGate: AllFilesAccessGate = AllFilesAccessGate { AllFilesAccessStatus.GRANTED },
): SearchUiViewModel {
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
    allFilesAccessGate = allFilesAccessGate,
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
