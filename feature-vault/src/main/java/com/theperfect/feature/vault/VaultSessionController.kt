package com.theperfect.feature.vault

import android.os.SystemClock
import com.theperfect.core.data.db.DatabaseKeyMaterial
import com.theperfect.core.model.security.VaultAuthMethod
import com.theperfect.core.model.security.VaultLockedException
import com.theperfect.core.model.security.VaultRecoveryReason
import com.theperfect.core.model.security.VaultState
import com.theperfect.core.model.security.VaultUnlockOutcome
import com.theperfect.core.security.CorruptedKeyEnvelopeException
import com.theperfect.core.security.KeystoreKeyInvalidatedException
import com.theperfect.core.security.VaultKeyHandle
import com.theperfect.core.security.VaultKeyManager
import java.io.Closeable
import java.util.Arrays
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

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
 * - Enforces inactivity auto-lock via monotonic elapsed-realtime clock ([monotonicClock]) and
 *   treats any backward monotonic jump (reboot) as expired.
 * - Closes the active database session after in-flight operations finish and wipes in-memory keys
 *   on lock().
 */
class VaultSessionController<S : Closeable>(
  private val keyManager: VaultKeyManager,
  private val sessionOpener: VaultDatabaseSessionOpener<S>,
  private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
  private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() },
  private val startupRecoveryRequired: Boolean = false,
) : Closeable {

  init {
    require(idleTimeoutMs > 0L) { "idleTimeoutMs must be positive." }
  }

  private val stateLock = Any()
  private var currentIdleTimeoutMs: Long = idleTimeoutMs
  private var activeKeyHandle: VaultKeyHandle? = null
  private var activeDatabaseKeyMaterial: DatabaseKeyMaterial? = null
  private var activeSession: S? = null
  private var lastActivityElapsedMs: Long? = null
  private var activeSessionOperations: Int = 0
  private var isSessionClosing: Boolean = false
  private var destructiveWipeInProgress: Boolean = false
  private var wipeRecoveryRequired: Boolean = false
  private var restoreRecoveryRequired: Boolean = startupRecoveryRequired

  private val _state = MutableStateFlow(
    if (restoreRecoveryRequired) {
      VaultState.RecoveryRequired(VaultRecoveryReason.RESTORE_RECOVERY_REQUIRED)
    } else {
      computeLockedOrUninitializedState(monotonicClock())
    },
  )
  val state: StateFlow<VaultState> = _state.asStateFlow()
  private val _sessionGeneration = MutableStateFlow(0L)
  val sessionGeneration: StateFlow<Long> = _sessionGeneration.asStateFlow()

  fun markRestoreRecoveryRequired(nowElapsedMs: Long = monotonicClock()) = synchronized(stateLock) {
    restoreRecoveryRequired = true
    lockInternal(nowElapsedMs)
    _state.value = VaultState.RecoveryRequired(VaultRecoveryReason.RESTORE_RECOVERY_REQUIRED)
  }

  fun refreshState(nowElapsedMs: Long = monotonicClock()): VaultState = synchronized(stateLock) {
    if (destructiveWipeInProgress || wipeRecoveryRequired || restoreRecoveryRequired) {
      if (restoreRecoveryRequired) {
        _state.value = VaultState.RecoveryRequired(VaultRecoveryReason.RESTORE_RECOVERY_REQUIRED)
      }
      return@synchronized _state.value
    }
    if (activeKeyHandle != null) {
      if (isIdleTimedOut(nowElapsedMs)) {
        lockInternal(nowElapsedMs)
      }
    } else if (_state.value !is VaultState.RecoveryRequired) {
      _state.value = computeLockedOrUninitializedState(nowElapsedMs)
    }
    _state.value
  }

  fun prepareKeystoreEnrollmentCipher(): Cipher = synchronized(stateLock) {
    check(!destructiveWipeInProgress && !wipeRecoveryRequired && !restoreRecoveryRequired) {
      "Vault wipe/restore recovery is required."
    }
    keyManager.prepareKeystoreEnrollmentCipher()
  }

  fun initializeWithAuthenticatedKeystoreCipher(
    authenticatedEncryptCipher: Cipher,
    optionalPassphrase: CharArray? = null,
    nowElapsedMs: Long = monotonicClock(),
  ): VaultState = synchronized(stateLock) {
    check(!destructiveWipeInProgress && !wipeRecoveryRequired && !restoreRecoveryRequired) {
      "Vault wipe/restore recovery is required before initialization."
    }
    check(keyManager.readEnvelopes() == null && _state.value is VaultState.Uninitialized) {
      "Vault is already initialized or requires recovery."
    }
    lockInternal(nowElapsedMs)
    val handle = keyManager.initializeWithAuthenticatedKeystoreCipher(
      authenticatedEncryptCipher = authenticatedEncryptCipher,
      optionalPassphrase = optionalPassphrase,
    )
    activateUnlockedSession(handle, VaultAuthMethod.KEYSTORE_AUTH_BOUND, nowElapsedMs)
  }

  fun initializeWithPassphraseOnly(
    passphrase: CharArray,
    nowElapsedMs: Long = monotonicClock(),
  ): VaultState = synchronized(stateLock) {
    check(!destructiveWipeInProgress && !wipeRecoveryRequired && !restoreRecoveryRequired) {
      "Vault wipe/restore recovery is required before initialization."
    }
    check(keyManager.readEnvelopes() == null && _state.value is VaultState.Uninitialized) {
      "Vault is already initialized or requires recovery."
    }
    lockInternal(nowElapsedMs)
    val handle = keyManager.initializeWithPassphraseOnly(passphrase)
    activateUnlockedSession(handle, VaultAuthMethod.PASSPHRASE_KDF, nowElapsedMs)
  }

  /**
   * Prepares the Keystore decrypt Cipher for BiometricPrompt.
   * Returns null and updates state honestly if Keystore key was permanently invalidated.
   */
  fun prepareKeystoreUnlockCipher(nowElapsedMs: Long = monotonicClock()): Cipher? = synchronized(stateLock) {
    if (destructiveWipeInProgress || wipeRecoveryRequired || restoreRecoveryRequired) return@synchronized null
    val envelopes = try {
      keyManager.readEnvelopes()
    } catch (_: CorruptedKeyEnvelopeException) {
      _state.value = VaultState.RecoveryRequired(VaultRecoveryReason.CORRUPTED_KEY_ENVELOPE)
      return null
    } ?: return null
    return try {
      keyManager.prepareKeystoreUnlockCipher()
    } catch (_: KeystoreKeyInvalidatedException) {
      if (envelopes.passphraseWrappedDek == null) {
        _state.value = VaultState.RecoveryRequired(
          VaultRecoveryReason.KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE,
        )
      } else {
        _state.value = computeLockedOrUninitializedState(nowElapsedMs)
      }
      null
    }
  }

  fun unlockWithAuthenticatedKeystoreCipher(
    authenticatedDecryptCipher: Cipher,
    nowElapsedMs: Long = monotonicClock(),
  ): VaultUnlockOutcome = synchronized(stateLock) {
    waitWhileSessionClosingLocked()
    if (destructiveWipeInProgress || wipeRecoveryRequired || restoreRecoveryRequired) {
      return@synchronized VaultUnlockOutcome.VaultNotInitialized
    }
    val result = keyManager.unlockWithAuthenticatedKeystoreCipher(authenticatedDecryptCipher, nowElapsedMs)
    handleUnlockResult(result.outcome, result.keyHandle, nowElapsedMs)
  }

  fun unlockWithPassphrase(
    passphrase: CharArray,
    nowElapsedMs: Long = monotonicClock(),
  ): VaultUnlockOutcome = synchronized(stateLock) {
    waitWhileSessionClosingLocked()
    if (destructiveWipeInProgress || wipeRecoveryRequired || restoreRecoveryRequired) {
      return@synchronized VaultUnlockOutcome.VaultNotInitialized
    }
    val result = keyManager.unlockWithPassphrase(passphrase, nowElapsedMs)
    handleUnlockResult(result.outcome, result.keyHandle, nowElapsedMs)
  }

  fun rewrapKeystoreAfterUnlock(
    authenticatedEncryptCipher: Cipher,
    nowElapsedMs: Long = monotonicClock(),
  ) = synchronized(stateLock) {
    val handle = requireActiveKeyHandleLocked(nowElapsedMs)
    keyManager.rewrapKeystoreWithActiveHandle(handle, authenticatedEncryptCipher)
    touchActivityLocked(nowElapsedMs)
  }

  fun reportHardwareBiometricLockout(permanent: Boolean): VaultUnlockOutcome =
    keyManager.reportHardwareBiometricLockout(permanent)

  /**
   * Executes [block] with the active encrypted DB session if and only if the vault is unlocked
   * and within its idle timeout window.
   */
  /** Runs [block] with a temporary copy of the active DB key; the copy is wiped afterwards. */
  fun <R> withDatabaseKeyCopy(block: (ByteArray) -> R): R = synchronized(stateLock) {
    requireActiveKeyHandleLocked(monotonicClock())
    val material = activeDatabaseKeyMaterial ?: throw VaultLockedException("Vault session is not open.")
    val copy = material.copyBytes()
    try {
      block(copy)
    } finally {
      Arrays.fill(copy, 0.toByte())
    }
  }

  fun <R> withUnlockedSession(
    nowElapsedMs: Long = monotonicClock(),
    block: (session: S) -> R,
  ): R = synchronized(stateLock) {
    requireActiveKeyHandleLocked(nowElapsedMs)
    val session = activeSession ?: throw VaultLockedException("Vault session is not open.")
    touchActivityLocked(nowElapsedMs)
    block(session)
  }

  /**
   * Executes a suspending operation against the active session and prevents it from being closed
   * until the operation completes.
   */
  suspend fun <R> withUnlockedSessionSuspending(
    nowElapsedMs: Long = monotonicClock(),
    block: suspend (session: S) -> R,
  ): R {
    val session = synchronized(stateLock) {
      requireActiveKeyHandleLocked(nowElapsedMs)
      val active = activeSession ?: throw VaultLockedException("Vault session is not open.")
      touchActivityLocked(nowElapsedMs)
      activeSessionOperations += 1
      active
    }

    try {
      return withContext(Dispatchers.IO) { block(session) }
    } finally {
      synchronized(stateLock) {
        activeSessionOperations -= 1
        if (activeSessionOperations == 0) {
          notifySessionWaitersLocked()
        }
      }
    }
  }

  /**
   * Executes [block] with a short-lived copy of the derived 32-byte file-blob key, wiping the
   * copy in a finally block immediately after [block] returns.
   */
  fun <R> withUnlockedFileBlobKey(
    nowElapsedMs: Long = monotonicClock(),
    block: (blobKeyCopy: ByteArray) -> R,
  ): R = synchronized(stateLock) {
    val handle = requireActiveKeyHandleLocked(nowElapsedMs)
    touchActivityLocked(nowElapsedMs)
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
  fun lock(nowElapsedMs: Long = monotonicClock()): VaultState = synchronized(stateLock) {
    lockInternal(nowElapsedMs)
    _state.value
  }

  /** Holds the lifecycle monitor, blocks new unlock/setup attempts, and waits for active work. */
  fun <R> withDestructiveWipeGate(action: () -> R): R = synchronized(stateLock) {
    check(!destructiveWipeInProgress) { "Another Vault wipe is already in progress." }
    destructiveWipeInProgress = true
    try {
      lockInternal(monotonicClock())
      val result = action()
      wipeRecoveryRequired = false
      result
    } catch (failure: Throwable) {
      // The durable intent remains on disk. Keep the in-process vault fail-closed until restart
      // replays the idempotent cleanup rather than allowing unlock against a partially wiped vault.
      wipeRecoveryRequired = true
      throw failure
    } finally {
      activeSession?.let { session -> runCatching { session.close() } }
      activeSession = null
      activeDatabaseKeyMaterial?.wipe()
      activeDatabaseKeyMaterial = null
      activeKeyHandle?.wipe()
      activeKeyHandle = null
      lastActivityElapsedMs = null
      destructiveWipeInProgress = false
      _state.value = computeLockedOrUninitializedState(monotonicClock())
    }
  }

  fun currentIdleTimeoutMs(): Long = synchronized(stateLock) {
    currentIdleTimeoutMs
  }

  /**
   * Updates the inactivity auto-lock timeout. If the vault is currently unlocked and the elapsed
   * idle duration already meets or exceeds [newIdleTimeoutMs], locks immediately and wipes keys.
   *
   * @return true if the vault was immediately locked due to exceeding the new timeout.
   */
  fun updateIdleTimeoutMs(
    newIdleTimeoutMs: Long,
    nowElapsedMs: Long = monotonicClock(),
  ): Boolean = synchronized(stateLock) {
    require(newIdleTimeoutMs > 0L) { "idleTimeoutMs must be positive." }
    currentIdleTimeoutMs = newIdleTimeoutMs
    if (activeKeyHandle != null && isIdleTimedOut(nowElapsedMs)) {
      lockInternal(nowElapsedMs)
      true
    } else {
      false
    }
  }

  fun checkIdleTimeout(nowElapsedMs: Long = monotonicClock()): Boolean = synchronized(stateLock) {
    if (activeKeyHandle != null && isIdleTimedOut(nowElapsedMs)) {
      lockInternal(nowElapsedMs)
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
    nowElapsedMs: Long,
  ): VaultUnlockOutcome {
    when (outcome) {
      is VaultUnlockOutcome.Success -> {
        val handle = requireNotNull(keyHandle) { "Success outcome must supply a VaultKeyHandle." }
        activateUnlockedSession(handle, outcome.authMethod, nowElapsedMs)
      }
      is VaultUnlockOutcome.KeyPermanentlyInvalidated -> {
        if (!outcome.canRecoverWithPassphrase) {
          _state.value = VaultState.RecoveryRequired(
            VaultRecoveryReason.KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE,
          )
        } else {
          _state.value = computeLockedOrUninitializedState(nowElapsedMs)
        }
      }
      else -> {
        _state.value = computeLockedOrUninitializedState(nowElapsedMs)
      }
    }
    return outcome
  }

  private fun activateUnlockedSession(
    handle: VaultKeyHandle,
    authMethod: VaultAuthMethod,
    nowElapsedMs: Long,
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

    // Defensive cleanup in case a previous unlocked session existed (e.g., double unlock).
    if (activeSession != null || activeDatabaseKeyMaterial != null || activeKeyHandle != null) {
      val prevSession = activeSession
      activeSession = null
      try {
        prevSession?.close()
      } finally {
        activeDatabaseKeyMaterial?.wipe()
        activeDatabaseKeyMaterial = null
        activeKeyHandle?.wipe()
        activeKeyHandle = null
      }
    }

    activeKeyHandle = handle
    activeDatabaseKeyMaterial = dbKeyMaterial
    activeSession = openedSession
    lastActivityElapsedMs = nowElapsedMs
    _sessionGeneration.value += 1L

    val unlocked = VaultState.Unlocked(
      authMethod = authMethod,
      unlockedAtElapsedMs = nowElapsedMs,
      lastActivityElapsedMs = nowElapsedMs,
    )
    _state.value = unlocked
    return unlocked
  }

  private fun lockInternal(nowElapsedMs: Long) {
    isSessionClosing = true
    if (activeSession != null) {
      _sessionGeneration.value += 1L
    }
    waitForActiveSessionOperationsLocked()
    val session = activeSession
    activeSession = null
    try {
      session?.close()
    } finally {
      activeDatabaseKeyMaterial?.wipe()
      activeDatabaseKeyMaterial = null
      activeKeyHandle?.wipe()
      activeKeyHandle = null
      lastActivityElapsedMs = null
      isSessionClosing = false
      notifySessionWaitersLocked()
      _state.value = computeLockedOrUninitializedState(nowElapsedMs)
    }
  }

  private fun waitWhileSessionClosingLocked() {
    var interrupted = false
    while (isSessionClosing) {
      try {
        waitForSessionOperationLocked()
      } catch (_: InterruptedException) {
        interrupted = true
      }
    }
    if (interrupted) {
      Thread.currentThread().interrupt()
    }
  }

  private fun requireActiveKeyHandleLocked(nowElapsedMs: Long): VaultKeyHandle {
    if (destructiveWipeInProgress || isSessionClosing) {
      throw VaultLockedException("Vault session is closing.")
    }
    val handle = activeKeyHandle ?: throw VaultLockedException("Vault is locked.")
    if (isIdleTimedOut(nowElapsedMs)) {
      lockInternal(nowElapsedMs)
      throw VaultLockedException("Vault auto-locked after inactivity timeout.")
    }
    if (handle.isWiped()) {
      lockInternal(nowElapsedMs)
      throw VaultLockedException("Vault key handle has been wiped.")
    }
    return handle
  }

  private fun isIdleTimedOut(nowElapsedMs: Long): Boolean {
    val lastActivity = lastActivityElapsedMs ?: return false
    if (nowElapsedMs < lastActivity) {
      // Monotonic clock moved backwards (reboot): treat session as expired.
      return true
    }
    return nowElapsedMs - lastActivity >= currentIdleTimeoutMs
  }

  private fun touchActivityLocked(nowElapsedMs: Long) {
    lastActivityElapsedMs = nowElapsedMs
    val current = _state.value
    if (current is VaultState.Unlocked) {
      _state.value = current.copy(lastActivityElapsedMs = nowElapsedMs)
    }
  }

  private fun waitForActiveSessionOperationsLocked() {
    var interrupted = false
    while (activeSessionOperations > 0) {
      try {
        waitForSessionOperationLocked()
      } catch (_: InterruptedException) {
        interrupted = true
      }
    }
    if (interrupted) {
      Thread.currentThread().interrupt()
    }
  }

  // Kotlin does not expose Object.wait on Any; java.lang.Object cast is the required monitor call.
  @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
  private fun waitForSessionOperationLocked() {
    (stateLock as java.lang.Object).wait()
  }

  // Pairs with waitForSessionOperationLocked: Object.notifyAll on the same monitor.
  @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
  private fun notifySessionWaitersLocked() {
    (stateLock as java.lang.Object).notifyAll()
  }

  private fun computeLockedOrUninitializedState(nowElapsedMs: Long): VaultState {
    if (destructiveWipeInProgress || wipeRecoveryRequired || restoreRecoveryRequired) {
      return VaultState.RecoveryRequired(VaultRecoveryReason.RESTORE_RECOVERY_REQUIRED)
    }
    val envelopes = try {
      keyManager.readEnvelopes()
    } catch (_: CorruptedKeyEnvelopeException) {
      return VaultState.RecoveryRequired(VaultRecoveryReason.CORRUPTED_KEY_ENVELOPE)
    } ?: return VaultState.Uninitialized
    return VaultState.Locked(
      hasKeystoreWrap = envelopes.keystoreWrappedDek != null,
      hasPassphraseWrap = envelopes.passphraseWrappedDek != null,
      lockoutStatus = keyManager.currentLockoutStatus(nowElapsedMs),
    )
  }

  companion object {
    const val DEFAULT_IDLE_TIMEOUT_MS: Long = 5L * 60L * 1000L // 5 minutes
  }
}
