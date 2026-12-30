package com.example.pooline.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class PoolAimGeometryTest {

    private val rect = Rect4(0f, 0f, 200f, 100f)

    @Test
    fun testPockets() {
        val pk = PoolAimGeometry.pocketCenters(rect)
        assertEquals(6, pk.size)
        assertTrue(PointF2(100f, 0f) in pk)
        assertTrue(PointF2(200f, 100f) in pk)
    }

    @Test
    fun testNearestPocket() {
        val (p, d) = PoolAimGeometry.nearestPocket(PointF2(5f, 5f), rect)
        assertEquals(PointF2(0f, 0f), p)
        assertEquals(hypot(5f, 5f), d, 1e-4f)
    }

    @Test
    fun testClamp() {
        assertEquals(PointF2(0f, 100f), PoolAimGeometry.clampToRect(PointF2(-5f, 500f), rect))
    }

    @Test
    fun testSingleBankReflects() {
        val segs = PoolAimGeometry.bankSegments(PointF2(100f, 50f), PointF2(1f, 1f), rect, 2)
        assertEquals(2, segs.size)
        assertEquals(PointF2(150f, 100f), segs[0].end)
        assertEquals(PointF2(200f, 50f), segs[1].end)
    }

    @Test
    fun testZeroOrNonFiniteDirection() {
        assertTrue(PoolAimGeometry.bankSegments(PointF2(1f, 1f), PointF2(0f, 0f), rect).isEmpty())
        assertTrue(PoolAimGeometry.bankSegments(PointF2(1f, 1f), PointF2(Float.NaN, 1f), rect).isEmpty())
        assertTrue(PoolAimGeometry.bankSegments(PointF2(1f, 1f), PointF2(Float.POSITIVE_INFINITY, 1f), rect).isEmpty())
    }

    @Test
    fun testAxisAlignedRay() {
        val segs = PoolAimGeometry.bankSegments(PointF2(50f, 50f), PointF2(1f, 0f), rect, 2)
        assertEquals(PointF2(200f, 50f), segs[0].end)
        assertEquals(PointF2(0f, 50f), segs[1].end)
    }

    @Test
    fun testGhostBallSitsTwoRadiiBehindObject() {
        val gb = PoolAimGeometry.ghostBall(PointF2(100f, 100f), PointF2(200f, 100f), 10f)
        assertEquals(80f, gb.x, 1e-4f)
        assertEquals(100f, gb.y, 1e-4f)
    }

    @Test
    fun testCutAngleStraightAndRightAngle() {
        assertEquals(0f, PoolAimGeometry.cutAngle(PointF2(0f, 0f), PointF2(100f, 0f), PointF2(200f, 0f)), 1e-3f)
        assertEquals(90f, PoolAimGeometry.cutAngle(PointF2(0f, 0f), PointF2(100f, 0f), PointF2(100f, 100f)), 1e-3f)
    }

    @Test
    fun testBestPocketPicksStraightestPocket() {
        val res = PoolAimGeometry.bestPocket(PointF2(20f, 50f), PointF2(100f, 50f), rect, 5f)
        assertNotNull(res)
        assertTrue(res!!.second < 80f)
    }

    @Test
    fun testBestPocketSkipsPocketTheBallSitsIn() {
        val res = PoolAimGeometry.bestPocket(PointF2(100f, 50f), PointF2(0f, 0f), rect, 5f)
        assertTrue(res == null || res.first != 0)
    }

    @Test
    fun testBestPocketNoneWhenCutTooThin() {
        assertNull(PoolAimGeometry.bestPocket(PointF2(50f, 50f), PointF2(100f, 50f), rect, 5f, maxCut = -1f))
    }

    @Test
    fun testDifficultyLabelsGrowWithCutAngle() {
        assertEquals("Easy", PoolAimGeometry.difficulty(0f, 100f, 1000f))
        assertEquals("Very hard", PoolAimGeometry.difficulty(85f, 1500f, 1000f))
    }

    @Test
    fun testPathLength() {
        val len = PoolAimGeometry.pathLength(
            listOf(
                Segment(PointF2(0f, 0f), PointF2(3f, 4f)),
                Segment(PointF2(3f, 4f), PointF2(3f, 10f))
            )
        )
        assertEquals(11f, len, 1e-4f)
    }

    @Test
    fun testPocketSnapHysteresis() {
        val segsNear = listOf(Segment(PointF2(100f, 50f), PointF2(195f, 95f)))
        val (snapped, state1) = PoolAimGeometry.applyPocketSnapHysteresis(
            segments = segsNear,
            rect = rect,
            pocketRadius = 10f,
            prevState = PocketSnapState()
        )
        assertTrue(state1.active)
        assertEquals(PointF2(200f, 100f), snapped.last().end)

        // Slightly further than lockR (14), still within unlockR (30.8) -> stays locked
        val segsMid = listOf(Segment(PointF2(100f, 50f), PointF2(185f, 85f)))
        val (_, state2) = PoolAimGeometry.applyPocketSnapHysteresis(
            segments = segsMid,
            rect = rect,
            pocketRadius = 10f,
            prevState = state1
        )
        assertTrue(state2.active)

        // Far outside unlockR -> unlocks
        val segsFar = listOf(Segment(PointF2(100f, 50f), PointF2(140f, 60f)))
        val (_, state3) = PoolAimGeometry.applyPocketSnapHysteresis(
            segments = segsFar,
            rect = rect,
            pocketRadius = 10f,
            prevState = state2
        )
        assertFalse(state3.active)
    }

    @Test
    fun testBankPocketLinesReflectEquallyOffInsetRails() {
        val table = Rect4(0f, 0f, 400f, 200f)
        val ball = PointF2(130f, 110f)
        val ballR = 6f
        val play = table.inset(ballR)
        val entries = PoolAimGeometry.pocketEntryCenters(table, ballR)
        val banks = PoolAimGeometry.bankPocketLines(ball, table, ballRadius = ballR)
        assertEquals(10, banks.size)

        // Verify angle_in == angle_out on every single bank line against its inset cushion normal
        for (b in banks) {
            val target = entries[b.pocketIndex]
            val incoming = PoolAimGeometry.unit(ball, b.railHit)
            val outgoing = PoolAimGeometry.unit(b.railHit, target)
            val isHorizRail = kotlin.math.abs(b.railHit.y - play.top) < 1e-2f ||
                kotlin.math.abs(b.railHit.y - play.bottom) < 1e-2f
            if (isHorizRail) {
                assertEquals(incoming.x, outgoing.x, 1e-3f)
                assertEquals(-incoming.y, outgoing.y, 1e-3f)
            } else {
                assertEquals(-incoming.x, outgoing.x, 1e-3f)
                assertEquals(incoming.y, outgoing.y, 1e-3f)
            }
        }
    }

    @Test
    fun directPocketLinesTargetEntryHolesAndFlagObstructionsAndRailHits() {
        // Matches real 8 Ball Pool table rect from screenshot (width=1186, height=595, ballR=17.5)
        val table = Rect4(399f, 233f, 1585f, 828f)
        val ballR = 17.5f
        val targetBall = PointF2(600f, 725f) // 13-ball near bottom-left

        val obstacles = listOf(
            targetBall,                 // self — must be ignored
            PointF2(445f, 765f),        // cue ball blocking bottom-left pocket (P3)
            PointF2(1557f, 245f),       // green 6-ball blocking top-right pocket (P2)
            PointF2(738f, 555f)         // orange 5-ball blocking top-middle pocket (P1)
        )

        val evaluated = PoolAimGeometry.evaluateDirectPocketLines(targetBall, table, ballR, obstacles)
        assertEquals(6, evaluated.size)

        // Verify corner lines target diagonal entry throats (inset by ballR)
        // and side-pocket lines target the cushion jaw gate (rect.top / rect.bottom)
        assertEquals(399f + ballR, evaluated[0].entry.x, 1e-2f)
        assertEquals(233f + ballR, evaluated[0].entry.y, 1e-2f)
        assertEquals(992f, evaluated[1].entry.x, 1e-2f)
        assertEquals(233f, evaluated[1].entry.y, 1e-2f)
        assertEquals(992f, evaluated[4].entry.x, 1e-2f)
        assertEquals(828f, evaluated[4].entry.y, 1e-2f)
        assertEquals(1585f - ballR, evaluated[5].entry.x, 1e-2f)
        assertEquals(828f - ballR, evaluated[5].entry.y, 1e-2f)

        // P0 (top-left) and P5 (bottom-right) are clear
        assertEquals(ShotBlockReason.CLEAR, evaluated[0].blockReason)
        assertEquals(ShotBlockReason.CLEAR, evaluated[5].blockReason)

        // P1 (top-mid), P2 (top-right), P3 (bottom-left) are obstructed by balls
        assertEquals(ShotBlockReason.OBSTRUCTED_BY_BALL, evaluated[1].blockReason)
        assertEquals(ShotBlockReason.OBSTRUCTED_BY_BALL, evaluated[2].blockReason)
        assertEquals(ShotBlockReason.OBSTRUCTED_BY_BALL, evaluated[3].blockReason)

        // P4 (bottom-mid) approaches at ~12° (< 22°), so it hits the side-pocket rail/jaw!
        assertEquals(ShotBlockReason.HITS_RAIL, evaluated[4].blockReason)
        assertTrue(evaluated[4].blockPoint != null)
    }

    @Test
    fun bankPocketLinesFlagBlockedLegs() {
        val table = Rect4(100f, 100f, 1100f, 600f)
        val ballR = 15f
        val ball = PointF2(400f, 350f)

        val clearBanks = PoolAimGeometry.evaluateBankPocketLines(ball, table, ballR, emptyList())
        assertTrue(clearBanks.isNotEmpty())
        val sampleBank = clearBanks.first { !it.isBlocked }

        // Place an obstacle dead on the midpoint of leg 1 -> that bank must turn OBSTRUCTED_BY_BALL
        val midLeg1 = PointF2(
            (ball.x + sampleBank.bank.railHit.x) * 0.5f,
            (ball.y + sampleBank.bank.railHit.y) * 0.5f
        )
        val blockedBanks = PoolAimGeometry.evaluateBankPocketLines(ball, table, ballR, listOf(midLeg1))
        val rechecked = blockedBanks.first {
            it.bank.pocketIndex == sampleBank.bank.pocketIndex &&
                PoolAimGeometry.dist(it.bank.railHit, sampleBank.bank.railHit) < 1f
        }
        assertEquals(ShotBlockReason.OBSTRUCTED_BY_BALL, rechecked.blockReason)
    }

    @Test
    fun exactSweptImpactAndTightSqueezeDetection() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 15f
        val obj = PointF2(500f, 250f)
        // Top-mid entry is at (500, 0)
        // Blocker dead on the path at (500, 120) -> impactPoint should be at y = 120 + 2*ballR = 150
        val blocker = PointF2(500f, 120f)
        val blocked = PoolAimGeometry.evaluateDirectPocketLines(obj, table, ballR, listOf(blocker))[1]
        assertEquals(ShotBlockReason.OBSTRUCTED_BY_BALL, blocked.blockReason)
        assertEquals(blocker, blocked.blockingBallCenter)
        assertNotNull(blocked.blockPoint)
        assertEquals(500f, blocked.blockPoint!!.x, 1e-2f)
        assertEquals(150f, blocked.blockPoint!!.y, 1e-2f)

        // Obstacle offset by 2.12 * ballR (= 31.8 px) -> CLEAR, but flagged as tight squeeze!
        val tightObs = PointF2(500f + ballR * 2.12f, 120f)
        val tight = PoolAimGeometry.evaluateDirectPocketLines(obj, table, ballR, listOf(tightObs))[1]
        assertEquals(ShotBlockReason.CLEAR, tight.blockReason)
        assertTrue(tight.isTightSqueeze)
        assertEquals(tightObs, tight.tightBallCenter)
    }

    @Test
    fun pocketAcceptanceBoundsAndCueKickFallback() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 15f

        // Straight shot into top-middle pocket has a valid acceptance cone
        val coneStraight = PoolAimGeometry.pocketAcceptanceBounds(PointF2(500f, 250f), 1, table, ballR)
        assertNotNull(coneStraight)
        assertTrue(coneStraight!!.second.x > coneStraight.first.x)

        // Very shallow side-pocket approach has no clean acceptance window
        val coneShallow = PoolAimGeometry.pocketAcceptanceBounds(PointF2(150f, 35f), 1, table, ballR)
        assertNull(coneShallow)

        // Cue ball snookered behind an obstacle wall directly in front of obj,
        // while obj has an open shot into top-right corner -> computeGhostShot finds 1-rail kick!
        val cue = PointF2(200f, 250f)
        val obj = PointF2(700f, 250f)
        val blocker = PointF2(450f, 250f) // directly blocks cue -> ghost
        val shot = PoolAimGeometry.computeGhostShot(
            cue = cue,
            obj = obj,
            rect = table,
            ballRadius = ballR,
            obstacles = listOf(cue, obj, blocker),
            allowKickFallback = true
        )
        assertNotNull("Should find a clear shot or 1-rail kick around snooker", shot)
        assertNotNull("Kick fallback should bounce off a cushion rail", shot!!.kickRailHit)
    }
}
