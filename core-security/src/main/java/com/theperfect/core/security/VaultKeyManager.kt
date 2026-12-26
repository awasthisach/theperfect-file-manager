package com.theperfect.core.security

import com.theperfect.core.model.security.VaultAuthMethod
import com.theperfect.core.model.security.VaultLockoutStatus
import com.theperfect.core.model.security.VaultUnlockOutcome
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import java.util.Properties
import javax.crypto.Cipher

data class VaultKeyEnvelopes(
  val keystoreWrappedDek: KeystoreWrappedDek? = null,
  val passphraseWrappedDek: PassphraseWrappedDek? = null,
) {
  val isInitialized: Boolean
    get() = keystoreWrappedDek != null || passphraseWrappedDek != null
}

interface VaultKeyEnvelopeStore {
  fun read(): VaultKeyEnvelopes?

  fun write(envelopes: VaultKeyEnvelopes)

  fun clear()
}

/**
 * Thrown when an existing key envelope file is malformed, truncated, or fails decoding.
 */
class CorruptedKeyEnvelopeException(
  message: String,
  cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Persists wrapped DEK envelopes ONLY (never plaintext keys) atomically via fsynced temp file + rename.
 */
class FileVaultKeyEnvelopeStore(
  private val envelopeFile: File,
) : VaultKeyEnvelopeStore {

  @Synchronized
  override fun read(): VaultKeyEnvelopes? {
    val path = envelopeFile.toPath()
    if (!envelopeFile.exists() && !java.nio.file.Files.isSymbolicLink(path)) return null
    if (!java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      throw CorruptedKeyEnvelopeException("Key envelope path is not a regular file.")
    }
    val bytes = java.nio.file.Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { input ->
      val buffer = ByteArray(MAX_ENVELOPE_BYTES + 1)
      var total = 0
      while (total < buffer.size) {
        val read = input.read(buffer, total, buffer.size - total)
        if (read == -1) break
        total += read
      }
      if (total > MAX_ENVELOPE_BYTES) {
        throw CorruptedKeyEnvelopeException("Key envelope exceeds maximum allowed size.")
      }
      buffer.copyOf(total)
    }
    val props = Properties()
    try {
      bytes.inputStream().use { props.load(it) }
    } catch (e: IllegalArgumentException) {
      throw CorruptedKeyEnvelopeException("Malformed key envelope properties.", e)
    }

    val decoder = Base64.getDecoder()
    val ksAliasRaw = props.getProperty(KEY_KS_ALIAS)
    val ksIvRaw = props.getProperty(KEY_KS_IV)
    val ksCtRaw = props.getProperty(KEY_KS_CT)
    val hasAnyKs = ksAliasRaw != null || ksIvRaw != null || ksCtRaw != null
    val ksWrap = if (hasAnyKs) {
      if (ksAliasRaw == null || ksIvRaw == null || ksCtRaw == null) {
        throw CorruptedKeyEnvelopeException("Incomplete Keystore wrap in key envelope.")
      }
      try {
        KeystoreWrappedDek(
          keyAlias = ksAliasRaw,
          iv = decoder.decode(ksIvRaw),
          ciphertextWithTag = decoder.decode(ksCtRaw),
        )
      } catch (e: IllegalArgumentException) {
        throw CorruptedKeyEnvelopeException("Invalid Base64 in Keystore key envelope.", e)
      }
    } else {
      null
    }

    val pwSaltRaw = props.getProperty(KEY_PW_SALT)
    val pwIvRaw = props.getProperty(KEY_PW_IV)
    val pwCtRaw = props.getProperty(KEY_PW_CT)
    val pwIterRaw = props.getProperty(KEY_PW_ITER)
    val pwAlgRaw = props.getProperty(KEY_PW_ALG)
    val hasAnyPw = pwSaltRaw != null || pwIvRaw != null || pwCtRaw != null || pwIterRaw != null || pwAlgRaw != null
    val pwWrap = if (hasAnyPw) {
      if (pwSaltRaw == null || pwIvRaw == null || pwCtRaw == null || pwIterRaw == null || pwAlgRaw == null) {
        throw CorruptedKeyEnvelopeException("Incomplete passphrase wrap in key envelope.")
      }
      val pwIter = pwIterRaw.toIntOrNull()
        ?: throw CorruptedKeyEnvelopeException("Invalid iteration count in key envelope.")
      try {
        PassphraseWrappedDek(
          salt = decoder.decode(pwSaltRaw),
          iv = decoder.decode(pwIvRaw),
          ciphertextWithTag = decoder.decode(pwCtRaw),
          iterations = pwIter,
          kdfAlgorithm = pwAlgRaw,
        )
      } catch (e: IllegalArgumentException) {
        throw CorruptedKeyEnvelopeException("Invalid Base64 in passphrase key envelope.", e)
      }
    } else {
      null
    }

    val result = VaultKeyEnvelopes(keystoreWrappedDek = ksWrap, passphraseWrappedDek = pwWrap)
    if (!result.isInitialized) {
      throw CorruptedKeyEnvelopeException("Key envelope file exists but contains no wrapped keys.")
    }
    return result
  }

  @Synchronized
  override fun write(envelopes: VaultKeyEnvelopes) {
    require(envelopes.isInitialized) { "Cannot write empty VaultKeyEnvelopes." }
    val encoder = Base64.getEncoder()
    val props = Properties().apply {
      setProperty(KEY_SCHEMA_VERSION, "1")
      envelopes.keystoreWrappedDek?.let { ks ->
        setProperty(KEY_KS_ALIAS, ks.keyAlias)
        setProperty(KEY_KS_IV, encoder.encodeToString(ks.iv))
        setProperty(KEY_KS_CT, encoder.encodeToString(ks.ciphertextWithTag))
      }
      envelopes.passphraseWrappedDek?.let { pw ->
        setProperty(KEY_PW_SALT, encoder.encodeToString(pw.salt))
        setProperty(KEY_PW_IV, encoder.encodeToString(pw.iv))
        setProperty(KEY_PW_CT, encoder.encodeToString(pw.ciphertextWithTag))
        setProperty(KEY_PW_ITER, pw.iterations.toString())
        setProperty(KEY_PW_ALG, pw.kdfAlgorithm)
      }
    }
    writeSyncedAtomically(envelopeFile) { props.store(it, "vault-envelopes-v1") }
  }

  @Synchronized
  override fun clear() {
    if (envelopeFile.exists() && !envelopeFile.delete()) {
      throw java.io.IOException("Could not delete Vault key envelope.")
    }
    if (envelopeFile.exists()) {
      throw java.io.IOException("Vault key envelope still exists after deletion.")
    }
  }

  companion object {
    const val MAX_ENVELOPE_BYTES: Int = 16 * 1024
    private const val KEY_SCHEMA_VERSION = "schema_version"
    private const val KEY_KS_ALIAS = "ks.alias"
    private const val KEY_KS_IV = "ks.iv"
    private const val KEY_KS_CT = "ks.ct"
    private const val KEY_PW_SALT = "pw.salt"
    private const val KEY_PW_IV = "pw.iv"
    private const val KEY_PW_CT = "pw.ct"
    private const val KEY_PW_ITER = "pw.iterations"
    private const val KEY_PW_ALG = "pw.kdf"
  }
}

/**
 * Active in-memory handle for unlocked vault keys.
 * Calling [close] / [wipe] immediately zeroes all held byte arrays in memory (best-effort; never
 * claims flash or JVM GC zeroization).
 */
class VaultKeyHandle internal constructor(
  private val masterDek: ByteArray,
  private val databaseKey: ByteArray,
  private val fileBlobKey: ByteArray,
) : Closeable {
  @Volatile
  private var wiped: Boolean = false

  fun isWiped(): Boolean = wiped

  fun copyDatabaseKeyBytes(): ByteArray {
    check(!wiped) { "VaultKeyHandle has been wiped." }
    return databaseKey.copyOf()
  }

  fun copyFileBlobKeyBytes(): ByteArray {
    check(!wiped) { "VaultKeyHandle has been wiped." }
    return fileBlobKey.copyOf()
  }

  internal fun copyMasterDekBytes(): ByteArray {
    check(!wiped) { "VaultKeyHandle has been wiped." }
    return masterDek.copyOf()
  }

  fun wipe() {
    if (!wiped) {
      Arrays.fill(masterDek, 0.toByte())
      Arrays.fill(databaseKey, 0.toByte())
      Arrays.fill(fileBlobKey, 0.toByte())
      wiped = true
    }
  }

  override fun close() {
    wipe()
  }

  companion object {
    internal fun fromMasterDek(masterDekBytes: ByteArray): VaultKeyHandle {
      require(masterDekBytes.size == VaultCryptoConstants.MASTER_DEK_BYTES) {
        "Master DEK must be 32 bytes."
      }
      val dekCopy = masterDekBytes.copyOf()
      val dbKey = VaultSubkeyDeriver.deriveDatabaseKey(dekCopy)
      val blobKey = VaultSubkeyDeriver.deriveFileBlobKey(dekCopy)
      return VaultKeyHandle(
        masterDek = dekCopy,
        databaseKey = dbKey,
        fileBlobKey = blobKey,
      )
    }
  }
}

data class VaultUnlockResult(
  val outcome: VaultUnlockOutcome,
  val keyHandle: VaultKeyHandle? = null,
)

/**
 * Coordinates auth-bound Keystore KEK wrapping, optional passphrase KDF wrapping,
 * persisted lockout enforcement, and recovery re-wrapping (OD-05).
 */
class VaultKeyManager(
  private val keystoreKekProvider: KeystoreKekProvider,
  private val passphraseKeyWrapper: PassphraseKeyWrapper,
  private val envelopeStore: VaultKeyEnvelopeStore,
  private val lockoutController: PersistedVaultLockoutController,
  private val secureRandom: SecureRandom = SecureRandom(),
) {
  init {
    require(keystoreKekProvider.requiresUserAuthentication) {
      "Keystore KEK provider must enforce user authentication (OD-05)."
    }
  }

  fun readEnvelopes(): VaultKeyEnvelopes? = envelopeStore.read()

  fun isInitialized(): Boolean = envelopeStore.read()?.isInitialized == true

  fun currentLockoutStatus(nowElapsedMs: Long = lockoutController.nowElapsedMs()): VaultLockoutStatus =
    lockoutController.currentStatus(nowElapsedMs)

  /**
   * Generates a new auth-bound Keystore KEK and returns an encrypt Cipher to pass into
   * BiometricPrompt.CryptoObject before calling [initializeWithAuthenticatedKeystoreCipher].
   */
  fun prepareKeystoreEnrollmentCipher(): Cipher {
    keystoreKekProvider.generateAuthBoundKey()
    return keystoreKekProvider.createEncryptCipher()
  }

  /**
   * Initializes a brand-new vault with a random 256-bit Master DEK wrapped by the authenticated
   * Keystore KEK cipher and an optional strong user passphrase.
   */
  fun initializeWithAuthenticatedKeystoreCipher(
    authenticatedEncryptCipher: Cipher,
    optionalPassphrase: CharArray? = null,
  ): VaultKeyHandle {
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { secureRandom.nextBytes(it) }
    try {
      val ksWrap = keystoreKekProvider.wrapDek(authenticatedEncryptCipher, masterDek)
      val pwWrap = optionalPassphrase?.let { passphraseKeyWrapper.wrapDek(it, masterDek) }
      envelopeStore.write(
        VaultKeyEnvelopes(
          keystoreWrappedDek = ksWrap,
          passphraseWrappedDek = pwWrap,
        ),
      )
      lockoutController.recordSuccessfulUnlock()
      return VaultKeyHandle.fromMasterDek(masterDek)
    } finally {
      Arrays.fill(masterDek, 0.toByte())
      optionalPassphrase?.let { Arrays.fill(it, '\u0000') }
    }
  }

  /**
   * Initializes a brand-new vault protected solely by a strong user passphrase (no weak PINs).
   */
  fun initializeWithPassphraseOnly(passphrase: CharArray): VaultKeyHandle {
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { secureRandom.nextBytes(it) }
    try {
      val pwWrap = passphraseKeyWrapper.wrapDek(passphrase, masterDek)
      envelopeStore.write(
        VaultKeyEnvelopes(
          keystoreWrappedDek = null,
          passphraseWrappedDek = pwWrap,
        ),
      )
      lockoutController.recordSuccessfulUnlock()
      return VaultKeyHandle.fromMasterDek(masterDek)
    } finally {
      Arrays.fill(masterDek, 0.toByte())
      Arrays.fill(passphrase, '\u0000')
    }
  }

  /**
   * Prepares a decrypt Cipher bound to the persisted Keystore envelope IV for BiometricPrompt.
   * Throws [KeystoreKeyInvalidatedException] if biometric enrollment invalidated the KEK.
   */
  fun prepareKeystoreUnlockCipher(): Cipher {
    val envelopes = envelopeStore.read()
      ?: throw IllegalStateException("Vault is not initialized.")
    val ksWrap = envelopes.keystoreWrappedDek
      ?: throw IllegalStateException("Vault has no Keystore key wrap configured.")
    return keystoreKekProvider.createDecryptCipher(ksWrap.iv)
  }

  fun unlockWithAuthenticatedKeystoreCipher(
    authenticatedDecryptCipher: Cipher,
    nowElapsedMs: Long = lockoutController.nowElapsedMs(),
  ): VaultUnlockResult {
    val envelopes = envelopeStore.read()
      ?: return VaultUnlockResult(VaultUnlockOutcome.VaultNotInitialized)
    val lockout = lockoutController.currentStatus(nowElapsedMs)
    if (lockout.isLockedOut) {
      return VaultUnlockResult(VaultUnlockOutcome.LockedOut(lockout))
    }
    val ksWrap = envelopes.keystoreWrappedDek
      ?: return VaultUnlockResult(
        VaultUnlockOutcome.InvalidCredentials(lockoutController.recordFailedAttempt(nowElapsedMs)),
      )

    return try {
      val masterDek = keystoreKekProvider.unwrapDek(authenticatedDecryptCipher, ksWrap)
      try {
        lockoutController.recordSuccessfulUnlock()
        VaultUnlockResult(
          outcome = VaultUnlockOutcome.Success(VaultAuthMethod.KEYSTORE_AUTH_BOUND),
          keyHandle = VaultKeyHandle.fromMasterDek(masterDek),
        )
      } finally {
        Arrays.fill(masterDek, 0.toByte())
      }
    } catch (_: KeystoreKeyInvalidatedException) {
      VaultUnlockResult(
        VaultUnlockOutcome.KeyPermanentlyInvalidated(
          canRecoverWithPassphrase = envelopes.passphraseWrappedDek != null,
        ),
      )
    } catch (_: Exception) {
      val updated = lockoutController.recordFailedAttempt(nowElapsedMs)
      val outcome = if (updated.isLockedOut) {
        VaultUnlockOutcome.LockedOut(updated)
      } else {
        VaultUnlockOutcome.InvalidCredentials(updated)
      }
      VaultUnlockResult(outcome)
    }
  }

  fun unlockWithPassphrase(
    passphrase: CharArray,
    nowElapsedMs: Long = lockoutController.nowElapsedMs(),
  ): VaultUnlockResult {
    val envelopes = envelopeStore.read()
    if (envelopes == null) {
      Arrays.fill(passphrase, '\u0000')
      return VaultUnlockResult(VaultUnlockOutcome.VaultNotInitialized)
    }
    val lockout = lockoutController.currentStatus(nowElapsedMs)
    if (lockout.isLockedOut) {
      Arrays.fill(passphrase, '\u0000')
      return VaultUnlockResult(VaultUnlockOutcome.LockedOut(lockout))
    }
    val pwWrap = envelopes.passphraseWrappedDek
    if (pwWrap == null) {
      Arrays.fill(passphrase, '\u0000')
      val updated = lockoutController.recordFailedAttempt(nowElapsedMs)
      return VaultUnlockResult(
        if (updated.isLockedOut) VaultUnlockOutcome.LockedOut(updated) else VaultUnlockOutcome.InvalidCredentials(updated),
      )
    }

    return try {
      val masterDek = passphraseKeyWrapper.unwrapDek(passphrase, pwWrap)
      try {
        lockoutController.recordSuccessfulUnlock()
        VaultUnlockResult(
          outcome = VaultUnlockOutcome.Success(VaultAuthMethod.PASSPHRASE_KDF),
          keyHandle = VaultKeyHandle.fromMasterDek(masterDek),
        )
      } finally {
        Arrays.fill(masterDek, 0.toByte())
      }
    } catch (_: VaultPassphraseMismatchException) {
      val updated = lockoutController.recordFailedAttempt(nowElapsedMs)
      val outcome = if (updated.isLockedOut) {
        VaultUnlockOutcome.LockedOut(updated)
      } else {
        VaultUnlockOutcome.InvalidCredentials(updated)
      }
      VaultUnlockResult(outcome)
    }
  }

  /**
   * Re-wraps an active Vault Master DEK under a newly generated auth-bound Keystore KEK
   * (for example, after passphrase recovery following biometric enrollment invalidation).
   */
  fun rewrapKeystoreWithActiveHandle(
    activeHandle: VaultKeyHandle,
    authenticatedEncryptCipher: Cipher,
  ) {
    val existing = envelopeStore.read()
      ?: throw IllegalStateException("Vault is not initialized.")
    val dekCopy = activeHandle.copyMasterDekBytes()
    try {
      val newKsWrap = keystoreKekProvider.wrapDek(authenticatedEncryptCipher, dekCopy)
      envelopeStore.write(existing.copy(keystoreWrappedDek = newKsWrap))
    } finally {
      Arrays.fill(dekCopy, 0.toByte())
    }
  }

  /**
   * Adds or rotates the passphrase wrap while keeping an existing Keystore wrap intact.
   */
  fun setOrRotatePassphraseWithActiveHandle(
    activeHandle: VaultKeyHandle,
    newPassphrase: CharArray,
  ) {
    val existing = envelopeStore.read()
      ?: throw IllegalStateException("Vault is not initialized.")
    val dekCopy = activeHandle.copyMasterDekBytes()
    try {
      val newPwWrap = passphraseKeyWrapper.wrapDek(newPassphrase, dekCopy)
      envelopeStore.write(existing.copy(passphraseWrappedDek = newPwWrap))
    } finally {
      Arrays.fill(dekCopy, 0.toByte())
      Arrays.fill(newPassphrase, '\u0000')
    }
  }

  fun reportHardwareBiometricLockout(permanent: Boolean): VaultUnlockOutcome =
    VaultUnlockOutcome.HardwareLockout(permanent = permanent)

  /**
   * Removes the non-exportable Keystore KEK, wrapped DEK envelope, and resets persisted lockout.
   *
   * This key-only operation does NOT delete the encrypted catalog database, SQLite sidecars,
   * encrypted blobs, or backup/restore staging. The app's VaultWipeCoordinator must remove and
   * verify those data paths before invoking this method.
   */
  fun resetVaultKeys() {
    keystoreKekProvider.deleteKey()
    check(!keystoreKekProvider.hasKey()) { "Android Keystore KEK still exists after deletion." }
    envelopeStore.clear()
    check(envelopeStore.read() == null) { "Vault key envelope still exists after reset." }
    lockoutController.recordSuccessfulUnlock()
  }
}
