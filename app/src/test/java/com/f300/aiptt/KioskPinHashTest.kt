package com.f300.aiptt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskPinHashTest {
    @Test
    fun deriveProducesSaltedFormatAndVerifiesOnlyTheCorrectPin() {
        val encoded = KioskPinHash.derive("2468")
        assertTrue(KioskPinHash.isHashed(encoded))
        assertTrue(encoded.startsWith("pbkdf2-sha1\$30000\$"))
        assertFalse(encoded.contains("2468"))
        assertTrue(KioskPinHash.verify("2468", encoded))
        assertFalse(KioskPinHash.verify("2469", encoded))
        assertFalse(KioskPinHash.verify("", encoded))
        assertFalse(KioskPinHash.verify("02468", encoded))
        val second = KioskPinHash.derive("2468")
        assertNotEquals("each derivation must use a fresh salt", encoded, second)
        assertTrue(KioskPinHash.verify("2468", second))
    }

    @Test
    fun tamperedOrMalformedHashesAreRejected() {
        val encoded = KioskPinHash.derive("864209")
        val parts = encoded.split('$')
        val flipped = (if (parts[3][0] == '0') "1" else "0") + parts[3].substring(1)
        assertFalse(KioskPinHash.verify("864209", "${parts[0]}\$${parts[1]}\$${parts[2]}\$$flipped"))
        assertFalse(KioskPinHash.verify("864209", "pbkdf2-sha1\$100000\$abc\$def"))
        assertFalse(KioskPinHash.verify("864209", ""))
        assertFalse(KioskPinHash.verify("864209", "plaintext"))
        assertFalse(KioskPinHash.isHashed("pbkdf2-sha1\$999\$${"00".repeat(16)}\$${"00".repeat(32)}"))
        assertFalse(KioskPinHash.isHashed("pbkdf2-sha1\$120000\$zzzz\$${"00".repeat(32)}"))
    }

    @Test
    fun exitPolicyPrefersMigratedHashButStillAcceptsLegacyPlaintextInMemory() {
        val hash = KioskPinHash.derive("482913")
        val hashed = AppConfig(kioskExitPinHash = hash)
        assertTrue(KioskExitPolicy.hasPin(hashed))
        assertTrue(KioskExitPolicy.verifyPin(hashed, "482913"))
        assertFalse(KioskExitPolicy.verifyPin(hashed, "482914"))
        val legacy = AppConfig(kioskExitPin = "482913")
        assertTrue(KioskExitPolicy.hasPin(legacy))
        assertTrue(KioskExitPolicy.verifyPin(legacy, " 482913 "))
        assertFalse(KioskExitPolicy.verifyPin(legacy, "482914"))
        assertFalse(KioskExitPolicy.hasPin(AppConfig()))
        assertFalse(KioskExitPolicy.hasPin(AppConfig(kioskExitPin = "12")))
        assertFalse(KioskExitPolicy.verifyPin(AppConfig(kioskExitPin = "12"), "12"))
    }
}
