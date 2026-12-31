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
 *
 * Uses spherical-geometry outer-rim white coverage (`0.60R..0.94R`), 16-sector angular white arc
 * span, opposing rim white caps, and full-disc material buckets so 3D-shaded solid balls with
 * centered or edge-rotated white number circles separate cleanly from 3D-rotated striped balls.
 */
object BallSuitClassifier {

    const val MIN_CONFIDENT_MATCH = 0.45f

    private const val RIM_SECTORS = 16
    private const val MIN_CUE_SCORE = 0.68f
    private const val MIN_EIGHT_SCORE = 0.60f
    private const val STRIPE_THRESHOLD = 0.60f
    private const val SOLID_THRESHOLD = 0.36f

    private data class BallMetrics(
        val coreWhite: Float,
        val coreColored: Float,
        val totWhite: Float,
        val rimWhite: Float,
        val rimBrightWhite: Float,
        val totColored: Float,
        val totDark: Float,
        val whiteRimSectors: Int,
        val maxWhiteArc: Int,
        val hasOppositeRimCaps: Boolean,
        val cueScore: Float,
        val eightBallScore: Float,
        val stripeScore: Float
    )

    /**
     * Classifies every ball in [balls] using pixels from [frame], enforcing at most ONE
     * [BallType.CUE] ball and at most ONE [BallType.EIGHT_BALL] per table.
     */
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

        // All balls on a billiard table share the exact same physical radius; using the
        // table-wide median estimated radius prevents touching or dark-shaded balls from
        // shrinking their outer-rim sampling annulus onto an interior white number circle.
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

        // 1. Pick at most ONE cue ball (highest cueScore >= MIN_CUE_SCORE)
        var bestCueIdx = -1
        var bestCueScore = MIN_CUE_SCORE
        for (i in metricsList.indices) {
            val m = metricsList[i]
            if (m.cueScore >= bestCueScore) {
                bestCueScore = m.cueScore
                bestCueIdx = i
            }
        }

        // 2. Pick at most ONE 8-ball among remaining balls (highest eightBallScore >= MIN_EIGHT_SCORE)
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

    /**
     * Returns true iff [ball] should be highlighted as a selectable playable ball for [suit].
     * Cue balls are never highlighted as playable object targets. When [filterEnabled] is true
     * and [showAllOverride] is false, strictly hides any ball not confidently matched to [suit].
     */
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

    /**
     * Returns all partner balls legally eligible to form a 2-ball combination (plant) shot with
     * [selectedBall] under 8-Ball rules:
     * - When [suit] is [PlayerSuit.EIGHT_BALL], combinations are illegal (no suit balls remain).
     * - When [filterEnabled] is true, both [selectedBall] and every returned partner must be
     *   confident playable balls of the player's own suit (never opponent balls, never the 8-ball).
     */
    fun eligibleComboPartners(
        balls: List<DetectedBall>,
        selectedBall: PointF2,
        suit: PlayerSuit,
        filterEnabled: Boolean,
        ballRadius: Float
    ): List<PointF2> {
        if (balls.size < 2) return emptyList()
        if (filterEnabled && suit == PlayerSuit.EIGHT_BALL) return emptyList()

        val selfMatch = balls.minByOrNull { PoolAimGeometry.dist(it.center, selectedBall) }
            ?.takeIf { PoolAimGeometry.dist(it.center, selectedBall) <= ballRadius * 1.45f }
        if (selfMatch != null) {
            if (selfMatch.isCueBall || selfMatch.ballType == BallType.CUE || selfMatch.ballType == BallType.EIGHT_BALL) {
                return emptyList()
            }
            if (filterEnabled && !isPlayableTarget(selfMatch, suit, filterEnabled = true, showAllOverride = false)) {
                return emptyList()
            }
        }

        val out = ArrayList<PointF2>(balls.size)
        for (b in balls) {
            if (PoolAimGeometry.dist(b.center, selectedBall) <= ballRadius * 1.45f) continue
            if (b.isCueBall || b.ballType == BallType.CUE || b.ballType == BallType.EIGHT_BALL) continue
            if (filterEnabled && !isPlayableTarget(b, suit, filterEnabled = true, showAllOverride = false)) continue
            out.add(b.center)
        }
        return out
    }

    private fun classifyObjectBall(m: BallMetrics): Pair<BallType, Float> {
        // Require real colored paint (prevents dark shadows or pure white glare from passing as solid/stripe)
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
        val rCore = rad * 0.62f
        val rRimLo = rad * 0.68f
        val rEdgeLo = rad * 0.76f
        val span = ceil(rMax.toDouble()).toInt().coerceAtLeast(3)

        var coreTot = 0
        var coreW = 0
        var coreC = 0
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

                // Low-saturation bright/shaded white material (catches lit white & 3D-shaded white stripe caps)
                val isBrightWhite = (s <= 0.24f || spread <= 34) && luma >= 140
                val isWhite = (s <= 0.24f || spread <= 34) && luma >= 102
                // Neutral dark achromatic body (black 8-ball; excludes dark maroon/purple/blue which keep chroma)
                val isDark = spread <= 32 && v <= 0.34f && luma <= 85
                // Chromatic ball paint
                val isColored = s >= 0.26f && spread >= 28 && v >= 0.16f

                if (dist <= rCore) {
                    coreTot++
                    if (isWhite) coreW++
                    else if (isColored) coreC++
                }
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

        if (tot < 16 || rimTot < 12 || coreTot < 6) {
            return BallMetrics(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, false, 0f, 0f, 0f)
        }

        val coreWhite = coreW.toFloat() / coreTot.toFloat()
        val coreColored = coreC.toFloat() / coreTot.toFloat()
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
        val whiteRimSectors = whiteBins.count { it }

        // Opposite extreme-edge white caps (r >= 0.76R): specular glints and edge-rolled solid
        // number discs stay inside the colored limb, whereas stripe poles touch both opposite edges.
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

        // Longest contiguous arc of white sectors on the outer rim
        var maxArc = 0
        for (i in 0 until RIM_SECTORS) {
            var run = 0
            while (run < RIM_SECTORS && whiteBins[(i + run) % RIM_SECTORS]) {
                run++
            }
            if (run > maxArc) maxArc = run
        }

        // Cue ball score: bright white core + majority unobstructed white rim sectors.
        // Tolerates up to ~35% rim occlusion from an overlapping cue stick tip, aim line, or rail shadow
        // while rejecting every striped ball (which carries substantial chromatic paint).
        val cueScore = if (
            coreWhite >= 0.68f &&
            coreColored <= 0.10f &&
            totColored <= 0.15f &&
            totDark <= 0.24f &&
            whiteRimSectors >= 9
        ) {
            val rimCov = whiteRimSectors.toFloat() / RIM_SECTORS.toFloat()
            (0.50f * coreWhite + 0.30f * rimCov + 0.20f * totWhite - totColored * 1.4f - totDark * 0.30f)
                .coerceIn(0f, 1f)
        } else {
            0f
        }

        // 8-ball score: substantial neutral black body + near-zero chromatic paint (allows centered white '8' disc)
        val eightBallScore = if (totDark >= 0.40f && totColored <= 0.14f && totWhite <= 0.44f && rimWhite <= 0.24f) {
            (0.55f + 0.45f * ((totDark - 0.40f) / 0.35f).coerceIn(0f, 1f) - totColored * 1.5f).coerceIn(0f, 1f)
        } else {
            0f
        }

        // Continuous stripe score combining rim whiteness, bright-rim whiteness, contiguous white arc,
        // total white area, and twin opposite rim caps.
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
            coreWhite = coreWhite,
            coreColored = coreColored,
            totWhite = totWhite,
            rimWhite = rimWhite,
            rimBrightWhite = rimBrightWhite,
            totColored = totColored,
            totDark = totDark,
            whiteRimSectors = whiteRimSectors,
            maxWhiteArc = maxArc,
            hasOppositeRimCaps = hasOpposite,
            cueScore = cueScore,
            eightBallScore = eightBallScore,
            stripeScore = stripeScore
        )
    }

    /**
     * Fast 9-point check for a solid bright warm-white ball core (used to exempt pocket-lip cue
     * balls from dark pocket-hole exclusion without accepting thin white aim lines or hollow rings).
     */
    internal fun isBrightWhiteCore(
        frame: ArgbFrame,
        cx: Float,
        cy: Float,
        ballR: Float,
        hsv: FloatArray
    ): Boolean {
        val r = (ballR * 0.45f).coerceAtLeast(2f)
        val d = r * 0.707f
        val oxs = floatArrayOf(0f, r, -r, 0f, 0f, d, -d, d, -d)
        val oys = floatArrayOf(0f, 0f, 0f, r, -r, d, d, -d, -d)
        var whitePts = 0
        var total = 0
        for (i in oxs.indices) {
            val px = (cx + oxs[i]).roundToInt()
            val py = (cy + oys[i]).roundToInt()
            if (px !in 0 until frame.width || py !in 0 until frame.height) continue
            total++
            val argb = frame.getPixel(px, py)
            val red = (argb ushr 16) and 0xFF
            val grn = (argb ushr 8) and 0xFF
            val blu = argb and 0xFF
            val spread = max(red, max(grn, blu)) - min(red, min(grn, blu))
            val luma = (299 * red + 587 * grn + 114 * blu) / 1000
            rgbToHsv(red, grn, blu, hsv)
            if ((hsv[1] <= 0.25f || spread <= 36) && luma >= 150) {
                whitePts++
            }
        }
        return total >= 7 && whitePts >= 7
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
