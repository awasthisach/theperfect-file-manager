package com.theperfect.core.model.security

/**
 * Cryptographic unlock mechanism used to open the vault (OD-05).
 * Sole 4-6 digit PIN is strictly prohibited and absent from this enum.
 */
enum class VaultAuthMethod {
  KEYSTORE_AUTH_BOUND,
  PASSPHRASE_KDF,
}

/**
 * Persisted lockout status enforced across app restarts (docs/VAULT_RECOVERY_POLICY.md).
 * Auto-wipe on failed attempts is intentionally disabled by default.
 */
data class VaultLockoutStatus(
  val failedAttempts: Int,
  val lockedUntilEpochMs: Long?,
  val remainingLockoutMs: Long,
  val autoWipeEnabled: Boolean = false,
) {
  val isLockedOut: Boolean
    get() = remainingLockoutMs > 0L
}

/**
 * Honest reason why recovery is required when local unlock keys can no longer decrypt the vault.
 */
enum class VaultRecoveryReason {
  KEYSTORE_KEY_PERMANENTLY_INVALIDATED_NO_PASSPHRASE,
  CORRUPTED_KEY_ENVELOPE,
  RESTORE_RECOVERY_REQUIRED,
}

/**
 * Domain-level vault lock state exposed via StateFlow.
 * Secondary actions check this state inside the domain layer, not only in UI navigation.
 */
sealed interface VaultState {
  data object Uninitialized : VaultState

  data class Locked(
    val hasKeystoreWrap: Boolean,
    val hasPassphraseWrap: Boolean,
    val lockoutStatus: VaultLockoutStatus,
  ) : VaultState

  data class Unlocked(
    val authMethod: VaultAuthMethod,
    val unlockedAtElapsedMs: Long,
    val lastActivityElapsedMs: Long,
  ) : VaultState

  data class RecoveryRequired(
    val reason: VaultRecoveryReason,
  ) : VaultState
}

/**
 * Explicit, non-ambiguous unlock result (no silent fallbacks).
 */
sealed interface VaultUnlockOutcome {
  data class Success(
    val authMethod: VaultAuthMethod,
  ) : VaultUnlockOutcome

  data class InvalidCredentials(
    val lockoutStatus: VaultLockoutStatus,
  ) : VaultUnlockOutcome

  data class LockedOut(
    val lockoutStatus: VaultLockoutStatus,
  ) : VaultUnlockOutcome

  data class HardwareLockout(
    val permanent: Boolean,
  ) : VaultUnlockOutcome

  data class KeyPermanentlyInvalidated(
    val canRecoverWithPassphrase: Boolean,
  ) : VaultUnlockOutcome

  data object VaultNotInitialized : VaultUnlockOutcome
}

/**
 * Thrown when an operation requires an unlocked vault session but the vault is locked or timed out.
 */
class VaultLockedException(
  message: String = "Vault is locked.",
) : IllegalStateException(message)

/**
 * Thrown when authenticated encryption detects ciphertext, header, IV, tag, or AAD tampering.
 */
class VaultTamperException(
  message: String,
  cause: Throwable? = null,
) : SecurityException(message, cause)

/**
 * Thrown when passphrase strength validation fails (e.g., 4-6 digit PIN or short passphrase).
 */
class WeakPassphraseException(
  val reasonCode: String,
  message: String,
) : IllegalArgumentException(message)
