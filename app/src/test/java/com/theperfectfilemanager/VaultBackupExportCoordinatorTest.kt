package com.theperfectfilemanager

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultBackupExportCoordinatorTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun stageThenLockThenFlush_writesStagedEncryptedBytesAndDeletesPendingFile() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val expected = byteArrayOf(1, 2, 3, 4, 5, 42, -12, 99)
    var vaultUnlocked = true

    val coordinator = VaultBackupExportCoordinator(pendingDir) { output ->
      check(vaultUnlocked) { "Vault must be unlocked while staging backup" }
      output.write(expected)
    }

    assertEquals(
      VaultBackupExportCoordinator.StageBackupResult.Staged,
      coordinator.stageBackup(),
    )
    assertEquals(1, pendingDir.listFiles()?.size ?: 0)
    // A second tap while the SAF picker is outstanding must not replace its archive.
    assertEquals(
      VaultBackupExportCoordinator.StageBackupResult.Busy,
      coordinator.stageBackup(),
    )
    assertEquals(1, pendingDir.listFiles()?.size ?: 0)

    // Simulate Lifecycle.Event.ON_STOP locking the vault while CreateDocument is open.
    vaultUnlocked = false

    val destination = ByteArrayOutputStream()
    assertEquals(
      VaultBackupExportCoordinator.FlushBackupResult.Saved,
      coordinator.flushPendingTo { destination },
    )
    assertArrayEquals(expected, destination.toByteArray())
    assertEquals(0, pendingDir.listFiles()?.size ?: 0)
  }

  @Test
  fun discardPending_deletesStagedFile_andSubsequentFlushReportsNoPendingBackup() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val coordinator = VaultBackupExportCoordinator(pendingDir) { it.write(byteArrayOf(7, 8, 9)) }

    assertEquals(
      VaultBackupExportCoordinator.StageBackupResult.Staged,
      coordinator.stageBackup(),
    )
    assertEquals(1, pendingDir.listFiles()?.size ?: 0)

    coordinator.discardPending()
    assertEquals(0, pendingDir.listFiles()?.size ?: 0)
    assertEquals(
      VaultBackupExportCoordinator.FlushBackupResult.NoPendingBackup,
      coordinator.flushPendingTo { ByteArrayOutputStream() },
    )
  }

  @Test
  fun stageBackup_cleansTempFileAndReturnsFailedOnExportException() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val coordinator = VaultBackupExportCoordinator(pendingDir) {
      it.write(byteArrayOf(1, 2))
      throw IllegalStateException("locked")
    }

    val result = coordinator.stageBackup()
    assertTrue(result is VaultBackupExportCoordinator.StageBackupResult.Failed)
    assertEquals(0, pendingDir.listFiles()?.size ?: 0)
    assertEquals(
      VaultBackupExportCoordinator.FlushBackupResult.NoPendingBackup,
      coordinator.flushPendingTo { ByteArrayOutputStream() },
    )
  }

  @Test
  fun stageBackup_cleansTempFileAndRethrowsCancellationException() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val coordinator = VaultBackupExportCoordinator(pendingDir) {
      it.write(byteArrayOf(9, 9))
      throw CancellationException("cancelled during staging")
    }

    var caughtCancellation = false
    try {
      coordinator.stageBackup()
    } catch (_: CancellationException) {
      caughtCancellation = true
    }

    assertTrue("CancellationException must propagate from stageBackup", caughtCancellation)
    assertEquals(0, pendingDir.listFiles()?.size ?: 0)
  }

  @Test
  fun flushPendingTo_cleansTempFileWhenOutputUnavailable() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val coordinator = VaultBackupExportCoordinator(pendingDir) { it.write(byteArrayOf(10, 20)) }

    assertEquals(
      VaultBackupExportCoordinator.StageBackupResult.Staged,
      coordinator.stageBackup(),
    )
    assertEquals(
      VaultBackupExportCoordinator.FlushBackupResult.OutputUnavailable,
      coordinator.flushPendingTo { null },
    )
    assertEquals(0, pendingDir.listFiles()?.size ?: 0)
  }

  @Test
  fun flushPendingTo_cleansTempFileWhenDestinationWriteFails() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val coordinator = VaultBackupExportCoordinator(pendingDir) { it.write(byteArrayOf(11, 22)) }

    assertEquals(
      VaultBackupExportCoordinator.StageBackupResult.Staged,
      coordinator.stageBackup(),
    )
    val result = coordinator.flushPendingTo {
      object : java.io.OutputStream() {
        override fun write(b: Int) {
          throw IOException("disk full")
        }
      }
    }

    assertTrue(result is VaultBackupExportCoordinator.FlushBackupResult.Failed)
    assertEquals(0, pendingDir.listFiles()?.size ?: 0)
  }

  @Test
  fun flushPendingTo_cleansTempFileAndRethrowsCancellationException() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val coordinator = VaultBackupExportCoordinator(pendingDir) { it.write(byteArrayOf(3, 4)) }

    assertEquals(
      VaultBackupExportCoordinator.StageBackupResult.Staged,
      coordinator.stageBackup(),
    )

    var caughtCancellation = false
    try {
      coordinator.flushPendingTo { throw CancellationException("cancelled during flush") }
    } catch (_: CancellationException) {
      caughtCancellation = true
    }

    assertTrue("CancellationException must propagate from flushPendingTo", caughtCancellation)
    assertEquals(0, pendingDir.listFiles()?.size ?: 0)
  }

  @Test
  fun stageBackup_returnsBusyWhilePendingArchiveIsBeingFlushed() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val executor = Executors.newSingleThreadExecutor()

    try {
      val coordinator = VaultBackupExportCoordinator(pendingDir) {
        it.write(byteArrayOf(12, 34, 56))
      }
      assertEquals(
        VaultBackupExportCoordinator.StageBackupResult.Staged,
        coordinator.stageBackup(),
      )

      val destination = object : java.io.OutputStream() {
        override fun write(b: Int) {
          entered.countDown()
          assertTrue(release.await(5, TimeUnit.SECONDS))
        }
      }
      val flush = executor.submit<VaultBackupExportCoordinator.FlushBackupResult> {
        coordinator.flushPendingTo { destination }
      }
      assertTrue(entered.await(5, TimeUnit.SECONDS))

      assertEquals(
        "A new stage must not delete a file currently being flushed",
        VaultBackupExportCoordinator.StageBackupResult.Busy,
        coordinator.stageBackup(),
      )
      assertEquals(1, pendingDir.listFiles()?.size ?: 0)

      release.countDown()
      assertEquals(
        VaultBackupExportCoordinator.FlushBackupResult.Saved,
        flush.get(5, TimeUnit.SECONDS),
      )
      assertEquals(0, pendingDir.listFiles()?.size ?: 0)
    } finally {
      release.countDown()
      executor.shutdownNow()
    }
  }

  @Test
  fun discardOrphans_deletesLeftoversWhenIdle_andPreservesActivePendingFile() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending").apply { mkdirs() }
    val stale = Files.createTempFile(pendingDir.toPath(), "stale-", ".bin").toFile()
    val coordinator = VaultBackupExportCoordinator(pendingDir) { it.write(byteArrayOf(5, 6)) }

    coordinator.discardOrphans()
    assertFalse("Stale file must be removed when idle", stale.exists())

    assertEquals(
      VaultBackupExportCoordinator.StageBackupResult.Staged,
      coordinator.stageBackup(),
    )
    coordinator.discardOrphans()
    assertEquals(
      "Active pending backup must not be swept by discardOrphans",
      1,
      pendingDir.listFiles()?.size ?: 0,
    )

    val out = ByteArrayOutputStream()
    assertEquals(
      VaultBackupExportCoordinator.FlushBackupResult.Saved,
      coordinator.flushPendingTo { out },
    )
    assertArrayEquals(byteArrayOf(5, 6), out.toByteArray())
  }

  @Test
  fun concurrentStageBackup_returnsBusyWithoutCorruptingActiveExport() {
    val pendingDir = File(tempFolder.root, "vault_backup_pending")
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val executor = Executors.newSingleThreadExecutor()

    try {
      val coordinator = VaultBackupExportCoordinator(pendingDir) { out ->
        entered.countDown()
        assertTrue(release.await(5, TimeUnit.SECONDS))
        out.write(byteArrayOf(8, 8, 8))
      }

      val first = executor.submit<VaultBackupExportCoordinator.StageBackupResult> {
        coordinator.stageBackup()
      }
      assertTrue(entered.await(5, TimeUnit.SECONDS))

      assertEquals(
        VaultBackupExportCoordinator.StageBackupResult.Busy,
        coordinator.stageBackup(),
      )

      release.countDown()
      assertEquals(
        VaultBackupExportCoordinator.StageBackupResult.Staged,
        first.get(5, TimeUnit.SECONDS),
      )

      val out = ByteArrayOutputStream()
      assertEquals(
        VaultBackupExportCoordinator.FlushBackupResult.Saved,
        coordinator.flushPendingTo { out },
      )
      assertArrayEquals(byteArrayOf(8, 8, 8), out.toByteArray())
      assertEquals(0, pendingDir.listFiles()?.size ?: 0)
    } finally {
      release.countDown()
      executor.shutdownNow()
    }
  }
}
