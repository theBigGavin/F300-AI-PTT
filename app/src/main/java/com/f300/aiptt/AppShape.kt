package com.f300.aiptt

/**
 * One shape scale for the whole app, based on Material 3 corner tokens
 * (4 / 8 / 12 / 16 / 28 dp and full pill). Semantic aliases prevent screens from
 * inventing in-between values such as 10, 13, 14, 18, 20, 22, 24 or 26 dp.
 */
internal object AppShape {
    const val NONE = 0
    const val EXTRA_SMALL = 4
    const val SMALL = 8
    const val MEDIUM = 12
    const val LARGE = 16
    const val EXTRA_LARGE = 28
    const val FULL = 999

    /** Large containers: settings sections, guide cards, transcript and composer. */
    const val CARD = EXTRA_LARGE
    /** Message bubbles use the large shape step. */
    const val BUBBLE = LARGE
    /** Input field inside the 28dp composer with 12dp padding: 28 - 12 = 16dp concentric. */
    const val FIELD = LARGE
    /** Inline banners and notices. */
    const val NOTICE = MEDIUM
    /** Buttons, chips and circular icon buttons use the full capsule shape. */
    const val CONTROL = FULL
    const val BADGE = FULL
}
