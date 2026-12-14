package com.theperfect.core.model.browser

/**
 * Active storage access mode for the File Browser, derived directly from [com.theperfect.core.model.search.AllFilesAccessGate].
 *
 * - [MANAGE_ALL_FILES]: API 30+ with `MANAGE_EXTERNAL_STORAGE` granted (S-2 personal use, OD-20).
 * - [ALL_FILES_PERMISSION_REQUIRED]: API 30+ before `MANAGE_EXTERNAL_STORAGE` is granted.
 * - [SAF_FALLBACK]: API 26-29 where `MANAGE_EXTERNAL_STORAGE` does not exist; uses SAF folder picker
 *   (`ACTION_OPEN_DOCUMENT_TREE`) with zero fallback to legacy storage permissions.
 */
enum class BrowserAccessMode {
  MANAGE_ALL_FILES,
  ALL_FILES_PERMISSION_REQUIRED,
  SAF_FALLBACK,
}

enum class BrowserSource {
  DIRECT_VOLUME,
  SAF_TREE,
}

enum class BrowserSortField {
  NAME,
  DATE_MODIFIED,
  SIZE,
}

enum class BrowserSortDirection {
  ASCENDING,
  DESCENDING,
}

data class BrowserSortSpec(
  val field: BrowserSortField = BrowserSortField.NAME,
  val direction: BrowserSortDirection = BrowserSortDirection.ASCENDING,
)

/**
 * Persisted SAF folder tree grant chosen via `ACTION_OPEN_DOCUMENT_TREE` (API 26-29 SAF fallback).
 */
data class SafTreeGrant(
  val treeUriString: String,
  val displayLabel: String,
  val grantedAtEpochMs: Long,
)

/**
 * Single directory or file entry shown in the File Browser.
 */
data class BrowserEntry(
  val id: String,
  val displayName: String,
  val isDirectory: Boolean,
  val mimeType: String,
  val sizeBytes: Long?,
  val lastModifiedEpochMs: Long?,
  val source: BrowserSource,
  val pathOrUri: String,
  val treeUriString: String? = null,
  val documentId: String? = null,
)

/**
 * Navigation breadcrumb item inside either a direct storage volume or a granted SAF folder tree.
 */
data class BrowserBreadcrumb(
  val id: String,
  val label: String,
)

/**
 * Direct filesystem directory lister used ONLY on API 30+ when `MANAGE_EXTERNAL_STORAGE` is granted.
 */
fun interface DirectDirectoryBrowser {
  fun listDirectory(
    directoryPath: String,
    excludedRootPaths: Set<String>,
  ): List<BrowserEntry>
}

/**
 * SAF tree gateway used on API 26-29 (`BrowserAccessMode.SAF_FALLBACK`).
 */
interface SafTreeBrowser {
  fun resolveRootDocumentId(treeUriString: String): String?

  fun resolveTreeLabel(treeUriString: String): String

  fun listChildDocuments(
    treeUriString: String,
    parentDocumentId: String,
  ): List<BrowserEntry>

  fun reconcilePersistedGrantUris(savedGrants: List<SafTreeGrant>): List<SafTreeGrant> = savedGrants
}

/**
 * App-private persistence for SAF folder tree grants.
 */
interface SafTreeGrantStore {
  fun readGrants(): List<SafTreeGrant>

  fun saveGrant(grant: SafTreeGrant)

  fun removeGrant(treeUriString: String)
}
