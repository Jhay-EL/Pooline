package com.example.pooline.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure pixel-buffer representation so [BallMagnetSnapper] works identically on Android
 * snapshots (Shizuku 1-shot screencap) and JVM unit tests.
 */
class ArgbFrame(
    val width: Int,
    val height: Int,
    val pixels: IntArray
) {
    fun getPixel(x: Int, y: Int): Int = pixels[y * width + x]
}

/**
 * A billiard ball center detected during a 1-shot full-table scan, in screen coordinates.
 */
data class DetectedBall(
    val center: PointF2,
    val confidence: Float,
    val isCueBall: Boolean = false,
    val estimatedRadiusPx: Float = 0f,
    val ballType: BallType = if (isCueBall) BallType.CUE else BallType.UNKNOWN,
    val typeConfidence: Float = 0f,
    val stripeScore: Float = 0f
)

/**
 * 1-shot **Table Ball Scanner**, local **Ball Magnet**, and **Auto Table Aligner**:
 * - [scanTableBalls] scans the calibrated table once on a single clean snapshot using
 *   felt-aware inward-only multi-radius Sobel radial voting + rim-contour least-squares
 *   circle refinement, and guarantees at most one cue ball via continuous whiteness scoring.
 * - [snapToBallCenter] runs a fast local `±2.5 × ballRadius` refinement around any tap.
 * - [detectTableRect] automatically locates the inner felt cushion noses on a clean snapshot
 *   for 1-tap table calibration.
 */
object BallMagnetSnapper {

    private const val EDGE_GRAD_THRESHOLD = 48f
    private const val MAX_DETECTED_BALLS = 22
    private const val MIN_CUE_SCORE = 0.78f

    private val MULTI_RADII_SCALES = floatArrayOf(0.94f, 1.00f, 1.06f)
    private val MULTI_RADII_WEIGHTS = floatArrayOf(0.55f, 1.00f, 0.55f)

    private val RIM_ANGLES = DoubleArray(16) { it * (2.0 * PI / 16.0) }
    private val RIM_COS = FloatArray(16) { cos(RIM_ANGLES[it]).toFloat() }
    private val RIM_SIN = FloatArray(16) { sin(RIM_ANGLES[it]).toFloat() }

    private data class FeltModel(
        val r: Int,
        val g: Int,
        val b: Int,
        val hue: Float
    )

    private data class RawCandidate(
        val fx: Int,
        val fy: Int,
        val rx: Int,
        val ry: Int,
        val votes: Float
    )

    private data class AcceptedCandidate(
        val frameX: Float,
        val frameY: Float,
        val radiusFrame: Float,
        val votes: Float,
        val cueScore: Float
    )

    /**
     * Scans the entire [tableInFrame] once on a clean [frame] and returns all detected balls
     * in screen coordinates (sorted strongest-first, NMS-deduplicated, pockets excluded,
     * with at most one ball classified as the cue ball).
     */
    fun scanTableBalls(
        frame: ArgbFrame,
        tableInFrame: Rect4,
        screenWidth: Int,
        screenHeight: Int,
        ballRadiusRatio: Float = PoolAimSettings.DEFAULT_BALL_RADIUS_RATIO
    ): List<DetectedBall> {
        if (frame.width < 64 || frame.height < 64 || screenWidth <= 0 || screenHeight <= 0) {
            return emptyList()
        }
        if (tableInFrame.width < 60f || tableInFrame.height < 30f) {
            return emptyList()
        }

        val sx = frame.width.toFloat() / screenWidth.toFloat()
        val sy = frame.height.toFloat() / screenHeight.toFloat()
        val ballR = (tableInFrame.width * ballRadiusRatio).coerceIn(4f, 36f)
        val felt = estimateFeltModel(frame, tableInFrame)

        val pad = (ballR * 0.6f).roundToInt().coerceAtLeast(3)
        val x0 = max(1, tableInFrame.left.roundToInt() - pad)
        val y0 = max(1, tableInFrame.top.roundToInt() - pad)
        val x1 = min(frame.width - 2, tableInFrame.right.roundToInt() + pad)
        val y1 = min(frame.height - 2, tableInFrame.bottom.roundToInt() + pad)
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        if (rw < 12 || rh < 12) return emptyList()

        val acc = computeRadialVoteAccumulator(frame, x0, y0, rw, rh, ballR, felt)

        val pockets = arrayOf(
            PointF2(tableInFrame.left, tableInFrame.top),
            PointF2(tableInFrame.centerX, tableInFrame.top),
            PointF2(tableInFrame.right, tableInFrame.top),
            PointF2(tableInFrame.left, tableInFrame.bottom),
            PointF2(tableInFrame.centerX, tableInFrame.bottom),
            PointF2(tableInFrame.right, tableInFrame.bottom)
        )
        val pocketExclR = ballR * 1.35f
        val inset = ballR * 0.24f
        val minX = tableInFrame.left + inset
        val maxX = tableInFrame.right - inset
        val minY = tableInFrame.top + inset
        val maxY = tableInFrame.bottom - inset
        val minVotes = max(18f, ballR * 3.0f)
        val hsv = FloatArray(3)

        val candidates = ArrayList<RawCandidate>(64)
        for (y in 2 until rh - 2) {
            val fy = y0 + y
            if (fy < minY || fy > maxY) continue
            val row = y * rw
            for (x in 2 until rw - 2) {
                val v = acc[row + x]
                if (v < minVotes) continue

                // 3x3 local maximum check
                if (v < acc[row + x - 1] || v < acc[row + x + 1] ||
                    v < acc[row - rw + x] || v < acc[row + rw + x] ||
                    v < acc[row - rw + x - 1] || v < acc[row - rw + x + 1] ||
                    v < acc[row + rw + x - 1] || v < acc[row + rw + x + 1]
                ) {
                    continue
                }

                val fx = x0 + x
                if (fx < minX || fx > maxX) continue

                // Exclude the 6 pocket mouths so dark pocket holes are not detected as 8-balls,
                // while allowing a bright white cue ball resting right on the pocket lip.
                var nearPocket = false
                for (p in pockets) {
                    if (hypot((fx - p.x).toDouble(), (fy - p.y).toDouble()) <= pocketExclR) {
                        nearPocket = true
                        break
                    }
                }
                if (nearPocket && !BallSuitClassifier.isBrightWhiteCore(frame, fx.toFloat(), fy.toFloat(), ballR, hsv)) {
                    continue
                }

                if (!isSolidBallInterior(frame, fx, fy, ballR, felt, hsv)) continue
                candidates.add(RawCandidate(fx, fy, x, y, v))
            }
        }

        if (candidates.isEmpty()) {
            val rescued = findCueBallFallback(frame, tableInFrame, ballR, emptyList(), sx, sy)
            return if (rescued != null) listOf(rescued) else emptyList()
        }
        candidates.sortByDescending { it.votes }

        val minCenterDist = ballR * 1.70f
        val accepted = ArrayList<AcceptedCandidate>(min(candidates.size, MAX_DETECTED_BALLS))

        for (c in candidates) {
            if (accepted.size >= MAX_DETECTED_BALLS) break

            val (accX, accY) = refinePeakSubpixel(acc, rw, rh, x0, y0, c.fx, c.fy)
            val (refX, refY, refR) = refineBallCenterOnRim(frame, accX, accY, ballR, felt, hsv)

            var overlaps = false
            for (prev in accepted) {
                if (hypot((refX - prev.frameX).toDouble(), (refY - prev.frameY).toDouble()) < minCenterDist) {
                    overlaps = true
                    break
                }
            }
            if (overlaps) continue

            val score = cueBallWhitenessScore(frame, refX, refY, refR, hsv)
            accepted.add(
                AcceptedCandidate(
                    frameX = refX,
                    frameY = refY,
                    radiusFrame = refR,
                    votes = c.votes,
                    cueScore = score
                )
            )
        }

        // Enforce at most ONE cue ball per table: pick the single highest-scoring white ball
        var bestCueIdx = -1
        var bestCueScore = MIN_CUE_SCORE
        for (i in accepted.indices) {
            if (accepted[i].cueScore >= bestCueScore) {
                bestCueScore = accepted[i].cueScore
                bestCueIdx = i
            }
        }

        val rawBalls = accepted.mapIndexed { idx, a ->
            DetectedBall(
                center = PointF2(a.frameX / sx, a.frameY / sy),
                confidence = a.votes,
                isCueBall = idx == bestCueIdx,
                estimatedRadiusPx = a.radiusFrame / sx
            )
        }
        val classified = BallSuitClassifier.classifyTableBalls(
            frame = frame,
            balls = rawBalls,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            fallbackRadiusFrame = ballR
        )
        if (classified.any { it.isCueBall }) {
            return classified
        }
        // Fallback cue-ball rescue pass: finds a filled warm-white cue-ball core even when
        // frozen to a cushion, resting on a pocket lip, or partially overlapped by the cue stick.
        val rescuedCue = findCueBallFallback(frame, tableInFrame, ballR, classified, sx, sy)
            ?: return classified
        val mergeDist = (ballR / sx) * 1.45f
        val out = ArrayList<DetectedBall>(classified.size + 1)
        var replaced = false
        for (b in classified) {
            val d = hypot((b.center.x - rescuedCue.center.x).toDouble(), (b.center.y - rescuedCue.center.y).toDouble()).toFloat()
            if (!replaced && d <= mergeDist) {
                out.add(rescuedCue)
                replaced = true
            } else {
                out.add(b)
            }
        }
        if (!replaced) out.add(rescuedCue)
        return out
    }

    /**
     * Dedicated filled warm-white disc rescue detector run ONLY when the primary Sobel pass
     * finds no [BallType.CUE]. Rejects thin 8BP aim lines and hollow aiming circles by requiring
     * a solid filled warm-white core (`r = 0.56R`) with minimal chromatic pixels in the full disc.
     */
    private fun findCueBallFallback(
        frame: ArgbFrame,
        tableInFrame: Rect4,
        ballR: Float,
        existingBalls: List<DetectedBall>,
        sx: Float,
        sy: Float
    ): DetectedBall? {
        val inset = ballR * 0.35f
        val x0 = max(2, (tableInFrame.left + inset).roundToInt())
        val y0 = max(2, (tableInFrame.top + inset).roundToInt())
        val x1 = min(frame.width - 3, (tableInFrame.right - inset).roundToInt())
        val y1 = min(frame.height - 3, (tableInFrame.bottom - inset).roundToInt())
        if (x1 <= x0 + 6 || y1 <= y0 + 6) return null

        val step = max(2, (ballR * 0.22f).roundToInt())
        val coreR = (ballR * 0.56f).coerceAtLeast(2.5f)
        val fullR = (ballR * 0.88f).coerceAtLeast(3.5f)
        val coreSpan = kotlin.math.ceil(coreR.toDouble()).toInt()
        val fullSpan = kotlin.math.ceil(fullR.toDouble()).toInt()
        val hsv = FloatArray(3)

        var bestScore = 0.70f
        var bestFx = -1f
        var bestFy = -1f

        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val p = frame.getPixel(x, y)
                val pr = (p ushr 16) and 0xFF
                val pg = (p ushr 8) and 0xFF
                val pb = p and 0xFF
                val pSpread = max(pr, max(pg, pb)) - min(pr, min(pg, pb))
                val pLuma = (299 * pr + 587 * pg + 114 * pb) / 1000
                if (pLuma >= 158 && pSpread <= 40) {
                    // Quick 9-point pre-filter before full core evaluation
                    if (BallSuitClassifier.isBrightWhiteCore(frame, x.toFloat(), y.toFloat(), ballR, hsv)) {
                        var coreTot = 0
                        var coreW = 0
                        var coreC = 0
                        var fullTot = 0
                        var fullW = 0
                        var fullC = 0
                        var fullD = 0

                        for (dy in -fullSpan..fullSpan) {
                            val py = y + dy
                            if (py !in 0 until frame.height) continue
                            for (dx in -fullSpan..fullSpan) {
                                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                if (dist > fullR) continue
                                val px = x + dx
                                if (px !in 0 until frame.width) continue
                                val argb = frame.getPixel(px, py)
                                val r = (argb ushr 16) and 0xFF
                                val g = (argb ushr 8) and 0xFF
                                val b = argb and 0xFF
                                val spread = max(r, max(g, b)) - min(r, min(g, b))
                                val luma = (299 * r + 587 * g + 114 * b) / 1000
                                rgbToHsv(argb, hsv)
                                val isW = (hsv[1] <= 0.25f || spread <= 36) && luma >= 115
                                val isC = hsv[1] >= 0.28f && spread >= 30 && hsv[2] >= 0.16f
                                val isD = spread <= 32 && hsv[2] <= 0.34f && luma <= 85

                                fullTot++
                                if (isW) fullW++ else if (isC) fullC++ else if (isD) fullD++
                                if (dist <= coreR) {
                                    coreTot++
                                    if (isW) coreW++ else if (isC) coreC++
                                }
                            }
                        }

                        if (coreTot >= 8 && fullTot >= 18) {
                            val cW = coreW.toFloat() / coreTot
                            val cC = coreC.toFloat() / coreTot
                            val fW = fullW.toFloat() / fullTot
                            val fC = fullC.toFloat() / fullTot
                            val fD = fullD.toFloat() / fullTot
                            if (cW >= 0.72f && cC <= 0.10f && fW >= 0.56f && fC <= 0.16f && fD <= 0.24f) {
                                val score = (0.60f * cW + 0.40f * fW - fC * 1.4f - fD * 0.30f).coerceIn(0f, 1f)
                                if (score > bestScore) {
                                    bestScore = score
                                    bestFx = x.toFloat()
                                    bestFy = y.toFloat()
                                }
                            }
                        }
                    }
                }
                x += step
            }
            y += step
        }

        if (bestFx < 0f) return null

        // Refine cue center with 2 iterations of warm-white centroid inside 0.85R
        // (keeps an attached aiming line or cue tip from pulling the center off the ball)
        var refX = bestFx
        var refY = bestFy
        val refR = (ballR * 0.85f).coerceAtLeast(3f)
        val refSpan = kotlin.math.ceil(refR.toDouble()).toInt()
        repeat(2) {
            var sumX = 0f
            var sumY = 0f
            var cnt = 0
            for (dy in -refSpan..refSpan) {
                val py = (refY + dy).roundToInt()
                if (py !in 0 until frame.height) continue
                for (dx in -refSpan..refSpan) {
                    if (hypot(dx.toDouble(), dy.toDouble()) > refR) continue
                    val px = (refX + dx).roundToInt()
                    if (px !in 0 until frame.width) continue
                    val argb = frame.getPixel(px, py)
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    val spread = max(r, max(g, b)) - min(r, min(g, b))
                    val luma = (299 * r + 587 * g + 114 * b) / 1000
                    rgbToHsv(argb, hsv)
                    if ((hsv[1] <= 0.25f || spread <= 36) && luma >= 125) {
                        sumX += px
                        sumY += py
                        cnt++
                    }
                }
            }
            if (cnt >= 8) {
                refX = sumX / cnt
                refY = sumY / cnt
            }
        }

        // Reject if this center already sits cleanly inside a confident SOLID/STRIPE/EIGHT_BALL
        val screenPt = PointF2(refX / sx, refY / sy)
        val existingOverlap = existingBalls.firstOrNull { b ->
            hypot((b.center.x - screenPt.x).toDouble(), (b.center.y - screenPt.y).toDouble()) < (ballR / sx) * 1.15f
        }
        if (existingOverlap != null &&
            (existingOverlap.ballType == BallType.SOLID || existingOverlap.ballType == BallType.STRIPE || existingOverlap.ballType == BallType.EIGHT_BALL) &&
            existingOverlap.typeConfidence >= 0.70f
        ) {
            return null
        }

        return DetectedBall(
            center = screenPt,
            confidence = ballR * 12f,
            isCueBall = true,
            estimatedRadiusPx = ballR / sx,
            ballType = BallType.CUE,
            typeConfidence = bestScore,
            stripeScore = 0f
        )
    }

    /**
     * Given a clean [frame], [tableInFrame], and the user's [tapInScreen] coordinates,
     * returns the magnetically snapped ball center in screen coordinates (or [tapInScreen]
     * unchanged if no ball circle is found near the tap).
     */
    fun snapToBallCenter(
        frame: ArgbFrame,
        tableInFrame: Rect4,
        tapInScreen: PointF2,
        screenWidth: Int,
        screenHeight: Int,
        ballRadiusRatio: Float = PoolAimSettings.DEFAULT_BALL_RADIUS_RATIO
    ): Pair<PointF2, Boolean> {
        if (frame.width < 64 || frame.height < 64 || screenWidth <= 0 || screenHeight <= 0) {
            return tapInScreen to false
        }

        val sx = frame.width.toFloat() / screenWidth.toFloat()
        val sy = frame.height.toFloat() / screenHeight.toFloat()
        val tapX = (tapInScreen.x * sx).roundToInt().coerceIn(2, frame.width - 3)
        val tapY = (tapInScreen.y * sy).roundToInt().coerceIn(2, frame.height - 3)

        val ballR = (tableInFrame.width * ballRadiusRatio).coerceIn(4f, 36f)
        val felt = estimateFeltModel(frame, tableInFrame)

        // Local ROI: +-2.5 * ballR around the tap
        val win = (ballR * 2.5f).roundToInt().coerceAtLeast(12)
        val x0 = max(1, tapX - win)
        val y0 = max(1, tapY - win)
        val x1 = min(frame.width - 2, tapX + win)
        val y1 = min(frame.height - 2, tapY + win)
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        if (rw < 8 || rh < 8) return tapInScreen to false

        val acc = computeRadialVoteAccumulator(frame, x0, y0, rw, rh, ballR, felt)

        // Find strongest non-felt circle peak within 1.9 * ballR of the tap
        val maxSearchR = ballR * 1.9f
        val minVotes = max(16f, ballR * 2.6f)
        val hsv = FloatArray(3)
        var bestScore = 0f
        var bestX = -1
        var bestY = -1

        for (y in 2 until rh - 2) {
            val fy = y0 + y
            for (x in 2 until rw - 2) {
                val v = acc[y * rw + x]
                if (v < minVotes) continue
                val fx = x0 + x
                val d = hypot((fx - tapX).toFloat(), (fy - tapY).toFloat())
                if (d > maxSearchR) continue
                if (!isSolidBallInterior(frame, fx, fy, ballR, felt, hsv)) continue

                // Gentle proximity preference so we lock onto the tapped ball, not an adjacent ball
                val score = v * (1f - 0.18f * (d / maxSearchR))
                if (score > bestScore) {
                    bestScore = score
                    bestX = fx
                    bestY = fy
                }
            }
        }

        if (bestX < 0) return tapInScreen to false

        val (accX, accY) = refinePeakSubpixel(acc, rw, rh, x0, y0, bestX, bestY)
        val (refinedX, refinedY, _) = refineBallCenterOnRim(frame, accX, accY, ballR, felt, hsv)
        val outScreen = PointF2(refinedX / sx, refinedY / sy)
        return outScreen to true
    }

    /**
     * Automatically detects the inner cushion-nose rectangle of the pool table in [frame]:
     * 1. Estimates the dominant felt color/hue inside the seed interior (handling both chromatic
     *    vignetted felt like blue/green/red tables and dark neutral felt like Golden/Lucky Shot).
     * 2. Finds the coarse felt-plus-cushion coverage bounding box.
     * 3. Refines all 4 edges via median luminance profiles along the flat cushion spans to lock
     *    sub-pixel onto the sharp dark-under-shadow -> bright-cushion-nose highlight ridge
     *    (falling back cleanly to the coarse felt boundary on flat/unshaded tables).
     */
    fun detectTableRect(
        frame: ArgbFrame,
        screenWidth: Int,
        screenHeight: Int,
        hintScreenRect: Rect4? = null
    ): Rect4? {
        if (frame.width < 120 || frame.height < 64 || screenWidth <= 0 || screenHeight <= 0) {
            return null
        }
        val sx = frame.width.toFloat() / screenWidth.toFloat()
        val sy = frame.height.toFloat() / screenHeight.toFloat()

        // Seed region where the table felt reliably lives (either user's hint or default 8BP center)
        val seedRect = if (hintScreenRect != null && hintScreenRect.width > 120f && hintScreenRect.height > 60f) {
            Rect4(
                left = (hintScreenRect.left * sx).coerceIn(0f, frame.width - 1f),
                top = (hintScreenRect.top * sy).coerceIn(0f, frame.height - 1f),
                right = (hintScreenRect.right * sx).coerceIn(1f, frame.width - 1f),
                bottom = (hintScreenRect.bottom * sy).coerceIn(1f, frame.height - 1f)
            )
        } else {
            Rect4(
                left = frame.width * 0.22f,
                top = frame.height * 0.34f,
                right = frame.width * 0.78f,
                bottom = frame.height * 0.80f
            )
        }

        val (felt, chromaticFelt) = estimateTableFeltModel(frame, seedRect)
        val hsv = FloatArray(3)

        // Build per-row felt-or-shadow coverage across the horizontal interior band
        val bandX0 = (frame.width * 0.12f).roundToInt().coerceIn(0, frame.width - 1)
        val bandX1 = (frame.width * 0.88f).roundToInt().coerceIn(bandX0 + 1, frame.width - 1)
        val rowFeltCount = IntArray(frame.height)
        val colStep = max(1, (bandX1 - bandX0) / 160)
        var maxRowFelt = 0
        for (y in 0 until frame.height) {
            var count = 0
            var x = bandX0
            while (x <= bandX1) {
                if (isTableSurfacePixel(frame.getPixel(x, y), felt, chromaticFelt, hsv)) count++
                x += colStep
            }
            rowFeltCount[y] = count
            if (count > maxRowFelt) maxRowFelt = count
        }
        if (maxRowFelt < 20) return null

        val rowThresh = (maxRowFelt * 0.45f).roundToInt().coerceAtLeast(10)
        val (coarseTop, coarseBottom) = findLongestRun(rowFeltCount, rowThresh) ?: return null
        val coarseH = coarseBottom - coarseTop
        if (coarseH < frame.height * 0.30f) return null

        // Build per-column felt-or-shadow coverage strictly inside [coarseTop..coarseBottom]
        val colFeltCount = IntArray(frame.width)
        val rowStep = max(1, coarseH / 90)
        var maxColFelt = 0
        for (x in 0 until frame.width) {
            var count = 0
            var y = coarseTop
            while (y <= coarseBottom) {
                if (isTableSurfacePixel(frame.getPixel(x, y), felt, chromaticFelt, hsv)) count++
                y += rowStep
            }
            colFeltCount[x] = count
            if (count > maxColFelt) maxColFelt = count
        }
        if (maxColFelt < 15) return null

        val colThresh = (maxColFelt * 0.45f).roundToInt().coerceAtLeast(8)
        val (coarseLeft, coarseRight) = findLongestRun(colFeltCount, colThresh) ?: return null
        val coarseW = coarseRight - coarseLeft
        if (coarseW < frame.width * 0.38f) return null

        // Refine all 4 coarse boundaries to the exact inner cushion-nose highlight ridge.
        // Sample along the flat cushion segments (avoiding corner/side pockets & center logo),
        // taking the median luminance so balls sitting on or near a rail are completely ignored.
        val horizSamples = IntArray(32)
        for (i in 0 until 16) {
            horizSamples[i] = (coarseLeft + coarseW * (0.18f + 0.24f * i / 15f))
                .roundToInt().coerceIn(0, frame.width - 1)
            horizSamples[16 + i] = (coarseLeft + coarseW * (0.58f + 0.24f * i / 15f))
                .roundToInt().coerceIn(0, frame.width - 1)
        }
        val vertSamples = IntArray(24) { i ->
            (coarseTop + coarseH * (0.20f + 0.60f * i / 23f))
                .roundToInt().coerceIn(0, frame.height - 1)
        }
        val hScratch = FloatArray(horizSamples.size)
        val vScratch = FloatArray(vertSamples.size)

        val rowMedianLuma: (Int) -> Float = { y ->
            for (i in horizSamples.indices) {
                hScratch[i] = pixelLuma(frame.getPixel(horizSamples[i], y))
            }
            hScratch.sort()
            hScratch[hScratch.size / 2]
        }
        val colMedianLuma: (Int) -> Float = { x ->
            for (i in vertSamples.indices) {
                vScratch[i] = pixelLuma(frame.getPixel(x, vertSamples[i]))
            }
            vScratch.sort()
            vScratch[vScratch.size / 2]
        }

        val cx = (coarseLeft + coarseRight) * 0.5f
        val cy = (coarseTop + coarseBottom) * 0.5f
        val topRes = findCushionNoseEdge(
            coarse = coarseTop,
            centerCoord = cy,
            inwardExtent = (coarseH * 0.12f).roundToInt().coerceAtLeast(8),
            outwardExtent = (coarseH * 0.10f).roundToInt().coerceAtLeast(8),
            limit = frame.height,
            profileFn = rowMedianLuma
        )
        val bottomRes = findCushionNoseEdge(
            coarse = coarseBottom,
            centerCoord = cy,
            inwardExtent = (coarseH * 0.12f).roundToInt().coerceAtLeast(8),
            outwardExtent = (coarseH * 0.10f).roundToInt().coerceAtLeast(8),
            limit = frame.height,
            profileFn = rowMedianLuma
        )
        val leftRes = findCushionNoseEdge(
            coarse = coarseLeft,
            centerCoord = cx,
            inwardExtent = (coarseW * 0.08f).roundToInt().coerceAtLeast(8),
            outwardExtent = (coarseW * 0.06f).roundToInt().coerceAtLeast(8),
            limit = frame.width,
            profileFn = colMedianLuma
        )
        val rightRes = findCushionNoseEdge(
            coarse = coarseRight,
            centerCoord = cx,
            inwardExtent = (coarseW * 0.08f).roundToInt().coerceAtLeast(8),
            outwardExtent = (coarseW * 0.06f).roundToInt().coerceAtLeast(8),
            limit = frame.width,
            profileFn = colMedianLuma
        )

        var refinedTop = topRes.pos
        var refinedBottom = bottomRes.pos
        var refinedLeft = leftRes.pos
        var refinedRight = rightRes.pos

        // If 1 or 2 cushions were temporarily occluded (e.g. a popup or ball cluster along one rail),
        // reconstruct the missing cushion edge(s) from the locked pair using the official 2.000:1 aspect.
        val officialAspect = PoolAimSettings.TABLE_ASPECT_RATIO
        if (topRes.locked && bottomRes.locked && !(leftRes.locked && rightRes.locked)) {
            val expectedW = (refinedBottom - refinedTop) * officialAspect
            when {
                leftRes.locked -> refinedRight = (refinedLeft + expectedW).coerceAtMost(frame.width - 1f)
                rightRes.locked -> refinedLeft = (refinedRight - expectedW).coerceAtLeast(0f)
                else -> {
                    refinedLeft = (cx - expectedW * 0.5f).coerceAtLeast(0f)
                    refinedRight = (cx + expectedW * 0.5f).coerceAtMost(frame.width - 1f)
                }
            }
        } else if (leftRes.locked && rightRes.locked && !(topRes.locked && bottomRes.locked)) {
            val expectedH = (refinedRight - refinedLeft) / officialAspect
            when {
                topRes.locked -> refinedBottom = (refinedTop + expectedH).coerceAtMost(frame.height - 1f)
                bottomRes.locked -> refinedTop = (refinedBottom - expectedH).coerceAtLeast(0f)
                else -> {
                    refinedTop = (cy - expectedH * 0.5f).coerceAtLeast(0f)
                    refinedBottom = (cy + expectedH * 0.5f).coerceAtMost(frame.height - 1f)
                }
            }
        }

        val tableW = refinedRight - refinedLeft
        val tableH = refinedBottom - refinedTop
        if (tableW < frame.width * 0.38f || tableH < frame.height * 0.30f) return null

        val aspect = tableW / tableH
        if (aspect !in 1.65f..2.35f) return null

        return Rect4(
            left = refinedLeft / sx,
            top = refinedTop / sy,
            right = refinedRight / sx,
            bottom = refinedBottom / sy
        ).normalized()
    }

    private data class NoseEdgeResult(val pos: Float, val locked: Boolean)

    private fun estimateTableFeltModel(frame: ArgbFrame, table: Rect4): Pair<FeltModel, Boolean> {
        val rs = ArrayList<Int>(128)
        val gs = ArrayList<Int>(128)
        val bs = ArrayList<Int>(128)
        val hues = ArrayList<Float>(128)
        val hsv = FloatArray(3)
        val insetX = table.width * 0.15f
        val insetY = table.height * 0.15f
        val x0 = (table.left + insetX).roundToInt().coerceIn(0, frame.width - 1)
        val x1 = (table.right - insetX).roundToInt().coerceIn(x0, frame.width - 1)
        val y0 = (table.top + insetY).roundToInt().coerceIn(0, frame.height - 1)
        val y1 = (table.bottom - insetY).roundToInt().coerceIn(y0, frame.height - 1)
        val stepX = max(1, (x1 - x0) / 14)
        val stepY = max(1, (y1 - y0) / 10)

        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val argb = frame.getPixel(x, y)
                rs.add((argb ushr 16) and 0xFF)
                gs.add((argb ushr 8) and 0xFF)
                bs.add(argb and 0xFF)
                rgbToHsv(argb, hsv)
                if (hsv[1] >= 0.22f && hsv[2] in 0.12f..0.94f) {
                    hues.add(hsv[0])
                }
                x += stepX
            }
            y += stepY
        }
        if (rs.isEmpty()) return FeltModel(35, 135, 175, 195f) to true
        rs.sort()
        gs.sort()
        bs.sort()
        val chromatic = hues.size >= (rs.size * 0.45f)
        val medHue = if (hues.isEmpty()) 195f else {
            hues.sort()
            hues[hues.size / 2]
        }
        return FeltModel(
            r = rs[rs.size / 2],
            g = gs[gs.size / 2],
            b = bs[bs.size / 2],
            hue = medHue
        ) to chromatic
    }

    private fun isTableSurfacePixel(
        argb: Int,
        felt: FeltModel,
        chromaticFelt: Boolean,
        hsv: FloatArray
    ): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val rgbDist = abs(r - felt.r) + abs(g - felt.g) + abs(b - felt.b)
        if (rgbDist <= 62) return true
        return if (chromaticFelt) {
            rgbToHsv(argb, hsv)
            val diff = abs(hsv[0] - felt.hue)
            val hDiff = min(diff, 360f - diff)
            hsv[1] >= 0.25f && hsv[2] in 0.10f..0.95f && hDiff <= 18f
        } else {
            val spread = max(r, max(g, b)) - min(r, min(g, b))
            spread <= 22 && rgbDist <= 95
        }
    }

    /**
     * Walks outward from well inside the felt past [coarse] and locates the FIRST (innermost)
     * sharp dark-shadow -> bright-cushion-nose luminance transition. Returns [coarse] with
     * `locked = false` when no cushion shadow/highlight ridge is present (e.g., flat test frames).
     */
    private fun findCushionNoseEdge(
        coarse: Int,
        centerCoord: Float,
        inwardExtent: Int,
        outwardExtent: Int,
        limit: Int,
        profileFn: (Int) -> Float
    ): NoseEdgeResult {
        val outDir = if (coarse < centerCoord) -1 else 1
        val startIn = coarse - outDir * inwardExtent
        val endOut = coarse + outDir * outwardExtent
        val coords = ArrayList<Int>(inwardExtent + outwardExtent + 2)
        var c = startIn
        while (if (outDir < 0) c >= endOut else c <= endOut) {
            if (c in 1 until limit - 1) coords.add(c)
            c += outDir
        }
        if (coords.size < 8) return NoseEdgeResult(coarse.toFloat(), locked = false)

        val prof = FloatArray(coords.size) { i -> profileFn(coords[i]) }
        val innerCount = max(3, prof.size / 4)
        val innerSlice = FloatArray(innerCount) { prof[it] }
        innerSlice.sort()
        val innerLuma = innerSlice[innerCount / 2]

        data class NoseCandidate(val idx: Int, val jump: Float, val step: Float, val pos: Float)
        val candidates = ArrayList<NoseCandidate>()
        for (i in 2 until coords.size - 2) {
            val lo = min(prof[i - 1], prof[i])
            val hi = max(prof[i + 1], prof[i + 2])
            val jump = hi - lo
            val localStep = prof[i + 1] - prof[i]
            if (jump >= 28f && localStep >= 12f && lo < innerLuma * 0.85f) {
                candidates.add(
                    NoseCandidate(
                        idx = i,
                        jump = jump,
                        step = localStep,
                        pos = 0.5f * (coords[i] + coords[i + 1])
                    )
                )
            }
        }
        if (candidates.isEmpty()) return NoseEdgeResult(coarse.toFloat(), locked = false)

        val maxJump = candidates.maxOf { it.jump }
        val peaks = ArrayList<NoseCandidate>()
        var clusterBest = candidates[0]
        var prevIdx = candidates[0].idx
        for (k in 1 until candidates.size) {
            val cand = candidates[k]
            if (cand.idx <= prevIdx + 3) {
                if (cand.step > clusterBest.step) clusterBest = cand
            } else {
                peaks.add(clusterBest)
                clusterBest = cand
            }
            prevIdx = cand.idx
        }
        peaks.add(clusterBest)

        // Pick the FIRST (innermost) strong peak so we never overshoot to the outer wood frame,
        // then interpolate the 65% shadow-valley -> bright-nose-ridge crossing so bilinear-scaled
        // phone screenshots lock onto the true cushion nose rather than the dark shadow foot.
        for (pk in peaks) {
            if (pk.jump >= maxJump * 0.45f) {
                var valleyIdx = pk.idx
                for (j in max(0, pk.idx - 3)..pk.idx) {
                    if (prof[j] < prof[valleyIdx]) valleyIdx = j
                }
                var ridgeIdx = min(coords.lastIndex, pk.idx + 1)
                for (j in (pk.idx + 1)..min(coords.lastIndex, pk.idx + 4)) {
                    if (prof[j] > prof[ridgeIdx]) {
                        ridgeIdx = j
                    } else if (prof[j] < prof[ridgeIdx] - 8f) {
                        break
                    }
                }
                val targetLuma = prof[valleyIdx] + (prof[ridgeIdx] - prof[valleyIdx]) * 0.65f
                var subPos = pk.pos
                for (j in valleyIdx until ridgeIdx) {
                    if (prof[j] <= targetLuma && prof[j + 1] >= targetLuma) {
                        val denom = (prof[j + 1] - prof[j]).coerceAtLeast(1e-3f)
                        val frac = ((targetLuma - prof[j]) / denom).coerceIn(0f, 1f)
                        subPos = coords[j] + frac * (coords[j + 1] - coords[j])
                        break
                    }
                }
                return NoseEdgeResult(subPos, locked = true)
            }
        }
        return NoseEdgeResult(coarse.toFloat(), locked = false)
    }

    private fun pixelLuma(argb: Int): Float {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    private fun findLongestRun(counts: IntArray, threshold: Int): Pair<Int, Int>? {
        var bestStart = -1
        var bestEnd = -1
        var curStart = -1
        for (i in counts.indices) {
            if (counts[i] >= threshold) {
                if (curStart < 0) curStart = i
                if (i - curStart > bestEnd - bestStart) {
                    bestStart = curStart
                    bestEnd = i
                }
            } else {
                curStart = -1
            }
        }
        return if (bestStart >= 0 && bestEnd > bestStart) bestStart to bestEnd else null
    }

    /**
     * Felt-aware inward-only multi-radius RGB Sobel radial vote accumulator:
     * - Ignores felt-to-felt edges (drop shadows & felt texture), eliminating shadow center bias.
     * - Votes strictly inward from felt into non-felt ball interiors across 3 tight radii
     *   (`0.94R`, `1.00R`, `1.06R`) for robustness to minor calibration offsets.
     * - Casts light symmetric votes on non-felt-to-non-felt edges so touching/frozen balls remain detectable.
     */
    private fun computeRadialVoteAccumulator(
        frame: ArgbFrame,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        ballR: Float,
        felt: FeltModel
    ): FloatArray {
        val rCh = IntArray(rw * rh)
        val gCh = IntArray(rw * rh)
        val bCh = IntArray(rw * rh)
        val feltMask = BooleanArray(rw * rh)
        val hsv = FloatArray(3)

        for (y in 0 until rh) {
            val fy = y0 + y
            val rowOff = y * rw
            for (x in 0 until rw) {
                val p = frame.getPixel(x0 + x, fy)
                rCh[rowOff + x] = (p ushr 16) and 0xFF
                gCh[rowOff + x] = (p ushr 8) and 0xFF
                bCh[rowOff + x] = p and 0xFF
                feltMask[rowOff + x] = isFeltOrShadow(p, felt, hsv)
            }
        }

        val probeStep = if (ballR >= 8f) 2f else 1.2f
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
                if (mag < EDGE_GRAD_THRESHOLD) continue

                val ux = gx / mag
                val uy = gy / mag

                val pxPlus = (x + ux * probeStep).roundToInt().coerceIn(0, rw - 1)
                val pyPlus = (y + uy * probeStep).roundToInt().coerceIn(0, rh - 1)
                val pxMinus = (x - ux * probeStep).roundToInt().coerceIn(0, rw - 1)
                val pyMinus = (y - uy * probeStep).roundToInt().coerceIn(0, rh - 1)

                val plusIsFelt = feltMask[pyPlus * rw + pxPlus]
                val minusIsFelt = feltMask[pyMinus * rw + pxMinus]

                // Skip felt-to-felt edges (drop shadows & table markings)
                if (plusIsFelt && minusIsFelt) continue

                if (minusIsFelt && !plusIsFelt) {
                    // Strictly inward toward +u
                    voteMultiRadius(acc, rw, rh, x, y, ux, uy, ballR, 1.0f)
                } else if (plusIsFelt && !minusIsFelt) {
                    // Strictly inward toward -u
                    voteMultiRadius(acc, rw, rh, x, y, -ux, -uy, ballR, 1.0f)
                } else {
                    // Both sides non-felt (touching balls or internal stripe): light symmetric vote
                    voteMultiRadius(acc, rw, rh, x, y, ux, uy, ballR, 0.35f)
                    voteMultiRadius(acc, rw, rh, x, y, -ux, -uy, ballR, 0.35f)
                }
            }
        }
        return acc
    }

    private fun voteMultiRadius(
        acc: FloatArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        ux: Float,
        uy: Float,
        ballR: Float,
        dirWeight: Float
    ) {
        for (i in MULTI_RADII_SCALES.indices) {
            val r = ballR * MULTI_RADII_SCALES[i]
            val wt = dirWeight * MULTI_RADII_WEIGHTS[i]
            vote3x3(acc, w, h, (x + ux * r).roundToInt(), (y + uy * r).roundToInt(), wt)
        }
    }

    private fun refinePeakSubpixel(
        acc: FloatArray,
        rw: Int,
        rh: Int,
        x0: Int,
        y0: Int,
        bestX: Int,
        bestY: Int
    ): Pair<Float, Float> {
        val rx0 = bestX - x0
        val ry0 = bestY - y0
        var sumX = 0f
        var sumY = 0f
        var sumW = 0f
        for (dy in -2..2) {
            val ry = ry0 + dy
            if (ry !in 0 until rh) continue
            for (dx in -2..2) {
                val rx = rx0 + dx
                if (rx !in 0 until rw) continue
                val w = acc[ry * rw + rx]
                sumX += (bestX + dx) * w
                sumY += (bestY + dy) * w
                sumW += w
            }
        }
        val refinedX = if (sumW > 0f) sumX / sumW else bestX.toFloat()
        val refinedY = if (sumW > 0f) sumY / sumW else bestY.toFloat()
        return refinedX to refinedY
    }

    /**
     * Casts 16 radial rays outward from the accumulator peak to locate exact non-felt-to-felt
     * rim pixels and solves a Kåsa algebraic least-squares circle fit for sub-pixel accuracy
     * (~0.2 px) and measured radius estimation.
     */
    private fun refineBallCenterOnRim(
        frame: ArgbFrame,
        initX: Float,
        initY: Float,
        ballR: Float,
        felt: FeltModel,
        hsv: FloatArray
    ): Triple<Float, Float, Float> {
        val rMin = (ballR * 0.55f).coerceAtLeast(2f)
        val rMax = ballR * 1.40f
        val step = 0.5f

        val ptsX = FloatArray(16)
        val ptsY = FloatArray(16)
        var count = 0

        for (i in 0 until 16) {
            val cx = RIM_COS[i]
            val sy = RIM_SIN[i]
            var r = rMin
            var prevNonFelt = false
            while (r <= rMax) {
                val px = (initX + cx * r).roundToInt()
                val py = (initY + sy * r).roundToInt()
                if (px !in 0 until frame.width || py !in 0 until frame.height) break
                val isF = isFeltOrShadow(frame.getPixel(px, py), felt, hsv)
                if (!isF) {
                    prevNonFelt = true
                } else if (prevNonFelt) {
                    val edgeR = r - step * 0.5f
                    ptsX[count] = initX + cx * edgeR
                    ptsY[count] = initY + sy * edgeR
                    count++
                    break
                }
                r += step
            }
        }

        if (count < 8) return Triple(initX, initY, ballR)

        // Kåsa least-squares circle fit in centered local coordinates for numerical stability
        var mx = 0.0
        var my = 0.0
        for (i in 0 until count) {
            mx += ptsX[i]
            my += ptsY[i]
        }
        mx /= count
        my /= count

        var suu = 0.0
        var suv = 0.0
        var svv = 0.0
        var suuu = 0.0
        var svvv = 0.0
        var suvv = 0.0
        var svuu = 0.0
        for (i in 0 until count) {
            val u = ptsX[i] - mx
            val v = ptsY[i] - my
            val uu = u * u
            val vv = v * v
            suu += uu
            suv += u * v
            svv += vv
            suuu += uu * u
            svvv += vv * v
            suvv += u * vv
            svuu += v * uu
        }
        val det = suu * svv - suv * suv
        if (abs(det) < 1e-6) return Triple(initX, initY, ballR)

        val rhs1 = 0.5 * (suuu + suvv)
        val rhs2 = 0.5 * (svvv + svuu)
        val uc = (rhs1 * svv - rhs2 * suv) / det
        val vc = (suu * rhs2 - suv * rhs1) / det

        val fitX = (mx + uc).toFloat()
        val fitY = (my + vc).toFloat()
        val fitR = sqrt((uc * uc + vc * vc + (suu + svv) / count).coerceAtLeast(1.0)).toFloat()

        val shift = hypot(fitX - initX, fitY - initY)
        if (!fitX.isFinite() || !fitY.isFinite() || !fitR.isFinite()) {
            return Triple(initX, initY, ballR)
        }
        if (shift > ballR * 0.35f || fitR < ballR * 0.78f || fitR > ballR * 1.25f) {
            return Triple(initX, initY, ballR)
        }
        return Triple(fitX, fitY, fitR)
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

    private fun isSolidBallInterior(
        frame: ArgbFrame,
        cx: Int,
        cy: Int,
        ballR: Float,
        felt: FeltModel,
        hsv: FloatArray
    ): Boolean {
        val r = max(2, (ballR * 0.48f).roundToInt())
        val d = max(1, (r * 0.7f).roundToInt())
        val offsets = arrayOf(
            0 to 0,
            r to 0, -r to 0, 0 to r, 0 to -r,
            d to d, -d to d, d to -d, -d to -d
        )
        var nonFelt = 0
        var total = 0
        for ((ox, oy) in offsets) {
            val x = cx + ox
            val y = cy + oy
            if (x in 0 until frame.width && y in 0 until frame.height) {
                total++
                if (!isFeltOrShadow(frame.getPixel(x, y), felt, hsv)) {
                    nonFelt++
                }
            }
        }
        return total >= 7 && nonFelt >= 6
    }

    /**
     * Continuous 0..1 whiteness score across 17 points covering both core and rim.
     * Penalizes any strongly colored patch (rejects striped balls with white bands and
     * dark balls with white number circles).
     */
    private fun cueBallWhitenessScore(
        frame: ArgbFrame,
        cx: Float,
        cy: Float,
        ballR: Float,
        hsv: FloatArray
    ): Float {
        val rInner = (ballR * 0.34f).coerceAtLeast(1.5f)
        val rOuter = (ballR * 0.66f).coerceAtLeast(2.0f)
        val dOuter = rOuter * 0.707f
        val dInner = rInner * 0.707f

        val offsetsX = floatArrayOf(
            0f,
            rInner, -rInner, 0f, 0f,
            dInner, -dInner, dInner, -dInner,
            rOuter, -rOuter, 0f, 0f,
            dOuter, -dOuter, dOuter, -dOuter
        )
        val offsetsY = floatArrayOf(
            0f,
            0f, 0f, rInner, -rInner,
            dInner, dInner, -dInner, -dInner,
            0f, 0f, rOuter, -rOuter,
            dOuter, dOuter, -dOuter, -dOuter
        )

        var whitePts = 0f
        var coloredPts = 0
        var total = 0
        for (i in offsetsX.indices) {
            val x = (cx + offsetsX[i]).roundToInt()
            val y = (cy + offsetsY[i]).roundToInt()
            if (x in 0 until frame.width && y in 0 until frame.height) {
                total++
                rgbToHsv(frame.getPixel(x, y), hsv)
                val s = hsv[1]
                val v = hsv[2]
                if (s <= 0.22f && v >= 0.72f) {
                    // Reward purer white (lower sat, higher brightness)
                    whitePts += 0.75f + 0.25f * (1f - s / 0.22f) * ((v - 0.72f) / 0.28f).coerceIn(0f, 1f)
                } else if (s >= 0.40f || v < 0.45f) {
                    coloredPts++
                }
            }
        }
        if (total < 10 || coloredPts >= 3) return 0f
        return (whitePts / total.toFloat()) - coloredPts * 0.12f
    }

    private fun estimateFeltModel(frame: ArgbFrame, table: Rect4): FeltModel {
        val rs = ArrayList<Int>(128)
        val gs = ArrayList<Int>(128)
        val bs = ArrayList<Int>(128)
        val hues = ArrayList<Float>(128)
        val hsv = FloatArray(3)
        val insetX = table.width * 0.12f
        val insetY = table.height * 0.15f
        val x0 = (table.left + insetX).roundToInt().coerceIn(0, frame.width - 1)
        val x1 = (table.right - insetX).roundToInt().coerceIn(x0, frame.width - 1)
        val y0 = (table.top + insetY).roundToInt().coerceIn(0, frame.height - 1)
        val y1 = (table.bottom - insetY).roundToInt().coerceIn(y0, frame.height - 1)
        val stepX = max(1, (x1 - x0) / 12)
        val stepY = max(1, (y1 - y0) / 8)

        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val argb = frame.getPixel(x, y)
                rs.add((argb ushr 16) and 0xFF)
                gs.add((argb ushr 8) and 0xFF)
                bs.add(argb and 0xFF)
                rgbToHsv(argb, hsv)
                if (hsv[1] >= 0.25f && hsv[2] in 0.15f..0.92f) {
                    hues.add(hsv[0])
                }
                x += stepX
            }
            y += stepY
        }
        if (rs.isEmpty()) return FeltModel(35, 135, 175, 195f)
        rs.sort()
        gs.sort()
        bs.sort()
        val medHue = if (hues.isEmpty()) 195f else {
            hues.sort()
            hues[hues.size / 2]
        }
        return FeltModel(
            r = rs[rs.size / 2],
            g = gs[gs.size / 2],
            b = bs[bs.size / 2],
            hue = medHue
        )
    }

    private fun isFelt(argb: Int, felt: FeltModel, hsv: FloatArray): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val rgbDist = abs(r - felt.r) + abs(g - felt.g) + abs(b - felt.b)
        if (rgbDist <= 58) return true
        if (rgbDist > 110) return false
        rgbToHsv(argb, hsv)
        val diff = abs(hsv[0] - felt.hue)
        val hDiff = min(diff, 360f - diff)
        return hsv[1] >= 0.30f && hsv[2] in 0.16f..0.90f && hDiff <= 14f
    }

    /**
     * Matches both regular table felt and slightly darker drop-shadow felt (same hue as felt,
     * darker luminance, still chromatic — never matches a neutral black 8-ball).
     */
    private fun isFeltOrShadow(argb: Int, felt: FeltModel, hsv: FloatArray): Boolean {
        if (isFelt(argb, felt, hsv)) return true
        rgbToHsv(argb, hsv)
        val diff = abs(hsv[0] - felt.hue)
        val hDiff = min(diff, 360f - diff)
        return hsv[1] >= 0.32f && hsv[2] in 0.12f..0.70f && hDiff <= 12f
    }

    private fun rgbToHsv(argb: Int, out: FloatArray) {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        val s = if (mx <= 1e-6f) 0f else d / mx
        var h = when {
            d <= 1e-6f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        if (h < 0f) h += 360f
        out[0] = h
        out[1] = s
        out[2] = mx
    }
}
