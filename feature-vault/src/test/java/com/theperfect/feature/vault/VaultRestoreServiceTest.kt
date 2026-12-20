package com.theperfect.feature.vault

import com.theperfect.core.backup.BackupEntry
import com.theperfect.core.backup.VaultBackupArchive
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.KeystoreWrappedDek
import com.theperfect.core.security.LockoutStateStore
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedLockoutRecord
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultKeyEnvelopes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultRestoreServiceTest {

  private val validPassphrase = "backup-restore-pass-2026"
  private val wrongPassphrase = "wrong-restore-pass-2026"

  private class InMemoryLockoutStore : LockoutStateStore {
    var record = PersistedLockoutRecord()
    override fun read(): PersistedLockoutRecord = record
    override fun write(record: PersistedLockoutRecord) {
      this.record = record
    }
  }

  private data class Harness(
    val root: File,
    val liveDb: File,
    val liveBlobs: File,
    val liveEnv: File,
    val stagingDir: File,
    val lockoutStore: InMemoryLockoutStore,
    val lockoutController: PersistedVaultLockoutController,
    val nowMs: () -> Long,
    val setNowMs: (Long) -> Unit,
  )

  private fun createHarness(): Harness {
    val root = createTempDirectory("restore-service-test").toFile()
    val liveDb = File(root, "databases/the_perfect_vault.db").apply {
      parentFile?.mkdirs()
      writeText("live-db-v1")
    }
    File("${liveDb.path}-wal").writeText("stale-wal")
    File("${liveDb.path}-shm").writeText("stale-shm")
    val liveBlobs = File(root, "files/vault").apply {
      mkdirs()
      File(this, "live.blob").writeText("live-blob-v1")
    }
    val liveEnv = File(root, "no_backup/vault_security/key_envelopes.properties").apply {
      parentFile?.mkdirs()
      writeText("live-env-v1")
    }
    val stagingDir = File(root, "cache/vault_restore_staging")
    var clock = 1_000L
    val lockoutStore = InMemoryLockoutStore()
    val lockoutController = PersistedVaultLockoutController(
      store = lockoutStore,
      monotonicClock = { clock },
    )
    return Harness(
      root = root,
      liveDb = liveDb,
      liveBlobs = liveBlobs,
      liveEnv = liveEnv,
      stagingDir = stagingDir,
      lockoutStore = lockoutStore,
      lockoutController = lockoutController,
      nowMs = { clock },
      setNowMs = { clock = it },
    )
  }

  private fun buildBackupArchive(
    root: File,
    passphrase: String = validPassphrase,
    includeKeystoreWrap: Boolean = false,
    includeSnapshot: Boolean = true,
  ): ByteArray {
    val work = File(root, "backup_build_${System.nanoTime()}").apply { mkdirs() }
    val entries = mutableListOf<BackupEntry>()
    if (includeSnapshot) {
      val snapshot = File(work, "snap.db").apply { writeText("restored-db-v2") }
      entries += BackupEntry("db/vault_snapshot.db", snapshot)
    }
    val pwWrap = PassphraseKeyWrapper().wrapDek(passphrase.toCharArray(), ByteArray(32) { (it + 3).toByte() })
    val ksWrap = if (includeKeystoreWrap) {
      KeystoreWrappedDek(
        keyAlias = "evil-alias",
        iv = ByteArray(12) { 1 },
        ciphertextWithTag = ByteArray(48) { 2 },
      )
    } else {
      null
    }
    val env = File(work, "env.properties")
    FileVaultKeyEnvelopeStore(env).write(
      VaultKeyEnvelopes(keystoreWrappedDek = ksWrap, passphraseWrappedDek = pwWrap),
    )
    entries += BackupEntry("keys/key_envelopes.properties", env)
    entries += BackupEntry("blobs/doc1.bin", File(work, "doc1.bin").apply { writeText("blob-1") })
    entries += BackupEntry("blobs/sub/doc2.bin", File(work, "doc2.bin").apply { writeText("blob-2") })
    return ByteArrayOutputStream().also { VaultBackupArchive.write(it, entries) }.toByteArray()
  }

  @Test
  fun validBackup_verifyThenConfirm_closesSessionSwapsProbesDiscardsOldCopiesAndResetsLockout() {
    val h = createHarness()
    try {
      h.lockoutController.recordFailedAttempt()
      assertEquals(1, h.lockoutController.currentStatus().failedAttempts)

      var sessionClosed = false
      var stateRefreshed = false
      val probedPaths = mutableListOf<File>()
      val service = VaultRestoreService(
        liveDbFile = h.liveDb,
        vaultBlobsDir = h.liveBlobs,
        envelopeFile = h.liveEnv,
        stagingDir = h.stagingDir,
        lockoutController = h.lockoutController,
        snapshotPasses = { file, key ->
          probedPaths += file
          key.isNotEmpty()
        },
        closeVaultSession = { sessionClosed = true },
        onRestoreStateChanged = { stateRefreshed = true },
      )

      val archive = buildBackupArchive(h.root)
      val pass1 = validPassphrase.toCharArray()
      val stageResult = service.stageAndVerify(ByteArrayInputStream(archive), pass1)
      assertEquals(VaultRestoreStageResult.Verified(blobCount = 2), stageResult)
      assertTrue("Passphrase buffer must be wiped after verify", pass1.all { it == '\u0000' })
      // Live vault must remain untouched until confirm step.
      assertFalse(sessionClosed)
      assertEquals("live-db-v1", h.liveDb.readText())
      assertEquals("live-blob-v1", File(h.liveBlobs, "live.blob").readText())

      val pass2 = validPassphrase.toCharArray()
      val outcome = service.confirmAndSwap(pass2)
      assertEquals(VaultRestoreOutcome.Success(blobCount = 2), outcome)
      assertTrue("Passphrase buffer must be wiped after confirm", pass2.all { it == '\u0000' })
      assertTrue(sessionClosed)
      assertTrue(stateRefreshed)
      assertEquals("restored-db-v2", h.liveDb.readText())
      assertFalse("Stale WAL must be removed", File("${h.liveDb.path}-wal").exists())
      assertFalse("Stale SHM must be removed", File("${h.liveDb.path}-shm").exists())
      assertFalse(File(h.liveBlobs, "live.blob").exists())
      assertEquals("blob-1", File(h.liveBlobs, "doc1.bin").readText())
      assertEquals("blob-2", File(h.liveBlobs, "sub/doc2.bin").readText())
      assertTrue(probedPaths.contains(h.liveDb))
      assertEquals(0, h.lockoutController.currentStatus().failedAttempts)
      assertFalse("Staging dir must be deleted after restore", h.stagingDir.exists())
      assertTrue(h.liveDb.parentFile!!.list()!!.none { it.startsWith(".restore_") })
    } finally {
      h.root.deleteRecursively()
    }
  }

  @Test
  fun wrongPassphraseOnVerify_recordsLockoutAttempt_leavesLiveVaultUntouched_clearsStaging() {
    val h = createHarness()
    try {
      var sessionClosed = false
      val service = VaultRestoreService(
        liveDbFile = h.liveDb,
        vaultBlobsDir = h.liveBlobs,
        envelopeFile = h.liveEnv,
        stagingDir = h.stagingDir,
        lockoutController = h.lockoutController,
        snapshotPasses = { _, _ -> error("probe must not run on wrong passphrase") },
        closeVaultSession = { sessionClosed = true },
      )

      val archive = buildBackupArchive(h.root)
      val result = service.stageAndVerify(ByteArrayInputStream(archive), wrongPassphrase.toCharArray())
      assertTrue(result is VaultRestoreStageResult.InvalidPassphrase)
      assertEquals(1, (result as VaultRestoreStageResult.InvalidPassphrase).lockoutStatus.failedAttempts)
      assertFalse(sessionClosed)
      assertEquals("live-db-v1", h.liveDb.readText())
      assertEquals("live-env-v1", h.liveEnv.readText())
      assertFalse(h.stagingDir.exists())
    } finally {
      h.root.deleteRecursively()
    }
  }

  @Test
  fun wrongPassphraseOnConfirm_recordsLockoutAttempt_doesNotCloseSessionOrTouchLiveVault() {
    val h = createHarness()
    try {
      var sessionClosed = false
      val service = VaultRestoreService(
        liveDbFile = h.liveDb,
        vaultBlobsDir = h.liveBlobs,
        envelopeFile = h.liveEnv,
        stagingDir = h.stagingDir,
        lockoutController = h.lockoutController,
        snapshotPasses = { _, _ -> true },
        closeVaultSession = { sessionClosed = true },
      )

      val archive = buildBackupArchive(h.root)
      assertEquals(
        VaultRestoreStageResult.Verified(blobCount = 2),
        service.stageAndVerify(ByteArrayInputStream(archive), validPassphrase.toCharArray()),
      )

      val outcome = service.confirmAndSwap(wrongPassphrase.toCharArray())
      assertTrue(outcome is VaultRestoreOutcome.InvalidPassphrase)
      assertEquals(1, (outcome as VaultRestoreOutcome.InvalidPassphrase).lockoutStatus.failedAttempts)
      assertFalse("Session must not close on wrong confirm passphrase", sessionClosed)
      assertEquals("live-db-v1", h.liveDb.readText())
      assertEquals("live-env-v1", h.liveEnv.readText())
    } finally {
      h.root.deleteRecursively()
    }
  }

  @Test
  fun corruptedAndMissingEntriesArchives_areRejectedWithoutTouchingLiveVaultOrLockout() {
    val h = createHarness()
    try {
      val service = VaultRestoreService(
        liveDbFile = h.liveDb,
        vaultBlobsDir = h.liveBlobs,
        envelopeFile = h.liveEnv,
        stagingDir = h.stagingDir,
        lockoutController = h.lockoutController,
        snapshotPasses = { _, _ -> true },
        closeVaultSession = { error("must not close session") },
      )

      val garbage = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x55, 0x66)
      val garbageResult = service.stageAndVerify(ByteArrayInputStream(garbage), validPassphrase.toCharArray())
      assertTrue(garbageResult is VaultRestoreStageResult.CorruptedArchive)

      val missingDb = buildBackupArchive(h.root, includeSnapshot = false)
      val missingResult = service.stageAndVerify(ByteArrayInputStream(missingDb), validPassphrase.toCharArray())
      assertTrue(missingResult is VaultRestoreStageResult.CorruptedArchive)

      assertEquals(0, h.lockoutController.currentStatus().failedAttempts)
      assertEquals("live-db-v1", h.liveDb.readText())
      assertFalse(h.stagingDir.exists())
    } finally {
      h.root.deleteRecursively()
    }
  }

  @Test
  fun failedLiveDbProbe_revertsAllLiveFilesIncludingWalShmAndBlobs() {
    val h = createHarness()
    try {
      var sessionClosed = false
      var stateRefreshed = false
      val service = VaultRestoreService(
        liveDbFile = h.liveDb,
        vaultBlobsDir = h.liveBlobs,
        envelopeFile = h.liveEnv,
        stagingDir = h.stagingDir,
        lockoutController = h.lockoutController,
        snapshotPasses = { file, _ -> file != h.liveDb }, // staging passes, live swap fails
        closeVaultSession = { sessionClosed = true },
        onRestoreStateChanged = { stateRefreshed = true },
      )

      val archive = buildBackupArchive(h.root)
      assertEquals(
        VaultRestoreStageResult.Verified(blobCount = 2),
        service.stageAndVerify(ByteArrayInputStream(archive), validPassphrase.toCharArray()),
      )

      val outcome = service.confirmAndSwap(validPassphrase.toCharArray())
      assertTrue(outcome is VaultRestoreOutcome.FailedRolledBack)
      assertTrue(sessionClosed)
      assertTrue(stateRefreshed)
      assertEquals("live-db-v1", h.liveDb.readText())
      assertEquals("stale-wal", File("${h.liveDb.path}-wal").readText())
      assertEquals("stale-shm", File("${h.liveDb.path}-shm").readText())
      assertEquals("live-env-v1", h.liveEnv.readText())
      assertEquals("live-blob-v1", File(h.liveBlobs, "live.blob").readText())
      assertFalse(File(h.liveBlobs, "doc1.bin").exists())
      assertFalse(h.stagingDir.exists())
    } finally {
      h.root.deleteRecursively()
    }
  }

  @Test
  fun activeLockout_blocksBothStageAndConfirm_withoutTouchingArchiveOrLiveVault() {
    val h = createHarness()
    try {
      repeat(5) { h.lockoutController.recordFailedAttempt() }
      assertTrue(h.lockoutController.currentStatus().isLockedOut)

      var probed = false
      val service = VaultRestoreService(
        liveDbFile = h.liveDb,
        vaultBlobsDir = h.liveBlobs,
        envelopeFile = h.liveEnv,
        stagingDir = h.stagingDir,
        lockoutController = h.lockoutController,
        snapshotPasses = { _, _ ->
          probed = true
          true
        },
        closeVaultSession = { error("must not close session while locked out") },
      )

      val archive = buildBackupArchive(h.root)
      val stageResult = service.stageAndVerify(ByteArrayInputStream(archive), validPassphrase.toCharArray())
      assertTrue(stageResult is VaultRestoreStageResult.LockedOut)
      val confirmResult = service.confirmAndSwap(validPassphrase.toCharArray())
      assertTrue(confirmResult is VaultRestoreOutcome.LockedOut)
      assertFalse(probed)
      assertEquals("live-db-v1", h.liveDb.readText())
      assertFalse(h.stagingDir.exists())
    } finally {
      h.root.deleteRecursively()
    }
  }

  @Test
  fun craftedArchiveWithKeystoreWrap_stripsKeystoreWrapFromLiveEnvelope() {
    val h = createHarness()
    try {
      val service = VaultRestoreService(
        liveDbFile = h.liveDb,
        vaultBlobsDir = h.liveBlobs,
        envelopeFile = h.liveEnv,
        stagingDir = h.stagingDir,
        lockoutController = h.lockoutController,
        snapshotPasses = { _, _ -> true },
        closeVaultSession = {},
      )

      val archive = buildBackupArchive(h.root, includeKeystoreWrap = true)
      assertEquals(
        VaultRestoreStageResult.Verified(blobCount = 2),
        service.stageAndVerify(ByteArrayInputStream(archive), validPassphrase.toCharArray()),
      )
      assertEquals(
        VaultRestoreOutcome.Success(blobCount = 2),
        service.confirmAndSwap(validPassphrase.toCharArray()),
      )

      val persisted = FileVaultKeyEnvelopeStore(h.liveEnv).read()
      assertNotNull(persisted)
      assertNull("Crafted Keystore wrap must be stripped on restore", persisted!!.keystoreWrappedDek)
      assertNotNull(persisted.passphraseWrappedDek)
    } finally {
      h.root.deleteRecursively()
    }
  }
}
