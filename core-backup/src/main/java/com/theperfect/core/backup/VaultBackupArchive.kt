package com.theperfect.core.backup

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** एक फ़ाइल जो archive में जाएगी। [name] relative और slash-separated होना चाहिए। */
data class BackupEntry(val name: String, val source: File)

/**
 * Extraction safety bounds for [VaultBackupArchive.extract] to prevent zip-bomb / disk exhaustion.
 */
data class ArchiveExtractLimits(
  val maxEntries: Int = 10_000,
  val maxEntryBytes: Long = 512L * 1024L * 1024L,
  val maxTotalBytes: Long = 2L * 1024L * 1024L * 1024L,
  val maxDepth: Int = 16,
  val maxManifestBytes: Long = 4L * 1024L,
  val maxEnvelopeBytes: Long = 16L * 1024L,
) {
  init {
    require(maxEntries > 0) { "maxEntries must be positive." }
    require(maxEntryBytes > 0L) { "maxEntryBytes must be positive." }
    require(maxTotalBytes >= maxEntryBytes) { "maxTotalBytes must be >= maxEntryBytes." }
    require(maxDepth > 0) { "maxDepth must be positive." }
    require(maxManifestBytes > 0L) { "maxManifestBytes must be positive." }
    require(maxEnvelopeBytes > 0L) { "maxEnvelopeBytes must be positive." }
  }
}

/**
 * Vault backup के लिए सादा zip container। इसमें सिर्फ़ पहले से encrypted डेटा जाता है
 * (SQLCipher database, vault blobs, passphrase-wrapped envelope)। यह अपना कोई secret नहीं जोड़ता।
 * [write] दिए गए OutputStream को बंद कर देता है।
 */
object VaultBackupArchive {
  const val FORMAT_VERSION: Int = 1
  const val MANIFEST_NAME: String = "manifest.txt"
  const val ENVELOPE_ENTRY_NAME: String = "keys/key_envelopes.properties"
  private const val COPY_BUFFER_BYTES: Int = 8 * 1024

  fun write(out: OutputStream, entries: List<BackupEntry>) {
    require(entries.none { it.name == MANIFEST_NAME }) { "Reserved entry name." }
    ZipOutputStream(out).use { zip ->
      zip.putNextEntry(ZipEntry(MANIFEST_NAME))
      zip.write("format_version=$FORMAT_VERSION\n".toByteArray(Charsets.UTF_8))
      zip.closeEntry()
      for (entry in entries) {
        require(isSafeName(entry.name)) { "Unsafe entry name." }
        require(entry.source.isFile) { "Missing source file." }
        zip.putNextEntry(ZipEntry(entry.name))
        entry.source.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
      }
    }
  }

  /**
   * Entries को [targetDir] में सुरक्षित रूप से निकालता है। सभी entries (directories सहित)
   * count होती हैं; path, symlink, depth, duplicate और streaming byte limits लागू हैं।
   * विफलता पर केवल इस extraction द्वारा बनाई गई files/directories हटाई जाती हैं।
   */
  fun extract(
    input: InputStream,
    targetDir: File,
    limits: ArchiveExtractLimits = ArchiveExtractLimits(),
  ): List<File> {
    require(targetDir.isDirectory || targetDir.mkdirs()) { "Could not create extraction directory." }
    val canonicalRoot = targetDir.canonicalFile
    val canonicalRootPath = canonicalRoot.toPath().normalize()
    val rootPrefix = canonicalRoot.canonicalPath + File.separator
    val extractedFiles = mutableListOf<File>()
    val createdDirectories = mutableListOf<File>()
    val seenNormalized = mutableSetOf<String>()
    var entryCount = 0
    var totalBytes = 0L
    val buffer = ByteArray(COPY_BUFFER_BYTES)

    fun rejectSymlinkSegments(segments: List<String>) {
      var current = canonicalRootPath
      for (segment in segments) {
        current = current.resolve(segment)
        if (Files.isSymbolicLink(current)) {
          throw IllegalArgumentException("Archive entry traverses a symbolic link.")
        }
      }
    }

    fun ensureDirectory(directory: File) {
      val canonical = directory.canonicalFile
      val canonicalPath = canonical.toPath().normalize()
      if (canonicalPath != canonicalRootPath &&
        (!canonicalPath.startsWith(canonicalRootPath) || !canonical.canonicalPath.startsWith(rootPrefix))
      ) {
        throw IllegalArgumentException("Archive directory escapes target directory.")
      }
      if (Files.isSymbolicLink(directory.toPath())) {
        throw IllegalArgumentException("Archive directory is a symbolic link.")
      }
      if (canonical.exists()) {
        if (!canonical.isDirectory) {
          throw IllegalArgumentException("Archive parent is not a directory.")
        }
        return
      }
      val parent = canonical.parentFile ?: throw IOException("Directory has no parent.")
      ensureDirectory(parent)
      if (!canonical.mkdir() && !canonical.isDirectory) {
        throw IOException("Could not create archive directory.")
      }
      createdDirectories += canonical
    }

    try {
      ZipInputStream(input).use { zip ->
        var entry = zip.nextEntry
        while (entry != null) {
          entryCount += 1
          require(entryCount <= limits.maxEntries) { "Archive entry count exceeds limit." }

          val rawName = entry.name
          val normalizedName = if (entry.isDirectory && rawName.endsWith("/")) {
            rawName.dropLast(1)
          } else {
            rawName
          }
          if (!isSafeName(normalizedName)) {
            throw IllegalArgumentException("Unsafe entry name.")
          }
          val segments = normalizedName.split('/')
          if (segments.size > limits.maxDepth) {
            throw IllegalArgumentException("Entry directory depth exceeds limit.")
          }
          val normalizedKey = normalizedName.lowercase(Locale.ROOT)
          if (!seenNormalized.add(normalizedKey)) {
            throw IllegalArgumentException("Duplicate archive entry.")
          }

          val rawFile = File(canonicalRoot, normalizedName)
          val normalizedPath = rawFile.toPath().normalize()
          if (!normalizedPath.startsWith(canonicalRootPath) || normalizedPath == canonicalRootPath) {
            throw IllegalArgumentException("Archive entry escapes target directory.")
          }
          rejectSymlinkSegments(segments)

          val dest = rawFile.canonicalFile
          if (!dest.toPath().normalize().startsWith(canonicalRootPath) ||
            !dest.canonicalPath.startsWith(rootPrefix)
          ) {
            throw IllegalArgumentException("Archive entry escapes target directory.")
          }

          if (entry.isDirectory) {
            val extraByte = zip.read()
            require(extraByte == -1) { "Directory entries must not contain data." }
            ensureDirectory(dest)
          } else {
            val parent = dest.parentFile ?: throw IOException("Archive file has no parent.")
            ensureDirectory(parent)
            if (Files.isSymbolicLink(dest.toPath())) {
              throw IllegalArgumentException("Archive entry targets a symbolic link.")
            }
            val outputStream = try {
              Files.newOutputStream(
                dest.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
              )
            } catch (e: FileAlreadyExistsException) {
              throw IllegalArgumentException("Archive entry would overwrite an existing path.", e)
            }
            extractedFiles += dest

            val entryLimit = when (normalizedKey) {
              MANIFEST_NAME -> minOf(limits.maxManifestBytes, limits.maxEntryBytes)
              ENVELOPE_ENTRY_NAME -> minOf(limits.maxEnvelopeBytes, limits.maxEntryBytes)
              else -> limits.maxEntryBytes
            }
            var entryBytes = 0L
            outputStream.use { out ->
              while (true) {
                val read = zip.read(buffer)
                if (read == -1) break
                entryBytes += read.toLong()
                totalBytes += read.toLong()
                require(entryBytes <= entryLimit) { "Archive entry exceeds size limit." }
                require(totalBytes <= limits.maxTotalBytes) { "Archive total size exceeds limit." }
                out.write(buffer, 0, read)
              }
            }
          }
          zip.closeEntry()
          entry = zip.nextEntry
        }
      }
      return extractedFiles
    } catch (e: Exception) {
      extractedFiles.asReversed().forEach { it.delete() }
      createdDirectories.asReversed().forEach { it.delete() }
      throw e
    }
  }

  internal fun isSafeName(name: String): Boolean {
    if (name.isEmpty()) return false
    if (name.startsWith("/") || name.contains('\\')) return false
    if (name.any { it.code < 0x20 || it == '\u007f' }) return false
    if (name.length >= 2 && name[1] == ':' && name[0].isLetter()) return false
    return name.split('/').none { it == ".." || it == "." || it.isEmpty() }
  }
}
