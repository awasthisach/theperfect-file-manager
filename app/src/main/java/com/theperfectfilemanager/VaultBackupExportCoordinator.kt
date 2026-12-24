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

  fun stageBackup(): StageBackupResult {
    synchronized(stateLock) {
      // Keep the staged archive reserved for its outstanding SAF picker/flush operation.
      if (stagingInProgress || flushingInProgress || pendingFile != null) {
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
      }
    }
  }

  fun flushPendingTo(openOutput: () -> OutputStream?): FlushBackupResult {
    val file = synchronized(stateLock) {
      if (flushingInProgress) return FlushBackupResult.NoPendingBackup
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
      }
    }
  }

  fun discardPending() {
    val file = synchronized(stateLock) {
      if (flushingInProgress) return
      val taken = pendingFile
      pendingFile = null
      taken
    }
    file?.deleteSafely()
  }

  fun discardOrphans() {
    synchronized(stateLock) {
      if (stagingInProgress || flushingInProgress || pendingFile != null) return
      if (!pendingDir.isDirectory) return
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
