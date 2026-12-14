package com.theperfect.feature.browser

import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.browser.BrowserAccessMode
import com.theperfect.core.model.browser.BrowserBreadcrumb
import com.theperfect.core.model.browser.BrowserEntry
import com.theperfect.core.model.browser.BrowserSortSpec
import com.theperfect.core.model.browser.SafTreeGrant
import com.theperfect.core.model.search.AllFilesAccessStatus
import com.theperfect.core.model.search.StorageVolumeDescriptor

/**
 * Immutable UI state for [BrowserScreen] (Item B3).
 *
 * - [accessMode] is derived strictly from [AllFilesAccessStatus]:
 *   - `GRANTED` (API 30+) -> [BrowserAccessMode.MANAGE_ALL_FILES]
 *   - `REQUIRED` (API 30+) -> [BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED]
 *   - `NOT_SUPPORTED` (API 26-29) -> [BrowserAccessMode.SAF_FALLBACK]
 * - [unlockedVaultItems] is ALWAYS empty whenever [isVaultUnlocked] is `false`.
 */
data class BrowserUiState(
  val allFilesAccessStatus: AllFilesAccessStatus = AllFilesAccessStatus.REQUIRED,
  val accessMode: BrowserAccessMode = BrowserAccessMode.ALL_FILES_PERMISSION_REQUIRED,
  val volumes: List<StorageVolumeDescriptor> = emptyList(),
  val safGrants: List<SafTreeGrant> = emptyList(),
  val activeSafTreeUri: String? = null,
  val breadcrumbs: List<BrowserBreadcrumb> = emptyList(),
  val entries: List<BrowserEntry> = emptyList(),
  val sortSpec: BrowserSortSpec = BrowserSortSpec(),
  val isLoading: Boolean = false,
  val errorMessage: String? = null,
  val isVaultUnlocked: Boolean = false,
  val unlockedVaultItems: List<VaultItemRecord> = emptyList(),
) {
  val isInsideFolder: Boolean
    get() = breadcrumbs.isNotEmpty()
}
