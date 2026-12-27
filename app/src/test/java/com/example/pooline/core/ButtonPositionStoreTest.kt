package com.example.pooline.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ButtonPositionStoreTest {

    @Test
    fun clampsSavedLandscapePositionsWithinBounds() {
        val pos = DockButtonPositions(
            menuX = 2500,
            menuY = -20,
            pickX = 1200,
            pickY = 900,
            hideX = 30,
            hideY = 1200
        )
        val clamped = pos.clampToBounds(screenWidth = 2400, screenHeight = 1080, btnSize = 88)
        assertEquals(2312, clamped.menuX)
        assertEquals(0, clamped.menuY)
        assertEquals(1200, clamped.pickX)
        assertEquals(900, clamped.pickY)
        assertEquals(30, clamped.hideX)
        assertEquals(992, clamped.hideY)
    }

    @Test
    fun defaultsScaleWithDensity() {
        val pos = DockButtonPositions.defaults(density = 2f)
        assertEquals(40, pos.menuX)
        assertEquals(48, pos.menuY)
        assertEquals(40, pos.pickX)
        assertEquals(152, pos.pickY)
        assertEquals(40, pos.hideX)
        assertEquals(256, pos.hideY)
    }
}
