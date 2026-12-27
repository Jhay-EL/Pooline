package com.example.pooline.core

/**
 * Colour themes for the overlay lines, ported from `src/pool_aim/themes.py`.
 */
data class PoolAimTheme(
    val name: String,
    val r: Int,
    val g: Int,
    val b: Int
) {
    val rgbInt: Int get() = (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    fun withAlpha(alpha: Int): Int =
        ((alpha.coerceIn(0, 255)) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}

object PoolAimThemes {

    val THEMES: List<PoolAimTheme> = listOf(
        PoolAimTheme("Classic White", 255, 255, 255),
        PoolAimTheme("Neon Green", 57, 255, 20),
        PoolAimTheme("Cyber Cyan", 0, 229, 255),
        PoolAimTheme("Hot Pink", 255, 64, 160),
        PoolAimTheme("Solar Amber", 255, 193, 7),
        PoolAimTheme("Crimson", 255, 82, 82),
        PoolAimTheme("Violet", 179, 136, 255)
    )

    fun nextTheme(rgbInt: Int): PoolAimTheme {
        val masked = rgbInt or (0xFF shl 24)
        val idx = THEMES.indexOfFirst { it.rgbInt == masked }
        return if (idx >= 0) THEMES[(idx + 1) % THEMES.size] else THEMES[0]
    }

    fun withAlpha(colorInt: Int, alpha: Int): Int =
        ((alpha.coerceIn(0, 255)) shl 24) or (colorInt and 0x00FFFFFF)
}
