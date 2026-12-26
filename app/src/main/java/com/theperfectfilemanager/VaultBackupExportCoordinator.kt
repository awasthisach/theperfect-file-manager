package com.theperfectfilemanager

import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import kotlinx.coroutines.CancellationException

/**
 * Stages an already-encrypted backup archive in an app-private sibling directory *before*
 * launching SAF `CreateDocument`, so `Lifecycle.Event.ON_STOP` can continue locking the vault
 * immediately (AUD-02) while the chosen document still receives the encrypted archive bytes.
 *
 * All methods perform blocking file I/O and must be invoked on a background dispatcher.
 */
internal class VaultBackupExportCoordinator(
  private val pendingDir: File,
  private val exportToStream: (OutputStream) -> Unit,
) {

  sealed interface StageBackupResult {
    data object Staged : StageBackupResult
    data object Busy : StageBackupResult
    data class Failed(val error: Exception) : StageBackupResult
  }

  sealed interface FlushBackupResult {
    data object Saved : FlushBackupResult
    data object NoPendingBackup : FlushBackupResult
    data object OutputUnavailable : FlushBackupResult
    data class Failed(val error: Exception) : FlushBackupResult
  }

  private val stateLock = Any()
  private var stagingInProgress: Boolean = false
  private var flushingInProgress: Boolean = false
  private var pendingFile: File? = null
  private var quiescing: Boolean = false

  fun stageBackup(): StageBackupResult {
    synchronized(stateLock) {
      // Keep the staged archive reserved for its outstanding SAF picker/flush operation.
      if (quiescing || stagingInProgress || flushingInProgress || pendingFile != null) {
        return StageBackupResult.Busy
      }
      stagingInProgress = true
    }

    var staged: File? = null
    try {
      check(pendingDir.isDirectory || pendingDir.mkdirs()) {
        "Pending backup directory could not be created."
      }
      val created = Files.createTempFile(pendingDir.toPath(), "pending-backup-", ".bin").toFile()
      staged = created
      created.outputStream().buffered().use { output ->
        exportToStream(output)
      }
      synchronized(stateLock) {
        pendingFile = created
      }
      return StageBackupResult.Staged
    } catch (cancelled: CancellationException) {
      staged?.deleteSafely()
      throw cancelled
    } catch (error: Exception) {
      staged?.deleteSafely()
      return StageBackupResult.Failed(error)
    } catch (fatal: Throwable) {
      staged?.deleteSafely()
      throw fatal
    } finally {
      synchronized(stateLock) {
        stagingInProgress = false
        (stateLock as java.lang.Object).notifyAll()
      }
    }
  }

  fun flushPendingTo(openOutput: () -> OutputStream?): FlushBackupResult {
    val file = synchronized(stateLock) {
      if (quiescing || flushingInProgress) return FlushBackupResult.NoPendingBackup
      val taken = pendingFile ?: return FlushBackupResult.NoPendingBackup
      pendingFile = null
      flushingInProgress = true
      taken
    }

    return try {
      if (!file.isFile) return FlushBackupResult.NoPendingBackup
      val output = openOutput() ?: return FlushBackupResult.OutputUnavailable
      output.use { destination ->
        file.inputStream().buffered().use { source ->
          source.copyTo(destination)
        }
      }
      FlushBackupResult.Saved
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      FlushBackupResult.Failed(error)
    } finally {
      file.deleteSafely()
      synchronized(stateLock) {
        flushingInProgress = false
        (stateLock as java.lang.Object).notifyAll()
      }
    }
  }

  /** Blocks new stage/flush work and waits for any active flush to finish before deletion. */
  fun quiesceAndDiscard(): Boolean = synchronized(stateLock) {
    quiescing = true
    var interrupted = false
    while (stagingInProgress || flushingInProgress) {
      try {
        (stateLock as java.lang.Object).wait()
      } catch (_: InterruptedException) {
        interrupted = true
      }
    }
    if (interrupted) Thread.currentThread().interrupt()

    // The wipe coordinator owns deletion and uses a no-follow filesystem walk. Do not recurse
    // through a cache-directory symlink here.
    val pendingPath = pendingDir.toPath()
    !Files.isSymbolicLink(pendingPath) &&
      (!Files.exists(pendingPath, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
        Files.isDirectory(pendingPath, java.nio.file.LinkOption.NOFOLLOW_LINKS))
  }

  /** Reopens export admission after a failed wipe or after a new Vault is initialized. */
  fun resumeAfterWipe() = synchronized(stateLock) {
    if (pendingFile?.exists() != true) pendingFile = null
    quiescing = false
    (stateLock as java.lang.Object).notifyAll()
  }

  private fun deleteAndVerify(file: File): Boolean =
    (file.deleteRecursively() || !file.exists()) && !file.exists()

  fun discardPending() {
    val file = synchronized(stateLock) {
      if (quiescing || flushingInProgress) return
      val taken = pendingFile
      pendingFile = null
      taken
    }
    file?.deleteSafely()
  }

  fun discardOrphans() {
    synchronized(stateLock) {
      if (quiescing || stagingInProgress || flushingInProgress || pendingFile != null) return
      val path = pendingDir.toPath()
      if (Files.isSymbolicLink(path) || !Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
      pendingDir.listFiles()?.forEach { it.deleteRecursively() }
    }
  }

  private fun File.deleteSafely() {
    try {
      delete()
    } catch (_: Exception) {
      // Best-effort cleanup must not mask the primary result or exception.
    }
  }
}
