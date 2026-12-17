package com.theperfect.core.security

import org.junit.Assert.assertThrows
import org.junit.Test

class PassphraseRepeatPatternTest {
    @Test
    fun repeatedFourCharBlockPassphraseIsRejected() {
        assertThrows(Exception::class.java) {
            PassphrasePolicy.validate("xqzpxqzpxqzp".toCharArray())
        }
    }
}
