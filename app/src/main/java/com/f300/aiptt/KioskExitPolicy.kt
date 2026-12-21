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

    /** True when either a legacy plaintext PIN or a migrated PBKDF2 hash is configured. */
    fun hasPin(config: AppConfig): Boolean =
        pinFromConfig(config.kioskExitPin).isNotEmpty() || KioskPinHash.isHashed(config.kioskExitPinHash)

    /**
     * Verifies an attempt against the loaded config. A plaintext PIN (only possible when a legacy
     * config could not be rewritten yet) is still checked; otherwise the salted hash is used.
     */
    fun verifyPin(config: AppConfig, entered: String): Boolean {
        val plain = pinFromConfig(config.kioskExitPin)
        if (plain.isNotEmpty()) return entered.trim() == plain
        return KioskPinHash.verify(entered.trim(), config.kioskExitPinHash)
    }

    /** Consecutive wrong PIN attempts trigger a cooldown before another attempt is accepted. */
    fun lockoutSeconds(failedAttempts: Int): Int =
        if (failedAttempts >= MAX_ATTEMPTS) LOCKOUT_SECONDS else 0

    fun attemptsRemaining(failedAttempts: Int): Int = (MAX_ATTEMPTS - failedAttempts).coerceAtLeast(0)

    /** Remaining cooldown for a wall-clock deadline; 0 means attempts are allowed again. */
    fun remainingLockoutSeconds(lockoutUntilEpochMs: Long, nowEpochMs: Long): Int {
        if (lockoutUntilEpochMs <= nowEpochMs) return 0
        return ((lockoutUntilEpochMs - nowEpochMs + 999L) / 1000L).toInt()
    }

    /**
     * Remaining cooldown with tamper resistance: within the same boot the monotonic elapsed
     * deadline is authoritative, so changing the wall clock cannot shorten or extend the lock.
     * After a reboot (or if the elapsed deadline is unavailable) the wall deadline is used but
     * capped at one full cooldown, so a far-future clock cannot lock the device for long.
     */
    fun effectiveRemainingSeconds(
        lockoutUntilWallMs: Long,
        wallNowMs: Long,
        lockoutUntilElapsedMs: Long,
        elapsedNowMs: Long,
        sameBoot: Boolean,
        maxSeconds: Int = LOCKOUT_SECONDS,
    ): Int {
        if (sameBoot && lockoutUntilElapsedMs > 0L) return remainingLockoutSeconds(lockoutUntilElapsedMs, elapsedNowMs)
        return minOf(remainingLockoutSeconds(lockoutUntilWallMs, wallNowMs), maxSeconds)
    }
}
