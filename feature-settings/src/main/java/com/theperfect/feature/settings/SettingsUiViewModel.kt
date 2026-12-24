package com.theperfect.feature.settings

import com.theperfect.core.search.ResumableIndexController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Pure Kotlin ViewModel/controller for Item B4 Settings & Privacy.
 *
 * Uses manual constructor injection (OD-02, zero Hilt) and exposes a single [StateFlow]
 * testable directly on the JVM with real or fake stores.
 */
class SettingsUiViewModel(
  private val preferenceStore: SettingsPreferenceStore,
  private val onApplyVaultIdleTimeoutMs: (Long) -> Boolean,
  private val indexController: ResumableIndexController? = null,
  private val isIndexStoreWired: Boolean = indexController != null,
  private val clockEpochMs: () -> Long = System::currentTimeMillis,
  private val onIndexMutated: suspend () -> Unit = {},
) {
  private val _uiState = MutableStateFlow(
    SettingsUiState(
      selectedAutoLockTimeout = VaultAutoLockTimeout.DEFAULT,
      isIndexStoreWired = isIndexStoreWired && indexController != null,
    )
  )
  val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

  suspend fun loadAutoLockTimeout() {
    val saved = try {
      withContext(Dispatchers.IO) { preferenceStore.readAutoLockTimeout() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      return
    }
    _uiState.update { it.copy(selectedAutoLockTimeout = saved) }
  }

  suspend fun selectAutoLockTimeout(timeout: VaultAutoLockTimeout) {
    try {
      withContext(Dispatchers.IO) { preferenceStore.writeAutoLockTimeout(timeout) }
      val lockedImmediately = onApplyVaultIdleTimeoutMs(timeout.toMillis())
      _uiState.update {
        it.copy(
          selectedAutoLockTimeout = timeout,
          statusMessage = SettingsStatusMessage.AutoLockUpdated(
            minutes = timeout.minutes,
            lockedImmediately = lockedImmediately,
          ),
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          statusMessage = null,
          errorMessage = e.message ?: "Unable to save auto-lock timeout.",
        )
      }
    }
  }

  suspend fun refreshExcludedFolders() {
    val controller = indexController
    if (!isIndexStoreWired || controller == null) {
      _uiState.update { it.copy(excludedFolders = emptyList()) }
      return
    }
    try {
      val folders = controller.getExcludedFolders().map { it.canonicalPath }
      _uiState.update {
        it.copy(
          excludedFolders = folders,
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          errorMessage = e.message ?: "Unable to read excluded folders.",
        )
      }
    }
  }

  suspend fun addExcludedFolder(folderPath: String) {
    val controller = indexController
    if (!isIndexStoreWired || controller == null) return
    val trimmed = folderPath.trim()
    if (trimmed.isEmpty()) {
      _uiState.update {
        it.copy(
          statusMessage = null,
          errorMessage = "Folder path cannot be empty.",
        )
      }
      return
    }

    _uiState.update { it.copy(isIndexBusy = true, errorMessage = null, statusMessage = null) }
    try {
      controller.addExcludedFolder(folderPath = trimmed, nowEpochMs = clockEpochMs())
      val folders = controller.getExcludedFolders().map { it.canonicalPath }
      onIndexMutated()
      _uiState.update {
        it.copy(
          excludedFolders = folders,
          isIndexBusy = false,
          statusMessage = SettingsStatusMessage.ExcludedFolderAdded(trimmed),
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isIndexBusy = false,
          statusMessage = null,
          errorMessage = e.message ?: "Unable to add excluded folder.",
        )
      }
    } finally {
      _uiState.update { it.copy(isIndexBusy = false) }
    }
  }

  suspend fun removeExcludedFolder(folderPath: String) {
    val controller = indexController
    if (!isIndexStoreWired || controller == null) return

    _uiState.update { it.copy(isIndexBusy = true, errorMessage = null, statusMessage = null) }
    try {
      controller.removeExcludedFolder(folderPath)
      val folders = controller.getExcludedFolders().map { it.canonicalPath }
      onIndexMutated()
      _uiState.update {
        it.copy(
          excludedFolders = folders,
          isIndexBusy = false,
          statusMessage = SettingsStatusMessage.ExcludedFolderRemoved(folderPath),
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isIndexBusy = false,
          statusMessage = null,
          errorMessage = e.message ?: "Unable to remove excluded folder.",
        )
      }
    } finally {
      _uiState.update { it.copy(isIndexBusy = false) }
    }
  }

  suspend fun deleteEntireIndex() {
    val controller = indexController
    if (!isIndexStoreWired || controller == null) return

    _uiState.update { it.copy(isIndexBusy = true, errorMessage = null, statusMessage = null) }
    try {
      controller.deleteEntireIndex()
      onIndexMutated()
      _uiState.update {
        it.copy(
          isIndexBusy = false,
          statusMessage = SettingsStatusMessage.EntireIndexDeleted,
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          isIndexBusy = false,
          statusMessage = null,
          errorMessage = e.message ?: "Unable to delete local index.",
        )
      }
    } finally {
      _uiState.update { it.copy(isIndexBusy = false) }
    }
  }

  fun clearFeedback() {
    _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
  }
}
