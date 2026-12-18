package com.f300.aiptt

/**
 * Native tokens for the Teenage Engineering inspired "instrument / toy" direction.
 * Body text is regular sans-serif; pixels are reserved for icons and small readouts.
 */
internal object TeTokens {
    // Putty / Graphite surfaces
    const val PUTTY = 0xFFDAD8CE.toInt()
    const val PUTTY_LIGHT = 0xFFE9E6DC.toInt()
    const val PUTTY_DEEP = 0xFFCBC9BE.toInt()
    const val GRAPHITE = 0xFF1A1D19.toInt()
    const val GRAPHITE_2 = 0xFF2C302B.toInt()
    const val CREAM = 0xFFFCFAF3.toInt()
    const val CREAM_DIM = 0xFFF1EEE2.toInt()
    const val INK = 0xFF20221F.toInt()
    const val INK_SOFT = 0xFF555A50.toInt()
    const val MUTED = 0xFF64685E.toInt()

    // Small-area signal colours: orange = input/record/primary, teal = output/link, yellow = delete/accent
    const val ORANGE = 0xFFFF5A1F.toInt()
    const val ORANGE_HI = 0xFFFF8245.toInt()
    const val ORANGE_LO = 0xFFB94212.toInt()
    const val TEAL = 0xFF2EC9C1.toInt()
    const val TEAL_HI = 0xFF63E0D8.toInt()
    const val TEAL_LO = 0xFF158E88.toInt()
    const val YELLOW = 0xFFFFD24D.toInt()
    const val YELLOW_HI = 0xFFFFE36A.toInt()
    const val YELLOW_LO = 0xFFC79B17.toInt()
    const val DANGER = 0xFFB4231D.toInt()
    const val DANGER_DARK = 0xFFFFB4AB.toInt()

    // Radii (dp): roughly 8 for real surfaces and keys; smaller internals 6/4; dots stay round.
    const val R_CARD = 8
    const val R_KEY = 6
    const val R_TAG = 4
    const val R_ROUND = 999

    const val GAP_PAGE = 16
    const val GAP_MODULE = 10
    const val TOUCH_KEY = 46
}
