package com.example.pooline.core

import android.content.Context
import kotlin.math.roundToInt

/**
 * Saved coordinates (in landscape screen pixels) for Pooline's 3 floating dock buttons:
 * Menu (☰), Detect Ball (🎯), and Hide/Show (👁).
 */
data class DockButtonPositions(
    val menuX: Int,
    val menuY: Int,
    val pickX: Int,
    val pickY: Int,
    val hideX: Int,
    val hideY: Int
) {
    fun clampToBounds(screenWidth: Int, screenHeight: Int, btnSize: Int): DockButtonPositions {
        val maxX = (screenWidth - btnSize).coerceAtLeast(0)
        val maxY = (screenHeight - btnSize).coerceAtLeast(0)
        return DockButtonPositions(
            menuX = menuX.coerceIn(0, maxX),
            menuY = menuY.coerceIn(0, maxY),
            pickX = pickX.coerceIn(0, maxX),
            pickY = pickY.coerceIn(0, maxY),
            hideX = hideX.coerceIn(0, maxX),
            hideY = hideY.coerceIn(0, maxY)
        )
    }

    companion object {
        fun defaults(density: Float): DockButtonPositions {
            val x = (20f * density).roundToInt()
            return DockButtonPositions(
                menuX = x,
                menuY = (24f * density).roundToInt(),
                pickX = x,
                pickY = (76f * density).roundToInt(),
                hideX = x,
                hideY = (128f * density).roundToInt()
            )
        }
    }
}

/**
 * Persists floating button positions in SharedPreferences so Pooline restores every button's
 * exact position when closed and reopened.
 */
class ButtonPositionPrefs(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(
        density: Float,
        landscapeWidth: Int,
        landscapeHeight: Int,
        btnSize: Int
    ): DockButtonPositions {
        val d = DockButtonPositions.defaults(density)
        val loaded = DockButtonPositions(
            menuX = prefs.getInt(KEY_MENU_X, d.menuX),
            menuY = prefs.getInt(KEY_MENU_Y, d.menuY),
            pickX = prefs.getInt(KEY_PICK_X, d.pickX),
            pickY = prefs.getInt(KEY_PICK_Y, d.pickY),
            hideX = prefs.getInt(KEY_HIDE_X, d.hideX),
            hideY = prefs.getInt(KEY_HIDE_Y, d.hideY)
        )
        return loaded.clampToBounds(landscapeWidth, landscapeHeight, btnSize)
    }

    fun save(pos: DockButtonPositions) {
        prefs.edit()
            .putInt(KEY_MENU_X, pos.menuX)
            .putInt(KEY_MENU_Y, pos.menuY)
            .putInt(KEY_PICK_X, pos.pickX)
            .putInt(KEY_PICK_Y, pos.pickY)
            .putInt(KEY_HIDE_X, pos.hideX)
            .putInt(KEY_HIDE_Y, pos.hideY)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "pooline_button_positions"
        private const val KEY_MENU_X = "menu_x"
        private const val KEY_MENU_Y = "menu_y"
        private const val KEY_PICK_X = "pick_x"
        private const val KEY_PICK_Y = "pick_y"
        private const val KEY_HIDE_X = "hide_x"
        private const val KEY_HIDE_Y = "hide_y"
    }
}
