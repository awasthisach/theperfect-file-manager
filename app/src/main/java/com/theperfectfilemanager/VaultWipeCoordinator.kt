package com.theperfectfilemanager

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Idempotent application-level Vault deletion.
 *
 * The durable intent is written before any destructive operation and removed only after every
 * known vault data/key path has been verified absent. A surviving intent is replayed on startup.
 * This is not a forensic flash erase guarantee.
 */
internal class VaultWipeCoordinator(
  private val wipeIntentFile: File,
  private val databaseFile: File,
  private val blobsDir: File,
  private val securityDir: File,
  private val backupStagingDir: File,
  private val backupPendingDir: File,
  private val restoreStagingDir: File,
  private val restoreJournalFile: File,
  private val envelopeFile: File,
  private val lockoutFile: File,
  private val withSessionGate: (action: () -> Unit) -> Unit,
  private val withRestoreLock: (action: () -> Unit) -> Unit,
  private val quiesceBackupExport: () -> Boolean,
  private val resumeBackupExport: () -> Unit,
  private val resetVaultKeys: () -> Unit,
  private val deletePath: ((File) -> Boolean)? = null,
  private val syncDirectoryOverride: ((File) -> Unit)? = null,
) {
  init {
    require(wipeIntentFile.absoluteFile.parentFile == securityDir.absoluteFile) {
      "Vault wipe intent must remain inside the security directory."
    }
    require(!Files.isSymbolicLink(securityDir.toPath())) {
      "Vault security directory must not be a symbolic link."
    }
  }

  sealed interface Result {
    data object Success : Result
    data object NoPendingWipe : Result
    data class Failed(val reason: String) : Result
  }

  /** Starts a user-requested wipe while holding the exclusive session gate. */
  fun wipe(): Result = execute(useSessionGate = true, createIntent = true)

  /** Replays an interrupted wipe before restore recovery or vault unlock can start. */
  fun recoverPendingWipeIfNeeded(): Result {
    if (!Files.exists(wipeIntentFile.toPath(), LinkOption.NOFOLLOW_LINKS)) return Result.NoPendingWipe
    return execute(useSessionGate = false, createIntent = false)
  }

  private fun execute(useSessionGate: Boolean, createIntent: Boolean): Result {
    return try {
      try {
        if (createIntent) {
          if (Files.exists(wipeIntentFile.toPath(), LinkOption.NOFOLLOW_LINKS)) validateIntent()
          else writeIntent()
        } else {
          validateIntent()
        }
      } catch (failure: Exception) {
        // If the marker exists but its durability/validation failed, fail closed in this process.
        if (useSessionGate && Files.exists(wipeIntentFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
          runCatching { withSessionGate { throw failure } }
        }
        throw failure
      }

      val action = {
        var backupQuiesced = false
        try {
          // Backup staging itself enters the session monitor, so quiesce it before acquiring
          // that monitor. Restore already takes restore-lock before session-lock.
          backupQuiesced = true
          if (!quiesceBackupExport()) {
            if (useSessionGate) {
              withSessionGate { throw IOException("Backup export could not be quiesced; Vault wipe was not completed.") }
            }
            throw IOException("Backup export could not be quiesced; Vault wipe was not completed.")
          }
          if (useSessionGate) withSessionGate { performWipeAfterQuiesce() }
          else performWipeAfterQuiesce()
        } finally {
          if (backupQuiesced) resumeBackupExport()
        }
      }
      withRestoreLock(action)
      Result.Success
    } catch (error: Exception) {
      Result.Failed(error.message ?: error.javaClass.simpleName)
    }
  }

  private fun performWipeAfterQuiesce() {
    val paths = buildList {
      add(databaseFile)
      listOf("-wal", "-shm", "-journal", ".restore-bak", ".restore-in")
        .forEach { add(File(databaseFile.path + it)) }
      add(blobsDir)
      add(File(blobsDir.path + ".restore-bak"))
      add(File(blobsDir.path + ".restore-in"))
      add(backupStagingDir)
      add(backupPendingDir)
      add(restoreStagingDir)
      add(restoreJournalFile)
      add(File(restoreJournalFile.path + ".restore-bak"))
      add(File(restoreJournalFile.path + ".restore-in"))
      add(envelopeFile)
      add(File(envelopeFile.path + ".restore-bak"))
      add(File(envelopeFile.path + ".restore-in"))
      add(File(restoreJournalFile.parentFile, ".restore_journal.properties.tmp"))
      add(File(envelopeFile.parentFile, ".key_envelopes.properties.tmp"))
      add(File(lockoutFile.parentFile, ".lockout_state.properties.tmp"))
      val staleIntentTemps = securityDir.listFiles()
        ?: throw IOException("Could not enumerate Vault security directory.")
      staleIntentTemps.filter { it.name.startsWith("vault-wipe-") && it.name.endsWith(".tmp") }
        .forEach(::add)
    }

    paths.distinctBy { it.absolutePath }.forEach(::deleteRequired)
    // Delete the non-exportable Android Keystore KEK only after encrypted data cleanup has
    // succeeded. If key deletion fails, the intent remains and startup retries.
    resetVaultKeys()
    deleteRequired(envelopeFile)
    deleteRequired(lockoutFile)

    val leftovers = (paths + listOf(envelopeFile, lockoutFile)).filter {
      Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS)
    }
    if (leftovers.isNotEmpty()) {
      throw IOException("Vault wipe left undeleted application data.")
    }
    deleteRequiredIntent()
  }

  private fun deleteRequired(file: File) {
    if (!delete(file) || Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
      throw IOException("Could not delete Vault data path: ${file.name}")
    }
    val parent = file.absoluteFile.parentFile
    if (parent != null && Files.exists(parent.toPath(), LinkOption.NOFOLLOW_LINKS)) {
      if (Files.isSymbolicLink(parent.toPath()) ||
        !Files.isDirectory(parent.toPath(), LinkOption.NOFOLLOW_LINKS)
      ) {
        throw IOException("Vault data parent is not a safe directory: ${parent.name}")
      }
      // Persist each parent-directory entry change before the final wipe intent is removed.
      syncDirectory(parent)
    }
  }

  private fun deleteRequiredIntent() {
    if (!delete(wipeIntentFile) || Files.exists(wipeIntentFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
      throw IOException("Vault wipe completed but its recovery intent could not be cleared.")
    }
    // Do not allow a new Vault to be initialized until intent removal is durable.
    syncDirectory(securityDir)
  }

  private fun syncDirectory(directory: File) {
    (syncDirectoryOverride ?: ::syncDirectoryWithOs)(directory)
  }

  private fun syncDirectoryWithOs(directory: File) {
    val descriptor = Os.open(
      directory.absolutePath,
      OsConstants.O_RDONLY or OsConstants.O_DIRECTORY,
      0,
    )
    try {
      Os.fsync(descriptor)
    } finally {
      Os.close(descriptor)
    }
  }

  private fun delete(file: File): Boolean =
    (deletePath ?: ::deleteWithoutFollowingLinks)(file)

  private fun writeIntent() {
    val parent = requireNotNull(wipeIntentFile.absoluteFile.parentFile) {
      "Vault wipe intent has no parent directory."
    }
    if (!parent.isDirectory && !parent.mkdirs()) {
      throw IOException("Could not create Vault security directory.")
    }
    val temporary = Files.createTempFile(parent.toPath(), "vault-wipe-", ".tmp").toFile()
    try {
      FileOutputStream(temporary).use { output ->
        output.write(INTENT_CONTENT.toByteArray(Charsets.UTF_8))
        output.fd.sync()
      }
      try {
        Files.move(
          temporary.toPath(),
          wipeIntentFile.toPath(),
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING,
        )
      } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
        Files.move(
          temporary.toPath(),
          wipeIntentFile.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
        )
      }
      // File fsync protects contents; directory fsync makes the rename durable before deletion.
      syncDirectory(parent)
    } finally {
      if (temporary.exists()) temporary.delete()
    }
    validateIntent()
  }

  private fun validateIntent() {
    if (!Files.isRegularFile(wipeIntentFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
      wipeIntentFile.readText(Charsets.UTF_8) != INTENT_CONTENT
    ) {
      throw IOException("Vault wipe recovery intent is invalid; manual recovery is required.")
    }
  }

  private fun deleteWithoutFollowingLinks(file: File): Boolean {
    val root = file.toPath()
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return true
    return try {
      if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
        Files.deleteIfExists(root)
      } else {
        Files.walkFileTree(root, object : SimpleFileVisitor<java.nio.file.Path>() {
          override fun visitFile(path: java.nio.file.Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.deleteIfExists(path)
            return FileVisitResult.CONTINUE
          }

          override fun postVisitDirectory(
            dir: java.nio.file.Path,
            error: IOException?,
          ): FileVisitResult {
            if (error != null) throw error
            Files.deleteIfExists(dir)
            return FileVisitResult.CONTINUE
          }
        })
        true
      }
    } catch (_: IOException) {
      false
    }
  }

  companion object {
    private const val INTENT_CONTENT = "schema=1\nstate=WIPE_PENDING\n"
  }
}
