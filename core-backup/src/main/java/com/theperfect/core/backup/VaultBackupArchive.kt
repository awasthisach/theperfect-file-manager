package com.theperfect.core.backup

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** एक फ़ाइल जो archive में जाएगी। [name] relative और slash-separated होना चाहिए। */
data class BackupEntry(val name: String, val source: File)

/**
 * Vault backup के लिए सादा zip container। इसमें सिर्फ़ पहले से encrypted डेटा जाता है
 * (SQLCipher database, vault blobs, passphrase-wrapped envelope)। यह अपना कोई secret नहीं जोड़ता।
 * [write] दिए गए OutputStream को बंद कर देता है।
 */
object VaultBackupArchive {
  const val FORMAT_VERSION: Int = 1
  const val MANIFEST_NAME: String = "manifest.txt"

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

  /** Entries को [targetDir] में निकालता है। असुरक्षित नाम (zip-slip) रद्द होते हैं। */
  fun extract(input: InputStream, targetDir: File): List<File> {
    val extracted = mutableListOf<File>()
    ZipInputStream(input).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        if (!entry.isDirectory) {
          require(isSafeName(entry.name)) { "Unsafe entry name." }
          val dest = File(targetDir, entry.name)
          dest.parentFile?.mkdirs()
          dest.outputStream().use { zip.copyTo(it) }
          extracted.add(dest)
        }
        zip.closeEntry()
        entry = zip.nextEntry
      }
    }
    return extracted
  }

  internal fun isSafeName(name: String): Boolean =
    name.isNotEmpty() &&
      !name.startsWith("/") &&
      !name.contains('\\') &&
      name.split('/').none { it == ".." || it.isEmpty() }
}
