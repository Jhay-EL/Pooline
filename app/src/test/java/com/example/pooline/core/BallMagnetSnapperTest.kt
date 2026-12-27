package com.example.pooline.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class BallMagnetSnapperTest {

    @Test
    fun magnetSnapsOffCenterTapDeadCenterOntoBall() {
        val w = 640
        val h = 320
        val feltBlue = argb(35, 135, 175)
        val purpleBall = argb(110, 40, 160)
        val pixels = IntArray(w * h) { feltBlue }
        val table = Rect4(100f, 60f, 540f, 280f) // width=440 -> ballR ~ 6.82px

        drawDisc(pixels, w, h, 260, 170, 7, purpleBall)
        val frame = ArgbFrame(w, h, pixels)

        // Tap 16 screen pixels off-center (frame coords: 268, 162 -> screen coords 2x: 536, 324)
        val (snapped, hit) = BallMagnetSnapper.snapToBallCenter(
            frame = frame,
            tableInFrame = table,
            tapInScreen = PointF2(536f, 324f),
            screenWidth = 1280,
            screenHeight = 640
        )

        assertTrue("Magnet should detect and snap to the purple ball", hit)
        assertTrue("Expected snapped X near 520, got ${snapped.x}", abs(snapped.x - 520f) < 3.5f)
        assertTrue("Expected snapped Y near 340, got ${snapped.y}", abs(snapped.y - 340f) < 3.5f)

        // Tap on empty felt far away from any ball -> should NOT snap
        val (emptyOut, emptyHit) = BallMagnetSnapper.snapToBallCenter(
            frame = frame,
            tableInFrame = table,
            tapInScreen = PointF2(800f, 400f),
            screenWidth = 1280,
            screenHeight = 640
        )
        assertFalse("Empty felt tap should not magnet-snap", emptyHit)
        assertTrue(abs(emptyOut.x - 800f) < 0.01f && abs(emptyOut.y - 400f) < 0.01f)
    }

    @Test
    fun scanTableBallsFindsAllBallsAndIgnoresPockets() {
        val w = 640
        val h = 320
        val feltBlue = argb(30, 130, 175)
        val pixels = IntArray(w * h) { feltBlue }
        val table = Rect4(100f, 60f, 540f, 280f) // width=440 -> ballR ~ 6.82px

        // Draw dark pocket holes on the 6 pocket positions — must be ignored
        val pocketBlack = argb(10, 12, 16)
        val pockets = listOf(
            100 to 60, 320 to 60, 540 to 60,
            100 to 280, 320 to 280, 540 to 280
        )
        for ((px, py) in pockets) {
            drawDisc(pixels, w, h, px, py, 9, pocketBlack)
        }

        // Draw 4 distinct balls inside the table:
        // 1. White cue ball at (200, 170)
        drawDisc(pixels, w, h, 200, 170, 7, argb(245, 245, 245))
        // 2. Yellow 1-ball at (320, 140)
        drawDisc(pixels, w, h, 320, 140, 7, argb(240, 200, 30))
        // 3. Black 8-ball at (410, 190) with white center dot
        drawDisc(pixels, w, h, 410, 190, 7, argb(18, 18, 22))
        drawDisc(pixels, w, h, 410, 190, 3, argb(240, 240, 240))
        // 4. Red 3-ball at (460, 130)
        drawDisc(pixels, w, h, 460, 130, 7, argb(215, 35, 35))

        val frame = ArgbFrame(w, h, pixels)
        val detected = BallMagnetSnapper.scanTableBalls(
            frame = frame,
            tableInFrame = table,
            screenWidth = 1280,
            screenHeight = 640
        )

        assertEquals("Should detect exactly the 4 balls and 0 pockets", 4, detected.size)

        val expectedScreenCenters = listOf(
            PointF2(400f, 340f),
            PointF2(640f, 280f),
            PointF2(820f, 380f),
            PointF2(920f, 260f)
        )
        for (exp in expectedScreenCenters) {
            val match = detected.any {
                hypot((it.center.x - exp.x).toDouble(), (it.center.y - exp.y).toDouble()) < 4.5
            }
            assertTrue("Missing expected ball near $exp in $detected", match)
        }

        val cueBalls = detected.filter { it.isCueBall }
        assertEquals("Should classify exactly 1 cue ball", 1, cueBalls.size)
        assertTrue(hypot((cueBalls[0].center.x - 400f).toDouble(), (cueBalls[0].center.y - 340f).toDouble()) < 4.5)
    }

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun drawDisc(pixels: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Int, color: Int) {
        for (y in (cy - r)..(cy + r)) {
            if (y !in 0 until h) continue
            for (x in (cx - r)..(cx + r)) {
                if (x !in 0 until w) continue
                if (hypot((x - cx).toDouble(), (y - cy).toDouble()) <= r) {
                    pixels[y * w + x] = color
                }
            }
        }
    }
}
