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

    @Test
    fun filtersImpossibleBackCutsAndFindsShortRailSideBank() {
        // Real geometry from user screenshot (1280x594 frame)
        val table = Rect4(242f, 136f, 1026f, 543f)
        val ballR = table.width * PoolAimSettings.DEFAULT_BALL_RADIUS_RATIO
        val cue = PointF2(670f, 170.6f)
        val green6 = PointF2(346.7f, 319.9f)
        val obstacles = listOf(
            cue,
            green6,
            PointF2(642.5f, 237.7f), // 14-stripe
            PointF2(678.2f, 341.1f), // 8-ball
            PointF2(733.1f, 510.2f), // 5-orange
            PointF2(741.7f, 479.0f), // 15-stripe
            PointF2(940.5f, 499.3f), // 3-red
            PointF2(958.1f, 184.0f)  // 10-stripe
        )

        val direct = PoolAimGeometry.evaluateDirectPocketLines(green6, table, ballR, obstacles, cueBall = cue)
        val playableDirect = direct.filter { it.isPlayableWithCue }
        assertEquals("Only bottom-left corner (P3) should be playable from top-center cue", 1, playableDirect.size)
        assertEquals(3, playableDirect[0].pocketIndex)
        assertFalse("Top-side pocket (172 deg back-cut) must NOT be playable", direct[1].isPlayableWithCue)
        assertFalse("Top-left corner (87 deg back-cut) must NOT be playable", direct[0].isPlayableWithCue)
        assertFalse("Bottom-side pocket (117 deg back-cut) must NOT be playable", direct[4].isPlayableWithCue)

        // Bottom-rail -> Top-Left corner (P0) bank is clear and jaw-safe; shallow side-jaw banks are rejected
        val banks = PoolAimGeometry.evaluateBankPocketLines(green6, table, ballR, obstacles, cueBall = cue)
        val playableBanks = banks.filter { it.isPlayableWithCue }
        assertTrue(
            "Should find playable bottom-rail -> top-left (P0) bank",
            playableBanks.any { it.bank.pocketIndex == 0 }
        )

        // Short-rail-to-side-pocket bank with steep jaw-clear approach (ball near bottom-left -> left rail -> top-side P1)
        val steepBankBall = PointF2(420f, 490f)
        val steepCue = PointF2(600f, 505f)
        val shortRailBanks = PoolAimGeometry.evaluateBankPocketLines(
            steepBankBall, table, ballR, listOf(steepCue, steepBankBall), cueBall = steepCue
        )
        assertTrue(
            "Should include steep jaw-clear short-rail -> top-side (P1) bank",
            shortRailBanks.any { it.isPlayableWithCue && it.bank.pocketIndex == 1 && it.bank.railHit.x < table.left + ballR * 2f }
        )
    }

    @Test
    fun evaluatesLegalOutgoingAndIncomingCombinationsAndRejectsBlockedOnes() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 15f
        val cue = PointF2(200f, 250f)
        val ballA = PointF2(500f, 250f)
        val ballB = PointF2(820f, 95f) // lined up nicely toward top-right corner P2 (985, 15)

        // Outgoing combo when ballA is selected: Cue -> ballA -> ballB -> P2
        val outgoing = PoolAimGeometry.evaluateCombinationShots(
            cue = cue,
            selectedBall = ballA,
            eligiblePartnerBalls = listOf(ballB),
            rect = table,
            ballRadius = ballR,
            allObstacles = listOf(cue, ballA, ballB)
        )
        assertTrue("Should find clean outgoing combination Cue -> A -> B -> P2", outgoing.isNotEmpty())
        assertEquals(2, outgoing[0].pocketIndex)
        assertFalse(outgoing[0].isIncoming)

        // Incoming combo when ballB is selected: Cue -> ballA -> ballB -> P2
        val incoming = PoolAimGeometry.evaluateCombinationShots(
            cue = cue,
            selectedBall = ballB,
            eligiblePartnerBalls = listOf(ballA),
            rect = table,
            ballRadius = ballR,
            allObstacles = listOf(cue, ballA, ballB)
        )
        assertTrue("Should find clean incoming combination Cue -> A -> B -> P2", incoming.isNotEmpty())
        assertEquals(2, incoming[0].pocketIndex)
        assertTrue(incoming[0].isIncoming)

        // Block leg 2 (A -> secondGhost) with an obstacle -> combination must disappear
        val midLeg2 = PointF2((ballA.x + outgoing[0].secondGhostBall.x) * 0.5f, (ballA.y + outgoing[0].secondGhostBall.y) * 0.5f)
        val blocked = PoolAimGeometry.evaluateCombinationShots(
            cue = cue,
            selectedBall = ballA,
            eligiblePartnerBalls = listOf(ballB),
            rect = table,
            ballRadius = ballR,
            allObstacles = listOf(cue, ballA, ballB, midLeg2)
        )
        assertTrue("Blocked combination leg must be rejected", blocked.isEmpty())

        // Suit legality: eligibleComboPartners excludes opponent balls and 8-ball
        val scanned = listOf(
            DetectedBall(cue, 100f, isCueBall = true, ballType = BallType.CUE, typeConfidence = 0.95f),
            DetectedBall(ballA, 100f, ballType = BallType.SOLID, typeConfidence = 0.92f),
            DetectedBall(ballB, 100f, ballType = BallType.SOLID, typeConfidence = 0.90f),
            DetectedBall(PointF2(600f, 350f), 100f, ballType = BallType.STRIPE, typeConfidence = 0.91f),
            DetectedBall(PointF2(700f, 350f), 100f, ballType = BallType.EIGHT_BALL, typeConfidence = 0.94f)
        )
        val partners = BallSuitClassifier.eligibleComboPartners(scanned, ballA, PlayerSuit.SOLIDS, filterEnabled = true, ballRadius = ballR)
        assertEquals(listOf(ballB), partners)
        val eightPartners = BallSuitClassifier.eligibleComboPartners(scanned, PointF2(700f, 350f), PlayerSuit.EIGHT_BALL, filterEnabled = true, ballRadius = ballR)
        assertTrue("No combination partners allowed on 8-ball", eightPartners.isEmpty())
    }

    @Test
    fun hitsRailPocketJawRejectsCornerAndSideKnuckleBounces() {
        val table = Rect4(100f, 100f, 1100f, 600f) // 1000x500 (exact 2:1)
        val ballR = 15.75f
        val play = table.inset(ballR)

        // Old 2D 2.15R circle check missed bounces at 2.00R along-rail from side pocket
        // and 2.10R..2.50R along-rail from corners because of the 1R vertical inset offset.
        val sideKnuckleHit = PointF2(table.centerX + ballR * 2.00f, play.top)
        assertTrue(
            "Side pocket jaw knuckle at 2.00R along rail must be rejected",
            PoolAimGeometry.hitsRailPocketJaw(sideKnuckleHit, table, ballR)
        )

        val cornerKnuckleHitHoriz = PointF2(table.left + ballR * 2.40f, play.top)
        assertTrue(
            "Corner jaw knuckle at 2.40R along top rail must be rejected",
            PoolAimGeometry.hitsRailPocketJaw(cornerKnuckleHitHoriz, table, ballR)
        )

        val cornerKnuckleHitVert = PointF2(play.left, table.bottom - ballR * 2.40f)
        assertTrue(
            "Corner jaw knuckle at 2.40R along left rail must be rejected",
            PoolAimGeometry.hitsRailPocketJaw(cornerKnuckleHitVert, table, ballR)
        )

        // Clean flat-rail bounce well inside the flat cushion span must be accepted
        val flatTopHit = PointF2(table.left + table.width * 0.25f, play.top)
        assertFalse(
            "Flat top-left cushion midpoint must be valid for banking",
            PoolAimGeometry.hitsRailPocketJaw(flatTopHit, table, ballR)
        )
        val flatLeftHit = PointF2(play.left, table.centerY)
        assertFalse(
            "Flat left cushion midpoint must be valid for banking",
            PoolAimGeometry.hitsRailPocketJaw(flatLeftHit, table, ballR)
        )
    }

    @Test
    fun nearRailBankMaintainsExactReflectionWithoutClampingBend() {
        val table = Rect4(0f, 0f, 800f, 400f)
        val ballR = 12.6f
        val play = table.inset(ballR)
        val entries = PoolAimGeometry.pocketEntryCenters(table, ballR)
        // Ball sitting slightly inside the 1R top rail zone (e.g. rail-frozen or 1-2px tight calibration)
        val railFrozenBall = PointF2(260f, table.top + ballR * 0.65f)

        val banks = PoolAimGeometry.allRailBankPocketLines(railFrozenBall, table, ballR)
        // Bottom-rail bank into top-right corner (P2) must reflect exactly from railFrozenBall
        val p2BottomBank = banks.firstOrNull {
            it.pocketIndex == 2 && kotlin.math.abs(it.railHit.y - play.bottom) < 1e-2f
        }
        assertNotNull("Expected bottom-rail bank into top-right corner", p2BottomBank)
        val incoming = PoolAimGeometry.unit(railFrozenBall, p2BottomBank!!.railHit)
        val outgoing = PoolAimGeometry.unit(p2BottomBank.railHit, entries[2])
        assertEquals(incoming.x, outgoing.x, 1e-3f)
        assertEquals(-incoming.y, outgoing.y, 1e-3f)
    }

    @Test
    fun snookeredCueBehindEightBallFindsMultiRailKickToFrozenObjectBall() {
        // Mirrors the user's screenshot: cue trapped in bottom-right behind 8-ball,
        // 5-ball frozen on left rail (~45% height).
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 15.75f
        val cue = PointF2(860f, 465f)
        val eightBall = PointF2(836f, 440f)
        val fiveBall = PointF2(20f, 225f)
        val obstacles = listOf(cue, eightBall, fiveBall)

        val shot = PoolAimGeometry.computeGhostShot(
            cue = cue,
            obj = fiveBall,
            rect = table,
            ballRadius = ballR,
            obstacles = obstacles,
            allowKickFallback = true,
            maxMultiRails = 8
        )
        assertNotNull("Should find a kick or escape around the 8-ball snooker", shot)
        assertTrue("Must bounce off at least 1 cushion rail", shot!!.kickRailHits.isNotEmpty())
        assertTrue("Bounce count must be within 1..8", shot.kickRailHits.size in 1..8)
        assertNotNull("Should include cue power guidance", shot.recommendedPowerPct)

        // Verify every leg clears the blocking 8-ball and every bounce avoids pocket jaws
        val clearance = ballR * 2.0f
        var prev = cue
        for (hit in shot.kickRailHits) {
            assertFalse("Bounce $hit must not hit a pocket jaw", PoolAimGeometry.hitsRailPocketJaw(hit, table, ballR))
            assertTrue(
                "Cue leg $prev -> $hit must clear 8-ball",
                PoolAimGeometry.pointToSegmentDistance(eightBall, prev, hit) >= clearance - 1e-2f
            )
            prev = hit
        }
        assertTrue(
            "Final leg $prev -> ${shot.ghostBall} must clear 8-ball",
            PoolAimGeometry.pointToSegmentDistance(eightBall, prev, shot.ghostBall) >= clearance - 1e-2f
        )
    }

    @Test
    fun denseSnookerFindsHighRailKickOrEscapeUpToEightRails() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 15.75f
        val cue = PointF2(150f, 430f)
        val target = PointF2(850f, 110f)
        // Dense blocker wall around the cue ball + blocking direct & simple 1-rail paths to target
        val blockers = listOf(
            PointF2(220f, 390f),
            PointF2(260f, 340f),
            PointF2(320f, 390f),
            PointF2(180f, 330f),
            PointF2(500f, 250f),
            PointF2(500f, 120f),
            PointF2(780f, 180f)
        )
        val obstacles = listOf(cue, target) + blockers

        val kick = PoolAimGeometry.computeBestKickShot(
            cue = cue,
            obj = target,
            rect = table,
            ballRadius = ballR,
            obstacles = obstacles,
            maxRails = 8,
            allowEscapeFallback = true
        )
        assertNotNull("Should find a multi-rail kick/escape path up to 8 rails", kick)
        assertTrue("Rail hits must be 1..8", kick!!.railHits.size in 1..8)
        assertTrue("Power estimate must be in 25..100", kick.recommendedPowerPct in 25..100)
        for (hit in kick.railHits) {
            assertFalse("Bounce $hit must avoid pocket jaws", PoolAimGeometry.hitsRailPocketJaw(hit, table, ballR))
        }
    }

    @Test
    fun allPocketsBlockedFallsBackToMultiRailSnookerEscape() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 15.75f
        val cue = PointF2(850f, 430f)
        val obj = PointF2(200f, 250f)
        // Block direct line from cue and block all 6 pocket mouths around obj
        val blockers = listOf(
            PointF2(790f, 412f), // snookers cue ball directly
            PointF2(100f, 130f), // blocks P0
            PointF2(350f, 125f), // blocks P1
            PointF2(560f, 140f), // blocks P2
            PointF2(100f, 370f), // blocks P3
            PointF2(350f, 375f), // blocks P4
            PointF2(560f, 360f)  // blocks P5
        )
        val shot = PoolAimGeometry.computeGhostShot(
            cue = cue,
            obj = obj,
            rect = table,
            ballRadius = ballR,
            obstacles = listOf(cue, obj) + blockers,
            allowKickFallback = true,
            maxMultiRails = 8
        )
        assertNotNull("Should still return a legal snooker escape when all pockets are blocked", shot)
        assertTrue("Must be flagged as contact-only snooker escape", shot!!.isEscapeOnly)
        assertTrue("Must use at least 1 cushion", shot.kickRailHits.isNotEmpty())
        assertEquals(2f * ballR, PoolAimGeometry.dist(shot.ghostBall, obj), 0.5f)
    }

    @Test
    fun multiRailBankSolverFindsTwoToEightRailBankWhenDirectAndOneRailBlocked() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 15.75f
        val cue = PointF2(180f, 250f)
        val obj = PointF2(420f, 250f)
        val multi = PoolAimGeometry.bestClearMultiRailBankPocket(
            cue = cue,
            obj = obj,
            rect = table,
            ballRadius = ballR,
            obstacles = listOf(cue, obj),
            minRails = 2,
            maxRails = 8
        )
        assertNotNull("Should find a valid multi-rail (2..8) object-ball bank", multi)
        assertTrue("Should bounce off at least 2 cushions", multi!!.railHits.size in 2..8)
        for (hit in multi.railHits) {
            assertFalse("Bank bounce must clear pocket jaws", PoolAimGeometry.hitsRailPocketJaw(hit, table, ballR))
        }
    }

    @Test
    fun nearRailCueKickHasZeroClampingAngleKink() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 14.8f
        val play = table.inset(ballR)
        // Cue ball sitting 4px below play.bottom (near bottom rail) shooting up-right toward right rail
        val cue = PointF2(820f, play.bottom + 4f)
        val dir = PoolAimGeometry.unit(cue, PointF2(play.right, 380f))
        val segs = PoolAimGeometry.bankSegments(cue, dir, table, maxBanks = 2, ballRadius = ballR)
        assertEquals(2, segs.size)
        // First segment must start at the exact unclamped cue position (no upward clamp kink!)
        assertEquals(cue.x, segs[0].start.x, 1e-3f)
        assertEquals(cue.y, segs[0].start.y, 1e-3f)
        val inDir = PoolAimGeometry.unit(segs[0].start, segs[0].end)
        val outDir = PoolAimGeometry.unit(segs[1].start, segs[1].end)
        assertEquals(-inDir.x, outDir.x, 1e-3f)
        assertEquals(inDir.y, outDir.y, 1e-3f)
    }

    @Test
    fun cushionReboundForceAndSideSpinAdjustTrajectoriesAndPower() {
        val table = Rect4(0f, 0f, 1000f, 500f)
        val ballR = 14.8f
        val ball = PointF2(350f, 300f)

        // 1. Cushion rebound ratio shifts 1-rail bank bounce point cleanly (tighter < 1.0 shifts closer to pocket)
        val idealBanks = PoolAimGeometry.bankPocketLines(ball, table, ballR, reboundRatio = 1.00f)
        val tightBanks = PoolAimGeometry.bankPocketLines(ball, table, ballR, reboundRatio = 0.90f)
        val wideBanks = PoolAimGeometry.bankPocketLines(ball, table, ballR, reboundRatio = 1.10f)
        val idealP5 = idealBanks.first { it.pocketIndex == 5 } // bottom-right off top rail
        val tightP5 = tightBanks.first { it.pocketIndex == 5 }
        val wideP5 = wideBanks.first { it.pocketIndex == 5 }
        assertTrue(
            "Tighter cushion (0.90x) must aim further right (closer to P5) than ideal",
            tightP5.railHit.x > idealP5.railHit.x + 5f
        )
        assertTrue(
            "Wider cushion (1.10x) must aim further left than ideal",
            wideP5.railHit.x < idealP5.railHit.x - 5f
        )

        // 2. Side spin & Force stat affect multi-rail kick bounce point and required power %
        val cue = PointF2(860f, 465f)
        val eightBall = PointF2(836f, 440f)
        val fiveBall = PointF2(20f, 225f)
        val obstacles = listOf(cue, eightBall, fiveBall)

        val centerLowForce = CueProfile(force = 5, aim = 10, spin = 10, time = 8, cushionRebound = 1.00f, shotSideSpin = 0)
        val centerHighForce = CueProfile(force = 13, aim = 10, spin = 10, time = 8, cushionRebound = 1.00f, shotSideSpin = 0)
        val leftSpinHighForce = CueProfile(force = 13, aim = 10, spin = 10, time = 8, cushionRebound = 1.00f, shotSideSpin = -2)

        val kickLow = PoolAimGeometry.computeBestKickShot(cue, fiveBall, table, ballR, obstacles, cueProfile = centerLowForce)
        val kickHigh = PoolAimGeometry.computeBestKickShot(cue, fiveBall, table, ballR, obstacles, cueProfile = centerHighForce)
        val kickSpin = PoolAimGeometry.computeBestKickShot(cue, fiveBall, table, ballR, obstacles, cueProfile = leftSpinHighForce)

        assertNotNull(kickLow)
        assertNotNull(kickHigh)
        assertNotNull(kickSpin)
        assertTrue(
            "Higher Force cue should need <= power % than low Force cue (${kickHigh!!.recommendedPowerPct} vs ${kickLow!!.recommendedPowerPct})",
            kickHigh.recommendedPowerPct <= kickLow.recommendedPowerPct
        )
        assertTrue(
            "Left side spin must noticeably shift the first cushion bounce point",
            PoolAimGeometry.dist(kickSpin!!.railHit, kickHigh.railHit) > 3f
        )
    }
}
