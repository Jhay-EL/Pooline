package com.example.pooline.core

import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure deterministic 2D billiards geometry & physics engine (no Android UI dependencies):
 * - Pocket positions & nearest-pocket snapping with hysteresis
 * - Exact inset-cushion bank reflections (ball center bounces 1 radius inside the rail)
 * - Ghost-ball contact point & cut angle calculation
 * - Obstruction-free direct pocket routing (`bestClearPocket`)
 * - Automatic 1-rail clear bank fallback (`bestClearBankPocket`) when all direct pockets are blocked
 * - Post-impact 90° cue-ball tangent deflection & scratch-risk detection
 */
data class PointF2(val x: Float, val y: Float)

/** Table rectangle defined by (left, top, right, bottom). */
data class Rect4(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(1f)
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val center: PointF2 get() = PointF2(centerX, centerY)

    fun inset(margin: Float): Rect4 {
        val m = margin.coerceAtLeast(0f)
        val maxM = min(width, height) * 0.45f
        val safeM = min(m, maxM)
        return Rect4(left + safeM, top + safeM, right - safeM, bottom - safeM)
    }

    fun normalized(minWidth: Float = 120f, minHeight: Float = 80f): Rect4 {
        val l = min(left, right)
        var r = max(left, right)
        val t = min(top, bottom)
        var b = max(top, bottom)
        if (r - l < minWidth) r = l + minWidth
        if (b - t < minHeight) b = t + minHeight
        return Rect4(l, t, r, b)
    }

    fun contains(p: PointF2): Boolean =
        p.x in left..right && p.y in top..bottom
}

data class Segment(val start: PointF2, val end: PointF2)

data class BankPocketLine(
    val pocketIndex: Int, // 0..5
    val railHit: PointF2,
    val pocket: PointF2
)

enum class ShotBlockReason {
    CLEAR,
    OBSTRUCTED_BY_BALL,
    HITS_RAIL
}

data class DirectPocketLine(
    val pocketIndex: Int, // 0..5
    val entry: PointF2,
    val blockReason: ShotBlockReason = ShotBlockReason.CLEAR,
    val blockPoint: PointF2? = null
) {
    val isBlocked: Boolean get() = blockReason != ShotBlockReason.CLEAR
}

data class EvaluatedBankPocketLine(
    val bank: BankPocketLine,
    val entry: PointF2,
    val blockReason: ShotBlockReason = ShotBlockReason.CLEAR,
    val blockPoint: PointF2? = null
) {
    val isBlocked: Boolean get() = blockReason != ShotBlockReason.CLEAR
}

data class GhostShotInfo(
    val pocketIndex: Int, // 0..5
    val pocket: PointF2,
    val ghostBall: PointF2,
    val cutAngleDeg: Float,
    val totalLength: Float,
    val difficulty: String,
    val isClear: Boolean = true,
    val bankRailHit: PointF2? = null, // non-null when routed via a 1-rail clear bank shot
    val cueDeflectionEnd: PointF2? = null,
    val scratchRisk: Boolean = false
)

/**
 * Hysteresis state for snapping the final bank-shot endpoint onto a nearby pocket
 * without flickering.
 */
data class PocketSnapState(
    val active: Boolean = false,
    val endpoint: PointF2? = null
)

object PoolAimGeometry {

    private const val EPS = 1e-3f
    private const val SIDE_POCKET_MIN_ANGLE_DEG = 28f
    private const val BALL_CLEARANCE_FACTOR = 1.95f
    private const val SELF_BALL_IGNORE_FACTOR = 1.45f

    fun dist(a: PointF2, b: PointF2): Float = hypot(a.x - b.x, a.y - b.y)

    fun pocketCenters(rect: Rect4): List<PointF2> {
        val mid = (rect.left + rect.right) * 0.5f
        return listOf(
            PointF2(rect.left, rect.top),
            PointF2(mid, rect.top),
            PointF2(rect.right, rect.top),
            PointF2(rect.left, rect.bottom),
            PointF2(mid, rect.bottom),
            PointF2(rect.right, rect.bottom)
        )
    }

    /** Return the closest pocket center and its distance from [pt]. */
    fun nearestPocket(pt: PointF2, rect: Rect4): Pair<PointF2, Float> {
        val pockets = pocketCenters(rect)
        var best = pockets[0]
        var bestDist = dist(pt, best)
        for (i in 1 until pockets.size) {
            val d = dist(pt, pockets[i])
            if (d < bestDist) {
                bestDist = d
                best = pockets[i]
            }
        }
        return best to bestDist
    }

    fun clampToRect(pt: PointF2, rect: Rect4): PointF2 =
        PointF2(
            pt.x.coerceIn(rect.left, rect.right),
            pt.y.coerceIn(rect.top, rect.bottom)
        )

    /**
     * Trace a ray from [start] bouncing off the four rails of [rect] (optionally inset by
     * [ballRadius] so the ball center reflects accurately off the cushion plane).
     */
    fun bankSegments(
        start: PointF2,
        direction: PointF2,
        rect: Rect4,
        maxBanks: Int = 2,
        ballRadius: Float = 0f
    ): List<Segment> {
        var vx = direction.x
        var vy = direction.y
        if (!vx.isFinite() || !vy.isFinite() || (vx == 0f && vy == 0f)) {
            return emptyList()
        }
        val playRect = if (ballRadius > 0f) rect.inset(ballRadius) else rect
        val clampedStart = clampToRect(start, playRect)
        var cx = clampedStart.x
        var cy = clampedStart.y
        val segments = ArrayList<Segment>(maxBanks.coerceAtLeast(0))

        repeat(max(0, maxBanks)) {
            var bestT = Float.POSITIVE_INFINITY
            var bestAxis = 0 // 1 = x, 2 = y

            if (vx > 0f) {
                val t = (playRect.right - cx) / vx
                if (t > EPS && t < bestT) {
                    bestT = t
                    bestAxis = 1
                }
            } else if (vx < 0f) {
                val t = (playRect.left - cx) / vx
                if (t > EPS && t < bestT) {
                    bestT = t
                    bestAxis = 1
                }
            }

            if (vy > 0f) {
                val t = (playRect.bottom - cy) / vy
                if (t > EPS && t < bestT) {
                    bestT = t
                    bestAxis = 2
                }
            } else if (vy < 0f) {
                val t = (playRect.top - cy) / vy
                if (t > EPS && t < bestT) {
                    bestT = t
                    bestAxis = 2
                }
            }

            if (bestAxis == 0 || !bestT.isFinite()) return segments

            val hit = PointF2(cx + vx * bestT, cy + vy * bestT)
            segments.add(Segment(PointF2(cx, cy), hit))
            if (bestAxis == 1) {
                vx = -vx
            } else {
                vy = -vy
            }
            cx = hit.x
            cy = hit.y
        }
        return segments
    }

    /** Apply pocket lock-on hysteresis to the last bank segment. */
    fun applyPocketSnapHysteresis(
        segments: List<Segment>,
        rect: Rect4,
        pocketRadius: Float,
        prevState: PocketSnapState
    ): Pair<List<Segment>, PocketSnapState> {
        if (segments.isEmpty()) {
            return segments to PocketSnapState(active = false, endpoint = null)
        }
        val lockR = pocketRadius * 1.4f
        val unlockR = lockR * 2.2f
        val last = segments.last()
        val (nearest, dLast) = nearestPocket(last.end, rect)

        var active = prevState.active
        var snapEndpoint = prevState.endpoint
        val out = segments.toMutableList()

        if (active && snapEndpoint != null) {
            if (dist(last.end, snapEndpoint) <= unlockR) {
                out[out.lastIndex] = Segment(last.start, snapEndpoint)
            } else {
                active = false
                snapEndpoint = null
            }
        }
        if (!active && dLast <= lockR) {
            active = true
            snapEndpoint = nearest
            out[out.lastIndex] = Segment(last.start, nearest)
        }

        return out to PocketSnapState(active = active, endpoint = snapEndpoint)
    }

    fun pointsFinite(points: Sequence<PointF2>): Boolean =
        points.all { it.x.isFinite() && it.y.isFinite() }

    /** Unit vector pointing from [a] to [b], or (0, 0) if they coincide. */
    fun unit(a: PointF2, b: PointF2): PointF2 {
        val d = dist(a, b)
        return if (d < 1e-6f) PointF2(0f, 0f) else PointF2((b.x - a.x) / d, (b.y - a.y) / d)
    }

    /**
     * Where the cue ball must be at impact to send [obj] toward [target]:
     * exactly two ball radii behind [obj] along the target-to-object line.
     */
    fun ghostBall(obj: PointF2, target: PointF2, ballRadius: Float): PointF2 {
        val u = unit(obj, target)
        return PointF2(obj.x - u.x * 2f * ballRadius, obj.y - u.y * 2f * ballRadius)
    }

    /** Unsigned angle in degrees (0..180) between two vectors. */
    fun angleBetween(a: PointF2, b: PointF2): Float {
        val na = hypot(a.x, a.y)
        val nb = hypot(b.x, b.y)
        if (na < 1e-6f || nb < 1e-6f) return 0f
        val cosVal = ((a.x * b.x + a.y * b.y) / (na * nb)).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(cosVal.toDouble())).toFloat()
    }

    /** Cut angle in degrees: 0 is straight-in, 90 is an impossible full-thickness miss. */
    fun cutAngle(cue: PointF2, obj: PointF2, target: PointF2): Float =
        angleBetween(
            PointF2(obj.x - cue.x, obj.y - cue.y),
            PointF2(target.x - obj.x, target.y - obj.y)
        )

    /**
     * Pick the pocket with the smallest (easiest) cut angle for the object ball (no obstacles).
     */
    fun bestPocket(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        maxCut: Float = 80f
    ): Pair<Int, Float>? {
        var bestIdx = -1
        var bestAngle = Float.POSITIVE_INFINITY
        val pockets = pocketCenters(rect)
        for (i in pockets.indices) {
            val pocket = pockets[i]
            if (dist(obj, pocket) <= 2f * ballRadius) continue
            val angle = cutAngle(cue, obj, pocket)
            if (angle > maxCut) continue
            if (angle < bestAngle) {
                bestAngle = angle
                bestIdx = i
            }
        }
        return if (bestIdx >= 0) bestIdx to bestAngle else null
    }

    /** Minimum distance from point [p] to line segment [a]..[b]. */
    fun pointToSegmentDistance(p: PointF2, a: PointF2, b: PointF2): Float {
        val abx = b.x - a.x
        val aby = b.y - a.y
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-6f) return dist(p, a)
        val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = a.x + abx * t
        val cy = a.y + aby * t
        return hypot(p.x - cx, p.y - cy)
    }

    /**
     * Returns true if a ball traveling from [a] to [b] does not collide with any obstacle
     * in [obstacles] (swept-circle clearance >= [clearanceRadius]).
     */
    fun isPathClear(
        a: PointF2,
        b: PointF2,
        obstacles: List<PointF2>,
        clearanceRadius: Float
    ): Boolean {
        for (obs in obstacles) {
            if (pointToSegmentDistance(obs, a, b) < clearanceRadius) {
                return false
            }
        }
        return true
    }

    /**
     * Pick the easiest (smallest cut angle) direct pocket with NO obstacle balls blocking
     * either `cue -> ghostBall` or `obj -> pocket`, and whose ghost ball lies inside [rect].
     */
    fun bestClearPocket(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2>,
        maxCut: Float = 80f
    ): Pair<Int, Float>? {
        val otherBalls = filterOtherBalls(obstacles, cue, obj, ballRadius)
        val clearance = ballRadius * 2.05f
        val railMargin = ballRadius * 0.55f

        var bestIdx = -1
        var bestAngle = Float.POSITIVE_INFINITY
        val pockets = pocketCenters(rect)
        for (i in pockets.indices) {
            val pocket = pockets[i]
            if (dist(obj, pocket) <= 2f * ballRadius) continue
            val angle = cutAngle(cue, obj, pocket)
            if (angle > maxCut) continue

            val ghost = ghostBall(obj, pocket, ballRadius)
            if (ghost.x < rect.left + railMargin || ghost.x > rect.right - railMargin ||
                ghost.y < rect.top + railMargin || ghost.y > rect.bottom - railMargin
            ) {
                continue
            }

            if (!isPathClear(cue, ghost, otherBalls, clearance)) continue
            if (!isPathClear(obj, pocket, otherBalls, clearance)) continue

            if (angle < bestAngle) {
                bestAngle = angle
                bestIdx = i
            }
        }
        return if (bestIdx >= 0) bestIdx to bestAngle else null
    }

    /**
     * Exact ball-center entry gate midpoints for all 6 pockets (midpoint between each pocket's
     * two cushion jaw knuckles):
     * - 4 corner pockets (`P0, P2, P3, P5`): inset diagonally by `ballRadius` (`rect.inset(ballRadius)`)
     *   to sit dead-center in the 45° corner throat.
     * - 2 side pockets (`P1, P4`): centered right on the cushion jaw gate `(mid, rect.top)` and
     *   `(mid, rect.bottom)` (NOT inset inward into the felt, which would cause angled shots to
     *   overshoot into the far side-pocket jaw).
     */
    fun pocketEntryCenters(rect: Rect4, ballRadius: Float): List<PointF2> {
        val play = rect.inset(ballRadius)
        val mid = (rect.left + rect.right) * 0.5f
        return listOf(
            PointF2(play.left, play.top),
            PointF2(mid, rect.top),
            PointF2(play.right, play.top),
            PointF2(play.left, play.bottom),
            PointF2(mid, rect.bottom),
            PointF2(play.right, play.bottom)
        )
    }

    /**
     * Evaluate all 6 direct pocket lines from [ball] to the 6 pocket entry holes, flagging
     * any line that cannot make the pocket due to:
     * - another ball obstructing the swept path (`OBSTRUCTED_BY_BALL`)
     * - hitting a side-pocket jaw / rail at a shallow angle or clipping a middle-pocket jaw along the rail (`HITS_RAIL`)
     */
    fun evaluateDirectPocketLines(
        ball: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2> = emptyList()
    ): List<DirectPocketLine> {
        val entries = pocketEntryCenters(rect, ballRadius)
        val otherBalls = obstacles.filter { dist(it, ball) > ballRadius * SELF_BALL_IGNORE_FACTOR }
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val out = ArrayList<DirectPocketLine>(entries.size)

        for (i in entries.indices) {
            val entry = entries[i]

            // 1. Check ball obstructions first (closest blocker along the shot ray)
            val blocker = findFirstBlockingBall(ball, entry, otherBalls, clearance)
            if (blocker != null) {
                out.add(
                    DirectPocketLine(
                        pocketIndex = i,
                        entry = entry,
                        blockReason = ShotBlockReason.OBSTRUCTED_BY_BALL,
                        blockPoint = blocker
                    )
                )
                continue
            }

            // 2. Check rail / pocket-jaw collision
            val railBlock = findRailBlockPoint(ball, entry, i, entries, ballRadius)
            if (railBlock != null) {
                out.add(
                    DirectPocketLine(
                        pocketIndex = i,
                        entry = entry,
                        blockReason = ShotBlockReason.HITS_RAIL,
                        blockPoint = railBlock
                    )
                )
                continue
            }

            out.add(DirectPocketLine(pocketIndex = i, entry = entry, blockReason = ShotBlockReason.CLEAR))
        }
        return out
    }

    /**
     * Evaluate all 1-rail bank pocket lines from [ball] to the pocket entry holes, flagging
     * any bank line that hits a pocket mouth on the bounce rail, enters a side pocket at an
     * unmakeable shallow angle, or is obstructed by another ball on either leg.
     */
    fun evaluateBankPocketLines(
        ball: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2> = emptyList()
    ): List<EvaluatedBankPocketLine> {
        val entries = pocketEntryCenters(rect, ballRadius)
        val pockets = pocketCenters(rect)
        val banks = bankPocketLines(ball, rect, ballRadius)
        val otherBalls = obstacles.filter { dist(it, ball) > ballRadius * SELF_BALL_IGNORE_FACTOR }
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val out = ArrayList<EvaluatedBankPocketLine>(banks.size)

        for (b in banks) {
            val entry = entries[b.pocketIndex]

            // Leg 1: ball -> railHit ball obstruction
            val leg1Blocker = findFirstBlockingBall(ball, b.railHit, otherBalls, clearance)
            if (leg1Blocker != null) {
                out.add(EvaluatedBankPocketLine(b, entry, ShotBlockReason.OBSTRUCTED_BY_BALL, leg1Blocker))
                continue
            }

            // Bounce point lands in a pocket mouth (won't bounce off flat cushion)
            val hitsPocketMouth = pockets.any { dist(b.railHit, it) < ballRadius * 2.15f }
            if (hitsPocketMouth) {
                out.add(EvaluatedBankPocketLine(b, entry, ShotBlockReason.HITS_RAIL, b.railHit))
                continue
            }

            // Leg 2: railHit -> entry ball obstruction
            val leg2Blocker = findFirstBlockingBall(b.railHit, entry, otherBalls, clearance)
            if (leg2Blocker != null) {
                out.add(EvaluatedBankPocketLine(b, entry, ShotBlockReason.OBSTRUCTED_BY_BALL, leg2Blocker))
                continue
            }

            // Leg 2: side-pocket jaw angle / rail clip check
            val railBlock = findRailBlockPoint(b.railHit, entry, b.pocketIndex, entries, ballRadius)
            if (railBlock != null) {
                out.add(EvaluatedBankPocketLine(b, entry, ShotBlockReason.HITS_RAIL, railBlock))
                continue
            }

            out.add(EvaluatedBankPocketLine(b, entry, ShotBlockReason.CLEAR))
        }
        return out
    }

    private fun findFirstBlockingBall(
        start: PointF2,
        end: PointF2,
        obstacles: List<PointF2>,
        clearance: Float
    ): PointF2? {
        val abx = end.x - start.x
        val aby = end.y - start.y
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-4f) return null

        var bestT = Float.POSITIVE_INFINITY
        var bestObs: PointF2? = null
        for (obs in obstacles) {
            val rawT = ((obs.x - start.x) * abx + (obs.y - start.y) * aby) / lenSq
            if (rawT <= 0.02f || rawT > 1.04f) continue
            val t = rawT.coerceIn(0f, 1f)
            val cx = start.x + abx * t
            val cy = start.y + aby * t
            if (hypot(obs.x - cx, obs.y - cy) < clearance && rawT < bestT) {
                bestT = rawT
                bestObs = obs
            }
        }
        return bestObs
    }

    /**
     * Checks whether a straight shot from [start] to pocket [entry] will hit a cushion rail
     * or pocket jaw before dropping cleanly into the pocket.
     */
    private fun findRailBlockPoint(
        start: PointF2,
        entry: PointF2,
        pocketIndex: Int,
        entries: List<PointF2>,
        ballRadius: Float
    ): PointF2? {
        val dx = entry.x - start.x
        val dy = entry.y - start.y
        val segLen = hypot(dx, dy)
        if (segLen <= ballRadius * 2.2f) return null

        // 1. Side pockets (P1 top-middle, P4 bottom-middle): shallow approach clips the near/far jaw
        if (pocketIndex == 1 || pocketIndex == 4) {
            val angleFromRailDeg = Math.toDegrees(
                kotlin.math.atan2(kotlin.math.abs(dy).toDouble(), kotlin.math.abs(dx).toDouble())
            ).toFloat()
            if (angleFromRailDeg < SIDE_POCKET_MIN_ANGLE_DEG) {
                val jawSign = if (start.x < entry.x) -1f else 1f
                return PointF2(entry.x + jawSign * ballRadius * 1.5f, entry.y)
            }
            return null
        }

        // 2. Corner pockets (P0, P2, P3, P5): check if a rail-frozen shot rolls across the
        //    intermediate side-pocket opening on the same long rail (clips the middle jaw)
        val sameRailSideIdx = if (pocketIndex == 0 || pocketIndex == 2) 1 else 4
        val sideEntry = entries[sameRailSideIdx]
        val crossesMidX = (start.x < sideEntry.x - ballRadius * 1.5f && entry.x > sideEntry.x) ||
            (start.x > sideEntry.x + ballRadius * 1.5f && entry.x < sideEntry.x)
        if (crossesMidX && pointToSegmentDistance(sideEntry, start, entry) < ballRadius * 1.12f) {
            return sideEntry
        }

        return null
    }

    /**
     * Compute exact 1-rail bank shot lines from [ball] off the opposite inset cushions into pockets:
     * - Top rail -> bottom pockets (P4, P5, P6)
     * - Bottom rail -> top pockets (P1, P2, P3)
     * - Left rail -> right corner pockets (P3, P6)
     * - Right rail -> left corner pockets (P1, P4)
     */
    fun bankPocketLines(
        ball: PointF2,
        rect: Rect4,
        ballRadius: Float
    ): List<BankPocketLine> {
        val play = rect.inset(ballRadius)
        val clampedBall = clampToRect(ball, play)
        val entries = pocketEntryCenters(rect, ballRadius)
        val pockets = pocketCenters(rect)
        // Pairs of (pocketIndex, railId): 0=top, 1=bottom, 2=left, 3=right
        val bankSpecs = listOf(
            3 to 0, 4 to 0, 5 to 0, // bottom pockets off top rail
            0 to 1, 1 to 1, 2 to 1, // top pockets off bottom rail
            2 to 2, 5 to 2,         // right corners off left rail
            0 to 3, 3 to 3          // left corners off right rail
        )
        val out = ArrayList<BankPocketLine>(bankSpecs.size)
        for ((pocketIdx, railId) in bankSpecs) {
            val entry = entries[pocketIdx]
            val mirrored = when (railId) {
                0 -> PointF2(entry.x, 2f * play.top - entry.y)
                1 -> PointF2(entry.x, 2f * play.bottom - entry.y)
                2 -> PointF2(2f * play.left - entry.x, entry.y)
                else -> PointF2(2f * play.right - entry.x, entry.y)
            }
            val railHit = intersectRail(clampedBall, mirrored, play, railId) ?: continue
            if (dist(clampedBall, railHit) < ballRadius * 1.5f || dist(railHit, entry) < ballRadius * 2.5f) {
                continue
            }
            // Extend visual endpoint cleanly to the pocket center while keeping railHit exact
            out.add(BankPocketLine(pocketIndex = pocketIdx, railHit = railHit, pocket = pockets[pocketIdx]))
        }
        return out
    }

    /**
     * Automatic 1-rail clear bank fallback: mirrors each pocket across the 4 inset rails
     * to find the easiest unobstructed 1-rail bank (`cue -> ghost`, `obj -> railHit`, `railHit -> pocket`).
     */
    fun bestClearBankPocket(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2>,
        maxCut: Float = 72f
    ): Triple<Int, PointF2, Float>? {
        val otherBalls = filterOtherBalls(obstacles, cue, obj, ballRadius)
        val clearance = ballRadius * 2.05f
        val play = rect.inset(ballRadius)
        val pockets = pocketCenters(rect)

        var best: Triple<Int, PointF2, Float>? = null

        for (i in pockets.indices) {
            val pocket = pockets[i]
            // Mirror pocket across all 4 inset cushion planes
            val mirrors = listOf(
                PointF2(pocket.x, 2f * play.top - pocket.y) to 0,    // top rail
                PointF2(pocket.x, 2f * play.bottom - pocket.y) to 1, // bottom rail
                PointF2(2f * play.left - pocket.x, pocket.y) to 2,   // left rail
                PointF2(2f * play.right - pocket.x, pocket.y) to 3   // right rail
            )
            for ((mirrored, railId) in mirrors) {
                val railHit = intersectRail(obj, mirrored, play, railId) ?: continue
                // Skip degenerate bounces right inside a pocket mouth
                if (dist(railHit, pocket) < ballRadius * 3f || dist(obj, railHit) < ballRadius * 2f) continue

                val angle = cutAngle(cue, obj, railHit)
                if (angle > maxCut) continue

                val ghost = ghostBall(obj, railHit, ballRadius)
                if (!play.contains(ghost)) continue

                if (!isPathClear(cue, ghost, otherBalls, clearance)) continue
                if (!isPathClear(obj, railHit, otherBalls, clearance)) continue
                if (!isPathClear(railHit, pocket, otherBalls, clearance)) continue

                if (best == null || angle < best.third) {
                    best = Triple(i, railHit, angle)
                }
            }
        }
        return best
    }

    private fun intersectRail(obj: PointF2, mirrored: PointF2, play: Rect4, railId: Int): PointF2? {
        val dx = mirrored.x - obj.x
        val dy = mirrored.y - obj.y
        return when (railId) {
            0 -> {
                if (dy >= -EPS) return null
                val t = (play.top - obj.y) / dy
                if (t <= EPS || t >= 1f) return null
                val x = obj.x + dx * t
                if (x in play.left..play.right) PointF2(x, play.top) else null
            }
            1 -> {
                if (dy <= EPS) return null
                val t = (play.bottom - obj.y) / dy
                if (t <= EPS || t >= 1f) return null
                val x = obj.x + dx * t
                if (x in play.left..play.right) PointF2(x, play.bottom) else null
            }
            2 -> {
                if (dx >= -EPS) return null
                val t = (play.left - obj.x) / dx
                if (t <= EPS || t >= 1f) return null
                val y = obj.y + dy * t
                if (y in play.top..play.bottom) PointF2(play.left, y) else null
            }
            else -> {
                if (dx <= EPS) return null
                val t = (play.right - obj.x) / dx
                if (t <= EPS || t >= 1f) return null
                val y = obj.y + dy * t
                if (y in play.top..play.bottom) PointF2(play.right, y) else null
            }
        }
    }

    /**
     * Compute cue-ball post-impact 90° tangent deflection line from [ghost] and flag
     * whether it heads into a pocket (scratch risk).
     */
    fun computeCueDeflection(
        cue: PointF2,
        obj: PointF2,
        ghost: PointF2,
        shotTarget: PointF2,
        rect: Rect4,
        ballRadius: Float
    ): Pair<PointF2?, Boolean> {
        val aimDir = unit(cue, ghost)
        val objDir = unit(obj, shotTarget)
        if ((aimDir.x == 0f && aimDir.y == 0f) || (objDir.x == 0f && objDir.y == 0f)) {
            return null to false
        }
        // Tangent is aimDir minus its projection along objDir (90° stun line)
        val proj = aimDir.x * objDir.x + aimDir.y * objDir.y
        val tx = aimDir.x - objDir.x * proj
        val ty = aimDir.y - objDir.y * proj
        val tLen = hypot(tx, ty)
        if (tLen < 0.08f) {
            // Nearly dead-straight shot -> cue ball stops near ghost ball
            return null to false
        }
        val tangentDir = PointF2(tx / tLen, ty / tLen)
        val seg = bankSegments(ghost, tangentDir, rect, maxBanks = 1, ballRadius = ballRadius).firstOrNull()
            ?: return null to false

        // Limit preview length to 42% of table width so it stays clean
        val maxLen = rect.width * 0.42f
        val segLen = dist(seg.start, seg.end)
        val endPt = if (segLen > maxLen) {
            PointF2(seg.start.x + tangentDir.x * maxLen, seg.start.y + tangentDir.y * maxLen)
        } else {
            seg.end
        }
        val (_, dPocket) = nearestPocket(seg.end, rect)
        val scratch = segLen <= maxLen * 1.15f && dPocket <= ballRadius * 2.5f
        return endPt to scratch
    }

    /**
     * Compute full ghost-ball + cut-angle + difficulty + deflection readout for `cue -> obj`:
     * 1. Finds the easiest obstruction-free direct pocket (`bestClearPocket`).
     * 2. If all direct pockets are blocked by obstacles, falls back to an obstruction-free
     *    1-rail bank shot (`bestClearBankPocket`).
     */
    fun computeGhostShot(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2> = emptyList(),
        maxCut: Float = 80f
    ): GhostShotInfo? {
        if (dist(cue, obj) < 1f) return null

        val direct = bestClearPocket(cue, obj, rect, ballRadius, obstacles, maxCut)
        if (direct != null) {
            val (idx, angle) = direct
            val pocket = pocketCenters(rect)[idx]
            val ghost = ghostBall(obj, pocket, ballRadius)
            val totalLen = dist(cue, obj) + dist(obj, pocket)
            val diff = difficulty(angle, totalLen, rect.width)
            val (deflectEnd, scratch) = computeCueDeflection(cue, obj, ghost, pocket, rect, ballRadius)
            return GhostShotInfo(
                pocketIndex = idx,
                pocket = pocket,
                ghostBall = ghost,
                cutAngleDeg = angle,
                totalLength = totalLen,
                difficulty = diff,
                isClear = true,
                bankRailHit = null,
                cueDeflectionEnd = deflectEnd,
                scratchRisk = scratch
            )
        }

        // Fallback: check unobstructed 1-rail bank shots
        val bank = bestClearBankPocket(cue, obj, rect, ballRadius, obstacles)
        if (bank != null) {
            val (idx, railHit, angle) = bank
            val pocket = pocketCenters(rect)[idx]
            val ghost = ghostBall(obj, railHit, ballRadius)
            val totalLen = dist(cue, obj) + dist(obj, railHit) + dist(railHit, pocket)
            val diff = difficulty(angle + 15f, totalLen, rect.width)
            val (deflectEnd, scratch) = computeCueDeflection(cue, obj, ghost, railHit, rect, ballRadius)
            return GhostShotInfo(
                pocketIndex = idx,
                pocket = pocket,
                ghostBall = ghost,
                cutAngleDeg = angle,
                totalLength = totalLen,
                difficulty = diff,
                isClear = true,
                bankRailHit = railHit,
                cueDeflectionEnd = deflectEnd,
                scratchRisk = scratch
            )
        }

        return null
    }

    private fun filterOtherBalls(
        obstacles: List<PointF2>,
        cue: PointF2,
        obj: PointF2,
        ballRadius: Float
    ): List<PointF2> = obstacles.filter {
        dist(it, cue) > ballRadius * 2.1f && dist(it, obj) > ballRadius * 2.1f
    }

    fun pathLength(segments: List<Segment>): Float {
        var total = 0f
        for (seg in segments) {
            total += dist(seg.start, seg.end)
        }
        return total
    }

    /** Rough shot difficulty label from cut angle (70%) and travel distance (30%). */
    fun difficulty(angle: Float, length: Float, tableWidth: Float): String {
        val score = (angle / 90f) * 0.7f + (min(length / max(tableWidth, 1f), 1.5f) / 1.5f) * 0.3f
        return when {
            score < 0.22f -> "Easy"
            score < 0.45f -> "Medium"
            score < 0.70f -> "Hard"
            else -> "Very hard"
        }
    }
}
