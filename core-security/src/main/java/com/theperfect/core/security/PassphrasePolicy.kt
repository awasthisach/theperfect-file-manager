package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import com.theperfect.core.model.security.WeakPassphraseException
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Enforces OD-05 passphrase strength rules (creation/rotation only; never applied on unlock):
 * - Sole 4-6 digit PINs (and any digits-only PINs) are strictly rejected.
 * - Minimum length is 12 non-blank characters with at least 4 distinct characters.
 * - No single character may exceed half of the total passphrase length.
 * - No run of 3 or more consecutive ascending or descending characters is allowed.
 * - The passphrase must not be the same block of characters repeated (for example abcabcabcabc).
 */
object PassphrasePolicy {
  const val MIN_PASSPHRASE_LENGTH: Int = 12
  const val MIN_DISTINCT_CHARS: Int = 4
  const val MIN_SEQUENTIAL_RUN_LENGTH: Int = 3

  const val REASON_BLANK: String = "PASSPHRASE_BLANK"
  const val REASON_TOO_SHORT: String = "PASSPHRASE_TOO_SHORT"
  const val REASON_DIGITS_ONLY_PIN_FORBIDDEN: String = "DIGITS_ONLY_PIN_FORBIDDEN"
  const val REASON_LOW_VARIETY: String = "PASSPHRASE_LOW_VARIETY"
  const val REASON_EXCESSIVE_REPETITION: String = "PASSPHRASE_EXCESSIVE_REPETITION"
  const val REASON_SEQUENTIAL_CHARS: String = "PASSPHRASE_SEQUENTIAL_CHARS"
  const val REASON_REPEATED_BLOCK: String = "PASSPHRASE_REPEATED_BLOCK"

  fun validate(passphrase: CharArray) {
    if (passphrase.isEmpty() || passphrase.all { it.isWhitespace() }) {
      throw WeakPassphraseException(
        reasonCode = REASON_BLANK,
        message = "Vault passphrase must not be empty or whitespace.",
      )
    }
    if (passphrase.all { it.isDigit() }) {
      throw WeakPassphraseException(
        reasonCode = REASON_DIGITS_ONLY_PIN_FORBIDDEN,
        message = "Digits-only PINs (including 4-6 digit PINs) are forbidden as a vault gate (OD-05).",
      )
    }
    if (passphrase.size < MIN_PASSPHRASE_LENGTH) {
      throw WeakPassphraseException(
        reasonCode = REASON_TOO_SHORT,
        message = "Vault passphrase must be at least $MIN_PASSPHRASE_LENGTH characters.",
      )
    }
    val frequencyByChar = HashMap<Char, Int>()
    var maxFrequency = 0
    for (ch in passphrase) {
      val count = (frequencyByChar[ch] ?: 0) + 1
      frequencyByChar[ch] = count
      if (count > maxFrequency) {
        maxFrequency = count
      }
    }
    if (frequencyByChar.size < MIN_DISTINCT_CHARS) {
      throw WeakPassphraseException(
        reasonCode = REASON_LOW_VARIETY,
        message = "Vault passphrase must contain at least $MIN_DISTINCT_CHARS distinct characters.",
      )
    }
    if (maxFrequency > passphrase.size / 2) {
      throw WeakPassphraseException(
        reasonCode = REASON_EXCESSIVE_REPETITION,
        message = "No single character may make up more than half of the vault passphrase.",
      )
    }
    if (hasRepeatedBlock(passphrase)) {
      throw WeakPassphraseException(
        reasonCode = REASON_REPEATED_BLOCK,
        message = "Vault passphrase must not be the same short block repeated.",
      )
    }
    if (hasSequentialRun(passphrase)) {
      throw WeakPassphraseException(
        reasonCode = REASON_SEQUENTIAL_CHARS,
        message = "Vault passphrase must not contain $MIN_SEQUENTIAL_RUN_LENGTH or more consecutive ascending or descending characters.",
      )
    }
  }

  private fun hasRepeatedBlock(passphrase: CharArray): Boolean {
    val length = passphrase.size
    for (period in 1..length / 2) {
      if (length % period != 0) continue
      var repeats = true
      for (i in period until length) {
        if (passphrase[i] != passphrase[i - period]) {
          repeats = false
          break
        }
      }
      if (repeats) return true
    }
    return false
  }

  private fun hasSequentialRun(passphrase: CharArray): Boolean {
    if (passphrase.size < MIN_SEQUENTIAL_RUN_LENGTH) return false
    for (i in 0..passphrase.size - MIN_SEQUENTIAL_RUN_LENGTH) {
      val first = passphrase[i].lowercaseChar().code
      val second = passphrase[i + 1].lowercaseChar().code
      val third = passphrase[i + 2].lowercaseChar().code
      val firstStep = second - first
      val secondStep = third - second
      if ((firstStep == 1 && secondStep == 1) || (firstStep == -1 && secondStep == -1)) {
        return true
      }
    }
    return false
  }
}

/**
 * Persisted wrapped copy of the 32-byte Vault Master DEK protected by a passphrase-derived KEK.
 */
data class PassphraseWrappedDek(
  val salt: ByteArray,
  val iv: ByteArray,
  val ciphertextWithTag: ByteArray,
  val iterations: Int,
  val kdfAlgorithm: String = PassphraseKeyWrapper.KDF_ALGORITHM,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is PassphraseWrappedDek) return false
    return salt.contentEquals(other.salt) &&
      iv.contentEquals(other.iv) &&
      ciphertextWithTag.contentEquals(other.ciphertextWithTag) &&
      iterations == other.iterations &&
      kdfAlgorithm == other.kdfAlgorithm
  }

  override fun hashCode(): Int {
    var result = salt.contentHashCode()
    result = 31 * result + iv.contentHashCode()
    result = 31 * result + ciphertextWithTag.contentHashCode()
    result = 31 * result + iterations
    result = 31 * result + kdfAlgorithm.hashCode()
    return result
  }
}

/**
 * Thrown when passphrase decryption fails due to an incorrect passphrase.
 */
class VaultPassphraseMismatchException(
  message: String = "Incorrect vault passphrase.",
  cause: Throwable? = null,
) : SecurityException(message, cause)

/**
 * Wraps and unwraps the 32-byte Vault Master DEK using PBKDF2-HMAC-SHA256 + AES-256-GCM.
 * Always wipes intermediate derived keys and caller passphrase CharArray buffers in finally blocks.
 */
class PassphraseKeyWrapper(
  private val iterations: Int = DEFAULT_ITERATIONS,
  private val secureRandom: SecureRandom = SecureRandom(),
) {
  init {
    require(iterations in MIN_ITERATIONS_FLOOR..MAX_ITERATIONS_CEILING) {
      "PBKDF2 iteration count must be in $MIN_ITERATIONS_FLOOR..$MAX_ITERATIONS_CEILING."
    }
  }

  fun wrapDek(
    passphrase: CharArray,
    dekBytes: ByteArray,
  ): PassphraseWrappedDek {
    require(dekBytes.size == VaultCryptoConstants.MASTER_DEK_BYTES) {
      "Vault DEK must be exactly ${VaultCryptoConstants.MASTER_DEK_BYTES} bytes."
    }
    var derivedKeyBytes: ByteArray? = null
    try {
      PassphrasePolicy.validate(passphrase)
      val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
      val iv = ByteArray(VaultCryptoConstants.GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
      derivedKeyBytes = deriveKeyBytes(passphrase, salt, iterations)

      val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
      val keySpec = SecretKeySpec(derivedKeyBytes, "AES")
      cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, iv))
      cipher.updateAAD(PASSPHRASE_WRAP_AAD)
      val ciphertext = cipher.doFinal(dekBytes)

      return PassphraseWrappedDek(
        salt = salt,
        iv = iv,
        ciphertextWithTag = ciphertext,
        iterations = iterations,
        kdfAlgorithm = KDF_ALGORITHM,
      )
    } finally {
      Arrays.fill(passphrase, '\u0000')
      derivedKeyBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  fun unwrapDek(
    passphrase: CharArray,
    wrapped: PassphraseWrappedDek,
  ): ByteArray {
    if (wrapped.kdfAlgorithm != KDF_ALGORITHM) {
      Arrays.fill(passphrase, '\u0000')
      throw VaultTamperException("Unsupported KDF algorithm in passphrase envelope.")
    }
    if (wrapped.iterations !in MIN_ITERATIONS_FLOOR..MAX_ITERATIONS_CEILING ||
      wrapped.salt.size !in SALT_BYTES..MAX_SALT_BYTES
    ) {
      Arrays.fill(passphrase, '\u0000')
      throw VaultTamperException("Invalid KDF parameters in passphrase envelope.")
    }
    val expectedCiphertextBytes = VaultCryptoConstants.MASTER_DEK_BYTES + VaultCryptoConstants.GCM_TAG_BYTES
    if (wrapped.iv.size != VaultCryptoConstants.GCM_IV_BYTES ||
      wrapped.ciphertextWithTag.size != expectedCiphertextBytes
    ) {
      Arrays.fill(passphrase, '\u0000')
      throw VaultTamperException("Malformed passphrase envelope.")
    }

    var derivedKeyBytes: ByteArray? = null
    try {
      derivedKeyBytes = deriveKeyBytes(passphrase, wrapped.salt, wrapped.iterations)
      val cipher = Cipher.getInstance(VaultCryptoConstants.AES_GCM_TRANSFORMATION)
      val keySpec = SecretKeySpec(derivedKeyBytes, "AES")
      cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(VaultCryptoConstants.GCM_TAG_BITS, wrapped.iv))
      cipher.updateAAD(PASSPHRASE_WRAP_AAD)
      val dek = try {
        cipher.doFinal(wrapped.ciphertextWithTag)
      } catch (badTag: AEADBadTagException) {
        throw VaultPassphraseMismatchException(cause = badTag)
      }
      if (dek.size != VaultCryptoConstants.MASTER_DEK_BYTES) {
        Arrays.fill(dek, 0.toByte())
        throw VaultTamperException("Decrypted DEK length mismatch.")
      }
      return dek
    } finally {
      Arrays.fill(passphrase, '\u0000')
      derivedKeyBytes?.let { Arrays.fill(it, 0.toByte()) }
    }
  }

  private fun deriveKeyBytes(
    passphrase: CharArray,
    salt: ByteArray,
    iterationCount: Int,
  ): ByteArray {
    val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
    val spec = PBEKeySpec(passphrase, salt, iterationCount, VaultCryptoConstants.AES_KEY_BITS)
    return try {
      factory.generateSecret(spec).encoded
    } finally {
      spec.clearPassword()
    }
  }

  companion object {
    const val KDF_ALGORITHM: String = "PBKDF2WithHmacSHA256"
    const val DEFAULT_ITERATIONS: Int = 600_000
    const val MIN_ITERATIONS_FLOOR: Int = 600_000
    // Upper bound preventing CPU DoS from attacker-supplied PBKDF2 iteration counts (CORESEC-001).
    // Set to 2x DEFAULT_ITERATIONS; all historical envelopes and backups created by this app use 600,000.
    const val MAX_ITERATIONS_CEILING: Int = 1_200_000
    const val SALT_BYTES: Int = 16
    const val MAX_SALT_BYTES: Int = 64
    private val PASSPHRASE_WRAP_AAD: ByteArray = "the_perfect_vault_dek_v1|passphrase".toByteArray(Charsets.UTF_8)
  }
}

object VaultCryptoConstants {
  const val MASTER_DEK_BYTES: Int = 32
  const val AES_KEY_BITS: Int = 256
  const val GCM_IV_BYTES: Int = 12
  const val GCM_TAG_BITS: Int = 128
  const val GCM_TAG_BYTES: Int = 16
  const val AES_GCM_TRANSFORMATION: String = "AES/GCM/NoPadding"
}
