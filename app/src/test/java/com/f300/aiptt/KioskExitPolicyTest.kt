package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskExitPolicyTest {
    @Test
    fun onlyFourToEightAsciiDigitsAreAcceptedAsPin() {
        assertTrue(KioskExitPolicy.isValidPin("1234"))
        assertTrue(KioskExitPolicy.isValidPin("01234567"))
        assertFalse(KioskExitPolicy.isValidPin("123"))
        assertFalse(KioskExitPolicy.isValidPin("123456789"))
        assertFalse(KioskExitPolicy.isValidPin("12a4"))
        assertFalse(KioskExitPolicy.isValidPin("１２３４")) // full-width digits must not pass
        assertFalse(KioskExitPolicy.isValidPin(""))
    }

    @Test
    fun malformedConfigPinIsIgnoredRatherThanWeakeningExitCheck() {
        assertEquals("", KioskExitPolicy.pinFromConfig(""))
        assertEquals("", KioskExitPolicy.pinFromConfig("   "))
        assertEquals("", KioskExitPolicy.pinFromConfig("12"))
        assertEquals("", KioskExitPolicy.pinFromConfig("abcd"))
        assertEquals("482913", KioskExitPolicy.pinFromConfig(" 482913 "))
        assertFalse(KioskExitPolicy.verify("", ""))
        assertFalse(KioskExitPolicy.verify("", "1234"))
        assertFalse(KioskExitPolicy.verify("bad", "bad"))
        assertTrue(KioskExitPolicy.verify("482913", "482913"))
        assertTrue(KioskExitPolicy.verify(" 482913 ", " 482913 "))
        assertFalse(KioskExitPolicy.verify("482913", "482914"))
        assertFalse(KioskExitPolicy.verify("482913", ""))
    }

    @Test
    fun fiveConsecutiveWrongAttemptsTriggerAThirtySecondCooldown() {
        assertEquals(5, KioskExitPolicy.attemptsRemaining(0))
        assertEquals(1, KioskExitPolicy.attemptsRemaining(4))
        assertEquals(0, KioskExitPolicy.attemptsRemaining(5))
        assertEquals(0, KioskExitPolicy.lockoutSeconds(0))
        assertEquals(0, KioskExitPolicy.lockoutSeconds(4))
        assertEquals(30, KioskExitPolicy.lockoutSeconds(5))
        assertEquals(30, KioskExitPolicy.lockoutSeconds(7))
    }
}
