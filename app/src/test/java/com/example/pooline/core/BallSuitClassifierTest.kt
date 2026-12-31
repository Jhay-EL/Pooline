package com.example.pooline.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

class BallSuitClassifierTest {

    @Test
    fun classifiesSolidsStripesCueAndEightBallAcrossRotations() {
        val w = 800
        val h = 440
        val feltBlue = argb(40, 140, 185)
        val pixels = IntArray(w * h) { feltBlue }
        val r = 12

        // 1. Cue ball (warm white with tiny red spin dot)
        drawSolidDisc(pixels, w, h, 140, 220, r, 245, 242, 230)
        drawSolidDisc(pixels, w, h, 142, 218, 2, 210, 35, 35)

        // 2. Solid balls (with centered white number circle + specular glint + dark maroon 7-ball)
        drawSolidBallWithNumber(pixels, w, h, 220, 140, r, 240, 200, 25, numOffsetX = 0, numOffsetY = 0)  // 1 yellow
        drawSolidBallWithNumber(pixels, w, h, 290, 140, r, 25, 95, 205, numOffsetX = 0, numOffsetY = 0)   // 2 blue (on blue felt!)
        drawSolidBallWithNumber(pixels, w, h, 360, 140, r, 215, 35, 35, numOffsetX = 1, numOffsetY = -1)  // 3 red
        drawSolidBallWithNumber(pixels, w, h, 430, 140, r, 110, 45, 175, numOffsetX = 0, numOffsetY = 0)  // 4 purple
        drawSolidBallWithNumber(pixels, w, h, 500, 140, r, 235, 115, 25, numOffsetX = 0, numOffsetY = 0)  // 5 orange
        drawSolidBallWithNumber(pixels, w, h, 570, 140, r, 25, 155, 65, numOffsetX = 0, numOffsetY = 0)   // 6 green
        drawSolidBallWithNumber(pixels, w, h, 640, 140, r, 130, 32, 24, numOffsetX = 2, numOffsetY = 5)   // 7 dark maroon (edge number)

        // 3. Black 8-ball (with centered white number disc)
        drawSolidBallWithNumber(pixels, w, h, 430, 230, r, 18, 18, 22, numOffsetX = 0, numOffsetY = 0)

        // 4. Striped balls at varied 3D orientations (0 deg, 45 deg, 90 deg, oblique cap, pole-facing)
        drawStripedBall(pixels, w, h, 220, 310, r, 240, 200, 25, angleRad = 0.0, bandHalf = 0.45f)       // 9 horizontal stripe
        drawStripedBall(pixels, w, h, 290, 310, r, 25, 95, 205, angleRad = Math.PI / 4, bandHalf = 0.45f)// 10 diagonal stripe
        drawStripedBall(pixels, w, h, 360, 310, r, 215, 35, 35, angleRad = Math.PI / 2, bandHalf = 0.45f)// 11 vertical stripe
        drawStripedBall(pixels, w, h, 430, 310, r, 110, 45, 175, angleRad = 0.3, bandHalf = 0.50f)       // 12 purple stripe
        drawStripedBall(pixels, w, h, 500, 310, r, 235, 115, 25, angleRad = 1.1, bandHalf = 0.45f)       // 13 orange stripe
        drawStripedBall(pixels, w, h, 570, 310, r, 25, 155, 65, angleRad = 0.0, bandHalf = 0.52f)        // 14 green stripe
        drawStripedBall(pixels, w, h, 640, 310, r, 130, 32, 24, angleRad = 0.0, bandHalf = 0.62f)        // 15 maroon edge-on stripe

        val centers = listOf(
            "CUE" to PointF2(140f, 220f),
            "1-SOLID" to PointF2(220f, 140f),
            "2-SOLID" to PointF2(290f, 140f),
            "3-SOLID" to PointF2(360f, 140f),
            "4-SOLID" to PointF2(430f, 140f),
            "5-SOLID" to PointF2(500f, 140f),
            "6-SOLID" to PointF2(570f, 140f),
            "7-SOLID" to PointF2(640f, 140f),
            "8-BALL" to PointF2(430f, 230f),
            "9-STRIPE" to PointF2(220f, 310f),
            "10-STRIPE" to PointF2(290f, 310f),
            "11-STRIPE" to PointF2(360f, 310f),
            "12-STRIPE" to PointF2(430f, 310f),
            "13-STRIPE" to PointF2(500f, 310f),
            "14-STRIPE" to PointF2(570f, 310f),
            "15-STRIPE" to PointF2(640f, 310f)
        )

        val frame = ArgbFrame(w, h, pixels)
        val input = centers.map { (_, pt) ->
            DetectedBall(center = pt, confidence = 100f, estimatedRadiusPx = r.toFloat())
        }

        val classified = BallSuitClassifier.classifyTableBalls(
            frame = frame,
            balls = input,
            screenWidth = w,
            screenHeight = h,
            fallbackRadiusFrame = r.toFloat()
        )

        assertEquals(centers.size, classified.size)
        for (i in centers.indices) {
            val (label, _) = centers[i]
            val got = classified[i]
            val expectedType = when {
                label == "CUE" -> BallType.CUE
                label == "8-BALL" -> BallType.EIGHT_BALL
                label.endsWith("SOLID") -> BallType.SOLID
                else -> BallType.STRIPE
            }
            assertEquals(
                "Ball $label misclassified as ${got.ballType} (stripeScore=${got.stripeScore}, conf=${got.typeConfidence})",
                expectedType,
                got.ballType
            )
            assertTrue("Ball $label should have confident score", got.typeConfidence >= BallSuitClassifier.MIN_CONFIDENT_MATCH)
        }
    }

    @Test
    fun isPlayableTargetStrictlyFiltersToSuitAndHidesCueAndUnknown() {
        val cue = DetectedBall(PointF2(10f, 10f), 100f, isCueBall = true, ballType = BallType.CUE, typeConfidence = 0.95f)
        val solid = DetectedBall(PointF2(20f, 20f), 100f, ballType = BallType.SOLID, typeConfidence = 0.90f)
        val lowConfSolid = DetectedBall(PointF2(25f, 25f), 100f, ballType = BallType.SOLID, typeConfidence = 0.25f)
        val stripe = DetectedBall(PointF2(30f, 30f), 100f, ballType = BallType.STRIPE, typeConfidence = 0.88f)
        val eight = DetectedBall(PointF2(40f, 40f), 100f, ballType = BallType.EIGHT_BALL, typeConfidence = 0.92f)
        val unknown = DetectedBall(PointF2(50f, 50f), 100f, ballType = BallType.UNKNOWN, typeConfidence = 0f)

        // SOLIDS: strictly highlights ONLY confident solids
        assertFalse(BallSuitClassifier.isPlayableTarget(cue, PlayerSuit.SOLIDS, filterEnabled = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(solid, PlayerSuit.SOLIDS, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(lowConfSolid, PlayerSuit.SOLIDS, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(stripe, PlayerSuit.SOLIDS, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(eight, PlayerSuit.SOLIDS, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(unknown, PlayerSuit.SOLIDS, filterEnabled = true))

        // STRIPES: strictly highlights ONLY confident stripes
        assertFalse(BallSuitClassifier.isPlayableTarget(cue, PlayerSuit.STRIPES, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(solid, PlayerSuit.STRIPES, filterEnabled = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(stripe, PlayerSuit.STRIPES, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(eight, PlayerSuit.STRIPES, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(unknown, PlayerSuit.STRIPES, filterEnabled = true))

        // EIGHT_BALL: strictly highlights ONLY the 8-ball
        assertFalse(BallSuitClassifier.isPlayableTarget(cue, PlayerSuit.EIGHT_BALL, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(solid, PlayerSuit.EIGHT_BALL, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(stripe, PlayerSuit.EIGHT_BALL, filterEnabled = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(eight, PlayerSuit.EIGHT_BALL, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(unknown, PlayerSuit.EIGHT_BALL, filterEnabled = true))

        // OPEN table: highlights confident solids & stripes, hides cue, 8-ball, and unknown
        assertFalse(BallSuitClassifier.isPlayableTarget(cue, PlayerSuit.OPEN, filterEnabled = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(solid, PlayerSuit.OPEN, filterEnabled = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(stripe, PlayerSuit.OPEN, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(eight, PlayerSuit.OPEN, filterEnabled = true))
        assertFalse(BallSuitClassifier.isPlayableTarget(unknown, PlayerSuit.OPEN, filterEnabled = true))

        // Show-All override: highlights all non-cue balls, still hides cue
        assertFalse(BallSuitClassifier.isPlayableTarget(cue, PlayerSuit.SOLIDS, filterEnabled = true, showAllOverride = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(solid, PlayerSuit.SOLIDS, filterEnabled = true, showAllOverride = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(stripe, PlayerSuit.SOLIDS, filterEnabled = true, showAllOverride = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(eight, PlayerSuit.SOLIDS, filterEnabled = true, showAllOverride = true))
        assertTrue(BallSuitClassifier.isPlayableTarget(unknown, PlayerSuit.SOLIDS, filterEnabled = true, showAllOverride = true))
    }

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r.coerceIn(0, 255)) shl 16) or ((g.coerceIn(0, 255)) shl 8) or b.coerceIn(0, 255)

    private fun drawSolidDisc(pixels: IntArray, w: Int, h: Int, cx: Int, cy: Int, rad: Int, r: Int, g: Int, b: Int) {
        val color = argb(r, g, b)
        for (dy in -rad..rad) {
            val y = cy + dy
            if (y !in 0 until h) continue
            for (dx in -rad..rad) {
                val x = cx + dx
                if (x !in 0 until w) continue
                if (hypot(dx.toDouble(), dy.toDouble()) <= rad) {
                    pixels[y * w + x] = color
                }
            }
        }
    }

    private fun drawSolidBallWithNumber(
        pixels: IntArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        rad: Int,
        baseR: Int,
        baseG: Int,
        baseB: Int,
        numOffsetX: Int,
        numOffsetY: Int
    ) {
        for (dy in -rad..rad) {
            val y = cy + dy
            if (y !in 0 until h) continue
            for (dx in -rad..rad) {
                val x = cx + dx
                if (x !in 0 until w) continue
                val d = hypot(dx.toDouble(), dy.toDouble())
                if (d > rad) continue
                // Subtle 3D spherical lighting falloff
                val shade = (1.0 - 0.25 * (d / rad) * (d / rad)).toFloat()
                var rr = (baseR * shade).roundToInt()
                var gg = (baseG * shade).roundToInt()
                var bb = (baseB * shade).roundToInt()

                // Centered/offset white number circle (~0.36R) with dark digit core
                val nd = hypot((dx - numOffsetX).toDouble(), (dy - numOffsetY).toDouble())
                if (nd <= rad * 0.36) {
                    if (nd <= rad * 0.14) {
                        rr = 28; gg = 28; bb = 30
                    } else {
                        rr = 242; gg = 242; bb = 238
                    }
                }
                // Small top-left specular glint
                val gd = hypot((dx + rad * 0.38).toDouble(), (dy + rad * 0.42).toDouble())
                if (gd <= rad * 0.16) {
                    rr = 245; gg = 245; bb = 245
                }
                pixels[y * w + x] = argb(rr, gg, bb)
            }
        }
    }

    private fun drawStripedBall(
        pixels: IntArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        rad: Int,
        baseR: Int,
        baseG: Int,
        baseB: Int,
        angleRad: Double,
        bandHalf: Float
    ) {
        val ca = cos(angleRad)
        val sa = sin(angleRad)
        for (dy in -rad..rad) {
            val y = cy + dy
            if (y !in 0 until h) continue
            for (dx in -rad..rad) {
                val x = cx + dx
                if (x !in 0 until w) continue
                val d = hypot(dx.toDouble(), dy.toDouble())
                if (d > rad) continue
                val rotY = (-dx * sa + dy * ca) / rad.toDouble()
                val shade = (1.0 - 0.22 * (d / rad) * (d / rad)).toFloat()
                val inBand = kotlin.math.abs(rotY) <= bandHalf
                val color = if (inBand) {
                    argb((baseR * shade).roundToInt(), (baseG * shade).roundToInt(), (baseB * shade).roundToInt())
                } else {
                    argb((244 * shade).roundToInt(), (242 * shade).roundToInt(), (238 * shade).roundToInt())
                }
                pixels[y * w + x] = color
            }
        }
    }
}
