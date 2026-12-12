package com.theperfect.core.model.search

/**
 * Runtime status of all-files storage access (`MANAGE_EXTERNAL_STORAGE`, S-2 personal use, OD-20).
 *
 * - [GRANTED]: API 30+ and `Environment.isExternalStorageManager()` returned `true`.
 * - [REQUIRED]: API 30+ and all-files access has not been granted yet.
 * - [NOT_SUPPORTED]: API 26-29 where `MANAGE_EXTERNAL_STORAGE` does not exist; legacy storage
 *   permissions are intentionally not used as a fallback (SAF fallback applies).
 */
enum class AllFilesAccessStatus {
  GRANTED,
  REQUIRED,
  NOT_SUPPORTED,
}

/**
 * Read-only gate reporting the current runtime all-files storage access state.
 */
fun interface AllFilesAccessGate {
  fun currentStatus(): AllFilesAccessStatus
}
