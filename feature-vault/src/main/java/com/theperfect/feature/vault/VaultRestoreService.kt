package com.theperfect.feature.vault

import com.theperfect.core.model.security.VaultLockoutStatus
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBackupKeyUnwrapper
import com.theperfect.core.security.VaultKeyEnvelopes
import com.theperfect.core.security.VaultPassphraseMismatchException
import java.io.File
import java.io.InputStream
import java.util.Arrays
import java.util.zip.ZipException

sealed interface VaultRestoreStageResult {
  data class Verified(val blobCount: Int) : VaultRestoreStageResult
  data class LockedOut(val lockoutStatus: VaultLockoutStatus) : VaultRestoreStageResult
  data class InvalidPassphrase(val lockoutStatus: VaultLockoutStatus) : VaultRestoreStageResult
  data class CorruptedArchive(val reason: String) : VaultRestoreStageResult
  data class Failed(val reason: String) : VaultRestoreStageResult
}

sealed interface VaultRestoreOutcome {
  data class Success(val blobCount: Int) : VaultRestoreOutcome
  data class LockedOut(val lockoutStatus: VaultLockoutStatus) : VaultRestoreOutcome
  data class InvalidPassphrase(val lockoutStatus: VaultLockoutStatus) : VaultRestoreOutcome
  data class FailedRolledBack(val reason: String) : VaultRestoreOutcome
}

/**
 * Coordinates staged backup verification, lockout enforcement, passphrase re-verification,
 * session close, live swap via [VaultRestoreSwap], post-swap DB verification, and rollback.
 *
 * Never logs paths, file names, passphrases, or key bytes. Always wipes passphrase and key
 * arrays in finally blocks.
 */
class VaultRestoreService(
  private val liveDbFile: File,
  private val vaultBlobsDir: File,
  private val envelopeFile: File,
  private val stagingDir: File,
  private val lockoutController: PersistedVaultLockoutController,
  private val unwrapper: VaultBackupKeyUnwrapper = VaultBackupKeyUnwrapper(),
  private val snapshotPasses: (File, ByteArray) -> Boolean,
  private val closeVaultSession: () -> Unit,
  private val onRestoreStateChanged: () -> Unit = {},
  private val swapFactory: (
    liveDbFile: File,
    liveBlobsDir: File,
    liveEnvelopeFile: File,
    incomingDbFile: File,
    incomingBlobsDir: File?,
    incomingEnvelopeFile: File,
  ) -> VaultRestoreSwap = { db, blobs, env, inDb, inBlobs, inEnv ->
    VaultRestoreSwap(
      liveDbFile = db,
      liveBlobsDir = blobs,
      liveEnvelopeFile = env,
      incomingDbFile = inDb,
      incomingWalFile = null,
      incomingShmFile = null,
      incomingBlobsDir = inBlobs,
      incomingEnvelopeFile = inEnv,
    )
  },
) {
  private val lock = Any()
  private var hasVerifiedStaging: Boolean = false
  private var pendingBlobCount: Int = 0

  fun checkLockout(): VaultLockoutStatus = lockoutController.currentStatus()

  /**
   * Step 1: Extract and verify the backup archive in [stagingDir] without touching the live vault.
   * Blocks immediately when locked out and records failed attempts on wrong passphrase.
   */
  fun stageAndVerify(input: InputStream, passphrase: CharArray): VaultRestoreStageResult {
    synchronized(lock) {
      try {
        val lockout = lockoutController.currentStatus()
        if (lockout.isLockedOut) {
          return VaultRestoreStageResult.LockedOut(lockout)
        }
        clearStagingLocked()
        val verified = VaultBackupVerifier(
          unwrapper = unwrapper,
          snapshotPasses = snapshotPasses,
        ).verify(
          input = input,
          stagingDir = stagingDir,
          passphrase = passphrase.copyOf(),
        )
        hasVerifiedStaging = true
        pendingBlobCount = verified.blobCount
        return VaultRestoreStageResult.Verified(verified.blobCount)
      } catch (_: VaultPassphraseMismatchException) {
        clearStagingLocked()
        val updated = lockoutController.recordFailedAttempt()
        return if (updated.isLockedOut) {
          VaultRestoreStageResult.LockedOut(updated)
        } else {
          VaultRestoreStageResult.InvalidPassphrase(updated)
        }
      } catch (_: VaultBackupRestoreException) {
        clearStagingLocked()
        return VaultRestoreStageResult.CorruptedArchive("Backup archive is missing required files or failed verification.")
      } catch (_: ZipException) {
        clearStagingLocked()
        return VaultRestoreStageResult.CorruptedArchive("Backup archive is corrupted.")
      } catch (_: IllegalArgumentException) {
        clearStagingLocked()
        return VaultRestoreStageResult.CorruptedArchive("Backup archive contains invalid entries.")
      } catch (_: Exception) {
        clearStagingLocked()
        return VaultRestoreStageResult.Failed("Backup verification failed.")
      } finally {
        Arrays.fill(passphrase, '\u0000')
      }
    }
  }

  /**
   * Step 2: Re-verify the user-re-entered passphrase against the staged envelope, close the
   * active vault session, swap the live files atomically, verify the swapped live DB, and either
   * discard old copies on success or revert completely on failure.
   */
  fun confirmAndSwap(passphrase: CharArray): VaultRestoreOutcome {
    synchronized(lock) {
      var dbKey: ByteArray? = null
      try {
        val lockout = lockoutController.currentStatus()
        if (lockout.isLockedOut) {
          clearStagingLocked()
          return VaultRestoreOutcome.LockedOut(lockout)
        }
        if (!hasVerifiedStaging) {
          clearStagingLocked()
          return VaultRestoreOutcome.FailedRolledBack("No verified backup is ready to restore.")
        }

        val stagedSnapshot = File(stagingDir, "db/vault_snapshot.db")
        val stagedEnvelope = File(stagingDir, "keys/key_envelopes.properties")
        val stagedBlobs = File(stagingDir, "blobs")
        if (!stagedSnapshot.isFile || !stagedEnvelope.isFile) {
          clearStagingLocked()
          return VaultRestoreOutcome.FailedRolledBack("Staged backup files are missing.")
        }

        val wrapped = FileVaultKeyEnvelopeStore(stagedEnvelope).read()?.passphraseWrappedDek
        if (wrapped == null) {
          clearStagingLocked()
          return VaultRestoreOutcome.FailedRolledBack("Staged backup is missing its passphrase envelope.")
        }

        dbKey = try {
          unwrapper.unwrapDatabaseKey(passphrase, wrapped)
        } catch (_: VaultPassphraseMismatchException) {
          val updated = lockoutController.recordFailedAttempt()
          if (updated.isLockedOut) {
            clearStagingLocked()
            return VaultRestoreOutcome.LockedOut(updated)
          }
          return VaultRestoreOutcome.InvalidPassphrase(updated)
        }

        // Write a passphrase-only envelope so any stray/crafted Keystore wrap in an archive
        // is never copied into the live envelope file.
        val sanitizedEnvelope = File(stagingDir, "clean_key_envelopes.properties")
        FileVaultKeyEnvelopeStore(sanitizedEnvelope).write(
          VaultKeyEnvelopes(keystoreWrappedDek = null, passphraseWrappedDek = wrapped),
        )

        closeVaultSession()

        val swap = swapFactory(
          liveDbFile,
          vaultBlobsDir,
          envelopeFile,
          stagedSnapshot,
          stagedBlobs.takeIf { it.isDirectory },
          sanitizedEnvelope,
        )

        val blobCount = pendingBlobCount
        return try {
          swap.apply()
          val probeCopy = dbKey.copyOf()
          val liveOk = try {
            snapshotPasses(liveDbFile, probeCopy)
          } finally {
            Arrays.fill(probeCopy, 0.toByte())
          }
          if (!liveOk) {
            swap.revert()
            clearStagingLocked()
            onRestoreStateChanged()
            VaultRestoreOutcome.FailedRolledBack("Restored database failed integrity verification; original vault kept.")
          } else {
            swap.discardOldCopies()
            lockoutController.recordSuccessfulUnlock()
            clearStagingLocked()
            onRestoreStateChanged()
            VaultRestoreOutcome.Success(blobCount)
          }
        } catch (_: Exception) {
          runCatching { swap.revert() }
          clearStagingLocked()
          onRestoreStateChanged()
          VaultRestoreOutcome.FailedRolledBack("Restore swap failed; original vault kept.")
        }
      } finally {
        dbKey?.let { Arrays.fill(it, 0.toByte()) }
        Arrays.fill(passphrase, '\u0000')
      }
    }
  }

  fun cancelPendingRestore() {
    synchronized(lock) {
      clearStagingLocked()
    }
  }

  private fun clearStagingLocked() {
    hasVerifiedStaging = false
    pendingBlobCount = 0
    if (stagingDir.exists()) {
      stagingDir.deleteRecursively()
    }
  }
}
