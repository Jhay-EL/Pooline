package com.example.pooline.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin 1-shot match HUD analyzer for 8 Ball Pool.
 *
 * Uses the same single clean [ArgbFrame] captured for table scanning to inspect:
 * 1. Left & Right ball indicator trays positioned just above the top wooden rail
 *    (flanking the center player avatars and pot badge).
 * 2. Active-turn detection via both avatar turn-timer border pixels (green/yellow/red)
 *    and active-vs-dimmed tray brightness ratio (~2.5× brighter on the shooter's side),
 *    supporting both Online 1v1 (local player on left) and Pass & Play seamlessly.
 * 3. Upright 2D HUD mini-ball saturation profiling (bottom/top cap saturation vs. equator
 *    saturation, invariant to bright vs. dimmed HUD states) with Left/Right differential
 *    cross-checking and 8-ball icon recognition.
 * 4. Rack-level state resolution ([resolveRackSuit]) handling HUD occlusion carryover,
 *    auto-promotion to 8-Ball when 0 suit balls remain, and automatic new-rack reset.
 */
object PlayerSuitDetector {

    private const val HUD_EDGE_GRAD_THRESHOLD = 42f
    private const val MAX_TRAY_BALLS = 7

    private val HUD_RADIUS_SCALES = floatArrayOf(0.85f, 1.00f, 1.15f)
    private val HUD_RADIUS_WEIGHTS = floatArrayOf(0.65f, 1.00f, 0.70f)

    private enum class HudSlotKind {
        EMPTY,
        COLORED,
        EIGHT_BALL
    }

    private data class HudSlotStats(
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val kind: HudSlotKind,
        val stripeScore: Float,
        val avgV: Float
    )

    private data class TrayAnalysis(
        val slots: List<HudSlotStats>,
        val coloredCount: Int,
        val hasEightBall: Boolean,
        val medianStripeScore: Float,
        val meanColoredV: Float
    )

    /**
     * Analyzes the top match HUD above [tableInFrame] on a clean [frame] and returns the
     * raw [SuitDetectionResult] before rack-memory / manual-override reconciliation.
     */
    fun detectHudSuit(
        frame: ArgbFrame,
        tableInFrame: Rect4,
        ballRadiusRatio: Float = PoolAimSettings.DEFAULT_BALL_RADIUS_RATIO
    ): SuitDetectionResult {
        if (frame.width < 160 || frame.height < 100 || tableInFrame.top < 24f || tableInFrame.width < 80f) {
            return SuitDetectionResult(PlayerSuit.OPEN, SuitSource.FALLBACK_OPEN, 0f)
        }

        val tableBallR = (tableInFrame.width * ballRadiusRatio).coerceIn(4f, 36f)
        val rHudEst = (tableBallR * 1.15f).coerceIn(5f, 28f)

        // Vertical tray band: strictly above top wooden rail (~0.072*tableH above felt)
        // and below the player-name text strip (~0.20*tableH above felt).
        val yTop = max(2, (tableInFrame.top - tableInFrame.height * 0.21f).roundToInt())
        val yBot = (tableInFrame.top - tableInFrame.height * 0.068f).roundToInt()
            .coerceIn(yTop + 10, frame.height - 2)
        if (yBot - yTop < (rHudEst * 1.3f).roundToInt()) {
            return SuitDetectionResult(PlayerSuit.OPEN, SuitSource.FALLBACK_OPEN, 0f)
        }

        // Horizontal tray bands flanking the center avatars ([cx ± 0.165*tw .. outer table edge])
        val leftX0 = max(2, (tableInFrame.left - tableInFrame.width * 0.03f).roundToInt())
        val leftX1 = (tableInFrame.centerX - tableInFrame.width * 0.165f).roundToInt()
            .coerceIn(leftX0 + 16, frame.width - 3)
        val rightX0 = (tableInFrame.centerX + tableInFrame.width * 0.165f).roundToInt()
            .coerceIn(2, frame.width - 18)
        val rightX1 = min(frame.width - 3, (tableInFrame.right + tableInFrame.width * 0.03f).roundToInt())
            .coerceAtLeast(rightX0 + 16)

        val leftPeaks = findTrayCirclePeaks(frame, leftX0, yTop, leftX1, yBot, rHudEst)
        val rightPeaks = findTrayCirclePeaks(frame, rightX0, yTop, rightX1, yBot, rHudEst)

        // Align Left and Right tray peaks onto their shared horizontal row y_tray
        val sharedY = findSharedTrayRow(leftPeaks, rightPeaks, yTop, yBot, tableInFrame)
        val maxRowDev = max(3.5f, rHudEst * 0.35f)
        val leftAligned = filterAndDedupeRow(leftPeaks, sharedY, maxRowDev, rHudEst)
        val rightAligned = filterAndDedupeRow(rightPeaks, sharedY, maxRowDev, rHudEst)

        val leftTray = analyzeTray(frame, leftAligned, rHudEst)
        val rightTray = analyzeTray(frame, rightAligned, rHudEst)

        val activeSide = detectActiveSide(frame, tableInFrame, leftTray, rightTray)
        val activeTray = if (activeSide == HudSide.LEFT) leftTray else rightTray
        val otherTray = if (activeSide == HudSide.LEFT) rightTray else leftTray

        // Case 1: Both trays have 0 colored balls and 0 8-balls -> Open table (or non-8-ball mode)
        if (leftTray.coloredCount == 0 && rightTray.coloredCount == 0 &&
            !leftTray.hasEightBall && !rightTray.hasEightBall
        ) {
            return SuitDetectionResult(
                suit = PlayerSuit.OPEN,
                source = SuitSource.AUTO_HUD,
                confidence = 0.80f,
                leftHudCount = 0,
                rightHudCount = 0,
                activeSide = activeSide
            )
        }

        // Case 2: Active player has cleared their group and has only the 8-ball in their HUD
        if (activeTray.coloredCount == 0 && activeTray.hasEightBall) {
            return SuitDetectionResult(
                suit = PlayerSuit.EIGHT_BALL,
                source = SuitSource.AUTO_HUD,
                confidence = 0.90f,
                leftHudCount = leftTray.coloredCount,
                rightHudCount = rightTray.coloredCount,
                activeSide = activeSide
            )
        }

        // Case 3: Differential Left vs Right stripe scoring
        val combinedScore: Float
        val scoreConfidence: Float
        when {
            activeTray.coloredCount > 0 && otherTray.coloredCount > 0 -> {
                // Opposite suits confirm each other: active stripeScore should mirror (1 - other stripeScore)
                val diff = activeTray.medianStripeScore - otherTray.medianStripeScore
                combinedScore = 0.5f * (activeTray.medianStripeScore + (1f - otherTray.medianStripeScore))
                scoreConfidence = (abs(diff) * 1.15f).coerceIn(0f, 1f)
            }
            activeTray.coloredCount > 0 -> {
                combinedScore = activeTray.medianStripeScore
                scoreConfidence = (abs(combinedScore - 0.5f) * 1.9f).coerceIn(0f, 1f)
            }
            otherTray.coloredCount > 0 -> {
                // Active tray had no colored balls (e.g. occluded by cue) while other tray did
                combinedScore = 1f - otherTray.medianStripeScore
                scoreConfidence = (abs(combinedScore - 0.5f) * 1.5f).coerceIn(0f, 0.80f)
            }
            else -> {
                return SuitDetectionResult(
                    suit = PlayerSuit.OPEN,
                    source = SuitSource.FALLBACK_OPEN,
                    confidence = 0f,
                    leftHudCount = leftTray.coloredCount,
                    rightHudCount = rightTray.coloredCount,
                    activeSide = activeSide
                )
            }
        }

        return when {
            combinedScore >= 0.60f && scoreConfidence >= 0.45f -> SuitDetectionResult(
                suit = PlayerSuit.STRIPES,
                source = SuitSource.AUTO_HUD,
                confidence = scoreConfidence,
                leftHudCount = leftTray.coloredCount,
                rightHudCount = rightTray.coloredCount,
                activeSide = activeSide
            )
            combinedScore <= 0.40f && scoreConfidence >= 0.45f -> SuitDetectionResult(
                suit = PlayerSuit.SOLIDS,
                source = SuitSource.AUTO_HUD,
                confidence = scoreConfidence,
                leftHudCount = leftTray.coloredCount,
                rightHudCount = rightTray.coloredCount,
                activeSide = activeSide
            )
            else -> SuitDetectionResult(
                suit = PlayerSuit.OPEN,
                source = SuitSource.FALLBACK_OPEN,
                confidence = 0f,
                leftHudCount = leftTray.coloredCount,
                rightHudCount = rightTray.coloredCount,
                activeSide = activeSide
            )
        }
    }

    /**
     * Reconciles raw [hudResult] with [tableBalls], previous rack memory, and any active
     * [manualOverride] so HUD occlusions carry over smoothly mid-rack, clearing your last
     * ball auto-promotes to [PlayerSuit.EIGHT_BALL], and a fresh rack auto-resets cleanly.
     */
    fun resolveRackSuit(
        hudResult: SuitDetectionResult,
        tableBalls: List<DetectedBall>,
        previousResult: SuitDetectionResult?,
        previousBallCount: Int,
        manualOverride: PlayerSuit?
    ): SuitDetectionResult {
        val solidCount = tableBalls.count {
            it.ballType == BallType.SOLID && it.typeConfidence >= BallSuitClassifier.MIN_CONFIDENT_MATCH
        }
        val stripeCount = tableBalls.count {
            it.ballType == BallType.STRIPE && it.typeConfidence >= BallSuitClassifier.MIN_CONFIDENT_MATCH
        }
        val hasEightBall = tableBalls.any {
            it.ballType == BallType.EIGHT_BALL && it.typeConfidence >= BallSuitClassifier.MIN_CONFIDENT_MATCH
        }

        // Detect fresh rack reset: table count jumped back up sharply (>= 11 balls after <= 8)
        val isNewRack = previousBallCount in 1..8 && tableBalls.size >= 11

        // 1. Respect explicit user override unless a brand-new rack clearly started
        if (manualOverride != null && !isNewRack) {
            return SuitDetectionResult(
                suit = manualOverride,
                source = SuitSource.MANUAL_OVERRIDE,
                confidence = 1f,
                leftHudCount = hudResult.leftHudCount,
                rightHudCount = hudResult.rightHudCount,
                activeSide = hudResult.activeSide
            )
        }

        // 2. High-confidence HUD result wins directly (with table-ball 8-ball promotion check)
        if (hudResult.source == SuitSource.AUTO_HUD && hudResult.confidence >= 0.45f) {
            val promoted = when (hudResult.suit) {
                PlayerSuit.SOLIDS -> if (solidCount == 0 && hasEightBall && hudResult.leftHudCount == 0 && hudResult.activeSide == HudSide.LEFT ||
                    solidCount == 0 && hasEightBall && hudResult.rightHudCount == 0 && hudResult.activeSide == HudSide.RIGHT
                ) {
                    PlayerSuit.EIGHT_BALL
                } else {
                    PlayerSuit.SOLIDS
                }
                PlayerSuit.STRIPES -> if (stripeCount == 0 && hasEightBall && hudResult.leftHudCount == 0 && hudResult.activeSide == HudSide.LEFT ||
                    stripeCount == 0 && hasEightBall && hudResult.rightHudCount == 0 && hudResult.activeSide == HudSide.RIGHT
                ) {
                    PlayerSuit.EIGHT_BALL
                } else {
                    PlayerSuit.STRIPES
                }
                else -> hudResult.suit
            }
            return hudResult.copy(suit = promoted)
        }

        // 3. HUD unreadable/obscured mid-rack -> carry over previous suit if still same rack
        if (!isNewRack && previousResult != null && previousResult.suit != PlayerSuit.OPEN) {
            val carriedSuit = when (previousResult.suit) {
                PlayerSuit.SOLIDS -> if (solidCount == 0 && hasEightBall && tableBalls.size <= 9) {
                    PlayerSuit.EIGHT_BALL
                } else {
                    PlayerSuit.SOLIDS
                }
                PlayerSuit.STRIPES -> if (stripeCount == 0 && hasEightBall && tableBalls.size <= 9) {
                    PlayerSuit.EIGHT_BALL
                } else {
                    PlayerSuit.STRIPES
                }
                else -> previousResult.suit
            }
            return SuitDetectionResult(
                suit = carriedSuit,
                source = SuitSource.CACHED_RACK,
                confidence = (previousResult.confidence * 0.85f).coerceIn(0.35f, 0.85f),
                leftHudCount = hudResult.leftHudCount,
                rightHudCount = hudResult.rightHudCount,
                activeSide = hudResult.activeSide
            )
        }

        // 4. Safe fallback -> OPEN table
        return SuitDetectionResult(
            suit = PlayerSuit.OPEN,
            source = SuitSource.FALLBACK_OPEN,
            confidence = 0f,
            leftHudCount = hudResult.leftHudCount,
            rightHudCount = hudResult.rightHudCount,
            activeSide = hudResult.activeSide
        )
    }

    private data class CirclePeak(
        val cx: Float,
        val cy: Float,
        val votes: Float
    )

    private fun findTrayCirclePeaks(
        frame: ArgbFrame,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        rHudEst: Float
    ): List<CirclePeak> {
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        if (rw < 16 || rh < 12) return emptyList()

        val rCh = IntArray(rw * rh)
        val gCh = IntArray(rw * rh)
        val bCh = IntArray(rw * rh)
        for (y in 0 until rh) {
            val fy = y0 + y
            val rowOff = y * rw
            for (x in 0 until rw) {
                val p = frame.getPixel(x0 + x, fy)
                rCh[rowOff + x] = (p ushr 16) and 0xFF
                gCh[rowOff + x] = (p ushr 8) and 0xFF
                bCh[rowOff + x] = p and 0xFF
            }
        }

        val acc = FloatArray(rw * rh)
        for (y in 1 until rh - 1) {
            val ro = y * rw
            val po = (y - 1) * rw
            val no = (y + 1) * rw
            for (x in 1 until rw - 1) {
                val gxr = -rCh[po + x - 1] + rCh[po + x + 1] -
                    2 * rCh[ro + x - 1] + 2 * rCh[ro + x + 1] -
                    rCh[no + x - 1] + rCh[no + x + 1]
                val gyr = -rCh[po + x - 1] - 2 * rCh[po + x] - rCh[po + x + 1] +
                    rCh[no + x - 1] + 2 * rCh[no + x] + rCh[no + x + 1]

                val gxg = -gCh[po + x - 1] + gCh[po + x + 1] -
                    2 * gCh[ro + x - 1] + 2 * gCh[ro + x + 1] -
                    gCh[no + x - 1] + gCh[no + x + 1]
                val gyg = -gCh[po + x - 1] - 2 * gCh[po + x] - gCh[po + x + 1] +
                    gCh[no + x - 1] + 2 * gCh[no + x] + gCh[no + x + 1]

                val gxb = -bCh[po + x - 1] + bCh[po + x + 1] -
                    2 * bCh[ro + x - 1] + 2 * bCh[ro + x + 1] -
                    bCh[no + x - 1] + bCh[no + x + 1]
                val gyb = -bCh[po + x - 1] - 2 * bCh[po + x] - bCh[po + x + 1] +
                    bCh[no + x - 1] + 2 * bCh[no + x] + bCh[no + x + 1]

                var gx = gxr.toFloat()
                var gy = gyr.toFloat()
                var mag = hypot(gx, gy)
                val magG = hypot(gxg.toFloat(), gyg.toFloat())
                if (magG > mag) {
                    gx = gxg.toFloat()
                    gy = gyg.toFloat()
                    mag = magG
                }
                val magB = hypot(gxb.toFloat(), gyb.toFloat())
                if (magB > mag) {
                    gx = gxb.toFloat()
                    gy = gyb.toFloat()
                    mag = magB
                }
                if (mag < HUD_EDGE_GRAD_THRESHOLD) continue

                val ux = gx / mag
                val uy = gy / mag
                for (i in HUD_RADIUS_SCALES.indices) {
                    val r = rHudEst * HUD_RADIUS_SCALES[i]
                    val wt = HUD_RADIUS_WEIGHTS[i]
                    // Symmetric vote handles both bright-on-dark and dark-8ball-on-slate edges
                    vote3x3(acc, rw, rh, (x + ux * r).roundToInt(), (y + uy * r).roundToInt(), wt)
                    vote3x3(acc, rw, rh, (x - ux * r).roundToInt(), (y - uy * r).roundToInt(), wt)
                }
            }
        }

        val minVotes = max(14f, rHudEst * 2.2f)
        val marginY = max(2, (rHudEst * 0.45f).roundToInt()).coerceAtMost(rh / 2 - 1)
        val marginX = max(2, (rHudEst * 0.45f).roundToInt()).coerceAtMost(rw / 2 - 1)
        val peaks = ArrayList<CirclePeak>(24)

        for (y in marginY until rh - marginY) {
            val row = y * rw
            for (x in marginX until rw - marginX) {
                val v = acc[row + x]
                if (v < minVotes) continue
                if (v < acc[row + x - 1] || v < acc[row + x + 1] ||
                    v < acc[row - rw + x] || v < acc[row + rw + x] ||
                    v < acc[row - rw + x - 1] || v < acc[row - rw + x + 1] ||
                    v < acc[row + rw + x - 1] || v < acc[row + rw + x + 1]
                ) {
                    continue
                }
                // Sub-pixel centroid in 5x5 neighborhood
                var sx = 0f
                var sy = 0f
                var sw = 0f
                for (dy in -2..2) {
                    val ry = y + dy
                    if (ry !in 0 until rh) continue
                    for (dx in -2..2) {
                        val rx = x + dx
                        if (rx !in 0 until rw) continue
                        val w = acc[ry * rw + rx]
                        sx += (x0 + rx) * w
                        sy += (y0 + ry) * w
                        sw += w
                    }
                }
                if (sw > 0f) {
                    peaks.add(CirclePeak(sx / sw, sy / sw, v))
                }
            }
        }
        peaks.sortByDescending { it.votes }
        return peaks
    }

    private fun vote3x3(acc: FloatArray, w: Int, h: Int, cx: Int, cy: Int, weight: Float) {
        if (cx !in 1 until w - 1 || cy !in 1 until h - 1) return
        val i = cy * w + cx
        acc[i] += 2f * weight
        acc[i - 1] += weight
        acc[i + 1] += weight
        acc[i - w] += weight
        acc[i + w] += weight
    }

    private fun findSharedTrayRow(
        leftPeaks: List<CirclePeak>,
        rightPeaks: List<CirclePeak>,
        yTop: Int,
        yBot: Int,
        tableInFrame: Rect4
    ): Float {
        val defaultY = tableInFrame.top - tableInFrame.height * 0.117f
        val all = ArrayList<CirclePeak>(leftPeaks.size + rightPeaks.size)
        all.addAll(leftPeaks.take(20))
        all.addAll(rightPeaks.take(20))
        if (all.isEmpty()) return defaultY

        var bestY = defaultY
        var bestScore = -1f
        for (yCand in yTop..yBot) {
            val yf = yCand.toFloat()
            var score = 0f
            for (p in all) {
                val dy = abs(p.cy - yf)
                if (dy <= 3.5f) {
                    score += p.votes * (1f - dy / 4.5f)
                }
            }
            // Gentle prior favoring the expected ball tray position (below player names)
            val distFromExpected = abs(yf - defaultY) / max(10f, tableInFrame.height * 0.08f)
            val weighted = score * (1f - 0.12f * distFromExpected.coerceAtMost(2f))
            if (weighted > bestScore) {
                bestScore = weighted
                bestY = yf
            }
        }
        return bestY
    }

    private fun filterAndDedupeRow(
        peaks: List<CirclePeak>,
        sharedY: Float,
        maxRowDev: Float,
        rHudEst: Float
    ): List<CirclePeak> {
        val minSpacing = rHudEst * 1.80f
        val accepted = ArrayList<CirclePeak>(MAX_TRAY_BALLS)
        for (p in peaks) {
            if (abs(p.cy - sharedY) > maxRowDev) continue
            val overlaps = accepted.any { hypot((it.cx - p.cx).toDouble(), (it.cy - p.cy).toDouble()) < minSpacing }
            if (overlaps) continue
            accepted.add(p)
            if (accepted.size >= MAX_TRAY_BALLS) break
        }
        return accepted.sortedBy { it.cx }
    }

    private fun analyzeTray(
        frame: ArgbFrame,
        peaks: List<CirclePeak>,
        rHudEst: Float
    ): TrayAnalysis {
        if (peaks.isEmpty()) {
            return TrayAnalysis(emptyList(), 0, false, 0.5f, 0f)
        }
        val hsv = FloatArray(3)
        val slots = peaks.map { p -> classifyHudSlot(frame, p.cx, p.cy, rHudEst, hsv) }
        val colored = slots.filter { it.kind == HudSlotKind.COLORED }
        val hasEight = slots.any { it.kind == HudSlotKind.EIGHT_BALL }

        val medianStripe = if (colored.isNotEmpty()) {
            val sorted = colored.map { it.stripeScore }.sorted()
            sorted[sorted.size / 2]
        } else {
            0.5f
        }
        val meanV = if (colored.isNotEmpty()) {
            colored.map { it.avgV }.average().toFloat()
        } else {
            0f
        }
        return TrayAnalysis(
            slots = slots,
            coloredCount = colored.size,
            hasEightBall = hasEight,
            medianStripeScore = medianStripe,
            meanColoredV = meanV
        )
    }

    /**
     * Classifies a single circular HUD slot as [HudSlotKind.EMPTY], [HudSlotKind.EIGHT_BALL],
     * or [HudSlotKind.COLORED] (with a bright/dimmed-invariant [HudSlotStats.stripeScore]).
     */
    private fun classifyHudSlot(
        frame: ArgbFrame,
        cx: Float,
        cy: Float,
        rad: Float,
        hsv: FloatArray
    ): HudSlotStats {
        val rMax = rad * 0.84f
        val span = ceil(rMax.toDouble()).toInt().coerceAtLeast(3)

        var totN = 0
        var sumV = 0f

        var topN = 0
        var topSatSum = 0f

        var botN = 0
        var botSatSum = 0f

        var eqN = 0
        var eqSatSum = 0f
        var eqColored = 0

        var outerN = 0
        var outerSatSum = 0f
        var outerVSum = 0f

        var centerN = 0
        var centerMaxV = 0f
        var centerWhite = 0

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
                BallSuitClassifier.rgbToHsv(r, g, b, hsv)
                val s = hsv[1]
                val v = hsv[2]

                totN++
                sumV += v

                val ny = dy / rad
                val nx = abs(dx) / rad

                // Top cap: dy in [-0.80r .. -0.36r]
                if (ny in -0.80f..-0.36f) {
                    topN++
                    topSatSum += s
                }
                // Bottom cap: dy in [+0.36r .. +0.80r]
                if (ny in 0.36f..0.80f) {
                    botN++
                    botSatSum += s
                }
                // Equator sides (excluding central number circle): |dy| <= 0.28r, |dx| >= 0.35r
                if (abs(ny) <= 0.28f && nx >= 0.35f) {
                    eqN++
                    eqSatSum += s
                    if (s >= 0.35f && v >= 0.14f) eqColored++
                }
                // Outer ring vs center (for distinguishing flat EMPTY slot vs black 8-BALL with white center '8')
                if (dist >= rad * 0.42f) {
                    outerN++
                    outerSatSum += s
                    outerVSum += v
                } else {
                    centerN++
                    if (v > centerMaxV) centerMaxV = v
                    if (s <= 0.28f && v >= 0.24f) centerWhite++
                }
            }
        }

        if (totN < 12 || topN < 3 || botN < 3 || eqN < 3) {
            return HudSlotStats(cx, cy, rad, HudSlotKind.EMPTY, 0.5f, 0f)
        }

        val avgV = sumV / totN
        val topSat = topSatSum / topN
        val botSat = botSatSum / botN
        val eqSat = eqSatSum / eqN
        val eqColoredFrac = eqColored.toFloat() / eqN
        val outerSat = if (outerN > 0) outerSatSum / outerN else 0f
        val outerV = if (outerN > 0) outerVSum / outerN else 0f
        val centerWhiteFrac = if (centerN > 0) centerWhite.toFloat() / centerN else 0f

        // 1. Colored solid or striped HUD ball (works for BOTH bright and dimmed ~0.38× states!)
        if (eqColoredFrac >= 0.42f && eqSat >= 0.38f && avgV >= 0.17f) {
            val poleSat = 0.5f * (topSat + botSat)
            // Saturation-based upright 2D stripe signature (invariant to bright vs dimmed HUD!):
            // - Solid HUD balls: botSat ~ 0.74..0.94, poleSat ~ 0.63..0.84, eqSat - poleSat ~ 0.00
            // - Striped HUD balls: botSat ~ 0.17..0.28, poleSat ~ 0.23..0.33, eqSat - poleSat ~ +0.45
            val sBotSat = ((0.55f - botSat) / 0.30f).coerceIn(0f, 1f)
            val sPoleSat = ((0.52f - poleSat) / 0.24f).coerceIn(0f, 1f)
            val sSatDrop = ((eqSat - poleSat - 0.12f) / 0.28f).coerceIn(0f, 1f)
            val stripeScore = (0.40f * sBotSat + 0.35f * sPoleSat + 0.25f * sSatDrop).coerceIn(0f, 1f)
            return HudSlotStats(cx, cy, rad, HudSlotKind.COLORED, stripeScore, avgV)
        }

        // 2. Black 8-ball HUD icon: dark low-saturation outer ring + crisp bright white center '8' disc
        if (outerSat <= 0.30f && outerV <= 0.34f &&
            centerMaxV >= 0.32f && (centerMaxV - outerV) >= 0.18f && centerWhiteFrac >= 0.20f
        ) {
            return HudSlotStats(cx, cy, rad, HudSlotKind.EIGHT_BALL, 0f, avgV)
        }

        // 3. Otherwise empty dark recessed slot
        return HudSlotStats(cx, cy, rad, HudSlotKind.EMPTY, 0.5f, avgV)
    }

    /**
     * Detects which side (LEFT or RIGHT) currently owns the active turn by combining:
     * 1. Vivid green/yellow/red turn-timer border around Left vs. Right center avatars.
     * 2. Active-vs-dimmed colored ball tray brightness ratio (~2.5× on the active side).
     * Defaults to [HudSide.LEFT] (local player in Online 1v1) when signals are neutral.
     */
    private fun detectActiveSide(
        frame: ArgbFrame,
        tableInFrame: Rect4,
        leftTray: TrayAnalysis,
        rightTray: TrayAnalysis
    ): HudSide {
        val y0 = max(1, (tableInFrame.top - tableInFrame.height * 0.27f).roundToInt())
        val y1 = (tableInFrame.top - tableInFrame.height * 0.085f).roundToInt()
            .coerceIn(y0 + 4, frame.height - 2)

        val lAx0 = max(1, (tableInFrame.centerX - tableInFrame.width * 0.175f).roundToInt())
        val lAx1 = (tableInFrame.centerX - tableInFrame.width * 0.045f).roundToInt()
            .coerceIn(lAx0 + 4, frame.width - 2)
        val rAx0 = (tableInFrame.centerX + tableInFrame.width * 0.045f).roundToInt()
            .coerceIn(1, frame.width - 5)
        val rAx1 = min(frame.width - 2, (tableInFrame.centerX + tableInFrame.width * 0.175f).roundToInt())
            .coerceAtLeast(rAx0 + 4)

        val leftTimerPx = countTimerBorderPixels(frame, lAx0, y0, lAx1, y1)
        val rightTimerPx = countTimerBorderPixels(frame, rAx0, y0, rAx1, y1)

        // Strong avatar turn-timer border (works even when shooting the dark 8-ball or on Open Table)
        val timerDiff = rightTimerPx - leftTimerPx
        if (abs(timerDiff) >= 35 && max(leftTimerPx, rightTimerPx) >= min(leftTimerPx, rightTimerPx) * 1.6f) {
            return if (rightTimerPx > leftTimerPx) HudSide.RIGHT else HudSide.LEFT
        }

        // Fallback / confirmation: active colored tray is ~2.4..2.7× brighter than dimmed tray
        if (leftTray.coloredCount > 0 && rightTray.coloredCount > 0) {
            val lv = leftTray.meanColoredV
            val rv = rightTray.meanColoredV
            if (rv > lv * 1.35f && rv >= 0.35f) return HudSide.RIGHT
            if (lv > rv * 1.35f && lv >= 0.35f) return HudSide.LEFT
        }

        return HudSide.LEFT
    }

    private fun countTimerBorderPixels(
        frame: ArgbFrame,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int
    ): Int {
        val hsv = FloatArray(3)
        var count = 0
        for (y in y0..y1) {
            for (x in x0..x1) {
                val argb = frame.getPixel(x, y)
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                BallSuitClassifier.rgbToHsv(r, g, b, hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                // 8BP turn timer border transitions vivid green -> bright yellow -> urgent red
                val isTimerHue = (h in 78f..155f) || (h in 42f..78f) || (h <= 14f || h >= 348f)
                if (isTimerHue && s >= 0.72f && v >= 0.70f) {
                    count++
                }
            }
        }
        return count
    }
}
