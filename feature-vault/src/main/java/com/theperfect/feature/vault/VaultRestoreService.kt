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
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Arrays
import java.util.TreeMap
import kotlinx.coroutines.CancellationException

private data class StagedSnapshotDigests(
  val attemptId: Long,
  val snapshotSha256: ByteArray,
  val envelopeSha256: ByteArray,
  val manifestSha256: ByteArray?,
  val blobSha256ByPath: Map<String, ByteArray>,
)

sealed interface VaultRestoreStageResult {
  data class Verified(val blobCount: Int) : VaultRestoreStageResult
  data class InvalidPassphrase(val lockoutStatus: VaultLockoutStatus) : VaultRestoreStageResult
  data class LockedOut(val lockoutStatus: VaultLockoutStatus) : VaultRestoreStageResult
  data class Invalid(val message: String) : VaultRestoreStageResult
}

sealed interface VaultRestoreOutcome {
  data class Success(val blobCount: Int) : VaultRestoreOutcome
  data class InvalidPassphrase(val lockoutStatus: VaultLockoutStatus) : VaultRestoreOutcome
  data class InvalidLivePassphrase(val lockoutStatus: VaultLockoutStatus) : VaultRestoreOutcome
  data class LockedOut(val lockoutStatus: VaultLockoutStatus) : VaultRestoreOutcome
  data class FailedRolledBack(val message: String) : VaultRestoreOutcome
  data class RecoveryRequired(val message: String) : VaultRestoreOutcome
}

/**
 * चालू (live) vault को बदलने की अनुमति। SEC-005: जब live vault मौजूद हो, तो overwrite से पहले
 * उसका passphrase जाँचा जाता है। passphrase भूल जाने पर उपयोगकर्ता [ReplaceWithoutAuth] चुन सकता है,
 * जो अलग और स्पष्ट पुष्टि के बाद ही भेजा जाए।
 */
sealed interface LiveVaultAuth {
  /** चालू vault का passphrase। सही होने पर ही overwrite होता है। */
  class Passphrase(val chars: CharArray) : LiveVaultAuth

  /** उपयोगकर्ता ने स्पष्ट पुष्टि दी है कि चालू vault मिटाकर backup से बदलना है (passphrase भूल गए)। */
  data object ReplaceWithoutAuth : LiveVaultAuth
}

/**
 * Backup restore का क्रम:
 * 1. [recoverPendingRestoreIfNeeded]: startup पर किसी अधूरे restore journal की जाँच और deterministic recovery।
 * 2. [stage]: backup को staging में खोलकर DB integrity और हर blob का AEAD सत्यापन करता है। Live vault को नहीं छूता।
 * 3. [confirmAndSwap]: चालू vault का passphrase (यदि live vault मौजूद है), फिर backup passphrase दोबारा जाँचता है,
 *    durable journal लिखता है, session बंद करता है, live फ़ाइलें बदलता है, नए DB की जाँच करता है, और
 *    विफल होने पर verified rollback करता है।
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
  private val onRecoveryRequired: () -> Unit = {},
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
  private var nextAttemptId = 0L
  private var verifiedSnapshotDigests: StagedSnapshotDigests? = null

  /** Serializes a full Vault wipe against staging, restore swaps, and startup journal recovery. */
  fun <R> withExclusiveMaintenance(action: () -> R): R = synchronized(lock) { action() }

  fun checkLockout(): VaultLockoutStatus = lockoutController.currentStatus()

  /** क्या चालू vault का कोई डेटा मौजूद है। उसी स्थिति में overwrite से पहले passphrase माँगा जाता है। */
  fun hasLiveVault(): Boolean = liveEnvelopeFile.isFile || liveDbFile.isFile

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
      } catch (e: CancellationException) {
        clearStagingLocked()
        throw e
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
      val digests = try {
        captureStagedSnapshotDigestsLocked(++nextAttemptId)
      } catch (e: CancellationException) {
        clearStagingLocked()
        throw e
      } catch (_: Exception) {
        clearStagingLocked()
        return@synchronized VaultRestoreStageResult.Invalid("Staged backup की integrity रिकॉर्ड नहीं हो सकी।")
      }
      hasVerifiedStaging = true
      pendingBlobCount = verified.blobCount
      verifiedSnapshotDigests = digests
      VaultRestoreStageResult.Verified(verified.blobCount)
    } finally {
      Arrays.fill(passphrase, '\u0000')
    }
  }

  fun confirmAndSwap(passphrase: CharArray, liveAuth: LiveVaultAuth): VaultRestoreOutcome = synchronized(lock) {
    val siblings = mutableListOf<File>()
    var preserveRecoveryArtifacts = false
    var dbKey: ByteArray? = null
    try {
      val lockout = lockoutController.currentStatus()
      if (lockout.isLockedOut) {
        clearStagingLocked()
        return@synchronized VaultRestoreOutcome.LockedOut(lockout)
      }
      val expectedDigests = verifiedSnapshotDigests
      if (!hasVerifiedStaging || expectedDigests == null) {
        clearStagingLocked()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("कोई सत्यापित backup तैयार नहीं है।")
      }

      // SEC-005: चालू vault मौजूद हो तो उसका passphrase जाँचे बिना कुछ नहीं बदला जाता।
      // गलत होने पर staging रहता है ताकि उपयोगकर्ता दोबारा कोशिश कर सके।
      if (liveAuth is LiveVaultAuth.Passphrase && hasLiveVault()) {
        val liveWrapped = try {
          FileVaultKeyEnvelopeStore(liveEnvelopeFile).read()?.passphraseWrappedDek
        } catch (_: CorruptedKeyEnvelopeException) {
          null
        }
        if (liveWrapped == null) {
          return@synchronized VaultRestoreOutcome.FailedRolledBack(
            "चालू vault की key फ़ाइल नहीं पढ़ी जा सकी; कुछ नहीं बदला गया।",
          )
        }
        val liveKey = try {
          unwrapper.unwrapDatabaseKey(liveAuth.chars, liveWrapped)
        } catch (_: VaultPassphraseMismatchException) {
          val updated = lockoutController.recordFailedAttempt()
          if (updated.isLockedOut) {
            clearStagingLocked()
            return@synchronized VaultRestoreOutcome.LockedOut(updated)
          }
          return@synchronized VaultRestoreOutcome.InvalidLivePassphrase(updated)
        }
        Arrays.fill(liveKey, 0.toByte())
      }

      val stagedSnapshot = File(stagingDir, "db/vault_snapshot.db")
      val stagedEnvelope = File(stagingDir, "keys/key_envelopes.properties")
      val stagedBlobs = File(stagingDir, "blobs")
      if (!stagedSnapshot.isFile || !stagedEnvelope.isFile) {
        clearStagingLocked()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("Staged backup अधूरा है।")
      }
      if (!verifyStagedSnapshotDigestsLocked(expectedDigests)) {
        clearStagingLocked()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("Staged backup बदल गया है; restore रोका गया।")
      }

      val wrapped = try {
        FileVaultKeyEnvelopeStore(stagedEnvelope).read()?.passphraseWrappedDek
      } catch (_: CorruptedKeyEnvelopeException) {
        null
      }
      if (wrapped == null) {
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

      // COREBACKUP-002: अंतिम copy/swap से ठीक पहले सभी staged digests फिर से सत्यापित करें।
      if (!verifyStagedSnapshotDigestsLocked(expectedDigests)) {
        clearStagingLocked()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("Staged backup बदल गया है; restore रोका गया।")
      }
      if (!stagedBlobs.exists()) {
        stagedBlobs.mkdirs()
      }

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
      } catch (e: CancellationException) {
        throw e
      } catch (rollbackFailed: VaultRollbackFailedException) {
        preserveRecoveryArtifacts = true
        onRecoveryRequired()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.RecoveryRequired(
          rollbackFailed.message ?: "Restore और rollback दोनों विफल हुए। Recovery फ़ाइलें सुरक्षित रखी गई हैं।",
        )
      } catch (_: Exception) {
        val rolledBackEntries = journalEntries.map { it.copy(rolledBack = true) }
        journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.ROLLED_BACK, rolledBackEntries))
        if (!journal.clear()) {
          preserveRecoveryArtifacts = true
          onRecoveryRequired()
          onRestoreStateChanged()
          return@synchronized VaultRestoreOutcome.RecoveryRequired(
            "Rollback पूरा हुआ पर restore journal साफ़ नहीं हो सका।",
          )
        }
        clearStagingLocked()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.FailedRolledBack("Restore विफल हुआ; पुराना vault सुरक्षित है।")
      }

      journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.VERIFYING, journalEntries))

      val probeKey = key.copyOf()
      val liveOk = try {
        snapshotPasses(liveDbFile, probeKey)
      } catch (e: CancellationException) {
        throw e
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
          onRecoveryRequired()
          onRestoreStateChanged()
          return@synchronized VaultRestoreOutcome.RecoveryRequired(
            rollbackFailed.message ?: "नए vault की जाँच और rollback दोनों विफल हुए। Recovery फ़ाइलें सुरक्षित रखी गई हैं।",
          )
        }
        val rolledBackEntries = journalEntries.map { it.copy(rolledBack = true) }
        journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.ROLLED_BACK, rolledBackEntries))
        if (!journal.clear()) {
          preserveRecoveryArtifacts = true
          onRecoveryRequired()
          onRestoreStateChanged()
          return@synchronized VaultRestoreOutcome.RecoveryRequired(
            "Rollback पूरा हुआ पर restore journal साफ़ नहीं हो सका।",
          )
        }
        clearStagingLocked()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.FailedRolledBack(
          "नए vault की जाँच विफल; पुराना vault वापस लगा दिया गया है।",
        )
      }

      journal.write(VaultRestoreJournal.Record(VaultRestoreJournal.Phase.COMMITTED, journalEntries))
      outcome.discardOldCopies()
      if (!journal.clear()) {
        preserveRecoveryArtifacts = true
        onRecoveryRequired()
        onRestoreStateChanged()
        return@synchronized VaultRestoreOutcome.RecoveryRequired(
          "Restore लागू हुआ पर restore journal साफ़ नहीं हो सका।",
        )
      }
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
      (liveAuth as? LiveVaultAuth.Passphrase)?.chars?.let { Arrays.fill(it, '\u0000') }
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

  private fun captureStagedSnapshotDigestsLocked(attemptId: Long): StagedSnapshotDigests {
    val snapshotFile = File(stagingDir, "db/vault_snapshot.db")
    val envelopeFile = File(stagingDir, "keys/key_envelopes.properties")
    val manifestFile = File(stagingDir, "manifest.txt")
    val blobsDir = File(stagingDir, "blobs")

    if (!Files.isRegularFile(snapshotFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
      !Files.isRegularFile(envelopeFile.toPath(), LinkOption.NOFOLLOW_LINKS)
    ) {
      throw IOException("Staged snapshot or envelope is not a regular file.")
    }
    val manifestDigest = if (manifestFile.exists() || Files.isSymbolicLink(manifestFile.toPath())) {
      if (!Files.isRegularFile(manifestFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        throw IOException("Staged manifest is not a regular file.")
      }
      sha256File(manifestFile)
    } else {
      null
    }

    val blobDigests = TreeMap<String, ByteArray>()
    if (blobsDir.exists() || Files.isSymbolicLink(blobsDir.toPath())) {
      if (Files.isSymbolicLink(blobsDir.toPath()) || !blobsDir.isDirectory) {
        throw IOException("Staged blobs directory is invalid.")
      }
      val canonicalBlobsRoot = blobsDir.canonicalFile.toPath()
      blobsDir.walkTopDown()
        .onEnter { dir ->
          if (dir == blobsDir) return@onEnter true
          if (Files.isSymbolicLink(dir.toPath()) || !dir.canonicalFile.toPath().startsWith(canonicalBlobsRoot)) {
            throw IOException("Staged blobs directory contains unsafe symlink.")
          }
          true
        }
        .forEach { file ->
          if (file == blobsDir) return@forEach
          val path = file.toPath()
          if (Files.isSymbolicLink(path)) {
            throw IOException("Staged blobs directory contains symbolic link.")
          }
          if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            val rel = file.relativeTo(blobsDir).invariantSeparatorsPath
            blobDigests[rel] = sha256File(file)
          }
        }
    }

    return StagedSnapshotDigests(
      attemptId = attemptId,
      snapshotSha256 = sha256File(snapshotFile),
      envelopeSha256 = sha256File(envelopeFile),
      manifestSha256 = manifestDigest,
      blobSha256ByPath = blobDigests,
    )
  }

  private fun verifyStagedSnapshotDigestsLocked(expected: StagedSnapshotDigests): Boolean {
    val actual = try {
      captureStagedSnapshotDigestsLocked(expected.attemptId)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return false
    }
    if (!MessageDigest.isEqual(expected.snapshotSha256, actual.snapshotSha256)) return false
    if (!MessageDigest.isEqual(expected.envelopeSha256, actual.envelopeSha256)) return false
    val expectedManifest = expected.manifestSha256
    val actualManifest = actual.manifestSha256
    if ((expectedManifest == null) != (actualManifest == null)) return false
    if (expectedManifest != null && actualManifest != null && !MessageDigest.isEqual(expectedManifest, actualManifest)) {
      return false
    }
    if (expected.blobSha256ByPath.keys != actual.blobSha256ByPath.keys) return false
    for ((rel, expectedDigest) in expected.blobSha256ByPath) {
      val actualDigest = actual.blobSha256ByPath[rel] ?: return false
      if (!MessageDigest.isEqual(expectedDigest, actualDigest)) return false
    }
    return true
  }

  private fun sha256File(file: File): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    FileInputStream(file).use { input ->
      while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        if (read > 0) digest.update(buffer, 0, read)
      }
    }
    return digest.digest()
  }

  private fun clearStagingLocked() {
    hasVerifiedStaging = false
    pendingBlobCount = 0
    verifiedSnapshotDigests = null
    if (stagingDir.exists()) {
      stagingDir.deleteRecursively()
    }
  }

  companion object {
    const val INCOMING_SUFFIX = ".restore-in"
  }
}
