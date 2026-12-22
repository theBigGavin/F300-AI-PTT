package com.f300.aiptt

/** The physical layout is shared by the illustration and its layout contract test. */
object F300PhysicalKeys {
    enum class Side { TOP, LEFT, RIGHT }

    data class Key(
        val number: Int,
        val label: String,
        val side: Side,
        val verticalPosition: Float,
        val height: Float,
    )

    val keys = listOf(
        Key(1, "电源", Side.TOP, 0f, 0f),
        Key(2, "PTT", Side.LEFT, 0.25f, 0.09f),
        Key(3, "A", Side.LEFT, 0.45f, 0.14f),
        Key(4, "B", Side.LEFT, 0.66f, 0.10f),
        Key(5, "音量＋", Side.RIGHT, 0.25f, 0.10f),
        Key(6, "音量－", Side.RIGHT, 0.43f, 0.15f),
    )
}
