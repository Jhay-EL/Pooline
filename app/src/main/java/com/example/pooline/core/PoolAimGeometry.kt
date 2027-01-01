package com.example.pooline.core

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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
    val blockPoint: PointF2? = null,
    val blockingBallCenter: PointF2? = null,
    val isTightSqueeze: Boolean = false,
    val tightBallCenter: PointF2? = null,
    val cutAngleDeg: Float? = null,
    val ghostBall: PointF2? = null,
    val cueBlocked: Boolean = false,
    val cueBlockPoint: PointF2? = null,
    val cueBlockingBallCenter: PointF2? = null
) {
    val isBlocked: Boolean get() = blockReason != ShotBlockReason.CLEAR
    val isPlayableWithCue: Boolean
        get() = !isBlocked && !cueBlocked &&
            (cutAngleDeg == null || cutAngleDeg <= PoolAimGeometry.MAX_PLAYABLE_CUT_DEG)
}

data class EvaluatedBankPocketLine(
    val bank: BankPocketLine,
    val entry: PointF2,
    val blockReason: ShotBlockReason = ShotBlockReason.CLEAR,
    val blockPoint: PointF2? = null,
    val blockingBallCenter: PointF2? = null,
    val isTightSqueeze: Boolean = false,
    val tightBallCenter: PointF2? = null,
    val cutAngleDeg: Float? = null,
    val ghostBall: PointF2? = null,
    val cueBlocked: Boolean = false
) {
    val isBlocked: Boolean get() = blockReason != ShotBlockReason.CLEAR
    val isPlayableWithCue: Boolean
        get() = !isBlocked && !cueBlocked &&
            (cutAngleDeg == null || cutAngleDeg <= PoolAimGeometry.MAX_BANK_CUT_DEG)
}

data class CombinationShotInfo(
    val firstBall: PointF2,
    val targetBall: PointF2,
    val pocketIndex: Int, // 0..5
    val pocketEntry: PointF2,
    val firstGhostBall: PointF2,
    val secondGhostBall: PointF2,
    val firstCutDeg: Float,
    val secondCutDeg: Float,
    val totalLength: Float,
    val isTightSqueeze: Boolean = false,
    val isIncoming: Boolean = false,
    val cueDeflectionEnd: PointF2? = null,
    val scratchRisk: Boolean = false
) {
    val difficultyScore: Float
        get() = firstCutDeg + secondCutDeg * 1.35f + totalLength * 0.02f
}

enum class BallShotAvailability {
    DIRECT,
    COMBO_OR_BANK,
    NONE
}

data class KickShotInfo(
    val pocketIndex: Int,
    val pocketEntry: PointF2,
    val ghostBall: PointF2,
    val railHit: PointF2,
    val cutAngleDeg: Float,
    val totalLength: Float
)

data class GhostShotInfo(
    val pocketIndex: Int, // 0..5
    val pocket: PointF2,
    val ghostBall: PointF2,
    val cutAngleDeg: Float,
    val totalLength: Float,
    val difficulty: String,
    val isClear: Boolean = true,
    val bankRailHit: PointF2? = null, // non-null when routed via a 1-rail clear bank shot
    val kickRailHit: PointF2? = null, // non-null when cue ball kicks off 1 rail to reach ghost ball
    val combination: CombinationShotInfo? = null, // non-null when routed via a 2-ball legal combination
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
    const val MAX_PLAYABLE_CUT_DEG = 78f
    const val MAX_BANK_CUT_DEG = 72f
    const val MAX_COMBO_FIRST_CUT_DEG = 68f
    const val MAX_COMBO_SECOND_CUT_DEG = 58f
    private const val SIDE_POCKET_JAW_HALF_RADII = 2.05f
    private const val CORNER_POCKET_JAW_OFFSET_RADII = 2.50f
    private const val SIDE_JAW_BOUNCE_EXCL_RADII = SIDE_POCKET_JAW_HALF_RADII + 0.15f
    private const val CORNER_JAW_BOUNCE_EXCL_RADII = CORNER_POCKET_JAW_OFFSET_RADII + 0.15f
    private const val BALL_CLEARANCE_FACTOR = 2.00f
    private const val BALL_TIGHT_FACTOR = 2.28f
    private const val SELF_BALL_IGNORE_FACTOR = 1.45f

    private data class BallCollisionHit(
        val impactPoint: PointF2,
        val blockerCenter: PointF2
    )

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
        // Keep rail-frozen / near-rail start points exact when shooting away from that rail
        // (avoids an artificial angle kink between the drawn first leg and the reflected leg).
        var cx = start.x.coerceIn(rect.left, rect.right)
        var cy = start.y.coerceIn(rect.top, rect.bottom)
        if (cx < playRect.left && vx <= 0f) cx = playRect.left
        if (cx > playRect.right && vx >= 0f) cx = playRect.right
        if (cy < playRect.top && vy <= 0f) cy = playRect.top
        if (cy > playRect.bottom && vy >= 0f) cy = playRect.bottom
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
     * Exact physical cut angle between the cue ball's impact vector (`cue -> ghostBall`) and the
     * object ball's line (`obj -> target`). Remains exact at close range (`3R..6R`) and guarantees
     * `<= 90°` iff the cue ball approaches `ghostBall` from the playable hemisphere without first
     * clipping `obj`.
     */
    fun trueCutAngle(cue: PointF2, obj: PointF2, target: PointF2, ballRadius: Float): Float {
        val gb = ghostBall(obj, target, ballRadius)
        if (dist(cue, gb) < 1e-3f) return cutAngle(cue, obj, target)
        return angleBetween(
            PointF2(gb.x - cue.x, gb.y - cue.y),
            PointF2(target.x - obj.x, target.y - obj.y)
        )
    }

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
     * either `cue -> ghostBall` or `obj -> pocketEntry`, clear of pocket jaws, and whose ghost ball
     * lies inside the playable cushion plane.
     */
    fun bestClearPocket(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2>,
        maxCut: Float = MAX_PLAYABLE_CUT_DEG
    ): Pair<Int, Float>? {
        val otherBalls = filterOtherBalls(obstacles, cue, obj, ballRadius)
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val railMargin = ballRadius * 0.55f
        val entries = pocketEntryCenters(rect, ballRadius)

        var bestIdx = -1
        var bestAngle = Float.POSITIVE_INFINITY
        for (i in entries.indices) {
            val entry = entries[i]
            if (dist(obj, entry) <= 2f * ballRadius) continue
            val angle = trueCutAngle(cue, obj, entry, ballRadius)
            if (angle > maxCut) continue

            val ghost = ghostBall(obj, entry, ballRadius)
            if (ghost.x < rect.left + railMargin || ghost.x > rect.right - railMargin ||
                ghost.y < rect.top + railMargin || ghost.y > rect.bottom - railMargin
            ) {
                continue
            }

            if (findRailBlockPoint(obj, entry, i, entries, rect, ballRadius) != null) continue
            if (!isPathClear(cue, ghost, otherBalls, clearance)) continue
            if (!isPathClear(obj, entry, otherBalls, clearance)) continue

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
     * Returns the two cushion jaw-knuckle coordinates flanking pocket [pocketIndex].
     */
    fun pocketJawKnuckles(rect: Rect4, ballRadius: Float, pocketIndex: Int): Pair<PointF2, PointF2> {
        val sideHalf = ballRadius * SIDE_POCKET_JAW_HALF_RADII
        val cornerOff = ballRadius * CORNER_POCKET_JAW_OFFSET_RADII
        val mid = (rect.left + rect.right) * 0.5f
        return when (pocketIndex) {
            0 -> PointF2(rect.left + cornerOff, rect.top) to PointF2(rect.left, rect.top + cornerOff)
            1 -> PointF2(mid - sideHalf, rect.top) to PointF2(mid + sideHalf, rect.top)
            2 -> PointF2(rect.right - cornerOff, rect.top) to PointF2(rect.right, rect.top + cornerOff)
            3 -> PointF2(rect.left + cornerOff, rect.bottom) to PointF2(rect.left, rect.bottom - cornerOff)
            4 -> PointF2(mid - sideHalf, rect.bottom) to PointF2(mid + sideHalf, rect.bottom)
            else -> PointF2(rect.right - cornerOff, rect.bottom) to PointF2(rect.right, rect.bottom - cornerOff)
        }
    }

    /**
     * Computes the extreme left/right clear target points inside pocket [pocketIndex]'s mouth
     * that still clear both cushion jaw knuckles by at least [ballRadius] when shooting from [start].
     * Returns null when the pocket mouth is too narrow from this approach angle.
     */
    fun pocketAcceptanceBounds(
        start: PointF2,
        pocketIndex: Int,
        rect: Rect4,
        ballRadius: Float
    ): Pair<PointF2, PointF2>? {
        val (jawA, jawB) = pocketJawKnuckles(rect, ballRadius, pocketIndex)
        val abx = jawB.x - jawA.x
        val aby = jawB.y - jawA.y
        val mouthWidth = hypot(abx, aby)
        if (mouthWidth <= ballRadius * 2.05f) return null

        val ux = abx / mouthWidth
        val uy = aby / mouthWidth

        // Project ball-center clearance inward from each jaw along the mouth chord
        // Adjusted for approach obliqueness: required chord margin = ballRadius / sin(approachAngle)
        val entry = pocketEntryCenters(rect, ballRadius)[pocketIndex]
        val shotDir = unit(start, entry)
        val sinAngle = abs(shotDir.x * uy - shotDir.y * ux).coerceAtLeast(0.05f)
        val marginAlongChord = ballRadius / sinAngle
        if (marginAlongChord * 2f >= mouthWidth) return null

        val leftPt = PointF2(jawA.x + ux * marginAlongChord, jawA.y + uy * marginAlongChord)
        val rightPt = PointF2(jawB.x - ux * marginAlongChord, jawB.y - uy * marginAlongChord)
        return leftPt to rightPt
    }

    /**
     * Evaluate all 6 direct pocket lines from [ball] to the 6 pocket entry holes, flagging
     * any line that cannot make the pocket due to:
     * - another ball obstructing the swept path (`OBSTRUCTED_BY_BALL`, stopping at exact contact point)
     * - hitting a pocket jaw knuckle or clipping an intermediate side-pocket jaw (`HITS_RAIL`)
     * - narrow clearance (`isTightSqueeze` for 2.00R..2.28R)
     * - when [cueBall] is provided: cut angle, ghost ball contact point, and cue-ball path obstruction
     */
    fun evaluateDirectPocketLines(
        ball: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2> = emptyList(),
        cueBall: PointF2? = null
    ): List<DirectPocketLine> {
        val entries = pocketEntryCenters(rect, ballRadius)
        val validCue = cueBall?.takeIf { dist(it, ball) > ballRadius * SELF_BALL_IGNORE_FACTOR }
        val otherBalls = obstacles.filter { dist(it, ball) > ballRadius * SELF_BALL_IGNORE_FACTOR }
        val otherForCue = if (validCue != null) {
            filterOtherBalls(obstacles, validCue, ball, ballRadius)
        } else {
            otherBalls
        }
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val tightClearance = ballRadius * BALL_TIGHT_FACTOR
        val railMargin = ballRadius * 0.55f
        val out = ArrayList<DirectPocketLine>(entries.size)

        for (i in entries.indices) {
            val entry = entries[i]
            val cutDeg = validCue?.let { trueCutAngle(it, ball, entry, ballRadius) }
            val ghost = if (validCue != null && cutDeg != null && cutDeg <= MAX_PLAYABLE_CUT_DEG) {
                ghostBall(ball, entry, ballRadius)
            } else {
                null
            }

            var cueBlocked = false
            var cueBlockPt: PointF2? = null
            var cueBlockerCenter: PointF2? = null
            if (validCue != null && ghost != null) {
                val ghostOutOfBounds = ghost.x < rect.left + railMargin || ghost.x > rect.right - railMargin ||
                    ghost.y < rect.top + railMargin || ghost.y > rect.bottom - railMargin
                if (ghostOutOfBounds) {
                    cueBlocked = true
                    cueBlockPt = ghost
                } else {
                    val cueHit = findFirstBlockingBallHit(validCue, ghost, otherForCue, clearance)
                    if (cueHit != null) {
                        cueBlocked = true
                        cueBlockPt = cueHit.impactPoint
                        cueBlockerCenter = cueHit.blockerCenter
                    }
                }
            }

            // 1. Check ball obstructions along object -> pocket
            val blocker = findFirstBlockingBallHit(ball, entry, otherBalls, clearance)
            if (blocker != null) {
                out.add(
                    DirectPocketLine(
                        pocketIndex = i,
                        entry = entry,
                        blockReason = ShotBlockReason.OBSTRUCTED_BY_BALL,
                        blockPoint = blocker.impactPoint,
                        blockingBallCenter = blocker.blockerCenter,
                        cutAngleDeg = cutDeg,
                        ghostBall = ghost,
                        cueBlocked = cueBlocked,
                        cueBlockPoint = cueBlockPt,
                        cueBlockingBallCenter = cueBlockerCenter
                    )
                )
                continue
            }

            // 2. Check pocket-jaw / rail collision
            val railBlock = findRailBlockPoint(ball, entry, i, entries, rect, ballRadius)
            if (railBlock != null) {
                out.add(
                    DirectPocketLine(
                        pocketIndex = i,
                        entry = entry,
                        blockReason = ShotBlockReason.HITS_RAIL,
                        blockPoint = railBlock,
                        cutAngleDeg = cutDeg,
                        ghostBall = ghost,
                        cueBlocked = cueBlocked,
                        cueBlockPoint = cueBlockPt,
                        cueBlockingBallCenter = cueBlockerCenter
                    )
                )
                continue
            }

            // 3. Check tight squeeze (clear, but within 2.00R..2.28R of another ball)
            val tightObj = findTightSqueezeBall(ball, entry, otherBalls, clearance, tightClearance)
            val tightCue = if (validCue != null && ghost != null && !cueBlocked) {
                findTightSqueezeBall(validCue, ghost, otherForCue, clearance, tightClearance)
            } else {
                null
            }
            val tightBall = tightObj ?: tightCue

            out.add(
                DirectPocketLine(
                    pocketIndex = i,
                    entry = entry,
                    blockReason = ShotBlockReason.CLEAR,
                    isTightSqueeze = tightBall != null,
                    tightBallCenter = tightBall,
                    cutAngleDeg = cutDeg,
                    ghostBall = ghost,
                    cueBlocked = cueBlocked,
                    cueBlockPoint = cueBlockPt,
                    cueBlockingBallCenter = cueBlockerCenter
                )
            )
        }
        return out
    }

    /**
     * Evaluate all 1-rail bank pocket lines from [ball] to the pocket entry holes, flagging
     * any bank line that hits a pocket mouth on the bounce rail, clips a pocket jaw, or is
     * obstructed by another ball on either leg (plus optional cue-ball cut/obstruction check).
     */
    fun evaluateBankPocketLines(
        ball: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2> = emptyList(),
        cueBall: PointF2? = null,
        includeShortRailSideBanks: Boolean = true
    ): List<EvaluatedBankPocketLine> {
        val entries = pocketEntryCenters(rect, ballRadius)
        val banks = if (includeShortRailSideBanks) {
            allRailBankPocketLines(ball, rect, ballRadius)
        } else {
            bankPocketLines(ball, rect, ballRadius)
        }
        val validCue = cueBall?.takeIf { dist(it, ball) > ballRadius * SELF_BALL_IGNORE_FACTOR }
        val otherBalls = obstacles.filter { dist(it, ball) > ballRadius * SELF_BALL_IGNORE_FACTOR }
        val otherForCue = if (validCue != null) {
            filterOtherBalls(obstacles, validCue, ball, ballRadius)
        } else {
            otherBalls
        }
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val tightClearance = ballRadius * BALL_TIGHT_FACTOR
        val play = rect.inset(ballRadius * 0.55f)
        val out = ArrayList<EvaluatedBankPocketLine>(banks.size)

        for (b in banks) {
            val entry = entries[b.pocketIndex]
            val cutDeg = validCue?.let { trueCutAngle(it, ball, b.railHit, ballRadius) }
            val ghost = if (validCue != null && cutDeg != null && cutDeg <= MAX_BANK_CUT_DEG) {
                ghostBall(ball, b.railHit, ballRadius)
            } else {
                null
            }
            val cueBlocked = if (validCue != null && ghost != null) {
                !play.contains(ghost) || findFirstBlockingBallHit(validCue, ghost, otherForCue, clearance) != null
            } else {
                false
            }

            // Leg 1: ball -> railHit ball obstruction
            val leg1Blocker = findFirstBlockingBallHit(ball, b.railHit, otherBalls, clearance)
            if (leg1Blocker != null) {
                out.add(
                    EvaluatedBankPocketLine(
                        bank = b,
                        entry = entry,
                        blockReason = ShotBlockReason.OBSTRUCTED_BY_BALL,
                        blockPoint = leg1Blocker.impactPoint,
                        blockingBallCenter = leg1Blocker.blockerCenter,
                        cutAngleDeg = cutDeg,
                        ghostBall = ghost,
                        cueBlocked = cueBlocked
                    )
                )
                continue
            }

            // Bounce point lands inside a pocket mouth or on a curved/beveled jaw knuckle
            val hitsPocketMouth = hitsRailPocketJaw(b.railHit, rect, ballRadius)
            if (hitsPocketMouth) {
                out.add(
                    EvaluatedBankPocketLine(
                        bank = b,
                        entry = entry,
                        blockReason = ShotBlockReason.HITS_RAIL,
                        blockPoint = b.railHit,
                        cutAngleDeg = cutDeg,
                        ghostBall = ghost,
                        cueBlocked = cueBlocked
                    )
                )
                continue
            }

            // Leg 2: railHit -> entry ball obstruction
            val leg2Blocker = findFirstBlockingBallHit(b.railHit, entry, otherBalls, clearance)
            if (leg2Blocker != null) {
                out.add(
                    EvaluatedBankPocketLine(
                        bank = b,
                        entry = entry,
                        blockReason = ShotBlockReason.OBSTRUCTED_BY_BALL,
                        blockPoint = leg2Blocker.impactPoint,
                        blockingBallCenter = leg2Blocker.blockerCenter,
                        cutAngleDeg = cutDeg,
                        ghostBall = ghost,
                        cueBlocked = cueBlocked
                    )
                )
                continue
            }

            // Leg 2: pocket-jaw / rail clip check
            val railBlock = findRailBlockPoint(b.railHit, entry, b.pocketIndex, entries, rect, ballRadius)
            if (railBlock != null) {
                out.add(
                    EvaluatedBankPocketLine(
                        bank = b,
                        entry = entry,
                        blockReason = ShotBlockReason.HITS_RAIL,
                        blockPoint = railBlock,
                        cutAngleDeg = cutDeg,
                        ghostBall = ghost,
                        cueBlocked = cueBlocked
                    )
                )
                continue
            }

            val tightBall = findTightSqueezeBall(ball, b.railHit, otherBalls, clearance, tightClearance)
                ?: findTightSqueezeBall(b.railHit, entry, otherBalls, clearance, tightClearance)

            out.add(
                EvaluatedBankPocketLine(
                    bank = b,
                    entry = entry,
                    blockReason = ShotBlockReason.CLEAR,
                    isTightSqueeze = tightBall != null,
                    tightBallCenter = tightBall,
                    cutAngleDeg = cutDeg,
                    ghostBall = ghost,
                    cueBlocked = cueBlocked
                )
            )
        }
        return out
    }

    /**
     * Swept ray-circle collision query: returns the first obstacle hit along [start]..[end]
     * together with the exact impact point where the moving ball's center first reaches
     * distance [clearance] from the obstacle center.
     */
    private fun findFirstBlockingBallHit(
        start: PointF2,
        end: PointF2,
        obstacles: List<PointF2>,
        clearance: Float
    ): BallCollisionHit? {
        val abx = end.x - start.x
        val aby = end.y - start.y
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-4f) return null
        val segLen = sqrt(lenSq)
        val ux = abx / segLen
        val uy = aby / segLen
        val clearSq = clearance * clearance

        var bestImpactDist = Float.POSITIVE_INFINITY
        var bestHit: BallCollisionHit? = null

        for (obs in obstacles) {
            val ox = obs.x - start.x
            val oy = obs.y - start.y
            val proj = ox * ux + oy * uy
            if (proj <= segLen * 0.02f || proj > segLen * 1.04f) continue

            val clampedProj = proj.coerceIn(0f, segLen)
            val cx = start.x + ux * clampedProj
            val cy = start.y + uy * clampedProj
            val dx = obs.x - cx
            val dy = obs.y - cy
            val perpSq = dx * dx + dy * dy
            if (perpSq >= clearSq) continue

            // Exact swept contact distance along the shot ray
            val backOff = sqrt((clearSq - perpSq).coerceAtLeast(0f))
            val impactDist = (proj - backOff).coerceIn(0f, segLen)
            if (impactDist < bestImpactDist) {
                bestImpactDist = impactDist
                bestHit = BallCollisionHit(
                    impactPoint = PointF2(start.x + ux * impactDist, start.y + uy * impactDist),
                    blockerCenter = obs
                )
            }
        }
        return bestHit
    }

    private fun findTightSqueezeBall(
        start: PointF2,
        end: PointF2,
        obstacles: List<PointF2>,
        minClearance: Float,
        tightClearance: Float
    ): PointF2? {
        val abx = end.x - start.x
        val aby = end.y - start.y
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-4f) return null

        var tightestDist = tightClearance
        var tightestObs: PointF2? = null
        for (obs in obstacles) {
            val rawT = ((obs.x - start.x) * abx + (obs.y - start.y) * aby) / lenSq
            if (rawT <= 0.02f || rawT > 1.02f) continue
            val t = rawT.coerceIn(0f, 1f)
            val cx = start.x + abx * t
            val cy = start.y + aby * t
            val d = hypot(obs.x - cx, obs.y - cy)
            if (d >= minClearance && d < tightestDist) {
                tightestDist = d
                tightestObs = obs
            }
        }
        return tightestObs
    }

    /**
     * Checks whether a straight shot from [start] to pocket [entry] will clip a cushion jaw
     * knuckle or an intermediate side-pocket jaw before dropping cleanly into the pocket.
     */
    private fun findRailBlockPoint(
        start: PointF2,
        entry: PointF2,
        pocketIndex: Int,
        entries: List<PointF2>,
        rect: Rect4,
        ballRadius: Float
    ): PointF2? {
        val dx = entry.x - start.x
        val dy = entry.y - start.y
        val segLen = hypot(dx, dy)
        if (segLen <= ballRadius * 2.2f) return null

        // 1. Check swept-circle clearance past BOTH pocket jaw knuckles
        val (jawA, jawB) = pocketJawKnuckles(rect, ballRadius, pocketIndex)
        val jawClearance = ballRadius * 0.98f
        val dA = pointToSegmentDistance(jawA, start, entry)
        val dB = pointToSegmentDistance(jawB, start, entry)
        if (dA < jawClearance || dB < jawClearance) {
            return if (dA <= dB) jawA else jawB
        }

        // 2. Corner pockets (P0, P2, P3, P5): check if a rail-frozen shot rolls across the
        //    intermediate side-pocket opening on the same long rail (clips the middle jaw)
        if (pocketIndex != 1 && pocketIndex != 4) {
            val sameRailSideIdx = if (pocketIndex == 0 || pocketIndex == 2) 1 else 4
            val sideEntry = entries[sameRailSideIdx]
            val crossesMidX = (start.x < sideEntry.x - ballRadius * 1.5f && entry.x > sideEntry.x) ||
                (start.x > sideEntry.x + ballRadius * 1.5f && entry.x < sideEntry.x)
            if (crossesMidX && pointToSegmentDistance(sideEntry, start, entry) < ballRadius * 1.12f) {
                return sideEntry
            }
        }

        return null
    }

    /**
     * Returns true if a ball-center bounce point [railHit] on `rect.inset(ballRadius)` lands
     * inside a pocket opening or on a rounded/45°-beveled pocket jaw knuckle instead of a flat
     * cushion rail segment (checks along-rail distance from corners and side pockets rather than
     * 2D Euclidean distance, which under-counted by the 1R inset offset).
     */
    fun hitsRailPocketJaw(railHit: PointF2, rect: Rect4, ballRadius: Float): Boolean {
        val play = rect.inset(ballRadius)
        val railTol = max(1.5f, ballRadius * 0.25f)
        val cornerExcl = ballRadius * CORNER_JAW_BOUNCE_EXCL_RADII
        val sideExcl = ballRadius * SIDE_JAW_BOUNCE_EXCL_RADII

        val onTopOrBottom = abs(railHit.y - play.top) <= railTol ||
            abs(railHit.y - play.bottom) <= railTol
        if (onTopOrBottom) {
            if (railHit.x < rect.left + cornerExcl || railHit.x > rect.right - cornerExcl) {
                return true
            }
            if (abs(railHit.x - rect.centerX) < sideExcl) {
                return true
            }
        }

        val onLeftOrRight = abs(railHit.x - play.left) <= railTol ||
            abs(railHit.x - play.right) <= railTol
        if (onLeftOrRight) {
            if (railHit.y < rect.top + cornerExcl || railHit.y > rect.bottom - cornerExcl) {
                return true
            }
        }

        return false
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
        val startBall = clampToRect(ball, rect)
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
            val railHit = intersectRail(startBall, mirrored, play, railId) ?: continue
            if (dist(startBall, railHit) < ballRadius * 1.5f || dist(railHit, entry) < ballRadius * 2.5f) {
                continue
            }
            // Extend visual endpoint cleanly to the pocket center while keeping railHit exact
            out.add(BankPocketLine(pocketIndex = pocketIdx, railHit = railHit, pocket = pockets[pocketIdx]))
        }
        return out
    }

    /**
     * Complete non-degenerate 1-rail bank lines including short-rail-to-side-pocket banks
     * (left/right rails into top-middle and bottom-middle side pockets) in addition to the 10
     * standard opposite-rail banks.
     */
    fun allRailBankPocketLines(
        ball: PointF2,
        rect: Rect4,
        ballRadius: Float
    ): List<BankPocketLine> {
        val play = rect.inset(ballRadius)
        val startBall = clampToRect(ball, rect)
        val entries = pocketEntryCenters(rect, ballRadius)
        val pockets = pocketCenters(rect)
        val bankSpecs = listOf(
            3 to 0, 4 to 0, 5 to 0, // bottom pockets off top rail
            0 to 1, 1 to 1, 2 to 1, // top pockets off bottom rail
            1 to 2, 2 to 2, 4 to 2, 5 to 2, // middle & right pockets off left rail
            0 to 3, 1 to 3, 3 to 3, 4 to 3  // middle & left pockets off right rail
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
            val railHit = intersectRail(startBall, mirrored, play, railId) ?: continue
            if (dist(startBall, railHit) < ballRadius * 1.5f || dist(railHit, entry) < ballRadius * 2.5f) {
                continue
            }
            out.add(BankPocketLine(pocketIndex = pocketIdx, railHit = railHit, pocket = pockets[pocketIdx]))
        }
        return out
    }

    /**
     * Evaluates legal 2-ball combination (plant) shots involving [selectedBall] and any ball in
     * [eligiblePartnerBalls] (caller passes only balls belonging to the active player's suit):
     * - Outgoing plant: `cue -> firstGhost -> selectedBall -> secondGhost -> partner -> pocket`
     * - Incoming plant: `cue -> firstGhost -> partner -> secondGhost -> selectedBall -> pocket`
     *
     * Strictly verifies playable cuts on both impacts (`<= 68°` first, `<= 58°` second), playable
     * cushion bounds for both ghost balls, pocket-jaw clearance, and 3-leg obstacle clearance.
     */
    fun evaluateCombinationShots(
        cue: PointF2,
        selectedBall: PointF2,
        eligiblePartnerBalls: List<PointF2>,
        rect: Rect4,
        ballRadius: Float,
        allObstacles: List<PointF2>,
        maxResults: Int = 2
    ): List<CombinationShotInfo> {
        if (eligiblePartnerBalls.isEmpty() || dist(cue, selectedBall) <= ballRadius * SELF_BALL_IGNORE_FACTOR) {
            return emptyList()
        }
        val entries = pocketEntryCenters(rect, ballRadius)
        val playMargin = rect.inset(ballRadius * 0.55f)
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val tightClearance = ballRadius * BALL_TIGHT_FACTOR
        val found = ArrayList<CombinationShotInfo>()

        fun evaluatePair(firstBall: PointF2, targetBall: PointF2, isIncoming: Boolean) {
            if (dist(cue, firstBall) <= ballRadius * SELF_BALL_IGNORE_FACTOR) return
            if (dist(firstBall, targetBall) <= ballRadius * 1.75f) return

            // Leg 1 obstacles exclude cue and firstBall (but KEEP targetBall so cue doesn't clip it!)
            val leg1Obstacles = allObstacles.filter {
                dist(it, cue) > ballRadius * SELF_BALL_IGNORE_FACTOR &&
                    dist(it, firstBall) > ballRadius * SELF_BALL_IGNORE_FACTOR
            }
            val leg23Obstacles = leg1Obstacles.filter {
                dist(it, targetBall) > ballRadius * SELF_BALL_IGNORE_FACTOR
            }

            var bestForPair: CombinationShotInfo? = null

            for (i in entries.indices) {
                val entry = entries[i]
                if (dist(targetBall, entry) <= 2f * ballRadius) continue

                val secondGhost = ghostBall(targetBall, entry, ballRadius)
                if (!playMargin.contains(secondGhost)) continue

                val frozenPlant = dist(firstBall, secondGhost) <= ballRadius * 0.30f
                val aimPointForFirst = if (frozenPlant) targetBall else secondGhost

                val secondCut = if (frozenPlant) {
                    cutAngle(firstBall, targetBall, entry)
                } else {
                    trueCutAngle(firstBall, targetBall, entry, ballRadius)
                }
                if (secondCut > MAX_COMBO_SECOND_CUT_DEG) continue

                val firstGhost = ghostBall(firstBall, aimPointForFirst, ballRadius)
                if (!playMargin.contains(firstGhost)) continue

                val firstCut = trueCutAngle(cue, firstBall, aimPointForFirst, ballRadius)
                if (firstCut > MAX_COMBO_FIRST_CUT_DEG) continue

                // Jaw & rail clearance on the final pocketing leg
                if (findRailBlockPoint(targetBall, entry, i, entries, rect, ballRadius) != null) continue

                // Strict 3-leg obstacle clearance
                if (findFirstBlockingBallHit(cue, firstGhost, leg1Obstacles, clearance) != null) continue
                if (!frozenPlant && findFirstBlockingBallHit(firstBall, secondGhost, leg23Obstacles, clearance) != null) continue
                if (findFirstBlockingBallHit(targetBall, entry, leg23Obstacles, clearance) != null) continue

                val tight = findTightSqueezeBall(cue, firstGhost, leg1Obstacles, clearance, tightClearance) != null ||
                    (!frozenPlant && findTightSqueezeBall(firstBall, secondGhost, leg23Obstacles, clearance, tightClearance) != null) ||
                    findTightSqueezeBall(targetBall, entry, leg23Obstacles, clearance, tightClearance) != null

                val totalLen = dist(cue, firstGhost) + (if (frozenPlant) 0f else dist(firstBall, secondGhost)) + dist(targetBall, entry)
                val (deflectEnd, scratch) = computeCueDeflection(
                    cue, firstBall, firstGhost, aimPointForFirst, rect, ballRadius
                )
                val candidate = CombinationShotInfo(
                    firstBall = firstBall,
                    targetBall = targetBall,
                    pocketIndex = i,
                    pocketEntry = entry,
                    firstGhostBall = firstGhost,
                    secondGhostBall = secondGhost,
                    firstCutDeg = firstCut,
                    secondCutDeg = secondCut,
                    totalLength = totalLen,
                    isTightSqueeze = tight,
                    isIncoming = isIncoming,
                    cueDeflectionEnd = deflectEnd,
                    scratchRisk = scratch
                )
                if (bestForPair == null || candidate.difficultyScore < bestForPair.difficultyScore) {
                    bestForPair = candidate
                }
            }
            if (bestForPair != null) {
                found.add(bestForPair)
            }
        }

        for (partner in eligiblePartnerBalls) {
            if (dist(partner, selectedBall) <= ballRadius * SELF_BALL_IGNORE_FACTOR) continue
            if (dist(partner, cue) <= ballRadius * SELF_BALL_IGNORE_FACTOR) continue
            // Outgoing plant: Cue -> selectedBall -> partner -> pocket
            evaluatePair(firstBall = selectedBall, targetBall = partner, isIncoming = false)
            // Incoming plant: Cue -> partner -> selectedBall -> pocket
            evaluatePair(firstBall = partner, targetBall = selectedBall, isIncoming = true)
        }

        found.sortBy { it.difficultyScore }
        return if (maxResults > 0 && found.size > maxResults) found.subList(0, maxResults) else found
    }

    /**
     * Fast per-ball shot availability classifier used during table scan ([BallPickOverlayView])
     * to distinguish player balls with a direct pocket shot, a combo/bank/kick option, or none.
     */
    fun evaluateBallShotAvailability(
        cue: PointF2,
        ball: PointF2,
        eligibleComboPartners: List<PointF2>,
        rect: Rect4,
        ballRadius: Float,
        allObstacles: List<PointF2>,
        allowCombo: Boolean = true,
        allowBank: Boolean = true,
        allowKick: Boolean = true
    ): BallShotAvailability {
        if (bestClearPocket(cue, ball, rect, ballRadius, allObstacles) != null) {
            return BallShotAvailability.DIRECT
        }
        if (allowCombo && eligibleComboPartners.isNotEmpty() &&
            evaluateCombinationShots(cue, ball, eligibleComboPartners, rect, ballRadius, allObstacles, maxResults = 1).isNotEmpty()
        ) {
            return BallShotAvailability.COMBO_OR_BANK
        }
        if (allowBank && bestClearBankPocket(cue, ball, rect, ballRadius, allObstacles) != null) {
            return BallShotAvailability.COMBO_OR_BANK
        }
        if (allowKick && computeBestKickShot(cue, ball, rect, ballRadius, allObstacles) != null) {
            return BallShotAvailability.COMBO_OR_BANK
        }
        return BallShotAvailability.NONE
    }
    /**
     * Automatic 1-rail clear bank fallback: mirrors each pocket entry across the 4 inset rails
     * to find the easiest unobstructed 1-rail bank (`cue -> ghost`, `obj -> railHit`, `railHit -> entry`).
     */
    fun bestClearBankPocket(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2>,
        maxCut: Float = MAX_BANK_CUT_DEG
    ): Triple<Int, PointF2, Float>? {
        val otherBalls = filterOtherBalls(obstacles, cue, obj, ballRadius)
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val play = rect.inset(ballRadius)
        val entries = pocketEntryCenters(rect, ballRadius)

        var best: Triple<Int, PointF2, Float>? = null

        for (i in entries.indices) {
            val entry = entries[i]
            // Mirror pocket entry across all 4 inset cushion planes
            val mirrors = listOf(
                PointF2(entry.x, 2f * play.top - entry.y) to 0,    // top rail
                PointF2(entry.x, 2f * play.bottom - entry.y) to 1, // bottom rail
                PointF2(2f * play.left - entry.x, entry.y) to 2,   // left rail
                PointF2(2f * play.right - entry.x, entry.y) to 3   // right rail
            )
            for ((mirrored, railId) in mirrors) {
                val railHit = intersectRail(obj, mirrored, play, railId) ?: continue
                // Skip bounces landing inside any pocket mouth or on a beveled/curved jaw knuckle
                if (hitsRailPocketJaw(railHit, rect, ballRadius)) continue
                if (dist(railHit, entry) < ballRadius * 2.5f || dist(obj, railHit) < ballRadius * 1.5f) continue

                val angle = trueCutAngle(cue, obj, railHit, ballRadius)
                if (angle > maxCut) continue

                val ghost = ghostBall(obj, railHit, ballRadius)
                if (!play.contains(ghost)) continue

                if (findRailBlockPoint(railHit, entry, i, entries, rect, ballRadius) != null) continue
                if (!isPathClear(cue, ghost, otherBalls, clearance)) continue
                if (!isPathClear(obj, railHit, otherBalls, clearance)) continue
                if (!isPathClear(railHit, entry, otherBalls, clearance)) continue

                if (best == null || angle < best.third) {
                    best = Triple(i, railHit, angle)
                }
            }
        }
        return best
    }

    /**
     * 1-rail cue-ball kick shot finder: when the cue ball is snookered from hitting [obj]'s
     * ghost ball directly, mirrors each clear pocket's ghost ball across the 4 inset cushion
     * planes to find the cleanest cushion-first kick (`cue -> railHit -> ghost -> obj -> entry`).
     */
    fun computeBestKickShot(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2>,
        maxCut: Float = 75f
    ): KickShotInfo? {
        if (dist(cue, obj) <= ballRadius * SELF_BALL_IGNORE_FACTOR) return null
        val otherBalls = filterOtherBalls(obstacles, cue, obj, ballRadius)
        val clearance = ballRadius * BALL_CLEARANCE_FACTOR
        val play = rect.inset(ballRadius)
        val entries = pocketEntryCenters(rect, ballRadius)
        val railMargin = ballRadius * 0.55f

        var best: KickShotInfo? = null
        var bestScore = Float.POSITIVE_INFINITY

        for (i in entries.indices) {
            val entry = entries[i]
            if (dist(obj, entry) <= 2f * ballRadius) continue
            if (findRailBlockPoint(obj, entry, i, entries, rect, ballRadius) != null) continue
            if (!isPathClear(obj, entry, otherBalls, clearance)) continue

            val ghost = ghostBall(obj, entry, ballRadius)
            if (ghost.x < rect.left + railMargin || ghost.x > rect.right - railMargin ||
                ghost.y < rect.top + railMargin || ghost.y > rect.bottom - railMargin
            ) {
                continue
            }

            // Mirror ghost ball across all 4 inset cushion planes
            val mirrors = listOf(
                PointF2(ghost.x, 2f * play.top - ghost.y) to 0,
                PointF2(ghost.x, 2f * play.bottom - ghost.y) to 1,
                PointF2(2f * play.left - ghost.x, ghost.y) to 2,
                PointF2(2f * play.right - ghost.x, ghost.y) to 3
            )
            for ((mirrored, railId) in mirrors) {
                val railHit = intersectRail(cue, mirrored, play, railId) ?: continue
                if (hitsRailPocketJaw(railHit, rect, ballRadius)) continue
                if (dist(cue, railHit) < ballRadius * 1.5f || dist(railHit, ghost) < ballRadius * 1.5f) continue

                val angle = trueCutAngle(railHit, obj, entry, ballRadius)
                if (angle > maxCut) continue

                // Make sure neither leg hits another ball (and leg 1 doesn't prematurely clip obj)
                if (!isPathClear(cue, railHit, otherBalls + obj, clearance)) continue
                if (!isPathClear(railHit, ghost, otherBalls, clearance)) continue

                val totalLen = dist(cue, railHit) + dist(railHit, ghost) + dist(obj, entry)
                val score = angle * 1.4f + (totalLen / rect.width) * 20f
                if (score < bestScore) {
                    bestScore = score
                    best = KickShotInfo(
                        pocketIndex = i,
                        pocketEntry = entry,
                        ghostBall = ghost,
                        railHit = railHit,
                        cutAngleDeg = angle,
                        totalLength = totalLen
                    )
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
     * 1. Finds the easiest obstruction-free direct pocket (`bestClearPocket`), targeting exact entry gates.
     * 2. If all direct pockets are blocked, checks legal 2-ball combination shots (`evaluateCombinationShots`).
     * 3. Next, falls back to an obstruction-free 1-rail bank (`bestClearBankPocket`).
     * 4. If the cue ball is snookered from hitting `obj` directly, falls back to a 1-rail kick (`computeBestKickShot`).
     */
    fun computeGhostShot(
        cue: PointF2,
        obj: PointF2,
        rect: Rect4,
        ballRadius: Float,
        obstacles: List<PointF2> = emptyList(),
        maxCut: Float = MAX_PLAYABLE_CUT_DEG,
        allowKickFallback: Boolean = true,
        eligibleComboPartners: List<PointF2> = emptyList(),
        allowComboFallback: Boolean = false
    ): GhostShotInfo? {
        if (dist(cue, obj) < ballRadius * SELF_BALL_IGNORE_FACTOR) return null
        val entries = pocketEntryCenters(rect, ballRadius)

        val direct = bestClearPocket(cue, obj, rect, ballRadius, obstacles, maxCut)
        if (direct != null) {
            val (idx, angle) = direct
            val entry = entries[idx]
            val ghost = ghostBall(obj, entry, ballRadius)
            val totalLen = dist(cue, obj) + dist(obj, entry)
            val diff = difficulty(angle, totalLen, rect.width)
            val (deflectEnd, scratch) = computeCueDeflection(cue, obj, ghost, entry, rect, ballRadius)
            return GhostShotInfo(
                pocketIndex = idx,
                pocket = entry,
                ghostBall = ghost,
                cutAngleDeg = angle,
                totalLength = totalLen,
                difficulty = diff,
                isClear = true,
                bankRailHit = null,
                kickRailHit = null,
                combination = null,
                cueDeflectionEnd = deflectEnd,
                scratchRisk = scratch
            )
        }

        // Fallback 1: legal 2-ball combination (plant) shot
        if (allowComboFallback && eligibleComboPartners.isNotEmpty()) {
            val combo = evaluateCombinationShots(
                cue = cue,
                selectedBall = obj,
                eligiblePartnerBalls = eligibleComboPartners,
                rect = rect,
                ballRadius = ballRadius,
                allObstacles = obstacles,
                maxResults = 1
            ).firstOrNull()
            if (combo != null) {
                val combinedAngle = (combo.firstCutDeg + combo.secondCutDeg * 0.7f).coerceAtMost(85f)
                val diff = difficulty(combinedAngle + 10f, combo.totalLength, rect.width)
                return GhostShotInfo(
                    pocketIndex = combo.pocketIndex,
                    pocket = combo.pocketEntry,
                    ghostBall = combo.firstGhostBall,
                    cutAngleDeg = combo.firstCutDeg,
                    totalLength = combo.totalLength,
                    difficulty = diff,
                    isClear = true,
                    bankRailHit = null,
                    kickRailHit = null,
                    combination = combo,
                    cueDeflectionEnd = combo.cueDeflectionEnd,
                    scratchRisk = combo.scratchRisk
                )
            }
        }

        // Fallback 2: check unobstructed 1-rail bank shots
        val bank = bestClearBankPocket(cue, obj, rect, ballRadius, obstacles)
        if (bank != null) {
            val (idx, railHit, angle) = bank
            val entry = entries[idx]
            val ghost = ghostBall(obj, railHit, ballRadius)
            val totalLen = dist(cue, obj) + dist(obj, railHit) + dist(railHit, entry)
            val diff = difficulty(angle + 15f, totalLen, rect.width)
            val (deflectEnd, scratch) = computeCueDeflection(cue, obj, ghost, railHit, rect, ballRadius)
            return GhostShotInfo(
                pocketIndex = idx,
                pocket = entry,
                ghostBall = ghost,
                cutAngleDeg = angle,
                totalLength = totalLen,
                difficulty = diff,
                isClear = true,
                bankRailHit = railHit,
                kickRailHit = null,
                cueDeflectionEnd = deflectEnd,
                scratchRisk = scratch
            )
        }

        // Fallback 2: 1-rail cue-ball kick shot when cue is snookered
        if (allowKickFallback) {
            val kick = computeBestKickShot(cue, obj, rect, ballRadius, obstacles)
            if (kick != null) {
                val diff = difficulty(kick.cutAngleDeg + 20f, kick.totalLength, rect.width)
                val (deflectEnd, scratch) = computeCueDeflection(
                    kick.railHit, obj, kick.ghostBall, kick.pocketEntry, rect, ballRadius
                )
                return GhostShotInfo(
                    pocketIndex = kick.pocketIndex,
                    pocket = kick.pocketEntry,
                    ghostBall = kick.ghostBall,
                    cutAngleDeg = kick.cutAngleDeg,
                    totalLength = kick.totalLength,
                    difficulty = diff,
                    isClear = true,
                    bankRailHit = null,
                    kickRailHit = kick.railHit,
                    cueDeflectionEnd = deflectEnd,
                    scratchRisk = scratch
                )
            }
        }

        return null
    }

    private fun filterOtherBalls(
        obstacles: List<PointF2>,
        cue: PointF2,
        obj: PointF2,
        ballRadius: Float
    ): List<PointF2> = obstacles.filter {
        dist(it, cue) > ballRadius * SELF_BALL_IGNORE_FACTOR &&
            dist(it, obj) > ballRadius * SELF_BALL_IGNORE_FACTOR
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
