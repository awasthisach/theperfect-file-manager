package com.theperfect.core.storage.browser

/**
 * Pure-Kotlin validator for SAF `content://` URIs (zero Android framework dependency, JVM-testable).
 */
object SafUriValidator {
  private const val CONTENT_SCHEME_PREFIX = "content://"

  fun isValidContentUri(uriString: String?): Boolean {
    if (uriString.isNullOrBlank()) return false
    val trimmed = uriString.trim()
    if (!trimmed.startsWith(CONTENT_SCHEME_PREFIX, ignoreCase = false)) return false
    if (trimmed.length <= CONTENT_SCHEME_PREFIX.length) return false
    val afterScheme = trimmed.substring(CONTENT_SCHEME_PREFIX.length)
    val slashIdx = afterScheme.indexOf('/')
    val authority = if (slashIdx >= 0) afterScheme.substring(0, slashIdx) else afterScheme
    if (authority.isBlank() || authority.any { it.isWhitespace() }) return false
    if (trimmed.contains('\u0000') || trimmed.contains('\n') || trimmed.contains('\r')) return false
    return true
  }

  fun deriveFallbackLabel(treeUriString: String): String {
    val trimmed = treeUriString.trim().trimEnd('/')
    val lastSegment = trimmed.substringAfterLast('/', missingDelimiterValue = "")
    val decoded = lastSegment
      .replace("%2F", "/", ignoreCase = true)
      .replace("%3A", ":", ignoreCase = true)
      .replace("%20", " ", ignoreCase = true)
    val leaf = decoded.substringAfterLast(':', missingDelimiterValue = decoded)
      .substringAfterLast('/', missingDelimiterValue = decoded)
      .trim()
    return leaf.ifEmpty { "Selected Folder" }
  }
}
