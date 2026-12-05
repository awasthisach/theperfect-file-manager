package com.theperfect.core.storage.inventory

import com.theperfect.core.model.search.FileInventoryEnumerator
import com.theperfect.core.model.search.IndexScanPolicy
import com.theperfect.core.model.search.IndexSkipReason
import com.theperfect.core.model.search.IndexableMediaType
import com.theperfect.core.model.search.IndexedFileMetadata
import com.theperfect.core.model.search.InventoryEnumerationResult
import com.theperfect.core.model.search.SkippedFileRecord
import com.theperfect.core.model.search.StorageVolumeProvider
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Pure on-device filesystem inventory enumerator (Phase S1 — no ML, no network).
 *
 * Enforces:
 * - Internal storage + mounted removable SD card traversal via [StorageVolumeProvider].
 * - Unconditional vault root exclusion (vault items are never indexed in v1).
 * - Hidden/system folder skipping (dotfiles, `.android_secure`, `Android/data`, `Android/obb`, `Android/media`, `lost+found`).
 * - User-excluded folder skipping, symlink escape protection, and max file size cap (50 MB default).
 * - In-scope v1 file classification (JPEG/PNG/WebP images, PDFs, plain text, extractable documents).
 */
class LocalFileInventoryEnumerator(
  private val volumeProvider: StorageVolumeProvider,
) : FileInventoryEnumerator {

  override fun enumerate(
    policy: IndexScanPolicy,
    nowEpochMs: Long,
  ): InventoryEnumerationResult {
    val discovered = mutableListOf<IndexedFileMetadata>()
    val skipped = mutableListOf<SkippedFileRecord>()
    val mountedVolumeIds = linkedSetOf<String>()

    val normalizedVaultRoots = policy.vaultRootPaths
      .mapNotNull { canonicalPathOrNull(File(it)) }
      .toSet()
    val normalizedExcludedRoots = policy.excludedFolderPaths
      .mapNotNull { canonicalPathOrNull(File(it)) }
      .toSet()

    for (volume in volumeProvider.getVolumes()) {
      if (!volume.isMounted) {
        skipped.add(SkippedFileRecord(path = volume.rootCanonicalPath, reason = IndexSkipReason.VOLUME_UNMOUNTED))
        continue
      }

      val rootFile = File(volume.rootCanonicalPath)
      val rootCanonical = canonicalPathOrNull(rootFile)
      if (rootCanonical == null || !rootFile.exists() || !rootFile.isDirectory) {
        skipped.add(SkippedFileRecord(path = volume.rootCanonicalPath, reason = IndexSkipReason.VOLUME_UNMOUNTED))
        continue
      }

      mountedVolumeIds.add(volume.id)
      val visitedDirs = hashSetOf<String>()
      walkDirectory(
        directory = File(rootCanonical),
        volumeId = volume.id,
        volumeRootCanonical = rootCanonical,
        vaultRoots = normalizedVaultRoots,
        excludedRoots = normalizedExcludedRoots,
        maxFileSizeBytes = policy.maxFileSizeBytes,
        nowEpochMs = nowEpochMs,
        visitedDirs = visitedDirs,
        discovered = discovered,
        skipped = skipped,
      )
    }

    return InventoryEnumerationResult(
      discoveredFiles = discovered.sortedBy { it.canonicalPath },
      skippedFiles = skipped,
      mountedVolumeIds = mountedVolumeIds,
    )
  }

  private fun walkDirectory(
    directory: File,
    volumeId: String,
    volumeRootCanonical: String,
    vaultRoots: Set<String>,
    excludedRoots: Set<String>,
    maxFileSizeBytes: Long,
    nowEpochMs: Long,
    visitedDirs: MutableSet<String>,
    discovered: MutableList<IndexedFileMetadata>,
    skipped: MutableList<SkippedFileRecord>,
  ) {
    val dirCanonical = canonicalPathOrNull(directory)
    if (dirCanonical == null || !isWithinRoot(dirCanonical, volumeRootCanonical)) {
      skipped.add(SkippedFileRecord(path = directory.path, reason = IndexSkipReason.UNREADABLE_OR_SYMLINK_ESCAPE))
      return
    }
    if (!visitedDirs.add(dirCanonical)) {
      return
    }
    if (matchesAnyRoot(dirCanonical, vaultRoots)) {
      skipped.add(SkippedFileRecord(path = dirCanonical, reason = IndexSkipReason.VAULT_PATH))
      return
    }
    if (matchesAnyRoot(dirCanonical, excludedRoots)) {
      skipped.add(SkippedFileRecord(path = dirCanonical, reason = IndexSkipReason.EXCLUDED_FOLDER))
      return
    }
    if (dirCanonical != volumeRootCanonical && isHiddenOrSystemDirectory(dirCanonical, volumeRootCanonical, directory.name)) {
      skipped.add(SkippedFileRecord(path = dirCanonical, reason = IndexSkipReason.HIDDEN_OR_SYSTEM_PATH))
      return
    }

    val children = directory.listFiles() ?: run {
      skipped.add(SkippedFileRecord(path = dirCanonical, reason = IndexSkipReason.UNREADABLE_OR_SYMLINK_ESCAPE))
      return
    }

    for (child in children.sortedBy { it.name }) {
      val childCanonical = canonicalPathOrNull(child)
      if (childCanonical == null) {
        skipped.add(SkippedFileRecord(path = child.path, reason = IndexSkipReason.UNREADABLE_OR_SYMLINK_ESCAPE))
        continue
      }

      // Vault exclusion MUST run before symlink-root check so a symlink targeting the vault is explicitly labeled VAULT_PATH.
      if (matchesAnyRoot(childCanonical, vaultRoots) || isVaultDatabaseArtifact(child.name)) {
        skipped.add(SkippedFileRecord(path = childCanonical, reason = IndexSkipReason.VAULT_PATH))
        continue
      }

      if (!isWithinRoot(childCanonical, volumeRootCanonical)) {
        skipped.add(SkippedFileRecord(path = child.path, reason = IndexSkipReason.UNREADABLE_OR_SYMLINK_ESCAPE))
        continue
      }

      if (child.isDirectory) {
        walkDirectory(
          directory = child,
          volumeId = volumeId,
          volumeRootCanonical = volumeRootCanonical,
          vaultRoots = vaultRoots,
          excludedRoots = excludedRoots,
          maxFileSizeBytes = maxFileSizeBytes,
          nowEpochMs = nowEpochMs,
          visitedDirs = visitedDirs,
          discovered = discovered,
          skipped = skipped,
        )
      } else if (child.isFile) {
        inspectFile(
          file = child,
          canonicalPath = childCanonical,
          volumeId = volumeId,
          maxFileSizeBytes = maxFileSizeBytes,
          nowEpochMs = nowEpochMs,
          discovered = discovered,
          skipped = skipped,
        )
      }
    }
  }

  private fun inspectFile(
    file: File,
    canonicalPath: String,
    volumeId: String,
    maxFileSizeBytes: Long,
    nowEpochMs: Long,
    discovered: MutableList<IndexedFileMetadata>,
    skipped: MutableList<SkippedFileRecord>,
  ) {
    if (file.name.startsWith(".")) {
      skipped.add(SkippedFileRecord(path = canonicalPath, reason = IndexSkipReason.HIDDEN_OR_SYSTEM_PATH))
      return
    }
    if (!file.canRead()) {
      skipped.add(SkippedFileRecord(path = canonicalPath, reason = IndexSkipReason.UNREADABLE_OR_SYMLINK_ESCAPE))
      return
    }
    val sizeBytes = file.length()
    if (sizeBytes > maxFileSizeBytes) {
      skipped.add(SkippedFileRecord(path = canonicalPath, reason = IndexSkipReason.EXCEEDS_SIZE_LIMIT))
      return
    }

    val classification = classifyFile(file.name)
    if (classification == null) {
      skipped.add(SkippedFileRecord(path = canonicalPath, reason = IndexSkipReason.UNSUPPORTED_TYPE))
      return
    }

    discovered.add(
      IndexedFileMetadata(
        canonicalPath = canonicalPath,
        volumeId = volumeId,
        displayName = file.name,
        mimeType = classification.first,
        mediaType = classification.second,
        sizeBytes = sizeBytes,
        lastModifiedEpochMs = file.lastModified(),
        indexedAtEpochMs = nowEpochMs,
      )
    )
  }

  private fun isHiddenOrSystemDirectory(
    dirCanonical: String,
    volumeRootCanonical: String,
    dirName: String,
  ): Boolean {
    if (dirName.startsWith(".") || dirName.equals("lost+found", ignoreCase = true)) {
      return true
    }
    val relative = dirCanonical.removePrefix(volumeRootCanonical).trimStart(File.separatorChar)
    val normalizedRelative = relative.replace(File.separatorChar, '/').lowercase(Locale.ROOT)
    return SYSTEM_RELATIVE_PREFIXES.any { prefix ->
      normalizedRelative == prefix || normalizedRelative.startsWith("$prefix/")
    }
  }

  private fun isVaultDatabaseArtifact(fileName: String): Boolean {
    val lower = fileName.lowercase(Locale.ROOT)
    return lower == "the_perfect_vault.db" ||
      lower == "the_perfect_vault.db-wal" ||
      lower == "the_perfect_vault.db-shm"
  }

  private fun matchesAnyRoot(
    candidateCanonical: String,
    roots: Set<String>,
  ): Boolean = roots.any { root -> isWithinRoot(candidateCanonical, root) }

  private fun isWithinRoot(
    candidateCanonical: String,
    rootCanonical: String,
  ): Boolean {
    val cleanRoot = rootCanonical.trimEnd(File.separatorChar)
    return candidateCanonical == cleanRoot || candidateCanonical.startsWith("$cleanRoot${File.separatorChar}")
  }

  private fun canonicalPathOrNull(file: File): String? =
    try {
      file.canonicalPath
    } catch (_: IOException) {
      null
    }

  companion object {
    private val SYSTEM_RELATIVE_PREFIXES = setOf(
      "android/data",
      "android/obb",
      "android/media",
      ".android_secure",
    )

    private val EXTENSION_MAP: Map<String, Pair<String, IndexableMediaType>> = mapOf(
      "jpg" to ("image/jpeg" to IndexableMediaType.IMAGE),
      "jpeg" to ("image/jpeg" to IndexableMediaType.IMAGE),
      "png" to ("image/png" to IndexableMediaType.IMAGE),
      "webp" to ("image/webp" to IndexableMediaType.IMAGE),
      "pdf" to ("application/pdf" to IndexableMediaType.PDF),
      "txt" to ("text/plain" to IndexableMediaType.TEXT),
      "md" to ("text/markdown" to IndexableMediaType.TEXT),
      "csv" to ("text/csv" to IndexableMediaType.TEXT),
      "log" to ("text/plain" to IndexableMediaType.TEXT),
      "json" to ("application/json" to IndexableMediaType.TEXT),
      "xml" to ("application/xml" to IndexableMediaType.TEXT),
      "docx" to ("application/vnd.openxmlformats-officedocument.wordprocessingml.document" to IndexableMediaType.DOCUMENT),
      "odt" to ("application/vnd.oasis.opendocument.text" to IndexableMediaType.DOCUMENT),
      "rtf" to ("application/rtf" to IndexableMediaType.DOCUMENT),
      "html" to ("text/html" to IndexableMediaType.DOCUMENT),
      "htm" to ("text/html" to IndexableMediaType.DOCUMENT),
    )

    fun classifyFile(fileName: String): Pair<String, IndexableMediaType>? {
      val dotIndex = fileName.lastIndexOf('.')
      if (dotIndex <= 0 || dotIndex == fileName.lastIndex) return null
      val ext = fileName.substring(dotIndex + 1).lowercase(Locale.ROOT)
      return EXTENSION_MAP[ext]
    }
  }
}
