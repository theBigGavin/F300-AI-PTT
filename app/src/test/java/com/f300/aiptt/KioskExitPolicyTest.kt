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

    @Test
    fun wallClockCooldownRoundsUpAndEndsExactlyAtTheDeadline() {
        val now = 1_000_000L
        assertEquals(0, KioskExitPolicy.remainingLockoutSeconds(0L, now))
        assertEquals(0, KioskExitPolicy.remainingLockoutSeconds(now, now))
        assertEquals(0, KioskExitPolicy.remainingLockoutSeconds(now - 1, now))
        assertEquals(1, KioskExitPolicy.remainingLockoutSeconds(now + 1, now))
        assertEquals(1, KioskExitPolicy.remainingLockoutSeconds(now + 999, now))
        assertEquals(1, KioskExitPolicy.remainingLockoutSeconds(now + 1000, now))
        assertEquals(2, KioskExitPolicy.remainingLockoutSeconds(now + 1001, now))
        assertEquals(30, KioskExitPolicy.remainingLockoutSeconds(now + 30_000, now))
    }

    @Test
    fun monotonicDeadlineResistsWallClockChangesWithinTheSameBoot() {
        val wallNow = 1_000_000_000L
        val elapsedNow = 50_000L
        val elapsedUntil = elapsedNow + 27_000L
        val wallUntil = wallNow + 27_000L
        // Wall clock moved forward by an hour: monotonic remaining still wins.
        assertEquals(27, KioskExitPolicy.effectiveRemainingSeconds(wallUntil, wallNow + 3_600_000L, elapsedUntil, elapsedNow, sameBoot = true))
        // Wall clock moved back by an hour: still locked.
        assertEquals(27, KioskExitPolicy.effectiveRemainingSeconds(wallUntil, wallNow - 3_600_000L, elapsedUntil, elapsedNow, sameBoot = true))
        // Monotonic deadline passed even though wall says far future: lock ends.
        assertEquals(0, KioskExitPolicy.effectiveRemainingSeconds(wallNow + 3_600_000L, wallNow, elapsedUntil, elapsedUntil + 1, sameBoot = true))
        // Different boot: an active persisted lockout always costs one full cooldown from the next
        // check, regardless of how the wall clock was moved before/after reboot.
        assertEquals(30, KioskExitPolicy.effectiveRemainingSeconds(wallNow + 3_600_000L, wallNow, elapsedUntil, elapsedNow, sameBoot = false))
        assertEquals(30, KioskExitPolicy.effectiveRemainingSeconds(wallNow + 10_000L, wallNow, elapsedUntil, elapsedNow, sameBoot = false))
        assertEquals(30, KioskExitPolicy.effectiveRemainingSeconds(wallNow - 5_000L, wallNow, elapsedUntil, elapsedNow, sameBoot = false))
        assertEquals(30, KioskExitPolicy.effectiveRemainingSeconds(wallNow - 3_600_000L, wallNow + 3_600_000L, elapsedUntil, elapsedNow, sameBoot = false))
        // No elapsed deadline recorded: legacy guard still costs one full cooldown.
        assertEquals(30, KioskExitPolicy.effectiveRemainingSeconds(wallNow + 999_000L, wallNow, 0L, elapsedNow, sameBoot = true))
        assertEquals(30, KioskExitPolicy.effectiveRemainingSeconds(wallNow - 999_000L, wallNow, 0L, elapsedNow, sameBoot = true))
        // No persisted lockout record: nothing to enforce.
        assertEquals(0, KioskExitPolicy.effectiveRemainingSeconds(0L, wallNow, 0L, elapsedNow, sameBoot = false))
        assertEquals(0, KioskExitPolicy.effectiveRemainingSeconds(0L, wallNow, 0L, elapsedNow, sameBoot = true))
    }
}
