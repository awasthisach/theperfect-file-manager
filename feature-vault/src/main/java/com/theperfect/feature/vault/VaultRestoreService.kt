package com.theperfect.feature.vault

import com.theperfect.core.data.db.SnapshotInspection
import com.theperfect.core.model.security.VaultLockoutStatus
import com.theperfect.core.security.CorruptedKeyEnvelopeException
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBackupKeyUnwrapper
import com.theperfect.core.security.VaultBlobCipher
import com.theperfect.core.security.VaultKeyEnvelopes
import com.theperfect.core.security.VaultPassphraseMismatchException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Arrays

sealed interface VaultRestoreStageResult {
  data class Verified(val blobCount: Int) : VaultRestoreStageResult
  data class InvalidPassphrase(val lockoutStatus: VaultLockoutStatus) : VaultRestoreStageResult
  data class LockedOut(val lockoutStatus: VaultLockoutStatus) : VaultRestoreStageResult
  data class Invalid(val message: String) : VaultRestoreStageResult
}

sealed interface VaultRestoreOutcome {
  data class Success(val blobCount: Int) : VaultRestoreOutcome
  data class InvalidPassphrase(val lockoutStatus: VaultLockoutStatus) : VaultRestoreOutcome
  data class LockedOut(val lockoutStatus: VaultLockoutStatus) : VaultRestoreOutcome
  data class FailedRolledBack(val message: String) : VaultRestoreOutcome
  data class RecoveryRequired(val message: String) : VaultRestoreOutcome
}

/**
 * Backup restore का क्रम:
 * 1. [recoverPendingRestoreIfNeeded]: startup पर किसी अधूरे restore journal की जाँच और deterministic recovery।
 * 2. [stage]: backup को staging में खोलकर DB integrity और हर blob का AEAD सत्यापन करता है। Live vault को नहीं छूता।
 * 3. [confirmAndSwap]: passphrase दोबारा जाँचता है, durable journal लिखता है, session बंद करता है,
 *    live फ़ाइलें बदलता है, नए DB की जाँच करता है, और विफल होने पर verified rollback करता है।
 *    यदि rollback स्वयं विफल हो तो [VaultRestoreOutcome.RecoveryRequired] लौटता है और backup फ़ाइलें नहीं मिटतीं।
 *
 * Passphrase और key bytes हर रास्ते पर मिटाए जाते हैं। Path या passphrase कभी log नहीं होते।
 */
class VaultRestoreService(
  private val liveDbFile: File,
  private val liveBlobsDir: File,
  private val liveEnvelopeFile: File,
  private val stagingDir: File,
  private val lockoutController: PersistedVaultLockoutController,
  private val snapshotPasses: (File, ByteArray) -> Boolean,
  private val closeVaultSession: () -> Unit,
  private val onRestoreStateChanged: () -> Unit = {},
  private val unwrapper: VaultBackupKeyUnwrapper = VaultBackupKeyUnwrapper(),
  private val snapshotInspector: (File, ByteArray) -> SnapshotInspection = { file, key ->
    SnapshotInspection(integrityOk = snapshotPasses(file, key))
  },
  private val journalFile: File = File(
    requireNotNull(liveEnvelopeFile.absoluteFile.parentFile ?: liveDbFile.absoluteFile.parentFile) {
      "Restore targets must have a parent directory."
    },
    "restore_journal.properties",
  ),
  private val swapMoveFn: (File, File) -> Unit = VaultRestoreSwap::move,
  blobCipher: VaultBlobCipher = VaultBlobCipher(),
) {
  private val lock = Any()
  private val journal = VaultRestoreJournal(journalFile)
  private val verifier = VaultBackupVerifier(
    unwrapper = unwrapper,
    blobCipher = blobCipher,
    snapshotInspector = snapshotInspector,
  )
  private var hasVerifiedStaging = false
  private var pendingBlobCount = 0

  fun checkLockout(): VaultLockoutStatus = lockoutController.currentStatus()

  fun recoverPendingRestoreIfNeeded(
    notifyStateChanged: Boolean = true,
  ): VaultRestoreJournal.RecoveryResult = synchronized(lock) {
    val result = journal.recoverIfNeeded(swapMoveFn)
    if (notifyStateChanged &&
      (result is VaultRestoreJournal.RecoveryResult.RecoveredCommitted ||
        result is VaultRestoreJournal.RecoveryResult.RecoveredRolledBack)
    ) {
      onRestoreStateChanged()
    }
    result
  }

  fun stage(input: InputStream, passphrase: CharArray): VaultRestoreStageResult = synchronized(lock) {
    try {
      val lockout = lockoutController.currentStatus()
      if (lockout.isLockedOut) {
        return@synchronized VaultRestoreStageResult.LockedOut(lockout)
      }
      clearStagingLocked()
      val verified = try {
        verifier.verify(input, stagingDir, passphrase)
      } catch (_: VaultPassphraseMismatchException) {
        clearStagingLocked()
        val updated = lockoutController.recordFailedAttempt()
        return@synchronized if (updated.isLockedOut) {
          VaultRestoreStageResult.LockedOut(updated)
        } else {
          VaultRestoreStageResult.InvalidPassphrase(updated)
        }
      } catch (e: VaultBackupRestoreException) {
        clearStagingLocked()
        return@synchronized VaultRestoreStageResult.Invalid(e.message.orEmpty())
      } catch (_: CorruptedKeyEnvelopeException) {
        clearStagingLocked()
        return@synchronized VaultRestoreStageResult.Invalid("Backup का key envelope खराब है।")
      } catch (_: Exception) {
        clearStagingLocked()
        return@synchronized VaultRestoreStageResult.Invalid("Backup फ़ाइल पढ़ी नहीं जा सकी।")
      }
      hasVerifiedStaging = true
      pendingBlobCount = verified.blobCount
      VaultRestoreStageResult.Verified(verified.blobCount)
    } finally {
      Arrays.fill(passphrase, '\u0000')
    }
  }

  fun confirmAndSwap(passphrase: CharArray): VaultRestoreOutcome = synchronized(lock) {
    val siblings = mutableListOf<File>()
    var preserveRecoveryArtifacts = false
    var dbKey: ByteArray? = null
    try {
      val lockout = lockoutController.currentStatus()
      if (lockout.isLockedOut) {
        clearStagingLocked()
        return@synchronized VaultRestoreOutcome.LockedOut(lockout)
      }
      if (!hasVerifiedStaging) {
        return@synchronized VaultRestoreOutcome.FailedRolledBack("कोई सत्यापित backup तैयार नहीं है।")
      }

      val stagedSnapshot = File(stagingDir, "db/vault_snapshot.db")
      val stagedEnvelope = File(stagingDir, "keys/key_envelopes.properties")
      val stagedBlobs = File(stagingDir, "blobs").apply { mkdirs() }
      val wrapped = try {
        FileVaultKeyEnvelopeStore(stagedEnvelope).read()?.passphraseWrappedDek
      } catch (_: CorruptedKeyEnvelopeException) {
        null
      }
      if (!stagedSnapshot.isFile || wrapped == null) {
        clearStagingLocked()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("Staged backup अधूरा है।")
      }

      val key = try {
        unwrapper.unwrapDatabaseKey(passphrase, wrapped)
      } catch (_: VaultPassphraseMismatchException) {
        val updated = lockoutController.recordFailedAttempt()
        if (updated.isLockedOut) {
          clearStagingLocked()
          return@synchronized VaultRestoreOutcome.LockedOut(updated)
        }
        return@synchronized VaultRestoreOutcome.InvalidPassphrase(updated)
      }
      dbKey = key

      // सिर्फ़ passphrase वाला envelope लिखा जाता है। Backup में आए किसी भी Keystore wrap को
      // live envelope में नहीं जाने दिया जाता।
      val sanitizedEnvelope = File(stagingDir, "clean_key_envelopes.properties")
      FileVaultKeyEnvelopeStore(sanitizedEnvelope).write(
        VaultKeyEnvelopes(passphraseWrappedDek = wrapped),
      )

      closeVaultSession()

      val replacements = listOf(
        VaultRestoreSwap.Replacement(liveDbFile, sibling(stagedSnapshot, liveDbFile, siblings)),
        VaultRestoreSwap.Replacement(File(liveDbFile.path + "-wal"), null),
        VaultRestoreSwap.Replacement(File(liveDbFile.path + "-shm"), null),
        VaultRestoreSwap.Replacement(liveEnvelopeFile, sibling(sanitizedEnvelope, liveEnvelopeFile, siblings)),
        VaultRestoreSwap.Replacement(liveBlobsDir, sibling(stagedBlobs, liveBlobsDir, siblings)),
      )
      val journalEntries = replacements.map { r ->
        val existed = r.target.exists()
        VaultRestoreJournal.Entry(
          target = r.target,
          bak = if (existed) File(r.target.path + VaultRestoreSwap.BAK_SUFFIX) else null,
          hadTarget = existed,
          incoming = r.incoming,
        )
      }
      journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.PREPARED, journalEntries))
      journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.SWAPPING, journalEntries))

      val outcome = try {
        VaultRestoreSwap(swapMoveFn).swap(replacements)
      } catch (rollbackFailed: VaultRollbackFailedException) {
        preserveRecoveryArtifacts = true
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.RecoveryRequired(
          rollbackFailed.message ?: "Restore और rollback दोनों विफल हुए। Recovery फ़ाइलें सुरक्षित रखी गई हैं।",
        )
      } catch (_: Exception) {
        journal.clear()
        clearStagingLocked()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("Restore विफल हुआ; पुराना vault सुरक्षित है।")
      }

      journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.VERIFYING, journalEntries))

      val probeKey = key.copyOf()
      val liveOk = try {
        snapshotPasses(liveDbFile, probeKey)
      } catch (_: Exception) {
        false
      } finally {
        Arrays.fill(probeKey, 0.toByte())
      }

      if (!liveOk) {
        try {
          outcome.revert()
        } catch (rollbackFailed: VaultRollbackFailedException) {
          preserveRecoveryArtifacts = true
          onRestoreStateChanged()
          return@synchronized VaultRestoreOutcome.RecoveryRequired(
            rollbackFailed.message ?: "नए vault की जाँच और rollback दोनों विफल हुए। Recovery फ़ाइलें सुरक्षित रखी गई हैं।",
          )
        }
        journal.clear()
        clearStagingLocked()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.FailedRolledBack(
          "नए vault की जाँच विफल; पुराना vault वापस लगा दिया गया है।",
        )
      }

      journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.COMMITTED, journalEntries))
      outcome.discardOldCopies()
      journal.clear()
      lockoutController.recordSuccessfulUnlock()
      val count = pendingBlobCount
      clearStagingLocked()
      onRestoreStateChanged()
      VaultRestoreOutcome.Success(count)
    } finally {
      if (!preserveRecoveryArtifacts) {
        siblings.forEach { it.deleteRecursively() }
      }
      dbKey?.let { Arrays.fill(it, 0.toByte()) }
      Arrays.fill(passphrase, '\u0000')
    }
  }

  fun cancelPendingRestore() = synchronized(lock) {
    clearStagingLocked()
  }

  /** Target के पास (उसी folder में) एक temp copy बनाता है, ताकि rename उसी filesystem पर हो। */
  private fun sibling(source: File, target: File, created: MutableList<File>): File {
    val parent = requireNotNull(target.absoluteFile.parentFile) { "Target has no parent folder." }
    val temp = File(parent, target.name + INCOMING_SUFFIX)
    if (temp.exists()) temp.deleteRecursively()
    created += temp
    if (!source.copyRecursively(temp, overwrite = true)) {
      throw IOException("Failed to stage backup file.")
    }
    return temp
  }

  private fun clearStagingLocked() {
    hasVerifiedStaging = false
    pendingBlobCount = 0
    if (stagingDir.exists()) {
      stagingDir.deleteRecursively()
    }
  }

  companion object {
    const val INCOMING_SUFFIX = ".restore-in"
  }
}
