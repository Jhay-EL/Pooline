package com.example.pooline.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Visual classification of a billiard ball detected on the table.
 */
enum class BallType {
    CUE,
    SOLID,
    STRIPE,
    EIGHT_BALL,
    UNKNOWN
}

/**
 * Active player's legal target suit for the current rack.
 */
enum class PlayerSuit {
    OPEN,
    SOLIDS,
    STRIPES,
    EIGHT_BALL
}

/**
 * Which HUD side currently owns the active turn.
 */
enum class HudSide {
    LEFT,
    RIGHT
}

/**
 * Provenance of the active [PlayerSuit] decision.
 */
enum class SuitSource {
    AUTO_HUD,
    CACHED_RACK,
    MANUAL_OVERRIDE,
    FALLBACK_OPEN
}

/**
 * Result of analyzing the match HUD and reconciling it with table/rack state.
 */
data class SuitDetectionResult(
    val suit: PlayerSuit,
    val source: SuitSource,
    val confidence: Float,
    val leftHudCount: Int = 0,
    val rightHudCount: Int = 0,
    val activeSide: HudSide = HudSide.LEFT
)

/**
 * Pure-Kotlin pixel classifier that labels every detected table ball as [BallType.CUE],
 * [BallType.EIGHT_BALL], [BallType.SOLID], [BallType.STRIPE], or [BallType.UNKNOWN].
 */
object BallSuitClassifier {

    const val MIN_CONFIDENT_MATCH = 0.45f

    private const val RIM_SECTORS = 16
    private const val MIN_CUE_SCORE = 0.72f
    private const val MIN_EIGHT_SCORE = 0.60f
    private const val STRIPE_THRESHOLD = 0.60f
    private const val SOLID_THRESHOLD = 0.36f

    private data class BallMetrics(
        val totWhite: Float,
        val rimWhite: Float,
        val rimBrightWhite: Float,
        val totColored: Float,
        val totDark: Float,
        val maxWhiteArc: Int,
        val hasOppositeRimCaps: Boolean,
        val cueScore: Float,
        val eightBallScore: Float,
        val stripeScore: Float
    )

    fun classifyTableBalls(
        frame: ArgbFrame,
        balls: List<DetectedBall>,
        screenWidth: Int,
        screenHeight: Int,
        fallbackRadiusFrame: Float
    ): List<DetectedBall> {
        if (balls.isEmpty() || frame.width < 32 || frame.height < 32 || screenWidth <= 0 || screenHeight <= 0) {
            return balls
        }

        val sx = frame.width.toFloat() / screenWidth.toFloat()
        val sy = frame.height.toFloat() / screenHeight.toFloat()
        val hsv = FloatArray(3)

        val validRadii = balls.mapNotNull { b ->
            val rFrame = b.estimatedRadiusPx * sx
            if (rFrame in 4f..40f) rFrame else null
        }.sorted()
        val unifiedRad = if (validRadii.size >= 3) {
            max(validRadii[validRadii.size / 2], fallbackRadiusFrame * 0.94f).coerceIn(4f, 40f)
        } else {
            fallbackRadiusFrame.coerceIn(4f, 40f)
        }

        val metricsList = ArrayList<BallMetrics>(balls.size)
        for (ball in balls) {
            val fx = ball.center.x * sx
            val fy = ball.center.y * sy
            metricsList.add(measureBall(frame, fx, fy, unifiedRad, hsv))
        }

        var bestCueIdx = -1
        var bestCueScore = MIN_CUE_SCORE
        for (i in metricsList.indices) {
            val m = metricsList[i]
            if (m.cueScore >= bestCueScore) {
                bestCueScore = m.cueScore
                bestCueIdx = i
            }
        }

        var bestEightIdx = -1
        var bestEightScore = MIN_EIGHT_SCORE
        for (i in metricsList.indices) {
            if (i == bestCueIdx) continue
            val m = metricsList[i]
            if (m.eightBallScore >= bestEightScore) {
                bestEightScore = m.eightBallScore
                bestEightIdx = i
            }
        }

        return balls.mapIndexed { idx, ball ->
            val m = metricsList[idx]
            when (idx) {
                bestCueIdx -> ball.copy(
                    isCueBall = true,
                    ballType = BallType.CUE,
                    typeConfidence = m.cueScore.coerceIn(0f, 1f),
                    stripeScore = 0f
                )
                bestEightIdx -> ball.copy(
                    isCueBall = false,
                    ballType = BallType.EIGHT_BALL,
                    typeConfidence = m.eightBallScore.coerceIn(0f, 1f),
                    stripeScore = 0f
                )
                else -> {
                    val (type, conf) = classifyObjectBall(m)
                    ball.copy(
                        isCueBall = false,
                        ballType = type,
                        typeConfidence = conf,
                        stripeScore = m.stripeScore
                    )
                }
            }
        }
    }

    fun isPlayableTarget(
        ball: DetectedBall,
        suit: PlayerSuit,
        filterEnabled: Boolean,
        showAllOverride: Boolean = false
    ): Boolean {
        if (ball.isCueBall || ball.ballType == BallType.CUE) return false
        if (!filterEnabled || showAllOverride) return true
        if (ball.typeConfidence < MIN_CONFIDENT_MATCH) return false
        return when (suit) {
            PlayerSuit.SOLIDS -> ball.ballType == BallType.SOLID
            PlayerSuit.STRIPES -> ball.ballType == BallType.STRIPE
            PlayerSuit.EIGHT_BALL -> ball.ballType == BallType.EIGHT_BALL
            PlayerSuit.OPEN -> ball.ballType == BallType.SOLID || ball.ballType == BallType.STRIPE
        }
    }

    private fun classifyObjectBall(m: BallMetrics): Pair<BallType, Float> {
        if (m.totColored < 0.16f) {
            return BallType.UNKNOWN to 0f
        }
        return when {
            m.stripeScore >= STRIPE_THRESHOLD -> {
                val conf = (0.50f + 0.50f * ((m.stripeScore - STRIPE_THRESHOLD) / (1f - STRIPE_THRESHOLD)))
                    .coerceIn(0.50f, 1.0f)
                BallType.STRIPE to conf
            }
            m.stripeScore <= SOLID_THRESHOLD && m.totColored >= 0.36f -> {
                val conf = (0.50f + 0.50f * ((SOLID_THRESHOLD - m.stripeScore) / SOLID_THRESHOLD))
                    .coerceIn(0.50f, 1.0f)
                BallType.SOLID to conf
            }
            else -> BallType.UNKNOWN to 0f
        }
    }

    private fun measureBall(
        frame: ArgbFrame,
        cx: Float,
        cy: Float,
        rad: Float,
        hsv: FloatArray
    ): BallMetrics {
        val rMax = rad * 0.96f
        val rInt = rad * 0.88f
        val rRimLo = rad * 0.68f
        val rEdgeLo = rad * 0.76f
        val span = ceil(rMax.toDouble()).toInt().coerceAtLeast(3)

        var tot = 0
        var wCnt = 0
        var cCnt = 0
        var dCnt = 0
        var rimTot = 0
        var rimW = 0
        var rimBW = 0

        val bTot = IntArray(RIM_SECTORS)
        val bW = IntArray(RIM_SECTORS)
        val bBW = IntArray(RIM_SECTORS)
        val edgeTot = IntArray(RIM_SECTORS)
        val edgeW = IntArray(RIM_SECTORS)

        for (dy in -span..span) {
            val py = (cy + dy).roundToInt()
            if (py !in 0 until frame.height) continue
            for (dx in -span..span) {
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (dist > rMax) continue
                val px = (cx + dx).roundToInt()
                if (px !in 0 until frame.width) continue

                val argb = frame.getPixel(px, py)
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                val spread = mx - mn
                val luma = (299 * r + 587 * g + 114 * b) / 1000
                rgbToHsv(r, g, b, hsv)
                val s = hsv[1]
                val v = hsv[2]

                val isBrightWhite = (s <= 0.24f || spread <= 34) && luma >= 140
                val isWhite = (s <= 0.24f || spread <= 34) && luma >= 102
                val isDark = spread <= 32 && v <= 0.34f && luma <= 85
                val isColored = s >= 0.26f && spread >= 28 && v >= 0.16f

                if (dist <= rInt) {
                    tot++
                    when {
                        isWhite -> wCnt++
                        isDark -> dCnt++
                        isColored -> cCnt++
                    }
                }
                if (dist >= rRimLo) {
                    rimTot++
                    var ang = atan2(dy.toDouble(), dx.toDouble())
                    if (ang < 0.0) ang += 2.0 * PI
                    val bi = ((ang / (2.0 * PI)) * RIM_SECTORS).toInt().coerceIn(0, RIM_SECTORS - 1)
                    bTot[bi]++
                    if (isWhite) {
                        rimW++
                        bW[bi]++
                    }
                    if (isBrightWhite) {
                        rimBW++
                        bBW[bi]++
                    }
                    if (dist >= rEdgeLo) {
                        edgeTot[bi]++
                        if (isWhite) edgeW[bi]++
                    }
                }
            }
        }

        if (tot < 16 || rimTot < 12) {
            return BallMetrics(0f, 0f, 0f, 0f, 0f, 0, false, 0f, 0f, 0f)
        }

        val totWhite = wCnt.toFloat() / tot.toFloat()
        val totColored = cCnt.toFloat() / tot.toFloat()
        val totDark = dCnt.toFloat() / tot.toFloat()
        val rimWhite = rimW.toFloat() / rimTot.toFloat()
        val rimBrightWhite = rimBW.toFloat() / rimTot.toFloat()

        val whiteBins = BooleanArray(RIM_SECTORS) { i ->
            bTot[i] > 0 && (
                bW[i].toFloat() / bTot[i] >= 0.42f ||
                    bBW[i].toFloat() / bTot[i] >= 0.32f
                )
        }

        val edgeWhiteBins = BooleanArray(RIM_SECTORS) { i ->
            edgeTot[i] > 0 && edgeW[i].toFloat() / edgeTot[i] >= 0.42f
        }
        var hasOpposite = false
        outer@ for (i in 0 until RIM_SECTORS) {
            if (!edgeWhiteBins[i] || !edgeWhiteBins[(i + 1) % RIM_SECTORS]) continue
            for (off in 6..10) {
                val j = (i + off) % RIM_SECTORS
                if (edgeWhiteBins[j] && edgeWhiteBins[(j + 1) % RIM_SECTORS]) {
                    hasOpposite = true
                    break@outer
                }
            }
        }

        var maxArc = 0
        for (i in 0 until RIM_SECTORS) {
            var run = 0
            while (run < RIM_SECTORS && whiteBins[(i + run) % RIM_SECTORS]) {
                run++
            }
            if (run > maxArc) maxArc = run
        }

        val cueScore = if (totWhite >= 0.65f && totColored <= 0.10f && totDark <= 0.16f && rimWhite >= 0.50f) {
            (0.65f * totWhite + 0.35f * rimWhite - totColored * 1.5f - totDark * 0.5f).coerceIn(0f, 1f)
        } else {
            0f
        }

        val eightBallScore = if (totDark >= 0.40f && totColored <= 0.14f && totWhite <= 0.44f && rimWhite <= 0.24f) {
            (0.55f + 0.45f * ((totDark - 0.40f) / 0.35f).coerceIn(0f, 1f) - totColored * 1.5f).coerceIn(0f, 1f)
        } else {
            0f
        }

        val sRimW = ((rimWhite - 0.17f) / 0.16f).coerceIn(0f, 1f)
        val sRimBW = ((rimBrightWhite - 0.13f) / 0.15f).coerceIn(0f, 1f)
        val sArc = ((maxArc - 2f) / 2.0f).coerceIn(0f, 1f)
        val sTotW = ((totWhite - 0.34f) / 0.12f).coerceIn(0f, 1f)
        val stripeScore = (
            0.32f * sRimW +
                0.30f * sRimBW +
                0.20f * sArc +
                0.18f * sTotW +
                if (hasOpposite) 0.24f else 0f
            ).coerceIn(0f, 1f)

        return BallMetrics(
            totWhite = totWhite,
            rimWhite = rimWhite,
            rimBrightWhite = rimBrightWhite,
            totColored = totColored,
            totDark = totDark,
            maxWhiteArc = maxArc,
            hasOppositeRimCaps = hasOpposite,
            cueScore = cueScore,
            eightBallScore = eightBallScore,
            stripeScore = stripeScore
        )
    }

    internal fun rgbToHsv(r: Int, g: Int, b: Int, out: FloatArray) {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val mx = max(rf, max(gf, bf))
        val mn = min(rf, min(gf, bf))
        val d = mx - mn
        val s = if (mx <= 1e-6f) 0f else d / mx
        var h = when {
            d <= 1e-6f -> 0f
            mx == rf -> 60f * (((gf - bf) / d) % 6f)
            mx == gf -> 60f * (((bf - rf) / d) + 2f)
            else -> 60f * (((rf - gf) / d) + 4f)
        }
        if (h < 0f) h += 360f
        out[0] = h
        out[1] = s
        out[2] = mx
    }
}
