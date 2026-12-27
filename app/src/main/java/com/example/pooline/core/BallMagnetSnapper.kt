package com.example.pooline.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
    val isCueBall: Boolean = false
)

/**
 * 1-shot **Table Ball Scanner** & local **Ball Magnet**:
 * - [scanTableBalls] scans the entire calibrated table once on a single clean snapshot
 *   (captured via Shizuku only when 🎯 is tapped) and returns every detected ball center.
 * - [snapToBallCenter] runs a fast local `±2.5 × ballRadius` refinement around any tap
 *   so the pocket-lines ring locks dead-center onto the target ball to sub-pixel accuracy.
 */
object BallMagnetSnapper {

    private const val EDGE_GRAD_THRESHOLD = 52f
    private const val MAX_DETECTED_BALLS = 22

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

    /**
     * Scans the entire [tableInFrame] once on a clean [frame] and returns all detected balls
     * in screen coordinates (sorted strongest-first, NMS-deduplicated, pockets excluded).
     */
    fun scanTableBalls(
        frame: ArgbFrame,
        tableInFrame: Rect4,
        screenWidth: Int,
        screenHeight: Int
    ): List<DetectedBall> {
        if (frame.width < 64 || frame.height < 64 || screenWidth <= 0 || screenHeight <= 0) {
            return emptyList()
        }
        if (tableInFrame.width < 60f || tableInFrame.height < 30f) {
            return emptyList()
        }

        val sx = frame.width.toFloat() / screenWidth.toFloat()
        val sy = frame.height.toFloat() / screenHeight.toFloat()
        val ballR = (tableInFrame.width * 0.0155f).coerceIn(4f, 36f)
        val felt = estimateFeltModel(frame, tableInFrame)

        val pad = (ballR * 0.6f).roundToInt().coerceAtLeast(3)
        val x0 = max(1, tableInFrame.left.roundToInt() - pad)
        val y0 = max(1, tableInFrame.top.roundToInt() - pad)
        val x1 = min(frame.width - 2, tableInFrame.right.roundToInt() + pad)
        val y1 = min(frame.height - 2, tableInFrame.bottom.roundToInt() + pad)
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        if (rw < 12 || rh < 12) return emptyList()

        val acc = computeRadialVoteAccumulator(frame, x0, y0, rw, rh, ballR)

        val pockets = arrayOf(
            PointF2(tableInFrame.left, tableInFrame.top),
            PointF2(tableInFrame.centerX, tableInFrame.top),
            PointF2(tableInFrame.right, tableInFrame.top),
            PointF2(tableInFrame.left, tableInFrame.bottom),
            PointF2(tableInFrame.centerX, tableInFrame.bottom),
            PointF2(tableInFrame.right, tableInFrame.bottom)
        )
        val pocketExclR = ballR * 1.35f
        val inset = ballR * 0.35f
        val minX = tableInFrame.left + inset
        val maxX = tableInFrame.right - inset
        val minY = tableInFrame.top + inset
        val maxY = tableInFrame.bottom - inset
        val minVotes = max(16f, ballR * 2.4f)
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

                // Exclude the 6 pocket mouths so dark pocket holes are not detected as 8-balls
                var nearPocket = false
                for (p in pockets) {
                    if (hypot((fx - p.x).toDouble(), (fy - p.y).toDouble()) <= pocketExclR) {
                        nearPocket = true
                        break
                    }
                }
                if (nearPocket) continue

                if (!isSolidBallInterior(frame, fx, fy, ballR, felt, hsv)) continue
                candidates.add(RawCandidate(fx, fy, x, y, v))
            }
        }

        if (candidates.isEmpty()) return emptyList()
        candidates.sortByDescending { it.votes }

        val minCenterDist = ballR * 1.70f
        val accepted = ArrayList<DetectedBall>(min(candidates.size, MAX_DETECTED_BALLS))
        val acceptedFrameCenters = ArrayList<PointF2>(min(candidates.size, MAX_DETECTED_BALLS))

        for (c in candidates) {
            if (accepted.size >= MAX_DETECTED_BALLS) break

            val (refX, refY) = refinePeakSubpixel(acc, rw, rh, x0, y0, c.fx, c.fy)
            var overlaps = false
            for (prev in acceptedFrameCenters) {
                if (hypot((refX - prev.x).toDouble(), (refY - prev.y).toDouble()) < minCenterDist) {
                    overlaps = true
                    break
                }
            }
            if (overlaps) continue

            acceptedFrameCenters.add(PointF2(refX, refY))
            val cue = isLikelyCueBall(frame, refX.roundToInt(), refY.roundToInt(), ballR, hsv)
            accepted.add(
                DetectedBall(
                    center = PointF2(refX / sx, refY / sy),
                    confidence = c.votes,
                    isCueBall = cue
                )
            )
        }
        return accepted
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
        screenHeight: Int
    ): Pair<PointF2, Boolean> {
        if (frame.width < 64 || frame.height < 64 || screenWidth <= 0 || screenHeight <= 0) {
            return tapInScreen to false
        }

        val sx = frame.width.toFloat() / screenWidth.toFloat()
        val sy = frame.height.toFloat() / screenHeight.toFloat()
        val tapX = (tapInScreen.x * sx).roundToInt().coerceIn(2, frame.width - 3)
        val tapY = (tapInScreen.y * sy).roundToInt().coerceIn(2, frame.height - 3)

        val ballR = (tableInFrame.width * 0.0155f).coerceIn(4f, 36f)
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

        val acc = computeRadialVoteAccumulator(frame, x0, y0, rw, rh, ballR)

        // Find strongest non-felt circle peak within 1.9 * ballR of the tap
        val maxSearchR = ballR * 1.9f
        val minVotes = max(14f, ballR * 2.2f)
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

        val (refinedX, refinedY) = refinePeakSubpixel(acc, rw, rh, x0, y0, bestX, bestY)
        val outScreen = PointF2(refinedX / sx, refinedY / sy)
        return outScreen to true
    }

    private fun computeRadialVoteAccumulator(
        frame: ArgbFrame,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        ballR: Float
    ): FloatArray {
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

        // 3-channel max-contrast RGB Sobel + fixed-radius circular voting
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
                vote3x3(acc, rw, rh, (x + ux * ballR).roundToInt(), (y + uy * ballR).roundToInt())
                vote3x3(acc, rw, rh, (x - ux * ballR).roundToInt(), (y - uy * ballR).roundToInt())
            }
        }
        return acc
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

    private fun vote3x3(acc: FloatArray, w: Int, h: Int, cx: Int, cy: Int) {
        if (cx !in 1 until w - 1 || cy !in 1 until h - 1) return
        val i = cy * w + cx
        acc[i] += 2f
        acc[i - 1] += 1f
        acc[i + 1] += 1f
        acc[i - w] += 1f
        acc[i + w] += 1f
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
                if (!isFelt(frame.getPixel(x, y), felt, hsv)) {
                    nonFelt++
                }
            }
        }
        return total >= 7 && nonFelt >= 6
    }

    private fun isLikelyCueBall(
        frame: ArgbFrame,
        cx: Int,
        cy: Int,
        ballR: Float,
        hsv: FloatArray
    ): Boolean {
        // Sample out near the ball's rim (0.68 * ballR) so object balls with a white number circle
        // in the middle (like the 8-ball) are NOT misclassified as the cue ball.
        val r = max(2, (ballR * 0.68f).roundToInt())
        val d = max(1, (r * 0.7f).roundToInt())
        val offsets = arrayOf(
            0 to 0,
            r to 0, -r to 0, 0 to r, 0 to -r,
            d to d, -d to d, d to -d, -d to -d
        )
        var whiteCount = 0
        var total = 0
        for ((ox, oy) in offsets) {
            val x = cx + ox
            val y = cy + oy
            if (x in 0 until frame.width && y in 0 until frame.height) {
                total++
                rgbToHsv(frame.getPixel(x, y), hsv)
                if (hsv[1] <= 0.22f && hsv[2] >= 0.76f) {
                    whiteCount++
                }
            }
        }
        return total >= 8 && whiteCount >= 7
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
