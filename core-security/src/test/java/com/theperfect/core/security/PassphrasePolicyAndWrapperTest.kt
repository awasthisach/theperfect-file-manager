package com.theperfect.core.security

import com.theperfect.core.model.security.VaultTamperException
import com.theperfect.core.model.security.WeakPassphraseException
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassphrasePolicyAndWrapperTest {

  @Test
  fun passphrasePolicy_rejects4To6DigitPinsLongNumericPinsShortAndRepeatedStrings() {
    val rejectedCases = listOf(
      "1234" to PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN,
      "987654" to PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN,
      "123456789012" to PassphrasePolicy.REASON_DIGITS_ONLY_PIN_FORBIDDEN,
      "shortPass1!" to PassphrasePolicy.REASON_TOO_SHORT,
      "            " to PassphrasePolicy.REASON_BLANK,
      "aaaaaaaaaaaa" to PassphrasePolicy.REASON_LOW_VARIETY,
    )

    for ((candidate, expectedReason) in rejectedCases) {
      var thrown: WeakPassphraseException? = null
      try {
        PassphrasePolicy.validate(candidate.toCharArray())
      } catch (e: WeakPassphraseException) {
        thrown = e
      }
      assertNotNull("Expected WeakPassphraseException for '$candidate'", thrown)
      assertEquals(expectedReason, thrown!!.reasonCode)
    }
  }

  @Test
  fun passphraseWrapper_roundTripsDekWipesPassphraseBufferAndRejectsWrongOrTamperedInput() {
    assertTrue(
      "Production PBKDF2 default must be >= 600,000 iterations",
      PassphraseKeyWrapper.DEFAULT_ITERATIONS >= 600_000,
    )

    // Use a fast deterministic test iteration count >= MIN_ITERATIONS_FLOOR while keeping the
    // production default assertion above strictly enforced.
    val wrapper = PassphraseKeyWrapper(iterations = 20_000)
    val masterDek = ByteArray(VaultCryptoConstants.MASTER_DEK_BYTES).also { SecureRandom().nextBytes(it) }

    val wrapPassphrase = "correct-horse-battery-staple-2026".toCharArray()
    val wrapped = wrapper.wrapDek(wrapPassphrase, masterDek)
    assertTrue("Caller passphrase CharArray must be zeroed after wrapDek", wrapPassphrase.all { it == '\u0000' })
    assertEquals(PassphraseKeyWrapper.KDF_ALGORITHM, wrapped.kdfAlgorithm)
    assertEquals(20_000, wrapped.iterations)

    // Correct passphrase unwraps identically and wipes buffer.
    val unwrapPassphrase = "correct-horse-battery-staple-2026".toCharArray()
    val unwrapped = wrapper.unwrapDek(unwrapPassphrase, wrapped)
    assertTrue("Caller passphrase CharArray must be zeroed after unwrapDek", unwrapPassphrase.all { it == '\u0000' })
    assertArrayEquals(masterDek, unwrapped)

    // Wrong passphrase fails with VaultPassphraseMismatchException.
    val wrongPassphrase = "wrong-horse-battery-staple-2026".toCharArray()
    var mismatch: VaultPassphraseMismatchException? = null
    try {
      wrapper.unwrapDek(wrongPassphrase, wrapped)
    } catch (e: VaultPassphraseMismatchException) {
      mismatch = e
    }
    assertNotNull("Wrong passphrase must fail AEAD unwrap", mismatch)
    assertTrue("Wrong passphrase buffer must still be zeroed", wrongPassphrase.all { it == '\u0000' })

    // Tampered ciphertext fails AEAD authentication.
    val tamperedCt = wrapped.ciphertextWithTag.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
    var tamperedMismatch: VaultPassphraseMismatchException? = null
    try {
      wrapper.unwrapDek("correct-horse-battery-staple-2026".toCharArray(), wrapped.copy(ciphertextWithTag = tamperedCt))
    } catch (e: VaultPassphraseMismatchException) {
      tamperedMismatch = e
    }
    assertNotNull("Tampered ciphertext must fail AEAD authentication", tamperedMismatch)

    // Tampered algorithm/iterations fails with VaultTamperException.
    var tamperEx: VaultTamperException? = null
    try {
      wrapper.unwrapDek(
        "correct-horse-battery-staple-2026".toCharArray(),
        wrapped.copy(kdfAlgorithm = "PBKDF2WithHmacSHA1"),
      )
    } catch (e: VaultTamperException) {
      tamperEx = e
    }
    assertNotNull("Unsupported KDF algorithm must be rejected", tamperEx)
  }
}
