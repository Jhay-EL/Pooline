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
        assertEquals(BallType.CUE, cueBalls[0].ballType)
        assertTrue(hypot((cueBalls[0].center.x - 400f).toDouble(), (cueBalls[0].center.y - 340f).toDouble()) < 4.5)

        val eightBalls = detected.filter { it.ballType == BallType.EIGHT_BALL }
        assertEquals("Should classify exactly 1 black 8-ball", 1, eightBalls.size)
        assertTrue(hypot((eightBalls[0].center.x - 820f).toDouble(), (eightBalls[0].center.y - 380f).toDouble()) < 4.5)

        val solids = detected.filter { it.ballType == BallType.SOLID }
        assertEquals("Should classify the 2 colored solid balls", 2, solids.size)
    }

    @Test
    fun ignoresDropShadowsAndEnforcesSingleCueBallWithStripes() {
        val w = 640
        val h = 320
        val feltBlue = argb(30, 130, 175)
        val shadowBlue = argb(18, 78, 105) // darker felt drop shadow (same hue)
        val pixels = IntArray(w * h) { feltBlue }
        val table = Rect4(100f, 60f, 540f, 280f) // ballR ~ 6.82px

        // Ball 1: True white cue ball at (220, 170) with a drop shadow shifted (+3, +3)
        drawDisc(pixels, w, h, 223, 173, 7, shadowBlue)
        drawDisc(pixels, w, h, 220, 170, 7, argb(245, 245, 245))

        // Ball 2: Striped ball (mostly white with colored middle band) at (380, 170)
        drawDisc(pixels, w, h, 383, 173, 7, shadowBlue)
        drawDisc(pixels, w, h, 380, 170, 7, argb(242, 242, 242))
        for (y in 167..173) {
            for (x in 374..386) {
                if (hypot((x - 380).toDouble(), (y - 170).toDouble()) <= 6.5) {
                    pixels[y * w + x] = argb(220, 35, 35)
                }
            }
        }

        val frame = ArgbFrame(w, h, pixels)
        val detected = BallMagnetSnapper.scanTableBalls(frame, table, 1280, 640)

        assertEquals(2, detected.size)
        val cueBalls = detected.filter { it.isCueBall }
        assertEquals("Only the pure white ball should be classified as cue ball", 1, cueBalls.size)
        // Shadow must not pull cue ball center away from (440, 340)
        assertTrue("Expected cue X near 440, got ${cueBalls[0].center.x}", abs(cueBalls[0].center.x - 440f) < 3.0f)
        assertTrue("Expected cue Y near 340, got ${cueBalls[0].center.y}", abs(cueBalls[0].center.y - 340f) < 3.0f)
    }

    @Test
    fun detectTableRectFindsInnerFeltCushionBounds() {
        val w = 640
        val h = 360
        val woodBorder = argb(65, 38, 22)
        val feltBlue = argb(30, 130, 175)
        val pixels = IntArray(w * h) { woodBorder }

        // Draw a 2:1 felt rectangle from (100, 90) to (540, 310) -> width=440, height=220
        for (y in 90..310) {
            for (x in 100..540) {
                pixels[y * w + x] = feltBlue
            }
        }
        // Add a few balls inside the table so detection handles real obstacles
        drawDisc(pixels, w, h, 240, 200, 7, argb(245, 245, 245))
        drawDisc(pixels, w, h, 380, 180, 7, argb(220, 40, 40))

        val frame = ArgbFrame(w, h, pixels)
        val detected = BallMagnetSnapper.detectTableRect(frame, screenWidth = 1280, screenHeight = 720)
        assertTrue("Table rect should be detected", detected != null)
        assertTrue("left=${detected!!.left}", abs(detected.left - 200f) < 6f)
        assertTrue("top=${detected.top}", abs(detected.top - 180f) < 6f)
        assertTrue("right=${detected.right}", abs(detected.right - 1080f) < 6f)
        assertTrue("bottom=${detected.bottom}", abs(detected.bottom - 620f) < 6f)
    }

    @Test
    fun detectsCueBallWithAimLineCueStickAndOnPocketLip() {
        val w = 640
        val h = 320
        val feltBlue = argb(35, 135, 175)
        val pixels = IntArray(w * h) { feltBlue }
        val table = Rect4(100f, 60f, 540f, 280f) // ballR ~ 6.82px

        // Place white cue ball right near top-middle pocket lip (320, 60) at (326, 67) (~1.35R from pocket)
        drawDisc(pixels, w, h, 326, 67, 7, argb(246, 243, 232))
        // Draw dark-bordered white aiming line exiting downward-left from cue ball
        for (step in 4..45) {
            val lx = 326 - step
            val ly = 67 + step
            if (lx in 1 until w - 1 && ly in 1 until h - 1) {
                pixels[ly * w + lx] = argb(245, 245, 245)
                pixels[ly * w + lx - 1] = argb(20, 20, 20)
                pixels[ly * w + lx + 1] = argb(20, 20, 20)
            }
        }
        // Draw cue stick tip touching top-right edge of cue ball
        for (step in 5..18) {
            val sx = 326 + step
            val sy = 67 - (step / 3)
            if (sx in 0 until w && sy in 0 until h) {
                pixels[sy * w + sx] = argb(145, 55, 25)
            }
        }
        // Also draw a hollow white 8BP aiming circle on empty felt (must NOT fool cue fallback)
        for (dy in -8..8) {
            for (dx in -8..8) {
                val d = hypot(dx.toDouble(), dy.toDouble())
                if (d in 6.0..7.5) {
                    pixels[(190 + dy) * w + (220 + dx)] = argb(245, 245, 245)
                }
            }
        }
        // One solid red object ball
        drawDisc(pixels, w, h, 420, 180, 7, argb(220, 35, 35))

        val frame = ArgbFrame(w, h, pixels)
        val detected = BallMagnetSnapper.scanTableBalls(frame, table, 1280, 640)
        val cueBalls = detected.filter { it.isCueBall }
        assertEquals("Cue ball on pocket lip with cue stick & aim line must be detected", 1, cueBalls.size)
        assertTrue(
            "Cue ball should be near screen (652, 134), got ${cueBalls[0].center}",
            hypot((cueBalls[0].center.x - 652f).toDouble(), (cueBalls[0].center.y - 134f).toDouble()) < 6.0
        )
    }

    @Test
    fun detectTableRectSnapsToInnerCushionNoseThroughSameHueCushionRubberAndVignette() {
        val w = 640
        val h = 360
        val woodBorder = argb(95, 22, 12)
        val cushionRubber = argb(48, 136, 182)   // same cyan/blue hue as felt!
        val noseHighlight = argb(88, 200, 240)   // sharp inner cushion nose ridge
        val underShadow = argb(12, 68, 98)       // dark drop-shadow just inside the nose
        val pixels = IntArray(w * h) { woodBorder }

        // True inner cushion-nose rect: (100, 70) -> (540, 290) => 440x220 (exact 2.00:1)
        val left = 100
        val top = 70
        val right = 540
        val bottom = 290
        val rubberThick = 12

        // 1. Same-hue cushion rubber outside the inner nose
        for (y in (top - rubberThick)..(bottom + rubberThick)) {
            for (x in (left - rubberThick)..(right + rubberThick)) {
                pixels[y * w + x] = cushionRubber
            }
        }
        // 2. Bright 2px cushion-nose bevel highlight immediately outside inner rect
        for (x in (left - 1)..(right + 1)) {
            pixels[(top - 1) * w + x] = noseHighlight
            pixels[(top - 2) * w + x] = noseHighlight
            pixels[(bottom + 1) * w + x] = noseHighlight
            pixels[(bottom + 2) * w + x] = noseHighlight
        }
        for (y in (top - 1)..(bottom + 1)) {
            pixels[y * w + (left - 1)] = noseHighlight
            pixels[y * w + (left - 2)] = noseHighlight
            pixels[y * w + (right + 1)] = noseHighlight
            pixels[y * w + (right + 2)] = noseHighlight
        }
        // 3. Vignetted felt interior (bright center spotlight, darker outer edges) + cushion shadow
        val cx = (left + right) * 0.5
        val cy = (top + bottom) * 0.5
        for (y in top..bottom) {
            for (x in left..right) {
                val edgeDist = minOf(x - left, right - x, y - top, bottom - y)
                if (edgeDist <= 2) {
                    pixels[y * w + x] = underShadow
                } else {
                    val nx = (x - cx) / 220.0
                    val ny = (y - cy) / 110.0
                    val vig = (1.0 - 0.55 * (nx * nx + ny * ny)).coerceIn(0.35, 1.0)
                    val r = (105 * vig).toInt().coerceIn(22, 130)
                    val g = (190 * vig).toInt().coerceIn(95, 205)
                    val b = (212 * vig).toInt().coerceIn(135, 225)
                    pixels[y * w + x] = argb(r, g, b)
                }
            }
        }
        // Scatter a few balls including near the cushion
        drawDisc(pixels, w, h, 200, top + 8, 7, argb(245, 245, 245))
        drawDisc(pixels, w, h, 390, 180, 7, argb(220, 35, 35))

        val frame = ArgbFrame(w, h, pixels)
        val detected = BallMagnetSnapper.detectTableRect(frame, screenWidth = 1280, screenHeight = 720)
        assertTrue("Table rect should be detected on shaded 8BP-style table", detected != null)
        // Screen coords are 2x frame coords -> expected (200, 140, 1080, 580)
        assertEquals(200f, detected!!.left, 3.0f)
        assertEquals(140f, detected.top, 3.0f)
        assertEquals(1080f, detected.right, 3.0f)
        assertEquals(580f, detected.bottom, 3.0f)
    }

    @Test
    fun detectTableRectHandlesDarkNeutralFeltTable() {
        val w = 640
        val h = 360
        val bg = argb(18, 22, 30)
        val cushionGray = argb(58, 58, 58)
        val noseGray = argb(122, 122, 122)
        val shadowGray = argb(10, 10, 10)
        val feltGray = argb(68, 68, 68)
        val pixels = IntArray(w * h) { bg }

        val left = 100
        val top = 70
        val right = 540
        val bottom = 290
        val rubberThick = 12

        for (y in (top - rubberThick)..(bottom + rubberThick)) {
            for (x in (left - rubberThick)..(right + rubberThick)) {
                pixels[y * w + x] = cushionGray
            }
        }
        for (x in (left - 1)..(right + 1)) {
            pixels[(top - 1) * w + x] = noseGray
            pixels[(bottom + 1) * w + x] = noseGray
        }
        for (y in (top - 1)..(bottom + 1)) {
            pixels[y * w + (left - 1)] = noseGray
            pixels[y * w + (right + 1)] = noseGray
        }
        for (y in top..bottom) {
            for (x in left..right) {
                val edgeDist = minOf(x - left, right - x, y - top, bottom - y)
                pixels[y * w + x] = if (edgeDist <= 2) shadowGray else feltGray
            }
        }

        val frame = ArgbFrame(w, h, pixels)
        val detected = BallMagnetSnapper.detectTableRect(frame, screenWidth = 1280, screenHeight = 720)
        assertTrue("Dark neutral felt table (Golden/Lucky Shot style) should be detected", detected != null)
        assertEquals(200f, detected!!.left, 3.0f)
        assertEquals(140f, detected.top, 3.0f)
        assertEquals(1080f, detected.right, 3.0f)
        assertEquals(580f, detected.bottom, 3.0f)
    }

    @Test
    fun detectTableRectReconstructsOccludedRailFromOfficialAspectRatio() {
        val w = 640
        val h = 360
        val woodBorder = argb(95, 22, 12)
        val cushionRubber = argb(48, 136, 182)
        val noseHighlight = argb(88, 200, 240)
        val underShadow = argb(12, 68, 98)
        val feltBlue = argb(45, 145, 185)
        val pixels = IntArray(w * h) { woodBorder }

        val left = 100
        val top = 70
        val right = 540
        val bottom = 290
        val rubberThick = 12

        for (y in (top - rubberThick)..(bottom + rubberThick)) {
            for (x in (left - rubberThick)..(right + rubberThick)) {
                pixels[y * w + x] = cushionRubber
            }
        }
        // Highlight + shadow on Top, Bottom, and Left ONLY — omit Right ridge to simulate full occlusion!
        for (x in (left - 1)..(right + 1)) {
            pixels[(top - 1) * w + x] = noseHighlight
            pixels[(bottom + 1) * w + x] = noseHighlight
        }
        for (y in (top - 1)..(bottom + 1)) {
            pixels[y * w + (left - 1)] = noseHighlight
        }
        for (y in top..bottom) {
            for (x in left..right) {
                val nearLockedEdge = (y - top <= 2) || (bottom - y <= 2) || (x - left <= 2)
                pixels[y * w + x] = if (nearLockedEdge) underShadow else feltBlue
            }
        }

        val frame = ArgbFrame(w, h, pixels)
        val detected = BallMagnetSnapper.detectTableRect(frame, screenWidth = 1280, screenHeight = 720)
        assertTrue("Should reconstruct occluded right cushion using official 2.00:1 aspect", detected != null)
        assertEquals(200f, detected!!.left, 3.0f)
        assertEquals(140f, detected.top, 3.0f)
        assertEquals(1080f, detected.right, 4.0f)
        assertEquals(580f, detected.bottom, 3.0f)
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
