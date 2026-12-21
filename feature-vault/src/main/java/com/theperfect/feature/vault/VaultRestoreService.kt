package com.theperfect.feature.vault

import com.theperfect.core.model.security.VaultLockoutStatus
import com.theperfect.core.security.FileVaultKeyEnvelopeStore
import com.theperfect.core.security.PersistedVaultLockoutController
import com.theperfect.core.security.VaultBackupKeyUnwrapper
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
}

/**
 * Backup restore का क्रम:
 * 1. [stage]: backup को staging में खोलकर जाँचता है। Live vault को नहीं छूता।
 * 2. [confirmAndSwap]: passphrase दोबारा जाँचता है, session बंद करता है, live फ़ाइलें बदलता है,
 *    नए DB की जाँच करता है, और विफल होने पर पूरा rollback करता है।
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
) {
  private val lock = Any()
  private val verifier = VaultBackupVerifier(unwrapper, snapshotPasses)
  private var hasVerifiedStaging = false
  private var pendingBlobCount = 0

  fun checkLockout(): VaultLockoutStatus = lockoutController.currentStatus()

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
      val wrapped = FileVaultKeyEnvelopeStore(stagedEnvelope).read()?.passphraseWrappedDek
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

      val outcome = try {
        val replacements = listOf(
          VaultRestoreSwap.Replacement(liveDbFile, sibling(stagedSnapshot, liveDbFile, siblings)),
          VaultRestoreSwap.Replacement(File(liveDbFile.path + "-wal"), null),
          VaultRestoreSwap.Replacement(File(liveDbFile.path + "-shm"), null),
          VaultRestoreSwap.Replacement(liveEnvelopeFile, sibling(sanitizedEnvelope, liveEnvelopeFile, siblings)),
          VaultRestoreSwap.Replacement(liveBlobsDir, sibling(stagedBlobs, liveBlobsDir, siblings)),
        )
        VaultRestoreSwap().swap(replacements)
      } catch (_: Exception) {
        // swap() खुद पुरानी हालत लौटा चुका होता है। यहाँ सिर्फ़ staging साफ़ करना है।
        clearStagingLocked()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("Restore विफल हुआ; पुराना vault सुरक्षित है।")
      }

      val probeKey = key.copyOf()
      val liveOk = try {
        snapshotPasses(liveDbFile, probeKey)
      } catch (_: Exception) {
        false
      } finally {
        Arrays.fill(probeKey, 0.toByte())
      }

      if (!liveOk) {
        runCatching { outcome.revert() }
        clearStagingLocked()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.FailedRolledBack(
          "नए vault की जाँच विफल; पुराना vault वापस लगा दिया गया है।",
        )
      }

      outcome.discardOldCopies()
      lockoutController.recordSuccessfulUnlock()
      val count = pendingBlobCount
      clearStagingLocked()
      onRestoreStateChanged()
      VaultRestoreOutcome.Success(count)
    } finally {
      siblings.forEach { it.deleteRecursively() }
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
