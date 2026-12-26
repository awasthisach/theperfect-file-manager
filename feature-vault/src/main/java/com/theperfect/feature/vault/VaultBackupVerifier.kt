package com.theperfect.feature.vault

import com.theperfect.core.backup.VaultBackupArchive
import com.theperfect.core.data.db.SnapshotBlobRef
import com.theperfect.core.data.db.SnapshotInspection
import com.theperfect.core.model.security.VaultTamperException
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.VaultBackupKeyUnwrapper
import com.theperfect.core.security.VaultBlobCipher
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Arrays
import java.util.Locale

class VaultBackupRestoreException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Backup को staging में खोलकर जाँचता है: manifest format version, passphrase से DB/blob keys,
 * snapshot का integrity, और हर expected blob का AEAD authentication + SHA-256 + size सत्यापन।
 * live vault, live Keystore और live envelope को नहीं छूता। Passphrase और keys काम के बाद मिटाए जाते हैं।
 */
internal class VaultBackupVerifier(
  private val unwrapper: VaultBackupKeyUnwrapper = VaultBackupKeyUnwrapper(),
  private val blobCipher: VaultBlobCipher = VaultBlobCipher(),
  private val snapshotInspector: (File, ByteArray) -> SnapshotInspection,
) {
  data class Verified(val snapshot: File, val blobsDir: File, val blobCount: Int)

  fun verify(input: InputStream, stagingDir: File, passphrase: CharArray): Verified {
    try {
      require(stagingDir.list().isNullOrEmpty()) { "Staging directory must be empty." }
      stagingDir.mkdirs()
      VaultBackupArchive.extract(input, stagingDir)
      validateArchiveLayout(stagingDir)
      val manifestFile = File(stagingDir, VaultBackupArchive.MANIFEST_NAME)
      validateManifest(manifestFile)
      val snapshot = File(stagingDir, "db/vault_snapshot.db")
      val envelopeFile = File(stagingDir, "keys/key_envelopes.properties")
      if (!Files.isRegularFile(snapshot.toPath(), LinkOption.NOFOLLOW_LINKS) ||
        !Files.isRegularFile(envelopeFile.toPath(), LinkOption.NOFOLLOW_LINKS)
      ) {
        throw VaultBackupRestoreException("Backup में ज़रूरी फ़ाइलें नहीं हैं।")
      }
      if (Files.size(envelopeFile.toPath()) > MAX_ENVELOPE_BYTES) {
        throw VaultBackupRestoreException("Backup key envelope exceeds maximum allowed size.")
      }
      val wrapped = FileVaultKeyEnvelopeStore(envelopeFile).read()?.passphraseWrappedDek
        ?: throw VaultBackupRestoreException("Backup में passphrase envelope नहीं है।")
      val blobsDir = File(stagingDir, "blobs")
      val verifiedCount = unwrapper.unwrapKeys(passphrase, wrapped).use { keys ->
        val inspection = snapshotInspector(snapshot, keys.databaseKey)
        if (!inspection.integrityOk) {
          throw VaultBackupRestoreException("Backup का snapshot नहीं खुला। फ़ाइल या passphrase जाँचें।")
        }
        verifyAllBlobs(
          blobsDir = blobsDir,
          expectedBlobs = inspection.expectedBlobs,
          blobKey = keys.fileBlobKey,
        )
      }
      return Verified(snapshot, blobsDir, verifiedCount)
    } finally {
      Arrays.fill(passphrase, '\u0000')
    }
  }

  private fun validateArchiveLayout(stagingDir: File) {
    val topEntries = stagingDir.listFiles()
      ?: throw VaultBackupRestoreException("Backup staging directory could not be read.")
    val allowedTop = setOf(VaultBackupArchive.MANIFEST_NAME, "db", "keys", "blobs")
    for (entry in topEntries) {
      val path = entry.toPath()
      if (Files.isSymbolicLink(path) || entry.name !in allowedTop) {
        throw VaultBackupRestoreException("Backup में अनपेक्षित फ़ाइल या फ़ोल्डर मिला।")
      }
      when (entry.name) {
        VaultBackupArchive.MANIFEST_NAME -> {
          if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw VaultBackupRestoreException("Backup manifest invalid.")
          }
        }
        "db" -> validateSingleRegularFileDir(entry, "vault_snapshot.db")
        "keys" -> validateSingleRegularFileDir(entry, "key_envelopes.properties")
        "blobs" -> {
          if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw VaultBackupRestoreException("Backup में असुरक्षित blob directory मिला।")
          }
        }
      }
    }
  }

  private fun validateSingleRegularFileDir(dir: File, expectedFileName: String) {
    val dirPath = dir.toPath()
    if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
      throw VaultBackupRestoreException("Backup में ज़रूरी फ़ोल्डर अवैध है।")
    }
    val children = dir.listFiles()
      ?: throw VaultBackupRestoreException("Backup फ़ोल्डर पढ़ा नहीं जा सका।")
    if (children.size != 1) {
      throw VaultBackupRestoreException("Backup में अनपेक्षित अतिरिक्त फ़ाइलें मिलीं।")
    }
    val child = children[0]
    val childPath = child.toPath()
    if (child.name != expectedFileName || !Files.isRegularFile(childPath, LinkOption.NOFOLLOW_LINKS)) {
      throw VaultBackupRestoreException("Backup में अनपेक्षित या असुरक्षित फ़ाइल मिली।")
    }
  }

  private fun validateManifest(manifestFile: File) {
    if (!Files.isRegularFile(manifestFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
      throw VaultBackupRestoreException("Backup manifest missing or invalid.")
    }
    val bytes = try {
      Files.newInputStream(manifestFile.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
        val buffer = ByteArray(MAX_MANIFEST_BYTES + 1)
        var total = 0
        while (total < buffer.size) {
          val read = input.read(buffer, total, buffer.size - total)
          if (read == -1) break
          total += read
        }
        if (total > MAX_MANIFEST_BYTES) {
          throw VaultBackupRestoreException("Backup manifest exceeds maximum allowed size.")
        }
        buffer.copyOf(total)
      }
    } catch (e: VaultBackupRestoreException) {
      throw e
    } catch (e: Exception) {
      throw VaultBackupRestoreException("Backup manifest could not be parsed.", e)
    }
    val lines = bytes.toString(Charsets.UTF_8)
      .split(Regex("\\r?\\n"))
      .filter { it.isNotEmpty() }
    val expected = "$KEY_FORMAT_VERSION=${VaultBackupArchive.FORMAT_VERSION}"
    if (lines.size != 1 || lines[0] != expected) {
      throw VaultBackupRestoreException("Unsupported backup format version.")
    }
  }

  private fun verifyAllBlobs(
    blobsDir: File,
    expectedBlobs: List<SnapshotBlobRef>,
    blobKey: ByteArray,
  ): Int {
    val actualPaths = if (blobsDir.exists() || Files.isSymbolicLink(blobsDir.toPath())) {
      if (Files.isSymbolicLink(blobsDir.toPath()) || !blobsDir.isDirectory) {
        throw VaultBackupRestoreException("Backup में असुरक्षित blob directory मिला।")
      }
      val canonicalRoot = blobsDir.canonicalFile.toPath()
      val collected = mutableListOf<String>()
      blobsDir.walkTopDown()
        .onEnter { dir ->
          if (dir == blobsDir) return@onEnter true
          if (Files.isSymbolicLink(dir.toPath()) || !dir.canonicalFile.toPath().startsWith(canonicalRoot)) {
            throw VaultBackupRestoreException("Backup में असुरक्षित symlink मिला।")
          }
          true
        }
        .forEach { file ->
          if (file == blobsDir) return@forEach
          val path = file.toPath()
          if (Files.isSymbolicLink(path)) {
            throw VaultBackupRestoreException("Backup में असुरक्षित symlink मिला।")
          }
          if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            collected += file.relativeTo(blobsDir).invariantSeparatorsPath
          }
        }
      collected
    } else {
      emptyList()
    }

    val seenNormalizedPaths = mutableSetOf<String>()
    val seenIds = mutableSetOf<String>()
    val expectedPaths = mutableSetOf<String>()
    val blobFiles = VaultBlobFiles(blobsDir)

    for (ref in expectedBlobs) {
      if (!seenIds.add(ref.id)) {
        throw VaultBackupRestoreException("Backup में duplicate blob ID मिला।")
      }
      val normalized = ref.storageRelativePath.lowercase(Locale.ROOT)
      if (!seenNormalizedPaths.add(normalized)) {
        throw VaultBackupRestoreException("Backup में duplicate blob path मिला।")
      }
      val blobFile = blobFiles.resolveBlobFileOrNull(ref.storageRelativePath)
        ?: throw VaultBackupRestoreException("Backup में असुरक्षित blob path मिला।")
      if (!blobFile.isFile) {
        throw VaultBackupRestoreException("Backup में अपेक्षित encrypted फ़ाइल गायब है।")
      }
      val relativePath = blobFile.relativeTo(blobsDir.canonicalFile).invariantSeparatorsPath
      expectedPaths += relativePath

      val digestStream = DigestCountingDiscardStream()
      try {
        BufferedInputStream(FileInputStream(blobFile), 64 * 1024).use { input ->
          blobCipher.decryptStream(
            blobKey = blobKey,
            blobId = ref.id,
            input = input,
            output = digestStream,
          )
        }
      } catch (e: VaultTamperException) {
        throw VaultBackupRestoreException("Backup फ़ाइल की AEAD जाँच विफल हुई।", e)
      }

      if (ref.sizeBytes >= 0L && digestStream.byteCount != ref.sizeBytes) {
        throw VaultBackupRestoreException("Backup फ़ाइल का आकार डेटाबेस से मेल नहीं खाता।")
      }
      if (ref.contentSha256.isNotBlank() &&
        !digestStream.sha256Hex().equals(ref.contentSha256, ignoreCase = true)
      ) {
        throw VaultBackupRestoreException("Backup फ़ाइल का SHA-256 डेटाबेस से मेल नहीं खाता।")
      }
    }

    val unexpected = actualPaths.filter { it !in expectedPaths }
    if (unexpected.isNotEmpty()) {
      throw VaultBackupRestoreException("Backup में अनपेक्षित अतिरिक्त फ़ाइलें मिलीं।")
    }
    return expectedBlobs.size
  }

  private class DigestCountingDiscardStream : OutputStream() {
    private val digest = MessageDigest.getInstance("SHA-256")
    var byteCount: Long = 0L
      private set

    override fun write(b: Int) {
      digest.update(b.toByte())
      byteCount += 1L
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
      if (len <= 0) return
      digest.update(b, off, len)
      byteCount += len.toLong()
    }

    fun sha256Hex(): String = digest.digest().joinToString("") { "%02x".format(it) }
  }

  private companion object {
    const val KEY_FORMAT_VERSION = "format_version"
    const val MAX_MANIFEST_BYTES = 4 * 1024
    const val MAX_ENVELOPE_BYTES = FileVaultKeyEnvelopeStore.MAX_ENVELOPE_BYTES.toLong()
  }
}
