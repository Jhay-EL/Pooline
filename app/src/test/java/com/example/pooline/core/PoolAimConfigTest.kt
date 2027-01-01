package com.example.pooline.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PoolAimConfigTest {

    private val fallback = PoolAimSettings.defaultForScreen(1920, 1080)

    @Test
    fun testRoundtrip() {
        val tmp = File.createTempFile("pool-aim-test-", ".json")
        tmp.deleteOnExit()
        val input = PoolAimSettings(
            tableRect = Rect4(10f, 20f, 510f, 320f),
            p1 = PointF2(100f, 150f),
            p2 = PointF2(300f, 150f),
            marker = PointF2(200f, 160f),
            lastTarget = "p1",
            flags = PoolAimFlags(
                lines = false,
                ghost = false,
                kick = false,
                animate = false,
                snap = true,
                suitFilter = false,
                playableOnly = false,
                combo = false,
                solidLines = true,
                tableOverlay = false,
                multiRail = false
            ),
            cueProfile = CueProfile(
                force = 12,
                aim = 11,
                spin = 10,
                time = 9,
                cushionRebound = 0.94f,
                shotSideSpin = -2
            ),
            lineThickness = 5,
            overlayOpacity = 0.5f,
            lineOpacity = 0.45f,
            colorArgb = PoolAimThemes.THEMES[2].rgbInt
        )
        PoolAimConfig.save(input, tmp)
        val out = PoolAimConfig.load(tmp, fallback)

        assertEquals(input.tableRect, out.tableRect)
        assertEquals(input.p1, out.p1)
        assertEquals(input.p2, out.p2)
        assertEquals(input.marker, out.marker)
        assertEquals("p1", out.lastTarget)
        assertEquals(input.flags, out.flags)
        assertEquals(input.cueProfile, out.cueProfile)
        assertEquals(5, out.lineThickness)
        assertEquals(0.5f, out.overlayOpacity, 1e-4f)
        assertEquals(0.45f, out.lineOpacity, 1e-4f)
        assertEquals(input.colorArgb, out.colorArgb)
        assertEquals(input.tableRect.width * PoolAimSettings.DEFAULT_BALL_RADIUS_RATIO, out.ballRadius, 1e-4f)
    }

    @Test
    fun testRejectsGarbageAndClampsRanges() {
        val raw = """
            {
              "p1": ["a", 1],
              "visuals": {"thickness": 9999, "opacity": -4, "line_opacity": 0.01, "ball_radius_ratio": 9.9},
              "color": [999, -1, "x"],
              "table_rect": [0, 0, 1, 1],
              "last_target": "evil",
              "toggles": {"lines": "yes", "ghost": false, "suit_filter": 123, "playable_only": "nope", "combo": false, "solid_lines": true, "table_overlay": 0, "multi_rail": "fast"},
              "cue_profile": {"force": 99, "aim": -5, "spin": 13, "time": 0, "cushion_rebound": 5.0, "shot_side_spin": -9}
            }
        """.trimIndent()
        val out = PoolAimConfig.sanitize(raw, fallback)
        assertEquals(10, out.lineThickness)
        assertEquals(0.3f, out.overlayOpacity, 1e-4f)
        assertEquals(0.15f, out.lineOpacity, 1e-4f)
        assertEquals(120f, out.tableRect.width, 1e-4f)
        assertEquals(80f, out.tableRect.height, 1e-4f)
        assertEquals(fallback.lastTarget, out.lastTarget)
        assertEquals(fallback.flags.lines, out.flags.lines)
        assertEquals(false, out.flags.ghost)
        assertEquals(fallback.flags.suitFilter, out.flags.suitFilter)
        assertEquals(fallback.flags.playableOnly, out.flags.playableOnly)
        assertEquals(false, out.flags.combo)
        assertEquals(true, out.flags.solidLines)
        assertEquals(fallback.flags.tableOverlay, out.flags.tableOverlay)
        assertEquals(fallback.flags.multiRail, out.flags.multiRail)
        assertEquals(CueProfile.MAX_STAT, out.cueProfile.force)
        assertEquals(CueProfile.MIN_STAT, out.cueProfile.aim)
        assertEquals(13, out.cueProfile.spin)
        assertEquals(CueProfile.MIN_STAT, out.cueProfile.time)
        assertEquals(CueProfile.MAX_REBOUND, out.cueProfile.cushionRebound, 1e-4f)
        assertEquals(-CueProfile.MAX_SIDE_SPIN, out.cueProfile.shotSideSpin)
        assertEquals(fallback.colorArgb, out.colorArgb)
    }

    @Test
    fun testBadInputsReturnFallback() {
        val tmp = File.createTempFile("pool-aim-bad-", ".json")
        tmp.deleteOnExit()

        tmp.writeText("{not json")
        assertEquals(fallback, PoolAimConfig.load(tmp, fallback))

        tmp.writeText("[".repeat(100))
        assertEquals(fallback, PoolAimConfig.load(tmp, fallback))

        tmp.writeText(" ".repeat(PoolAimConfig.MAX_CONFIG_BYTES + 1))
        assertEquals(fallback, PoolAimConfig.load(tmp, fallback))
    }

    @Test
    fun testThemeCyclingWraps() {
        val first = PoolAimThemes.THEMES.first()
        val second = PoolAimThemes.nextTheme(first.rgbInt)
        assertEquals(PoolAimThemes.THEMES[1], second)

        val last = PoolAimThemes.THEMES.last()
        assertEquals(first, PoolAimThemes.nextTheme(last.rgbInt))

        // Unknown color resets to first theme
        assertEquals(first, PoolAimThemes.nextTheme(0xFF123456.toInt()))
    }

    @Test
    fun testDefaultForScreenUsesOfficialTwoToOneAspectOnPhoneAndTablet() {
        val phone = PoolAimSettings.defaultForScreen(2400, 1080)
        assertEquals(
            PoolAimSettings.TABLE_ASPECT_RATIO,
            phone.tableRect.width / phone.tableRect.height,
            1e-3f
        )
        assertTrue(PoolAimSettings.isValidTableAspect(phone.tableRect))

        val tablet = PoolAimSettings.defaultForScreen(2048, 1536)
        assertEquals(
            PoolAimSettings.TABLE_ASPECT_RATIO,
            tablet.tableRect.width / tablet.tableRect.height,
            1e-3f
        )
        assertTrue(PoolAimSettings.isValidTableAspect(tablet.tableRect))

        // Out-of-spec crooked table rects must be rejected by isValidTableAspect
        assertFalse(PoolAimSettings.isValidTableAspect(Rect4(0f, 0f, 896f, 467f))) // old 1.918:1 rubber overshoot
        assertFalse(PoolAimSettings.isValidTableAspect(Rect4(0f, 0f, 1000f, 420f)))
    }

    @Test
    fun testCueProfilePhysicsScaling() {
        val beginner = CueProfile(force = 2, aim = 2, spin = 2, time = 2, shotSideSpin = 2)
        val legendary = CueProfile(force = 13, aim = 13, spin = 13, time = 13, shotSideSpin = 2)
        assertTrue(legendary.maxReachTableWidths > beginner.maxReachTableWidths)
        assertTrue(legendary.maxFeasibleRails > beginner.maxFeasibleRails)
        assertTrue(legendary.maxPlayableCutDeg > beginner.maxPlayableCutDeg)
        assertTrue(legendary.railSpinKick() > beginner.railSpinKick())
        assertTrue(legendary.turnTimeSeconds > beginner.turnTimeSeconds)
    }
}
