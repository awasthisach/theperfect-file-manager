package com.theperfect.feature.vault

import com.theperfect.core.backup.BackupEntry
import com.theperfect.core.backup.VaultBackupArchive
import com.theperfect.core.data.db.SnapshotBlobRef
import com.theperfect.core.data.db.SnapshotInspection
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.KeystoreWrappedDek
import com.theperfect.core.security.LockoutStateStore
import com.theperfect.core.security.PassphraseKeyWrapper
import com.theperfect.core.security.PersistedLockoutRecord
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBackupKeyUnwrapper
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultKeyEnvelopes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VaultRestoreServiceTest {
  private val passphrase = "backup-pass-2026"
  private val livePassphrase = "live-vault-2026"
  private val backupDek = ByteArray(32) { (it + 1).toByte() }
  private val blobPlain = "BACKUP-BLOB".toByteArray(Charsets.UTF_8)
  private val blobRef = SnapshotBlobRef(
    id = "blob-1",
    storageRelativePath = "a.bin",
    sizeBytes = blobPlain.size.toLong(),
    contentSha256 = MessageDigest.getInstance("SHA-256").digest(blobPlain).joinToString("") { "%02x".format(it) },
  )
  private lateinit var root: File
  private lateinit var liveDb: File
  private lateinit var liveBlobs: File
  private lateinit var liveEnv: File
  private lateinit var staging: File
  private var sessionClosed = 0

  @Before
  fun setUp() {
    root = createTempDirectory("restore-svc").toFile()
    liveDb = File(root, "the_perfect_vault.db").apply { writeText("LIVE-DB") }
    liveBlobs = File(root, "blobs").apply {
      mkdirs()
      File(this, "live.bin").writeText("live")
    }
    liveEnv = File(root, "key_envelopes.properties").apply { writeText("LIVE-ENV") }
    staging = File(root, "staging")
  }

  private class InMemoryLockoutStore : LockoutStateStore {
    private var record = PersistedLockoutRecord()
    override fun read(): PersistedLockoutRecord = record
    override fun write(record: PersistedLockoutRecord) {
      this.record = record
    }
  }

  /** पहला snapshot-check (staging) सफल होता है; उसके बाद का (post-swap) [postSwapPasses] देता है। */
  private fun service(
    postSwapPasses: Boolean = true,
    expectedBlobs: List<SnapshotBlobRef> = listOf(blobRef),
  ): VaultRestoreService {
    var calls = 0
    return VaultRestoreService(
      liveDbFile = liveDb,
      liveBlobsDir = liveBlobs,
      liveEnvelopeFile = liveEnv,
      stagingDir = staging,
      lockoutController = PersistedVaultLockoutController(InMemoryLockoutStore(), { 0L }, { 0L }),
      snapshotPasses = { _, _ -> calls++ == 0 || postSwapPasses },
      snapshotInspector = { _, _ -> SnapshotInspection(integrityOk = calls++ == 0 || postSwapPasses, expectedBlobs = expectedBlobs) },
      closeVaultSession = { sessionClosed++ },
    )
  }

  private fun backupBytes(snapshotText: String = "BACKUP-DB"): ByteArray {
    val dir = createTempDirectory("backup-src").toFile()
    val snap = File(dir, "snap.db").apply { writeText(snapshotText) }
    val wrapped = PassphraseKeyWrapper().wrapDek(passphrase.toCharArray(), backupDek)
    val env = File(dir, "env.properties")
    FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(passphraseWrappedDek = wrapped))
    val encryptedBlob = VaultBackupKeyUnwrapper()
      .unwrapKeys(passphrase.toCharArray(), wrapped)
      .use { keys ->
        VaultBlobCipher().encryptBytes(keys.fileBlobKey, blobRef.id, blobPlain)
      }
    val blob = File(dir, "blob.bin").apply { writeBytes(encryptedBlob) }
    val entries = listOf(
      BackupEntry("db/vault_snapshot.db", snap),
      BackupEntry("keys/key_envelopes.properties", env),
      BackupEntry("blobs/a.bin", blob),
    )
    return ByteArrayOutputStream().also { VaultBackupArchive.write(it, entries) }.toByteArray()
  }

  /** SEC-005 टेस्ट के लिए असली (decodable) चालू vault envelope लिखता है। */
  private fun writeRealLiveEnvelope() {
    val wrapped = PassphraseKeyWrapper().wrapDek(livePassphrase.toCharArray(), ByteArray(32) { (it + 7).toByte() })
    FileVaultKeyEnvelopeStore(liveEnv).write(VaultKeyEnvelopes(passphraseWrappedDek = wrapped))
  }

  @Test
  fun stageThenConfirm_replacesLiveFiles_andKeepsOnlyPassphraseEnvelope() {
    val svc = service()
    val staged = svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray())
    assertTrue(staged is VaultRestoreStageResult.Verified)

    val outcome = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertEquals(VaultRestoreOutcome.Success(1), outcome)
    assertEquals("BACKUP-DB", liveDb.readText())
    assertTrue(File(liveBlobs, "a.bin").isFile)
    assertFalse(File(liveBlobs, "live.bin").exists())
    assertEquals(1, sessionClosed)
    assertNull(FileVaultKeyEnvelopeStore(liveEnv).read()?.keystoreWrappedDek)
    assertFalse(File(root, "the_perfect_vault.db.restore-bak").exists())
    assertFalse(File(root, "the_perfect_vault.db.restore-in").exists())
  }

  @Test
  fun wrongPassphrase_atStage_leavesLiveVaultUntouched() {
    val result = service().stage(ByteArrayInputStream(backupBytes()), "wrong-pass-2026".toCharArray())

    assertTrue(result is VaultRestoreStageResult.InvalidPassphrase)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)
  }

  @Test
  fun wrongPassphrase_atConfirm_leavesLiveVaultUntouched() {
    val svc = service()
    svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray())

    val outcome = svc.confirmAndSwap("wrong-pass-2026".toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertTrue(outcome is VaultRestoreOutcome.InvalidPassphrase)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)
  }

  @Test
  fun corruptedArchive_atStage_isRejectedWithoutTouchingLive() {
    val result = service().stage(ByteArrayInputStream("not-a-zip".toByteArray()), passphrase.toCharArray())

    assertTrue(result is VaultRestoreStageResult.Invalid)
    assertEquals("LIVE-DB", liveDb.readText())
  }

  @Test
  fun confirmWithoutVerifiedStaging_failsWithoutTouchingLive() {
    val outcome = service().confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertTrue(outcome is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
  }

  @Test
  fun postSwapProbeFailure_rollsBackEveryLiveFile() {
    val svc = service(postSwapPasses = false)
    svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray())

    val outcome = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertTrue(outcome is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals("LIVE-ENV", liveEnv.readText())
    assertTrue(File(liveBlobs, "live.bin").isFile)
    assertFalse(File(liveBlobs, "a.bin").exists())
    assertFalse(File(root, "the_perfect_vault.db.restore-bak").exists())
    assertFalse(File(root, "the_perfect_vault.db.restore-in").exists())
  }

  @Test
  fun stageThenConfirm_removesStaleWalAndShmSidecars_andRestoresThemOnRollback() {
    val wal = File(liveDb.path + "-wal").apply { writeText("STALE-WAL") }
    val shm = File(liveDb.path + "-shm").apply { writeText("STALE-SHM") }

    val failingSvc = service(postSwapPasses = false)
    assertTrue(failingSvc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    assertTrue(
      failingSvc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth) is VaultRestoreOutcome.FailedRolledBack,
    )
    assertEquals("STALE-WAL", wal.readText())
    assertEquals("STALE-SHM", shm.readText())

    val okSvc = service(postSwapPasses = true)
    assertTrue(okSvc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    assertEquals(
      VaultRestoreOutcome.Success(1),
      okSvc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth),
    )
    assertFalse("Stale WAL must be removed on restore", wal.exists())
    assertFalse("Stale SHM must be removed on restore", shm.exists())
  }

  @Test
  fun lockoutController_countsWrongAttempts_andBlocksRestoreWhileLockedOut() {
    val store = InMemoryLockoutStore()
    val lockout = PersistedVaultLockoutController(store, { 1_000L }, { 1_000L })
    val svc = VaultRestoreService(
      liveDbFile = liveDb,
      liveBlobsDir = liveBlobs,
      liveEnvelopeFile = liveEnv,
      stagingDir = staging,
      lockoutController = lockout,
      snapshotPasses = { _, _ -> true },
      snapshotInspector = { _, _ -> SnapshotInspection(integrityOk = true, expectedBlobs = listOf(blobRef)) },
      closeVaultSession = { sessionClosed++ },
    )
    val bytes = backupBytes()
    repeat(4) { i ->
      val res = svc.stage(ByteArrayInputStream(bytes), "wrong-pass-2026".toCharArray())
      assertTrue(res is VaultRestoreStageResult.InvalidPassphrase)
      assertEquals(i + 1, (res as VaultRestoreStageResult.InvalidPassphrase).lockoutStatus.failedAttempts)
    }
    val fifth = svc.stage(ByteArrayInputStream(bytes), "wrong-pass-2026".toCharArray())
    assertTrue(fifth is VaultRestoreStageResult.LockedOut)
    assertTrue(lockout.currentStatus().isLockedOut)

    val blockedStage = svc.stage(ByteArrayInputStream(bytes), passphrase.toCharArray())
    assertTrue(blockedStage is VaultRestoreStageResult.LockedOut)
    val blockedConfirm = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)
    assertTrue(blockedConfirm is VaultRestoreOutcome.LockedOut)
    assertEquals(0, sessionClosed)
    assertEquals("LIVE-DB", liveDb.readText())
  }

  @Test
  fun craftedKeystoreWrapInBackup_isStrippedFromLiveEnvelope() {
    val dir = createTempDirectory("backup-ks").toFile()
    val snap = File(dir, "snap.db").apply { writeText("BACKUP-DB") }
    val pwWrap = PassphraseKeyWrapper().wrapDek(passphrase.toCharArray(), ByteArray(32) { (it + 2).toByte() })
    val ksWrap = KeystoreWrappedDek("evil-alias", ByteArray(12) { 1 }, ByteArray(48) { 2 })
    val env = File(dir, "env.properties")
    FileVaultKeyEnvelopeStore(env).write(VaultKeyEnvelopes(keystoreWrappedDek = ksWrap, passphraseWrappedDek = pwWrap))
    val bytes = ByteArrayOutputStream().also {
      VaultBackupArchive.write(
        it,
        listOf(
          BackupEntry("db/vault_snapshot.db", snap),
          BackupEntry("keys/key_envelopes.properties", env),
        ),
      )
    }.toByteArray()

    val svc = service(expectedBlobs = emptyList())
    assertTrue(svc.stage(ByteArrayInputStream(bytes), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    assertEquals(
      VaultRestoreOutcome.Success(0),
      svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth),
    )
    assertNull(FileVaultKeyEnvelopeStore(liveEnv).read()?.keystoreWrappedDek)
    dir.deleteRecursively()
  }

  @Test
  fun midSwapFailure_rollsBackLiveFilesAndCleansIncomingTempFiles() {
    val wal = File(liveDb.path + "-wal").apply { writeText("STALE-WAL") }
    val shm = File(liveDb.path + "-shm").apply { writeText("STALE-SHM") }
    val blockingBak = File(liveEnv.path + VaultRestoreSwap.BAK_SUFFIX).apply { writeText("CONFLICT") }

    val svc = service()
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    val outcome = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertTrue(outcome is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals("STALE-WAL", wal.readText())
    assertEquals("STALE-SHM", shm.readText())
    assertEquals("LIVE-ENV", liveEnv.readText())
    assertTrue(File(liveBlobs, "live.bin").isFile)
    assertFalse(File(liveDb.path + VaultRestoreService.INCOMING_SUFFIX).exists())
    assertFalse(File(liveEnv.path + VaultRestoreService.INCOMING_SUFFIX).exists())
    assertFalse(File(liveBlobs.path + VaultRestoreService.INCOMING_SUFFIX).exists())
    assertTrue(blockingBak.exists())
  }

  @Test
  fun postSwapProbeFailure_withRollbackFailure_returnsRecoveryRequiredAndPreservesFiles() {
    val journalFile = File(root, "restore_journal.properties")
    var calls = 0
    val svc = VaultRestoreService(
      liveDbFile = liveDb,
      liveBlobsDir = liveBlobs,
      liveEnvelopeFile = liveEnv,
      stagingDir = staging,
      lockoutController = PersistedVaultLockoutController(InMemoryLockoutStore(), { 0L }, { 0L }),
      snapshotPasses = { _, _ -> calls++ == 0 },
      snapshotInspector = { _, _ -> SnapshotInspection(integrityOk = calls++ == 0, expectedBlobs = listOf(blobRef)) },
      closeVaultSession = { sessionClosed++ },
      journalFile = journalFile,
      swapMoveFn = { src, dst ->
        if (src.name == "the_perfect_vault.db.restore-bak" && dst.name == "the_perfect_vault.db") {
          throw java.io.IOException("simulated rollback failure")
        }
        VaultRestoreSwap.move(src, dst)
      },
    )
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)

    val outcome = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertTrue("Rollback failure MUST return RecoveryRequired, never FailedRolledBack", outcome is VaultRestoreOutcome.RecoveryRequired)
    assertTrue("Journal must be preserved when rollback fails", journalFile.exists())
    assertTrue("Backup DB must be preserved when rollback fails", File(root, "the_perfect_vault.db.restore-bak").exists())
    assertTrue("Staging dir must be preserved when rollback fails", staging.exists())
  }

  @Test
  fun backupExporter_purgesStaleStagingFilesBeforeExport() {
    val exportStaging = File(root, "export-staging").apply { mkdirs() }
    File(exportStaging, "vault_snapshot.db").writeText("STALE")
    File(exportStaging, "key_envelopes.properties").writeText("STALE")
    val wrapped = PassphraseKeyWrapper().wrapDek(passphrase.toCharArray(), ByteArray(32) { (it + 3).toByte() })
    val out = ByteArrayOutputStream()

    VaultBackupExporter(liveBlobs, exportStaging).export(out, wrapped) { target ->
      target.writeText("FRESH-SNAPSHOT")
    }

    assertTrue(out.size() > 0)
    assertTrue("Export staging must be empty after export", exportStaging.listFiles().isNullOrEmpty())
  }

  // ---- SEC-005: चालू vault का passphrase overwrite से पहले जाँचा जाता है ----

  @Test
  fun sec005_wrongLivePassphrase_rejectsBeforeAnyLiveChange_andKeepsStaging() {
    writeRealLiveEnvelope()
    val svc = service()
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)

    val outcome = svc.confirmAndSwap(
      passphrase.toCharArray(),
      LiveVaultAuth.Passphrase("wrong-live-2026".toCharArray()),
    )

    assertTrue(outcome is VaultRestoreOutcome.InvalidLivePassphrase)
    assertEquals(1, (outcome as VaultRestoreOutcome.InvalidLivePassphrase).lockoutStatus.failedAttempts)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)
    // गलत live passphrase पर staging बचा रहता है, ताकि सही passphrase से दोबारा कोशिश हो सके।
    val retry = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.Passphrase(livePassphrase.toCharArray()))
    assertEquals(VaultRestoreOutcome.Success(1), retry)
  }

  @Test
  fun sec005_correctLivePassphrase_allowsRestore() {
    writeRealLiveEnvelope()
    val svc = service()
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)

    val outcome = svc.confirmAndSwap(
      passphrase.toCharArray(),
      LiveVaultAuth.Passphrase(livePassphrase.toCharArray()),
    )

    assertEquals(VaultRestoreOutcome.Success(1), outcome)
    assertEquals("BACKUP-DB", liveDb.readText())
  }

  @Test
  fun sec005_wrongLivePassphrase_countsTowardLockout_andLocksAtFifth() {
    writeRealLiveEnvelope()
    val lockout = PersistedVaultLockoutController(InMemoryLockoutStore(), { 1_000L }, { 1_000L })
    val svc = VaultRestoreService(
      liveDbFile = liveDb,
      liveBlobsDir = liveBlobs,
      liveEnvelopeFile = liveEnv,
      stagingDir = staging,
      lockoutController = lockout,
      snapshotPasses = { _, _ -> true },
      snapshotInspector = { _, _ -> SnapshotInspection(integrityOk = true, expectedBlobs = listOf(blobRef)) },
      closeVaultSession = { sessionClosed++ },
    )
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)

    repeat(4) { i ->
      val res = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.Passphrase("wrong-live-2026".toCharArray()))
      assertTrue(res is VaultRestoreOutcome.InvalidLivePassphrase)
      assertEquals(i + 1, (res as VaultRestoreOutcome.InvalidLivePassphrase).lockoutStatus.failedAttempts)
    }
    val fifth = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.Passphrase("wrong-live-2026".toCharArray()))
    assertTrue(fifth is VaultRestoreOutcome.LockedOut)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)
  }

  @Test
  fun sec005_noLiveVault_restoresWithoutLivePassphrase() {
    liveDb.delete()
    liveEnv.delete()
    liveBlobs.deleteRecursively()
    val svc = service()
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)

    val outcome = svc.confirmAndSwap(
      passphrase.toCharArray(),
      LiveVaultAuth.Passphrase("any-live-2026".toCharArray()),
    )

    assertEquals(VaultRestoreOutcome.Success(1), outcome)
    assertEquals("BACKUP-DB", liveDb.readText())
  }

  @Test
  fun sec005_wipePath_replacesLiveVaultWithoutLivePassphrase() {
    writeRealLiveEnvelope()
    val svc = service()
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)

    val outcome = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertEquals(VaultRestoreOutcome.Success(1), outcome)
    assertEquals("BACKUP-DB", liveDb.readText())
  }

  @Test
  fun corebackup002_confirmRejectsSameSizeDatabaseMutationAfterStage() {
    val svc = service()
    assertTrue(svc.stage(ByteArrayInputStream(backupBytes("BACKUP-DB")), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    File(staging, "db/vault_snapshot.db").writeText("TAMPER-DB")

    val outcome = svc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth)

    assertTrue(outcome is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)
    assertFalse(staging.exists())
  }

  @Test
  fun corebackup002_confirmRejectsEnvelopeManifestAndBlobMutationsAfterStage() {
    // Envelope mutated
    val envSvc = service()
    assertTrue(envSvc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    val envFile = File(staging, "keys/key_envelopes.properties")
    envFile.writeText(envFile.readText() + "\n# tampered\n")
    assertTrue(envSvc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth) is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)

    // Manifest mutated
    val manifestSvc = service()
    assertTrue(manifestSvc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    File(staging, "manifest.txt").writeText("format_version=9\n")
    assertTrue(manifestSvc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth) is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)

    // Blob added
    val addBlobSvc = service()
    assertTrue(addBlobSvc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    File(staging, "blobs/injected.bin").writeText("evil")
    assertTrue(addBlobSvc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth) is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)

    // Blob removed
    val removeBlobSvc = service()
    assertTrue(removeBlobSvc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    File(staging, "blobs/a.bin").delete()
    assertTrue(removeBlobSvc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth) is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)

    // Blob content modified (same byte length)
    val modifyBlobSvc = service()
    assertTrue(modifyBlobSvc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray()) is VaultRestoreStageResult.Verified)
    val blobFile = File(staging, "blobs/a.bin")
    val originalBytes = blobFile.readBytes()
    originalBytes[originalBytes.lastIndex] = (originalBytes.last().toInt() xor 0xFF).toByte()
    blobFile.writeBytes(originalBytes)
    assertTrue(modifyBlobSvc.confirmAndSwap(passphrase.toCharArray(), LiveVaultAuth.ReplaceWithoutAuth) is VaultRestoreOutcome.FailedRolledBack)
    assertEquals("LIVE-DB", liveDb.readText())
    assertEquals(0, sessionClosed)
  }

  @Test
  fun restoreCancel_stageRethrowsCancellationExceptionAndClearsStaging() {
    val svc = VaultRestoreService(
      liveDbFile = liveDb,
      liveBlobsDir = liveBlobs,
      liveEnvelopeFile = liveEnv,
      stagingDir = staging,
      lockoutController = PersistedVaultLockoutController(InMemoryLockoutStore(), { 0L }, { 0L }),
      snapshotPasses = { _, _ -> true },
      snapshotInspector = { _, _ -> throw kotlinx.coroutines.CancellationException("cancelled during verify") },
      closeVaultSession = { sessionClosed++ },
    )

    var cancelled = false
    try {
      svc.stage(ByteArrayInputStream(backupBytes()), passphrase.toCharArray())
    } catch (_: kotlinx.coroutines.CancellationException) {
      cancelled = true
    }

    assertTrue("CancellationException must propagate from stage()", cancelled)
    assertFalse("Staging must be cleared when stage() is cancelled", staging.exists())
    assertEquals("LIVE-DB", liveDb.readText())
  }

  @Test
  fun rolledBackJournalPhase_recoversCleanlyOnStartup() {
    val journalFile = File(root, "restore_journal.properties")
    val journal = VaultRestoreJournal(journalFile)
    val bak = File(liveDb.path + VaultRestoreSwap.BAK_SUFFIX)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.ROLLED_BACK,
        entries = listOf(
          VaultRestoreJournal.Entry(
            target = liveDb,
            bak = bak,
            hadTarget = true,
            incoming = File(liveDb.path + ".restore-in"),
            rolledBack = true,
          ),
        ),
      ),
    )

    val result = journal.recoverIfNeeded()
    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredRolledBack, result)
    assertFalse("ROLLED_BACK journal must be cleared on recovery", journalFile.exists())
    assertEquals("LIVE-DB", liveDb.readText())
  }

  @Test
  fun verifyingRollback_deletesNewlyCreatedWalSidecarEvenWithoutIncomingFile() {
    val journalFile = File(root, "restore_journal.properties")
    val wal = File(liveDb.path + "-wal").apply { writeText("POST-SWAP-WAL") }
    val journal = VaultRestoreJournal(journalFile)
    journal.write(
      VaultRestoreJournal.Record(
        phase = VaultRestoreJournal.Phase.VERIFYING,
        entries = listOf(
          VaultRestoreJournal.Entry(
            target = wal,
            bak = null,
            hadTarget = false,
            incoming = null,
          ),
        ),
      ),
    )

    val result = journal.recoverIfNeeded()
    assertEquals(VaultRestoreJournal.RecoveryResult.RecoveredRolledBack, result)
    assertFalse("Newly created WAL sidecar must be deleted during rollback", wal.exists())
    assertFalse(journalFile.exists())
  }
}
