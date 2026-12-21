package com.f300.aiptt

/**
 * Operator PIN policy for leaving dedicated Kiosk mode. A production device should set
 * `kioskExitPin` (4-8 digits) in its private config.json; malformed values are ignored so a typo
 * cannot silently turn into an empty/weak credential. When no valid PIN is configured, the
 * settings page still asks for explicit confirmation and discloses that no PIN is configured.
 */
internal object KioskExitPolicy {
    private val PIN = Regex("^[0-9]{4,8}$")

    fun isValidPin(value: String): Boolean = PIN.matches(value)

    fun pinFromConfig(raw: String): String = raw.trim().takeIf { isValidPin(it) } ?: ""

    fun verify(configuredPin: String, entered: String): Boolean {
        val configured = pinFromConfig(configuredPin)
        return configured.isNotEmpty() && entered.trim() == configured
    }
}
