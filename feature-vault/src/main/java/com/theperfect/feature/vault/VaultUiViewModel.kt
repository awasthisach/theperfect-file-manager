package com.theperfect.feature.vault

import com.theperfect.core.model.VaultCatalogRepository
import com.theperfect.core.model.VaultFolder
import com.theperfect.core.model.VaultItemRecord
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.model.security.VaultTamperException
import com.theperfect.core.model.security.VaultUnlockOutcome
import com.theperfect.core.model.security.WeakPassphraseException
import com.theperfect.core.security.PassphrasePolicy
import com.theperfect.core.security.VaultBlobCipher
import java.io.Closeable
import java.io.File
import java.util.Arrays
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-memory decrypted preview for a single vault item while the vault is unlocked.
 * Cleared immediately when the preview closes, the user leaves Vault, or the vault locks.
 */
data class VaultDecryptedItemPreview(
  val itemId: String,
  val displayName: String,
  val contentText: String,
)

/**
 * Typed UI errors for Vault setup, unlock, lockout, and encrypted item operations.
 * Never embeds passphrases, keys, raw paths, or decrypted content.
 */
sealed interface VaultUiError {
  data object PassphraseMismatch : VaultUiError

  data class WeakPassphrase(
    val reasonCode: String,
  ) : VaultUiError

  data class InvalidPassphrase(
    val failedAttempts: Int,
  ) : VaultUiError

  data class LockedOut(
    val failedAttempts: Int,
    val remainingLockoutMs: Long,
  ) : VaultUiError

  data object KeystoreInvalidated : VaultUiError

  data class HardwareBiometricLockout(
    val permanent: Boolean,
  ) : VaultUiError

  data object EmptyItemTitle : VaultUiError

  data object EmptyItemContent : VaultUiError

  data object VaultLocked : VaultUiError

  data object TamperDetected : VaultUiError

  data object BlobNotFound : VaultUiError

  data object OperationFailed : VaultUiError
}

/**
 * Immutable UI state for the Vault screen.
 * [items] and [decryptedPreview] are always empty/null whenever [vaultState] is not [VaultState.Unlocked].
 */
data class VaultUiState(
  val vaultState: VaultState,
  val items: List<VaultItemRecord> = emptyList(),
  val decryptedPreview: VaultDecryptedItemPreview? = null,
  val isBusy: Boolean = false,
  val error: VaultUiError? = null,
)

/**
 * Pure-Kotlin Vault UI controller bridging [VaultSessionController], [VaultCatalogRepository],
 * and [VaultBlobCipher].
 *
 * Security invariants:
 * - Never logs passphrases, keys, filenames, paths, or plaintext.
 * - Wipes every passphrase [CharArray] and intermediate plaintext [ByteArray] in `finally` blocks.
 * - Runs PBKDF2, AEAD encryption/decryption, and file I/O on [ioDispatcher].
 * - Immediately clears [VaultUiState.items] and [VaultUiState.decryptedPreview] on lock or timeout.
 */
class VaultUiViewModel<S : Closeable>(
  private val sessionController: VaultSessionController<S>,
  private val catalogExtractor: (S) -> VaultCatalogRepository,
  private val blobCipher: VaultBlobCipher,
  private val vaultBlobsDir: File,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockEpochMs: () -> Long = System::currentTimeMillis,
  private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : Closeable {

  private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
  private val blobFiles = VaultBlobFiles(vaultBlobsDir)
  private val previewReader = VaultItemPreviewReader(sessionController, blobCipher, blobFiles, ioDispatcher)
  private val blobWriter = VaultBlobWriter(sessionController, blobCipher, blobFiles)
  private val lockEpoch = AtomicLong(0L)
  private val previewStateLock = Any()
  private var previewRequestGeneration: Long = 0L
  private var activePreviewRequestId: Long = 0L
  private var itemsObserverJob: Job? = null

  private val _uiState = MutableStateFlow(
    VaultUiState(vaultState = sessionController.state.value),
  )
  val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

  init {
    scope.launch {
      sessionController.state.collect { latestVaultState ->
        if (latestVaultState !is VaultState.Unlocked) {
          lockEpoch.incrementAndGet()
          stopObservingItems()
          _uiState.update { current ->
            current.copy(
              vaultState = latestVaultState,
              items = emptyList(),
              decryptedPreview = null,
            )
          }
        } else {
          _uiState.update { current ->
            current.copy(vaultState = latestVaultState)
          }
        }
      }
    }
  }

  /**
   * Refreshes vault lock/lockout/idle-timeout state off the caller thread.
   */
  suspend fun refreshState() {
    val latest = try {
      withContext(ioDispatcher) {
        sessionController.refreshState()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // Unreadable vault metadata must not crash the app on every resume. Drop decrypted
      // content from the UI; the session's own lock rules still decide the vault state.
      lockEpoch.incrementAndGet()
      stopObservingItems()
      _uiState.update { current ->
        current.copy(items = emptyList(), decryptedPreview = null)
      }
      return
    }
    if (latest !is VaultState.Unlocked) {
      lockEpoch.incrementAndGet()
      stopObservingItems()
      _uiState.update { current ->
        current.copy(
          vaultState = latest,
          items = emptyList(),
          decryptedPreview = null,
        )
      }
    } else {
      _uiState.update { current ->
        current.copy(vaultState = latest)
      }
      ensureItemsObservedIfUnlocked()
    }
  }

  /**
   * Initializes a brand-new vault with a strong passphrase (OD-05).
   * Both [passphrase] and [confirmPassphrase] are wiped in `finally`.
   */
  suspend fun setupPassphrase(
    passphrase: CharArray,
    confirmPassphrase: CharArray,
  ): Boolean {
    try {
      if (!passphrase.contentEquals(confirmPassphrase)) {
        _uiState.update { it.copy(error = VaultUiError.PassphraseMismatch, isBusy = false) }
        return false
      }
      val currentState = withContext(ioDispatcher) { sessionController.refreshState() }
      if (currentState !is VaultState.Uninitialized) {
        _uiState.update {
          it.copy(
            vaultState = currentState,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        return false
      }
      _uiState.update { it.copy(isBusy = true, error = null) }
      val passphraseCopy = passphrase.copyOf()
      val unlockedState = try {
        withContext(ioDispatcher) {
          sessionController.initializeWithPassphraseOnly(passphraseCopy)
        }
      } catch (weak: WeakPassphraseException) {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.WeakPassphrase(weak.reasonCode),
          )
        }
        return false
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        return false
      } finally {
        Arrays.fill(passphraseCopy, '\u0000')
      }

      onSessionUnlocked(unlockedState)
      return true
    } finally {
      Arrays.fill(passphrase, '\u0000')
      Arrays.fill(confirmPassphrase, '\u0000')
    }
  }

  /**
   * Attempts passphrase unlock against [VaultSessionController], respecting persisted lockout.
   * [passphrase] is always wiped in `finally`.
   */
  suspend fun unlockWithPassphrase(passphrase: CharArray): VaultUnlockOutcome {
    _uiState.update { it.copy(isBusy = true, error = null) }
    val passphraseCopy = passphrase.copyOf()
    try {
      val outcome = try {
        withContext(ioDispatcher) {
          sessionController.unlockWithPassphrase(passphraseCopy)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        return VaultUnlockOutcome.VaultNotInitialized
      }

      when (outcome) {
        is VaultUnlockOutcome.Success -> {
          onSessionUnlocked(sessionController.state.value)
        }
        is VaultUnlockOutcome.InvalidCredentials -> {
          stopObservingItems()
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              items = emptyList(),
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.InvalidPassphrase(outcome.lockoutStatus.failedAttempts),
            )
          }
        }
        is VaultUnlockOutcome.LockedOut -> {
          stopObservingItems()
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              items = emptyList(),
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.LockedOut(
                failedAttempts = outcome.lockoutStatus.failedAttempts,
                remainingLockoutMs = outcome.lockoutStatus.remainingLockoutMs,
              ),
            )
          }
        }
        is VaultUnlockOutcome.KeyPermanentlyInvalidated -> {
          stopObservingItems()
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              items = emptyList(),
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.KeystoreInvalidated,
            )
          }
        }
        is VaultUnlockOutcome.HardwareLockout -> {
          stopObservingItems()
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              items = emptyList(),
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.HardwareBiometricLockout(outcome.permanent),
            )
          }
        }
        VaultUnlockOutcome.VaultNotInitialized -> {
          stopObservingItems()
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              items = emptyList(),
              decryptedPreview = null,
              isBusy = false,
              error = null,
            )
          }
        }
      }
      return outcome
    } finally {
      Arrays.fill(passphraseCopy, '\u0000')
      Arrays.fill(passphrase, '\u0000')
    }
  }

  /**
   * Initializes a brand-new vault with a mandatory strong recovery passphrase AND an auth-bound
   * Keystore key wrap (`ks.*` + `pw.*`). Weak passphrases are rejected before launching biometrics.
   * Both [passphrase] and [confirmPassphrase] are wiped in `finally`.
   */
  suspend fun setupPassphraseWithBiometric(
    passphrase: CharArray,
    confirmPassphrase: CharArray,
    biometricGateway: BiometricAuthGateway,
  ): Boolean {
    try {
      if (!passphrase.contentEquals(confirmPassphrase)) {
        _uiState.update { it.copy(error = VaultUiError.PassphraseMismatch, isBusy = false) }
        return false
      }
      try {
        PassphrasePolicy.validate(passphrase)
      } catch (weak: WeakPassphraseException) {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.WeakPassphrase(weak.reasonCode),
          )
        }
        return false
      }

      val currentState = withContext(ioDispatcher) { sessionController.refreshState() }
      if (currentState !is VaultState.Uninitialized) {
        _uiState.update {
          it.copy(
            vaultState = currentState,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        return false
      }

      if (biometricGateway.checkCapability() != BiometricCapability.AVAILABLE) {
        _uiState.update {
          it.copy(
            vaultState = currentState,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        return false
      }

      _uiState.update { it.copy(isBusy = true, error = null) }
      val encryptCipher = try {
        withContext(ioDispatcher) {
          sessionController.prepareKeystoreEnrollmentCipher()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        return false
      }

      val authResult = try {
        biometricGateway.authenticate(
          BiometricAuthRequest(
            purpose = BiometricAuthPurpose.ENROLL_VAULT_KEY,
            cipher = encryptCipher,
          ),
        )
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        return false
      }

      return when (authResult) {
        is BiometricAuthResult.Success -> {
          val passphraseCopy = passphrase.copyOf()
          val unlockedState = try {
            withContext(ioDispatcher) {
              sessionController.initializeWithAuthenticatedKeystoreCipher(
                authenticatedEncryptCipher = authResult.authenticatedCipher,
                optionalPassphrase = passphraseCopy,
              )
            }
          } catch (weak: WeakPassphraseException) {
            _uiState.update {
              it.copy(
                vaultState = sessionController.state.value,
                isBusy = false,
                error = VaultUiError.WeakPassphrase(weak.reasonCode),
              )
            }
            return false
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            _uiState.update {
              it.copy(
                vaultState = sessionController.state.value,
                isBusy = false,
                error = VaultUiError.OperationFailed,
              )
            }
            return false
          } finally {
            Arrays.fill(passphraseCopy, '\u0000')
          }

          onSessionUnlocked(unlockedState)
          true
        }
        BiometricAuthResult.Cancelled -> {
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              isBusy = false,
              error = null,
            )
          }
          false
        }
        is BiometricAuthResult.HardwareLockout -> {
          val outcome = sessionController.reportHardwareBiometricLockout(authResult.permanent)
          applyBiometricUnlockOutcome(outcome)
          false
        }
        BiometricAuthResult.KeyInvalidated -> {
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              isBusy = false,
              error = VaultUiError.KeystoreInvalidated,
            )
          }
          false
        }
        is BiometricAuthResult.Unavailable,
        is BiometricAuthResult.Error,
        -> {
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              isBusy = false,
              error = VaultUiError.OperationFailed,
            )
          }
          false
        }
      }
    } finally {
      Arrays.fill(passphrase, '\u0000')
      Arrays.fill(confirmPassphrase, '\u0000')
    }
  }

  /**
   * Adds or re-wraps the auth-bound Keystore envelope (`ks.*`) for an already-unlocked vault
   * while preserving the existing passphrase recovery envelope (`pw.*`) byte-for-byte.
   */
  suspend fun enableBiometricForUnlockedVault(
    biometricGateway: BiometricAuthGateway,
  ): Boolean {
    val latest = withContext(ioDispatcher) { sessionController.refreshState() }
    if (latest !is VaultState.Unlocked) {
      handleSessionLockedError()
      return false
    }
    if (biometricGateway.checkCapability() != BiometricCapability.AVAILABLE) {
      _uiState.update {
        it.copy(
          vaultState = latest,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return false
    }

    _uiState.update { it.copy(isBusy = true, error = null) }
    val encryptCipher = try {
      withContext(ioDispatcher) {
        sessionController.prepareKeystoreEnrollmentCipher()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      _uiState.update {
        it.copy(
          vaultState = sessionController.state.value,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return false
    }

    val authResult = try {
      biometricGateway.authenticate(
        BiometricAuthRequest(
          purpose = BiometricAuthPurpose.ENROLL_VAULT_KEY,
          cipher = encryptCipher,
        ),
      )
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      _uiState.update {
        it.copy(
          vaultState = sessionController.state.value,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return false
    }

    return when (authResult) {
      is BiometricAuthResult.Success -> {
        try {
          withContext(ioDispatcher) {
            sessionController.rewrapKeystoreAfterUnlock(authResult.authenticatedCipher)
          }
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              isBusy = false,
              error = null,
            )
          }
          true
        } catch (_: VaultLockedException) {
          handleSessionLockedError()
          false
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              isBusy = false,
              error = VaultUiError.OperationFailed,
            )
          }
          false
        }
      }
      BiometricAuthResult.Cancelled -> {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = null,
          )
        }
        false
      }
      is BiometricAuthResult.HardwareLockout -> {
        sessionController.reportHardwareBiometricLockout(authResult.permanent)
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.HardwareBiometricLockout(authResult.permanent),
          )
        }
        false
      }
      BiometricAuthResult.KeyInvalidated -> {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.KeystoreInvalidated,
          )
        }
        false
      }
      is BiometricAuthResult.Unavailable,
      is BiometricAuthResult.Error,
      -> {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        false
      }
    }
  }

  /**
   * Attempts Keystore-backed biometric/device-credential unlock while enforcing persisted lockout:
   * - Never launches [biometricGateway] during an active lockout cooldown.
   * - Never increments lockout counters on user cancellation or negative-button dismissal.
   * - Routes hardware lockout through [VaultSessionController.reportHardwareBiometricLockout].
   * - Surfaces permanent Keystore invalidation honestly without altering recovery state.
   *
   * @return the [VaultUnlockOutcome] when an unlock or lockout outcome was produced, or `null`
   *   when the prompt was cancelled or biometric capability was unavailable without attempting unwrap.
   */
  suspend fun unlockWithBiometric(
    biometricGateway: BiometricAuthGateway,
  ): VaultUnlockOutcome? {
    val latest = withContext(ioDispatcher) { sessionController.refreshState() }
    when (latest) {
      VaultState.Uninitialized -> {
        applyBiometricUnlockOutcome(VaultUnlockOutcome.VaultNotInitialized)
        return VaultUnlockOutcome.VaultNotInitialized
      }
      is VaultState.Unlocked -> {
        onSessionUnlocked(latest)
        return VaultUnlockOutcome.Success(latest.authMethod)
      }
      is VaultState.RecoveryRequired -> {
        val outcome = VaultUnlockOutcome.KeyPermanentlyInvalidated(canRecoverWithPassphrase = false)
        applyBiometricUnlockOutcome(outcome)
        return outcome
      }
      is VaultState.Locked -> {
        if (latest.lockoutStatus.isLockedOut) {
          val outcome = VaultUnlockOutcome.LockedOut(latest.lockoutStatus)
          applyBiometricUnlockOutcome(outcome)
          return outcome
        }
        if (!latest.hasKeystoreWrap) {
          _uiState.update {
            it.copy(
              vaultState = latest,
              items = emptyList(),
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.OperationFailed,
            )
          }
          return null
        }
      }
    }

    if (biometricGateway.checkCapability() != BiometricCapability.AVAILABLE) {
      _uiState.update {
        it.copy(
          vaultState = latest,
          items = emptyList(),
          decryptedPreview = null,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return null
    }

    _uiState.update { it.copy(isBusy = true, error = null) }
    val decryptCipher = try {
      withContext(ioDispatcher) {
        sessionController.prepareKeystoreUnlockCipher()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      _uiState.update {
        it.copy(
          vaultState = sessionController.state.value,
          items = emptyList(),
          decryptedPreview = null,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return null
    }

    if (decryptCipher == null) {
      val postState = sessionController.state.value
      val canRecover = postState !is VaultState.RecoveryRequired && latest.hasPassphraseWrap
      val outcome = VaultUnlockOutcome.KeyPermanentlyInvalidated(
        canRecoverWithPassphrase = canRecover,
      )
      applyBiometricUnlockOutcome(outcome)
      return outcome
    }

    val authResult = try {
      biometricGateway.authenticate(
        BiometricAuthRequest(
          purpose = BiometricAuthPurpose.UNLOCK_VAULT,
          cipher = decryptCipher,
        ),
      )
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      _uiState.update {
        it.copy(
          vaultState = sessionController.state.value,
          items = emptyList(),
          decryptedPreview = null,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return null
    }

    return when (authResult) {
      is BiometricAuthResult.Success -> {
        val outcome = try {
          withContext(ioDispatcher) {
            sessionController.unlockWithAuthenticatedKeystoreCipher(authResult.authenticatedCipher)
          }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          _uiState.update {
            it.copy(
              vaultState = sessionController.state.value,
              items = emptyList(),
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.OperationFailed,
            )
          }
          return null
        }
        applyBiometricUnlockOutcome(outcome)
        outcome
      }
      BiometricAuthResult.Cancelled -> {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = null,
          )
        }
        null
      }
      is BiometricAuthResult.HardwareLockout -> {
        val outcome = sessionController.reportHardwareBiometricLockout(authResult.permanent)
        applyBiometricUnlockOutcome(outcome)
        outcome
      }
      BiometricAuthResult.KeyInvalidated -> {
        val outcome = VaultUnlockOutcome.KeyPermanentlyInvalidated(
          canRecoverWithPassphrase = latest.hasPassphraseWrap,
        )
        applyBiometricUnlockOutcome(outcome)
        outcome
      }
      is BiometricAuthResult.Unavailable,
      is BiometricAuthResult.Error,
      -> {
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = VaultUiError.OperationFailed,
          )
        }
        null
      }
    }
  }

  private suspend fun applyBiometricUnlockOutcome(outcome: VaultUnlockOutcome) {
    when (outcome) {
      is VaultUnlockOutcome.Success -> {
        onSessionUnlocked(sessionController.state.value)
      }
      is VaultUnlockOutcome.InvalidCredentials -> {
        stopObservingItems()
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = VaultUiError.InvalidPassphrase(outcome.lockoutStatus.failedAttempts),
          )
        }
      }
      is VaultUnlockOutcome.LockedOut -> {
        stopObservingItems()
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = VaultUiError.LockedOut(
              failedAttempts = outcome.lockoutStatus.failedAttempts,
              remainingLockoutMs = outcome.lockoutStatus.remainingLockoutMs,
            ),
          )
        }
      }
      is VaultUnlockOutcome.KeyPermanentlyInvalidated -> {
        stopObservingItems()
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = VaultUiError.KeystoreInvalidated,
          )
        }
      }
      is VaultUnlockOutcome.HardwareLockout -> {
        stopObservingItems()
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = VaultUiError.HardwareBiometricLockout(outcome.permanent),
          )
        }
      }
      VaultUnlockOutcome.VaultNotInitialized -> {
        stopObservingItems()
        _uiState.update {
          it.copy(
            vaultState = sessionController.state.value,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
            error = null,
          )
        }
      }
    }
  }

  /**
   * Encrypts a UTF-8 text note with [VaultBlobCipher], writes the ciphertext atomically to
   * [vaultBlobsDir], and records its metadata in Room via [VaultCatalogRepository].
   */
  suspend fun addEncryptedNote(
    displayName: String,
    plaintextContent: String,
  ): VaultItemRecord? {
    val cleanTitle = displayName.trim()
    if (cleanTitle.isEmpty()) {
      _uiState.update { it.copy(error = VaultUiError.EmptyItemTitle) }
      return null
    }
    if (plaintextContent.isBlank()) {
      _uiState.update { it.copy(error = VaultUiError.EmptyItemContent) }
      return null
    }

    _uiState.update { it.copy(isBusy = true, error = null) }
    val plaintextBytes = plaintextContent.toByteArray(Charsets.UTF_8)
    try {
      val createdRecord = withContext(ioDispatcher) {
        val repo = sessionController.withUnlockedSession { catalogExtractor(it) }
        val now = clockEpochMs()
        ensureDefaultFolder(repo, now)

        val itemId = idGenerator()
        val relativePath = "$itemId$BLOB_EXTENSION"
        val written = blobWriter.writeEncryptedNote(itemId, relativePath, plaintextBytes)
        val targetFile = written.file
        val contentSha256 = written.contentSha256

        val record = VaultItemRecord(
          id = itemId,
          folderId = DEFAULT_FOLDER_ID,
          displayName = cleanTitle,
          mimeType = MIME_TYPE_PLAIN_TEXT,
          sizeBytes = plaintextBytes.size.toLong(),
          contentSha256 = contentSha256,
          storageRelativePath = relativePath,
          createdAtEpochMs = now,
          updatedAtEpochMs = now,
        )

        try {
          repo.upsertItem(record)
        } catch (dbError: Throwable) {
          targetFile.delete()
          throw dbError
        }
        record
      }

      _uiState.update { current ->
        current.copy(
          vaultState = sessionController.state.value,
          isBusy = false,
          error = null,
        )
      }
      return createdRecord
    } catch (_: VaultLockedException) {
      handleSessionLockedError()
      return null
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      _uiState.update {
        it.copy(
          vaultState = sessionController.state.value,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return null
    } finally {
      Arrays.fill(plaintextBytes, 0.toByte())
    }
  }

  /**
   * Authenticates and decrypts the encrypted blob for [item] into an in-memory preview.
   */
  suspend fun openItemPreview(item: VaultItemRecord): VaultDecryptedItemPreview? {
    val startSessionGeneration = sessionController.sessionGeneration.value
    val startLockEpoch = lockEpoch.get()
    val requestId = synchronized(previewStateLock) {
      if (!isPreviewSessionCurrent(startSessionGeneration, startLockEpoch)) {
        null
      } else {
        val id = ++previewRequestGeneration
        activePreviewRequestId = id
        _uiState.update { current -> current.copy(isBusy = true, error = null) }
        id
      }
    }
    if (requestId == null) {
      if (sessionController.state.value !is VaultState.Unlocked) {
        handleSessionLockedError()
      }
      return null
    }
    try {
      val preview = previewReader.readOrNull(item)
      val stillCurrent = synchronized(previewStateLock) {
        isPreviewRequestCurrentLocked(startSessionGeneration, startLockEpoch, requestId)
      }
      if (!stillCurrent) {
        clearPreviewBusyIfLocked()
        return null
      }

      if (preview == null) {
        synchronized(previewStateLock) {
          if (isPreviewRequestCurrentLocked(startSessionGeneration, startLockEpoch, requestId)) {
            activePreviewRequestId = 0L
            _uiState.update { current ->
              current.copy(
                isBusy = false,
                decryptedPreview = null,
                error = VaultUiError.BlobNotFound,
              )
            }
          }
        }
        clearPreviewBusyIfLocked()
        return null
      }

      val published = synchronized(previewStateLock) {
        if (!isPreviewRequestCurrentLocked(startSessionGeneration, startLockEpoch, requestId)) {
          false
        } else {
          activePreviewRequestId = 0L
          _uiState.update { current ->
            current.copy(
              vaultState = sessionController.state.value,
              decryptedPreview = preview,
              isBusy = false,
              error = null,
            )
          }
          true
        }
      }
      if (!published) {
        clearPreviewBusyIfLocked()
        return null
      }
      return preview
    } catch (_: VaultLockedException) {
      handleSessionLockedError()
      return null
    } catch (_: VaultTamperException) {
      synchronized(previewStateLock) {
        if (isPreviewRequestCurrentLocked(startSessionGeneration, startLockEpoch, requestId)) {
          activePreviewRequestId = 0L
          _uiState.update { current ->
            current.copy(
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.TamperDetected,
            )
          }
        }
      }
      clearPreviewBusyIfLocked()
      return null
    } catch (e: CancellationException) {
      synchronized(previewStateLock) {
        if (previewRequestGeneration == requestId && activePreviewRequestId == requestId) {
          activePreviewRequestId = 0L
          _uiState.update { current -> current.copy(isBusy = false) }
        }
      }
      throw e
    } catch (_: Exception) {
      synchronized(previewStateLock) {
        if (isPreviewRequestCurrentLocked(startSessionGeneration, startLockEpoch, requestId)) {
          activePreviewRequestId = 0L
          _uiState.update { current ->
            current.copy(
              decryptedPreview = null,
              isBusy = false,
              error = VaultUiError.OperationFailed,
            )
          }
        }
      }
      clearPreviewBusyIfLocked()
      return null
    } finally {
      synchronized(previewStateLock) {
        if (activePreviewRequestId == requestId) {
          activePreviewRequestId = 0L
        }
      }
    }
  }

  fun closeItemPreview() {
    synchronized(previewStateLock) {
      previewRequestGeneration++
      val clearedActivePreview = activePreviewRequestId != 0L
      activePreviewRequestId = 0L
      _uiState.update { current ->
        if (clearedActivePreview) {
          current.copy(decryptedPreview = null, isBusy = false)
        } else {
          current.copy(decryptedPreview = null)
        }
      }
    }
  }

  fun clearError() {
    _uiState.update { it.copy(error = null) }
  }

  /**
   * Deletes [item] from the encrypted Room catalog and removes its encrypted blob file.
   */
  suspend fun deleteItem(item: VaultItemRecord): Boolean {
    _uiState.update { it.copy(isBusy = true, error = null) }
    try {
      withContext(ioDispatcher) {
        val repo = sessionController.withUnlockedSession { catalogExtractor(it) }
        repo.deleteItem(item.id)
        blobFiles.deleteBlobFileIfExists(item.storageRelativePath)
      }
      _uiState.update { current ->
        current.copy(
          vaultState = sessionController.state.value,
          decryptedPreview = if (current.decryptedPreview?.itemId == item.id) null else current.decryptedPreview,
          isBusy = false,
          error = null,
        )
      }
      return true
    } catch (_: VaultLockedException) {
      handleSessionLockedError()
      return false
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      _uiState.update {
        it.copy(
          vaultState = sessionController.state.value,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
      return false
    }
  }

  /**
   * Explicitly locks the vault: immediately clears items & decrypted preview from UI state,
   * cancels DB flow observation, closes the encrypted DB session, and wipes active key material.
   */
  suspend fun lock() {
    lockEpoch.incrementAndGet()
    stopObservingItems()
    _uiState.update { current ->
      current.copy(
        items = emptyList(),
        decryptedPreview = null,
        isBusy = false,
        error = null,
      )
    }
    val lockedState = withContext(ioDispatcher) {
      sessionController.lock()
    }
    _uiState.update { current ->
      current.copy(
        vaultState = lockedState,
        items = emptyList(),
        decryptedPreview = null,
        isBusy = false,
      )
    }
  }

  override fun close() {
    lockEpoch.incrementAndGet()
    stopObservingItems()
    _uiState.update {
      it.copy(
        items = emptyList(),
        decryptedPreview = null,
        isBusy = false,
        error = null,
      )
    }
    scope.cancel()
    sessionController.lock()
  }

  private suspend fun onSessionUnlocked(unlockedState: VaultState) {
    try {
      val repo = withContext(ioDispatcher) {
        val catalog = sessionController.withUnlockedSession { catalogExtractor(it) }
        ensureDefaultFolder(catalog, clockEpochMs())
        catalog
      }
      _uiState.update {
        it.copy(
          vaultState = unlockedState,
          isBusy = false,
          error = null,
        )
      }
      startObservingItems(repo)
    } catch (_: VaultLockedException) {
      handleSessionLockedError()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      _uiState.update {
        it.copy(
          vaultState = sessionController.state.value,
          isBusy = false,
          error = VaultUiError.OperationFailed,
        )
      }
    }
  }

  private suspend fun ensureItemsObservedIfUnlocked() {
    if (itemsObserverJob?.isActive == true) return
    val repo = try {
      withContext(ioDispatcher) {
        sessionController.withUnlockedSession { catalogExtractor(it) }
      }
    } catch (_: VaultLockedException) {
      handleSessionLockedError()
      return
    }
    startObservingItems(repo)
  }

  private fun startObservingItems(repo: VaultCatalogRepository) {
    stopObservingItems()
    itemsObserverJob = scope.launch(ioDispatcher) {
      try {
        repo.observeItemsInFolder(DEFAULT_FOLDER_ID, includeTrashed = false).collect { records ->
          if (sessionController.state.value is VaultState.Unlocked) {
            _uiState.update { current ->
              if (current.vaultState is VaultState.Unlocked) {
                current.copy(items = records)
              } else {
                current.copy(items = emptyList(), decryptedPreview = null)
              }
            }
          }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        if (sessionController.state.value !is VaultState.Unlocked) {
          _uiState.update { it.copy(items = emptyList(), decryptedPreview = null) }
        }
      }
    }
  }

  private fun stopObservingItems() {
    itemsObserverJob?.cancel()
    itemsObserverJob = null
  }

  private fun isPreviewSessionCurrent(
    startSessionGeneration: Long,
    startLockEpoch: Long,
  ): Boolean =
    lockEpoch.get() == startLockEpoch &&
      sessionController.sessionGeneration.value == startSessionGeneration &&
      sessionController.state.value is VaultState.Unlocked

  private fun isPreviewRequestCurrentLocked(
    startSessionGeneration: Long,
    startLockEpoch: Long,
    requestId: Long,
  ): Boolean =
    previewRequestGeneration == requestId &&
      isPreviewSessionCurrent(startSessionGeneration, startLockEpoch)

  private fun clearPreviewBusyIfLocked() {
    if (sessionController.state.value !is VaultState.Unlocked) {
      _uiState.update { current ->
        val latest = sessionController.state.value
        if (latest !is VaultState.Unlocked) {
          current.copy(
            vaultState = latest,
            items = emptyList(),
            decryptedPreview = null,
            isBusy = false,
          )
        } else {
          current
        }
      }
    }
  }

  private fun handleSessionLockedError() {
    lockEpoch.incrementAndGet()
    stopObservingItems()
    _uiState.update {
      it.copy(
        vaultState = sessionController.state.value,
        items = emptyList(),
        decryptedPreview = null,
        isBusy = false,
        error = VaultUiError.VaultLocked,
      )
    }
  }

  private suspend fun ensureDefaultFolder(
    repo: VaultCatalogRepository,
    nowEpochMs: Long,
  ) {
    repo.upsertFolder(
      VaultFolder(
        id = DEFAULT_FOLDER_ID,
        name = DEFAULT_FOLDER_NAME,
        parentId = null,
        createdAtEpochMs = nowEpochMs,
        updatedAtEpochMs = nowEpochMs,
      ),
    )
  }

  companion object {
    const val DEFAULT_FOLDER_ID: String = "vault-root"
    const val DEFAULT_FOLDER_NAME: String = "Vault"
    const val BLOB_EXTENSION: String = ".tpvb"
    // In-memory text preview cap: larger blobs are not decrypted into the heap (A3, OOM guard).
    const val MAX_PREVIEW_BLOB_BYTES: Long = VaultItemPreviewReader.MAX_PREVIEW_BLOB_BYTES
    const val MIME_TYPE_PLAIN_TEXT: String = "text/plain"
  }
}
