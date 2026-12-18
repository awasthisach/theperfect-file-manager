package com.theperfect.core.security

import com.theperfect.core.model.security.WeakPassphraseException
import org.junit.Assert.assertThrows
import org.junit.Test

class PassphraseRepeatPatternTest {
  @Test
  fun repeatedFourCharBlockPassphraseIsRejected() {
    assertThrows(WeakPassphraseException::class.java) {
      PassphrasePolicy.validate("xqzpxqzpxqzp".toCharArray())
    }
  }

  @Test
  fun nonRepeatingPassphraseIsAccepted() {
    PassphrasePolicy.validate("xqzpmkwtbfhd".toCharArray())
  }
}
