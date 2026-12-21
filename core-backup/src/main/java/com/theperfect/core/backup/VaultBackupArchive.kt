package com.theperfect.core.backup

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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
) {
  init {
    require(maxEntries > 0) { "maxEntries must be positive." }
    require(maxEntryBytes > 0L) { "maxEntryBytes must be positive." }
    require(maxTotalBytes >= maxEntryBytes) { "maxTotalBytes must be >= maxEntryBytes." }
    require(maxDepth > 0) { "maxDepth must be positive." }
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
   * count होती हैं; path, depth, duplicate और streaming byte limits लागू हैं।
   * विफलता पर केवल इस extraction द्वारा बनाई गई files/directories हटाई जाती हैं।
   */
  fun extract(
    input: InputStream,
    targetDir: File,
    limits: ArchiveExtractLimits = ArchiveExtractLimits(),
  ): List<File> {
    require(targetDir.isDirectory || targetDir.mkdirs()) { "Could not create extraction directory." }
    val canonicalRoot = targetDir.canonicalFile
    val rootPrefix = canonicalRoot.path + File.separator
    val extractedFiles = mutableListOf<File>()
    val createdDirectories = mutableListOf<File>()
    val seenNormalized = mutableSetOf<String>()
    var entryCount = 0
    var totalBytes = 0L
    val buffer = ByteArray(COPY_BUFFER_BYTES)

    fun ensureDirectory(directory: File) {
      val canonical = directory.canonicalFile
      require(canonical == canonicalRoot || canonical.path.startsWith(rootPrefix)) {
        "Archive directory escapes target directory."
      }
      if (canonical.exists()) {
        require(canonical.isDirectory) { "Archive parent is not a directory." }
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
          require(isSafeName(normalizedName)) { "Unsafe entry name." }
          val segments = normalizedName.split('/')
          require(segments.size <= limits.maxDepth) { "Entry directory depth exceeds limit." }
          val normalizedKey = normalizedName.lowercase(java.util.Locale.ROOT)
          require(seenNormalized.add(normalizedKey)) { "Duplicate archive entry." }

          val dest = File(canonicalRoot, normalizedName).canonicalFile
          require(dest.path.startsWith(rootPrefix)) { "Archive entry escapes target directory." }

          if (entry.isDirectory) {
            val extraByte = zip.read()
            require(extraByte == -1) { "Directory entries must not contain data." }
            ensureDirectory(dest)
          } else {
            val parent = dest.parentFile ?: throw IOException("Archive file has no parent.")
            ensureDirectory(parent)
            require(!dest.exists()) { "Archive entry would overwrite an existing path." }
            require(dest.createNewFile()) { "Could not create extracted file." }
            extractedFiles += dest

            var entryBytes = 0L
            dest.outputStream().use { out ->
              while (true) {
                val read = zip.read(buffer)
                if (read == -1) break
                entryBytes += read.toLong()
                totalBytes += read.toLong()
                require(entryBytes <= limits.maxEntryBytes) { "Archive entry exceeds size limit." }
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

  internal fun isSafeName(name: String): Boolean =
    name.isNotEmpty() &&
      !name.startsWith("/") &&
      !name.contains('\\') &&
      name.split('/').none { it == ".." || it == "." || it.isEmpty() }
}
