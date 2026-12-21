package com.f300.aiptt

/**
 * Operator PIN policy for leaving dedicated Kiosk mode. A production device should set
 * `kioskExitPin` (4-8 digits) in its private config.json; malformed values are ignored so a typo
 * cannot silently turn into an empty/weak credential. When no valid PIN is configured, the
 * settings page refuses to leave Kiosk until an administrator configures a PIN (default deny).
 */
internal object KioskExitPolicy {
    private val PIN = Regex("^[0-9]{4,8}$")
    const val MAX_ATTEMPTS = 5
    const val LOCKOUT_SECONDS = 30

    fun isValidPin(value: String): Boolean = PIN.matches(value)

    fun pinFromConfig(raw: String): String = raw.trim().takeIf { isValidPin(it) } ?: ""

    fun verify(configuredPin: String, entered: String): Boolean {
        val configured = pinFromConfig(configuredPin)
        return configured.isNotEmpty() && entered.trim() == configured
    }

    /** Consecutive wrong PIN attempts trigger a cooldown before another attempt is accepted. */
    fun lockoutSeconds(failedAttempts: Int): Int =
        if (failedAttempts >= MAX_ATTEMPTS) LOCKOUT_SECONDS else 0

    fun attemptsRemaining(failedAttempts: Int): Int = (MAX_ATTEMPTS - failedAttempts).coerceAtLeast(0)
}
