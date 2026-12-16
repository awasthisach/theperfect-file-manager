package com.theperfect.core.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.theperfect.core.model.security.VaultTamperException
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persisted wrapped copy of the 32-byte Vault Master DEK protected by an auth-bound Keystore KEK.
 */
data class KeystoreWrappedDek(
  val keyAlias: String,
  val iv: ByteArray,
  val ciphertextWithTag: ByteArray,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is KeystoreWrappedDek) return false
    return keyAlias == other.keyAlias &&
      iv.contentEquals(other.iv) &&
      ciphertextWithTag.contentEquals(other.ciphertextWithTag)
  }

  override fun hashCode(): Int {
    var result = keyAlias.hashCode()
    result = 31 * result + iv.contentHashCode()
    result = 31 * result + ciphertextWithTag.contentHashCode()
    return result
  }
}

/**
 * Surfacing wrapper for Android Keystore's KeyPermanentlyInvalidatedException so callers can
 * trigger honest passphrase/backup recovery (docs/VAULT_RECOVERY_POLICY.md).
 */
class KeystoreKeyInvalidatedException(
  message: String = "Auth-bound Keystore key was permanently invalidated.",
  cause: Throwable? = null,
) : SecurityException(message, cause)

/**
 * Abstraction over Android Keystore auth-bound KEK operations so unit tests can run on JVM
 * while Android runtime executes against TEE/StrongBox AndroidKeyStore.
 */
interface KeystoreKekProvider {
  val keyAlias: String
  val requiresUserAuthentication: Boolean

  fun hasKey(): Boolean

  fun generateAuthBoundKey()

  fun deleteKey()

  fun createEncryptCipher(): Cipher

  fun createDecryptCipher(iv: ByteArray): Cipher

  fun wrapDek(authenticatedCipher: Cipher, dekBytes: ByteArray): KeystoreWrappedDek

  fun unwrapDek(authenticatedCipher: Cipher, wrapped: KeystoreWrappedDek): ByteArray
}

/**
 * Production Android Keystore KEK provider (OD-05):
 * - Compromised app process is in scope: `setUserAuthenticationRequired(true)` is mandatory.
 * - On API 30+: per-use authentication (`timeout = 0`) bound to Strong Biometric or Device Credential.
 * - On API 26-29: per-use CryptoObject authentication (`validityDurationSeconds = -1`).
 * - Invalidated on biometric enrollment changes (`setInvalidatedByBiometricEnrollment(true)`).
 */
class AndroidKeystoreKekProvider(
  override val keyAlias: String = DEFAULT_KEY_ALIAS,
) : KeystoreKekProvider {

  override val requiresUserAuthentication: Boolean = true

  private fun loadKeyStore(): KeyStore =
    KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }

  override fun hasKey(): Boolean = loadKeyStore().containsAlias(keyAlias)

  override fun generateAuthBoundKey() {
    val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE_PROVIDER)
    val builder = KeyGenParameterSpec.Builder(
      keyAlias,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(VaultCryptoConstants.AES_KEY_BITS)
      .setRandomizedEncryptionRequired(true)
      .setUserAuthenticationRequired(true)
      .setInvalidatedByBiometricEnrollment(true)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.setUserAuthenticationParameters(
        0,
        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
      )
    } else {
      // API 26-29 only: setUserAuthenticationParameters requires API 30+, so the deprecated call is intentional.
      @Suppress("DEPRECATION")
      builder.setUserAuthenticationValidityDurationSeconds(-1)
    }

    keyGenerator.init(builder.build())
    keyGenerator.generateKey()
  }

  override fun deleteKey() {
    val ks = loadKeyStore()
    if (ks.containsAlias(keyAlias)) {
      ks.deleteEntry(keyAlias)
    }
  }

  private fun requireSecretKey(): SecretKey {
    val entry = loadKeyStore().getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
      ?: throw IllegalStateException("Auth-bound Keystore KEK is missing.")
    return entry.secretKey
  }

  override fun createEncryptCipher(): Cipher {
    val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
    try {
      cipher.init(Cipher.ENCRYPT_MODE, requireSecretKey())
    } catch (e: KeyPermanentlyInvalidatedException) {
      throw KeystoreKeyInvalidatedException(cause = e)
    }
    return cipher
  }

  override fun createDecryptCipher(iv: ByteArray): Cipher {
    require(iv.size == VaultCryptoConstants.GCM_IV_BYTES) {
      "Keystore GCM IV must be ${VaultCryptoConstants.GCM_IV_BYTES} bytes."
    }
    val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
    try {
      cipher.init(
        Cipher.DECRYPT_MODE,
        requireSecretKey(),
        GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv),
      )
    } catch (e: KeyPermanentlyInvalidatedException) {
      throw KeystoreKeyInvalidatedException(cause = e)
    }
    return cipher
  }

  override fun wrapDek(
    authenticatedCipher: Cipher,
    dekBytes: ByteArray,
  ): KeystoreWrappedDek {
    require(dekBytes.size == VaultCryptoConstants.MASTER_DEK_BYTES) {
      "Vault DEK must be exactly ${VaultCryptoConstants.MASTER_DEK_BYTES} bytes."
    }
    authenticatedCipher.updateAAD(KEYSTORE_WRAP_AAD)
    val ciphertext = authenticatedCipher.doFinal(dekBytes)
    val iv = authenticatedCipher.iv
      ?: throw IllegalStateException("Keystore cipher did not produce an IV.")
    return KeystoreWrappedDek(
      keyAlias = keyAlias,
      iv = iv.copyOf(),
      ciphertextWithTag = ciphertext,
    )
  }

  override fun unwrapDek(
    authenticatedCipher: Cipher,
    wrapped: KeystoreWrappedDek,
  ): ByteArray {
    if (wrapped.keyAlias != keyAlias) {
      throw VaultTamperException("Keystore envelope key alias mismatch.")
    }
    authenticatedCipher.updateAAD(KEYSTORE_WRAP_AAD)
    val dek = try {
      authenticatedCipher.doFinal(wrapped.ciphertextWithTag)
    } catch (badTag: AEADBadTagException) {
      throw VaultTamperException("Keystore wrapped DEK failed authentication.", badTag)
    }
    if (dek.size != VaultCryptoConstants.MASTER_DEK_BYTES) {
      Arrays.fill(dek, 0.toByte())
      throw VaultTamperException("Decrypted DEK length mismatch.")
    }
    return dek
  }

  companion object {
    const val ANDROID_KEYSTORE_PROVIDER: String = "AndroidKeyStore"
    const val DEFAULT_KEY_ALIAS: String = "com.theperfectfilemanager.vault.kek.v1"
    val KEYSTORE_WRAP_AAD: ByteArray = "the_perfect_vault_dek_v1|keystore".toByteArray(Charsets.UTF_8)
  }
}
