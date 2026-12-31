package com.example.pooline.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class PlayerSuitDetectorTest {

    private val frameW = 1280
    private val frameH = 594
    private val table = Rect4(242f, 136f, 1026f, 543f) // matches real 8BP 20:9 scaled frame

    @Test
    fun detectsActiveLeftStripesAndActiveRightSolidsWithDimming() {
        // Case A: Left active (green timer + bright stripes), Right dimmed solids
        val frameLeftActive = buildHudFrame(
            leftMode = TrayMode.STRIPES,
            rightMode = TrayMode.SOLIDS,
            activeSide = HudSide.LEFT
        )
        val resA = PlayerSuitDetector.detectHudSuit(frameLeftActive, table)
        assertEquals(PlayerSuit.STRIPES, resA.suit)
        assertEquals(SuitSource.AUTO_HUD, resA.source)
        assertEquals(HudSide.LEFT, resA.activeSide)
        assertTrue("Expected high confidence, got ${resA.confidence}", resA.confidence >= 0.70f)

        // Case B: Right active (green timer + bright solids), Left dimmed stripes
        val frameRightActive = buildHudFrame(
            leftMode = TrayMode.STRIPES,
            rightMode = TrayMode.SOLIDS,
            activeSide = HudSide.RIGHT
        )
        val resB = PlayerSuitDetector.detectHudSuit(frameRightActive, table)
        assertEquals(PlayerSuit.SOLIDS, resB.suit)
        assertEquals(SuitSource.AUTO_HUD, resB.source)
        assertEquals(HudSide.RIGHT, resB.activeSide)
        assertTrue("Expected high confidence, got ${resB.confidence}", resB.confidence >= 0.70f)
    }

    @Test
    fun detectsOpenTableWhenBothTraysAreEmpty() {
        val frame = buildHudFrame(
            leftMode = TrayMode.EMPTY,
            rightMode = TrayMode.EMPTY,
            activeSide = HudSide.LEFT
        )
        val res = PlayerSuitDetector.detectHudSuit(frame, table)
        assertEquals(PlayerSuit.OPEN, res.suit)
        assertEquals(SuitSource.AUTO_HUD, res.source)
        assertEquals(0, res.leftHudCount)
        assertEquals(0, res.rightHudCount)
    }

    @Test
    fun detectsEightBallWhenActivePlayerClearedGroup() {
        val frame = buildHudFrame(
            leftMode = TrayMode.EIGHT_ONLY,
            rightMode = TrayMode.SOLIDS,
            activeSide = HudSide.LEFT
        )
        val res = PlayerSuitDetector.detectHudSuit(frame, table)
        assertEquals(PlayerSuit.EIGHT_BALL, res.suit)
        assertEquals(SuitSource.AUTO_HUD, res.source)
        assertEquals(HudSide.LEFT, res.activeSide)
    }

    @Test
    fun detectsSingleRemainingStripeAgainstMultipleOpponentSolids() {
        val frame = buildHudFrame(
            leftMode = TrayMode.STRIPES,
            rightMode = TrayMode.SOLIDS,
            activeSide = HudSide.LEFT,
            leftCount = 1,
            rightCount = 5
        )
        val res = PlayerSuitDetector.detectHudSuit(frame, table)
        assertEquals(PlayerSuit.STRIPES, res.suit)
        assertEquals(SuitSource.AUTO_HUD, res.source)
    }

    @Test
    fun resolveRackSuitHandlesCarryoverEightPromotionAndNewRackReset() {
        val prevStripes = SuitDetectionResult(PlayerSuit.STRIPES, SuitSource.AUTO_HUD, 0.9f, 3, 4, HudSide.LEFT)
        val unreadableHud = SuitDetectionResult(PlayerSuit.OPEN, SuitSource.FALLBACK_OPEN, 0f)

        // Mid-rack HUD obscured while 2 stripes remain -> carries over STRIPES
        val midRackBalls = listOf(
            DetectedBall(PointF2(100f, 100f), 100f, isCueBall = true, ballType = BallType.CUE, typeConfidence = 0.95f),
            DetectedBall(PointF2(200f, 100f), 100f, ballType = BallType.STRIPE, typeConfidence = 0.85f),
            DetectedBall(PointF2(300f, 100f), 100f, ballType = BallType.SOLID, typeConfidence = 0.90f),
            DetectedBall(PointF2(400f, 100f), 100f, ballType = BallType.EIGHT_BALL, typeConfidence = 0.92f)
        )
        val carried = PlayerSuitDetector.resolveRackSuit(
            hudResult = unreadableHud,
            tableBalls = midRackBalls,
            previousResult = prevStripes,
            previousBallCount = 5,
            manualOverride = null
        )
        assertEquals(PlayerSuit.STRIPES, carried.suit)
        assertEquals(SuitSource.CACHED_RACK, carried.source)

        // Zero stripes remaining + 8-ball present -> auto-promotes to EIGHT_BALL
        val eightReadyBalls = listOf(
            DetectedBall(PointF2(100f, 100f), 100f, isCueBall = true, ballType = BallType.CUE, typeConfidence = 0.95f),
            DetectedBall(PointF2(300f, 100f), 100f, ballType = BallType.SOLID, typeConfidence = 0.90f),
            DetectedBall(PointF2(400f, 100f), 100f, ballType = BallType.EIGHT_BALL, typeConfidence = 0.92f)
        )
        val promoted = PlayerSuitDetector.resolveRackSuit(
            hudResult = unreadableHud,
            tableBalls = eightReadyBalls,
            previousResult = prevStripes,
            previousBallCount = 4,
            manualOverride = null
        )
        assertEquals(PlayerSuit.EIGHT_BALL, promoted.suit)

        // New rack starts (count jumps from 3 to 14) -> resets manual override & cached suit
        val freshRackBalls = List(14) { i ->
            DetectedBall(
                PointF2(100f + i * 30f, 200f),
                100f,
                ballType = if (i % 2 == 0) BallType.SOLID else BallType.STRIPE,
                typeConfidence = 0.90f
            )
        }
        val reset = PlayerSuitDetector.resolveRackSuit(
            hudResult = SuitDetectionResult(PlayerSuit.OPEN, SuitSource.AUTO_HUD, 0.80f),
            tableBalls = freshRackBalls,
            previousResult = prevStripes,
            previousBallCount = 3,
            manualOverride = PlayerSuit.SOLIDS
        )
        assertEquals(PlayerSuit.OPEN, reset.suit)
        assertEquals(SuitSource.AUTO_HUD, reset.source)
    }

    private enum class TrayMode { EMPTY, SOLIDS, STRIPES, EIGHT_ONLY }

    private fun buildHudFrame(
        leftMode: TrayMode,
        rightMode: TrayMode,
        activeSide: HudSide,
        leftCount: Int = 6,
        rightCount: Int = 6
    ): ArgbFrame {
        val pixels = IntArray(frameW * frameH) { argb(27, 41, 64) } // dark navy HUD bg

        // Draw blue table felt inside table rect + wood rail strip above it
        for (y in 110 until 136) {
            for (x in 210..1060) {
                pixels[y * frameW + x] = argb(92, 12, 5)
            }
        }
        for (y in table.top.toInt()..table.bottom.toInt()) {
            for (x in table.left.toInt()..table.right.toInt()) {
                pixels[y * frameW + x] = argb(40, 145, 185)
            }
        }

        // Draw center avatars (left: 518..578, right: 690..750, y: 34..94)
        drawAvatar(pixels, 518, 34, 578, 94, hasGreenTimer = activeSide == HudSide.LEFT)
        drawAvatar(pixels, 690, 34, 750, 94, hasGreenTimer = activeSide == HudSide.RIGHT)

        val palette = listOf(
            Triple(240, 195, 25),
            Triple(30, 95, 215),
            Triple(220, 35, 35),
            Triple(115, 45, 175),
            Triple(240, 115, 25),
            Triple(25, 160, 65),
            Triple(140, 32, 24)
        )

        val trayY = 88
        val hudR = 14
        val leftActiveScale = if (activeSide == HudSide.LEFT) 1.0f else 0.38f
        val rightActiveScale = if (activeSide == HudSide.RIGHT) 1.0f else 0.38f

        // Left 7 slots: x = 258 + i*37
        for (i in 0 until 7) {
            val sx = 258 + i * 37
            drawHudSlot(pixels, sx, trayY, hudR, leftMode, i, leftCount, leftActiveScale, palette[i])
        }
        // Right 7 slots: x = 791 + i*37
        for (i in 0 until 7) {
            val sx = 791 + i * 37
            drawHudSlot(pixels, sx, trayY, hudR, rightMode, i, rightCount, rightActiveScale, palette[i])
        }

        return ArgbFrame(frameW, frameH, pixels)
    }

    private fun drawAvatar(pixels: IntArray, x0: Int, y0: Int, x1: Int, y1: Int, hasGreenTimer: Boolean) {
        for (y in y0..y1) {
            for (x in x0..x1) {
                val onBorder = (x - x0 < 4) || (x1 - x < 4) || (y - y0 < 4) || (y1 - y < 4)
                pixels[y * frameW + x] = when {
                    onBorder && hasGreenTimer -> argb(20, 245, 45)
                    onBorder -> argb(45, 65, 85)
                    else -> argb(30, 130, 210)
                }
            }
        }
    }

    private fun drawHudSlot(
        pixels: IntArray,
        cx: Int,
        cy: Int,
        rad: Int,
        mode: TrayMode,
        slotIdx: Int,
        activeCount: Int,
        brightnessScale: Float,
        rgb: Triple<Int, Int, Int>
    ) {
        val isFilled = when (mode) {
            TrayMode.EMPTY -> false
            TrayMode.EIGHT_ONLY -> slotIdx == 0
            TrayMode.SOLIDS, TrayMode.STRIPES -> slotIdx < activeCount
        }
        for (dy in -rad..rad) {
            val y = cy + dy
            for (dx in -rad..rad) {
                val x = cx + dx
                val d = hypot(dx.toDouble(), dy.toDouble())
                if (d > rad) continue
                if (!isFilled) {
                    pixels[y * frameW + x] = argb(18, 22, 28)
                    continue
                }
                val (br, bg, bb) = when (mode) {
                    TrayMode.EIGHT_ONLY -> {
                        if (d <= rad * 0.38) Triple(240, 240, 240) else Triple(22, 22, 26)
                    }
                    TrayMode.SOLIDS -> {
                        if (d <= rad * 0.34) Triple(242, 242, 240) else rgb
                    }
                    TrayMode.STRIPES -> {
                        if (d <= rad * 0.34 || abs(dy) > rad * 0.35) {
                            Triple(242, 242, 240)
                        } else {
                            rgb
                        }
                    }
                    TrayMode.EMPTY -> Triple(18, 22, 28)
                }
                pixels[y * frameW + x] = argb(
                    (br * brightnessScale).roundToInt(),
                    (bg * brightnessScale).roundToInt(),
                    (bb * brightnessScale).roundToInt()
                )
            }
        }
    }

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r.coerceIn(0, 255)) shl 16) or ((g.coerceIn(0, 255)) shl 8) or b.coerceIn(0, 255)
}
