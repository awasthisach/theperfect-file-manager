package com.theperfect.feature.settings

/**
 * Typed feedback banner shown after a Settings action completes.
 */
sealed interface SettingsStatusMessage {
  data class AutoLockUpdated(
    val minutes: Int,
    val lockedImmediately: Boolean,
  ) : SettingsStatusMessage

  data object EntireIndexDeleted : SettingsStatusMessage

  data class ExcludedFolderAdded(
    val folderPath: String,
  ) : SettingsStatusMessage

  data class ExcludedFolderRemoved(
    val folderPath: String,
  ) : SettingsStatusMessage
}

/**
 * Immutable UI state for [SettingsScreen].
 */
data class SettingsUiState(
  val selectedAutoLockTimeout: VaultAutoLockTimeout = VaultAutoLockTimeout.DEFAULT,
  val excludedFolders: List<String> = emptyList(),
  val isIndexStoreWired: Boolean = false,
  val isIndexBusy: Boolean = false,
  val statusMessage: SettingsStatusMessage? = null,
  val errorMessage: String? = null,
) {
  val isIndexMaintenanceEnabled: Boolean
    get() = isIndexStoreWired && !isIndexBusy
}
