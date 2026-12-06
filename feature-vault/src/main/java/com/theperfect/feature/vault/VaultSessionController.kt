package com.theperfect.feature.vault

import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.model.security.VaultAuthMethod
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.core.model.security.VaultRecoveryReason
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.model.security.VaultUnlockOutcome
import com.theperfect.core.security.KeystoreKeyInvalidatedException
import com.theperfect.core.security.VaultKeyHandle
import com.theperfect.core.security.VaultKeyManager
import java.io.Closeable
import java.util.Arrays
import javax.crypto.Cipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Callback that opens an encrypted database session from derived [DatabaseKeyMaterial].
 * Kept as a functional interface so JVM lifecycle tests can verify session open/close and
 * key-material wiping without requiring Android native libsqlcipher.so.
 */
fun interface VaultDatabaseSessionOpener<S : Closeable> {
  fun open(keyMaterial: DatabaseKeyMaterial): S
}

/**
 * Domain-layer vault lifecycle controller (REQ-P2-03, OD-05):
 * - Manages Locked / Unlocked / Uninitialized / RecoveryRequired transitions via [state].
 * - Enforces inactivity auto-lock and domain-layer lock checks on every privileged access.
 * - Immediately closes the active database session and wipes in-memory key handles on lock().
 */
class VaultSessionController<S : Closeable>(
  private val keyManager: VaultKeyManager,
  private val sessionOpener: VaultDatabaseSessionOpener<S>,
  private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
  private val clock: () -> Long = { System.currentTimeMillis() },
) : Closeable {

  init {
    require(idleTimeoutMs > 0L) { "idleTimeoutMs must be positive." }
  }

  private val stateLock = Any()
  private var activeKeyHandle: VaultKeyHandle? = null
  private var activeDatabaseKeyMaterial: DatabaseKeyMaterial? = null
  private var activeSession: S? = null
  private var lastActivityEpochMs: Long = 0L

  private val _state = MutableStateFlow(computeLockedOrUninitializedState(clock()))
  val state: StateFlow<VaultState> = _state.asStateFlow()

  fun refreshState(nowEpochMs: Long = clock()): VaultState = synchronized(stateLock) {
    if (activeKeyHandle != null) {
      if (isIdleTimedOut(nowEpochMs)) {
        lockInternal(nowEpochMs)
      }
    } else if (_state.value !is VaultState.RecoveryRequired) {
      _state.value = computeLockedOrUninitializedState(nowEpochMs)
    }
    _state.value
  }

  fun prepareKeystoreEnrollmentCipher(): Cipher = keyManager.prepareKeystoreEnrollmentCipher()

  fun initializeWithAuthenticatedKeystoreCipher(
    authenticatedEncryptCipher: Cipher,
    optionalPassphrase: CharArray? = null,
    nowEpochMs: Long = clock(),
  ): VaultState = synchronized(stateLock) {
    lockInternal(nowEpochMs)
    val handle = keyManager.initializeWithAuthenticatedKeystoreCipher(
      authenticatedEncryptCipher = authenticatedEncryptCipher,
      optionalPassphrase = optionalPassphrase,
    )
    activateUnlockedSession(handle, VaultAuthMethod.KEYSTORE_AUTH_BOUND, nowEpochMs)
  }

  fun initializeWithPassphraseOnly(
    passphrase: CharArray,
    nowEpochMs: Long = clock(),
  ): VaultState = synchronized(stateLock) {
    lockInternal(nowEpochMs)
    val handle = keyManager.initializeWithPassphraseOnly(passphrase)
    activateUnlockedSession(handle, VaultAuthMethod.PASSPHRASE_KDF, nowEpochMs)
  }

  /**
   * Prepares the Keystore decrypt Cipher for BiometricPrompt.
   * Returns null and updates state honestly if Keystore key was permanently invalidated.
   */
  fun prepareKeystoreUnlockCipher(nowEpochMs: Long = clock()): Cipher? = synchronized(stateLock) {
    val envelopes = keyManager.readEnvelopes() ?: return null
    return try {
      keyManager.prepareKeystoreUnlockCipher()
    } catch (_: KeystoreKeyInvalidatedException) {
      if (envelopes.passphraseWrappedDek == null) {
        _state.value = VaultState.RecoveryRequired(
          VaultRecoveryReason.KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE,
        )
      } else {
        _state.value = computeLockedOrUninitializedState(nowEpochMs)
      }
      null
    }
  }

  fun unlockWithAuthenticatedKeystoreCipher(
    authenticatedDecryptCipher: Cipher,
    nowEpochMs: Long = clock(),
  ): VaultUnlockOutcome = synchronized(stateLock) {
    val result = keyManager.unlockWithAuthenticatedKeystoreCipher(authenticatedDecryptCipher, nowEpochMs)
    handleUnlockResult(result.outcome, result.keyHandle, nowEpochMs)
  }

  fun unlockWithPassphrase(
    passphrase: CharArray,
    nowEpochMs: Long = clock(),
  ): VaultUnlockOutcome = synchronized(stateLock) {
    val result = keyManager.unlockWithPassphrase(passphrase, nowEpochMs)
    handleUnlockResult(result.outcome, result.keyHandle, nowEpochMs)
  }

  fun rewrapKeystoreAfterUnlock(
    authenticatedEncryptCipher: Cipher,
    nowEpochMs: Long = clock(),
  ) = synchronized(stateLock) {
    val handle = requireActiveKeyHandleLocked(nowEpochMs)
    keyManager.rewrapKeystoreWithActiveHandle(handle, authenticatedEncryptCipher)
    touchActivityLocked(nowEpochMs)
  }

  fun reportHardwareBiometricLockout(permanent: Boolean): VaultUnlockOutcome =
    keyManager.reportHardwareBiometricLockout(permanent)

  /**
   * Executes [block] with the active encrypted DB session if and only if the vault is unlocked
   * and within its idle timeout window.
   */
  fun <R> withUnlockedSession(
    nowEpochMs: Long = clock(),
    block: (session: S) -> R,
  ): R = synchronized(stateLock) {
    requireActiveKeyHandleLocked(nowEpochMs)
    val session = activeSession ?: throw VaultLockedException("Vault session is not open.")
    touchActivityLocked(nowEpochMs)
    block(session)
  }

  /**
   * Executes [block] with a short-lived copy of the derived 32-byte file-blob key, wiping the
   * copy in a finally block immediately after [block] returns.
   */
  fun <R> withUnlockedFileBlobKey(
    nowEpochMs: Long = clock(),
    block: (blobKeyCopy: ByteArray) -> R,
  ): R = synchronized(stateLock) {
    val handle = requireActiveKeyHandleLocked(nowEpochMs)
    touchActivityLocked(nowEpochMs)
    val keyCopy = handle.copyFileBlobKeyBytes()
    try {
      block(keyCopy)
    } finally {
      Arrays.fill(keyCopy, 0.toByte())
    }
  }

  /**
   * Explicitly locks the vault, closes the encrypted DB session, and wipes all active key material.
   */
  fun lock(nowEpochMs: Long = clock()): VaultState = synchronized(stateLock) {
    lockInternal(nowEpochMs)
    _state.value
  }

  fun checkIdleTimeout(nowEpochMs: Long = clock()): Boolean = synchronized(stateLock) {
    if (activeKeyHandle != null && isIdleTimedOut(nowEpochMs)) {
      lockInternal(nowEpochMs)
      true
    } else {
      false
    }
  }

  override fun close() {
    lock()
  }

  private fun handleUnlockResult(
    outcome: VaultUnlockOutcome,
    keyHandle: VaultKeyHandle?,
    nowEpochMs: Long,
  ): VaultUnlockOutcome {
    when (outcome) {
      is VaultUnlockOutcome.Success -> {
        val handle = requireNotNull(keyHandle) { "Success outcome must supply a VaultKeyHandle." }
        activateUnlockedSession(handle, outcome.authMethod, nowEpochMs)
      }
      is VaultUnlockOutcome.KeyPermanentlyInvalidated -> {
        if (!outcome.canRecoverWithPassphrase) {
          _state.value = VaultState.RecoveryRequired(
            VaultRecoveryReason.KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE,
          )
        } else {
          _state.value = computeLockedOrUninitializedState(nowEpochMs)
        }
      }
      else -> {
        _state.value = computeLockedOrUninitializedState(nowEpochMs)
      }
    }
    return outcome
  }

  private fun activateUnlockedSession(
    handle: VaultKeyHandle,
    authMethod: VaultAuthMethod,
    nowEpochMs: Long,
  ): VaultState {
    val dbKeyBytes = handle.copyDatabaseKeyBytes()
    val dbKeyMaterial = try {
      DatabaseKeyMaterial.fromBytes(dbKeyBytes)
    } finally {
      Arrays.fill(dbKeyBytes, 0.toByte())
    }

    val openedSession = try {
      sessionOpener.open(dbKeyMaterial)
    } catch (t: Throwable) {
      dbKeyMaterial.wipe()
      handle.wipe()
      throw t
    }

    activeKeyHandle = handle
    activeDatabaseKeyMaterial = dbKeyMaterial
    activeSession = openedSession
    lastActivityEpochMs = nowEpochMs

    val unlocked = VaultState.Unlocked(
      authMethod = authMethod,
      unlockedAtEpochMs = nowEpochMs,
      lastActivityEpochMs = nowEpochMs,
    )
    _state.value = unlocked
    return unlocked
  }

  private fun lockInternal(nowEpochMs: Long) {
    val session = activeSession
    activeSession = null
    try {
      session?.close()
    } finally {
      activeDatabaseKeyMaterial?.wipe()
      activeDatabaseKeyMaterial = null
      activeKeyHandle?.wipe()
      activeKeyHandle = null
      lastActivityEpochMs = 0L
      _state.value = computeLockedOrUninitializedState(nowEpochMs)
    }
  }

  private fun requireActiveKeyHandleLocked(nowEpochMs: Long): VaultKeyHandle {
    val handle = activeKeyHandle ?: throw VaultLockedException("Vault is locked.")
    if (isIdleTimedOut(nowEpochMs)) {
      lockInternal(nowEpochMs)
      throw VaultLockedException("Vault auto-locked after inactivity timeout.")
    }
    if (handle.isWiped()) {
      lockInternal(nowEpochMs)
      throw VaultLockedException("Vault key handle has been wiped.")
    }
    return handle
  }

  private fun isIdleTimedOut(nowEpochMs: Long): Boolean {
    if (lastActivityEpochMs == 0L) return false
    return nowEpochMs >= lastActivityEpochMs + idleTimeoutMs
  }

  private fun touchActivityLocked(nowEpochMs: Long) {
    lastActivityEpochMs = nowEpochMs
    val current = _state.value
    if (current is VaultState.Unlocked) {
      _state.value = current.copy(lastActivityEpochMs = nowEpochMs)
    }
  }

  private fun computeLockedOrUninitializedState(nowEpochMs: Long): VaultState {
    val envelopes = keyManager.readEnvelopes() ?: return VaultState.Uninitialized
    return VaultState.Locked(
      hasKeystoreWrap = envelopes.keystoreWrappedDek != null,
      hasPassphraseWrap = envelopes.passphraseWrappedDek != null,
      lockoutStatus = keyManager.currentLockoutStatus(nowEpochMs),
    )
  }

  companion object {
    const val DEFAULT_IDLE_TIMEOUT_MS: Long = 5L * 60L * 1000L // 5 minutes
  }
}
