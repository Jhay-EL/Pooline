package com.example.pooline.core

import org.junit.Assert.assertEquals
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
            flags = PoolAimFlags(lines = false, ghost = false, kick = false, animate = false, snap = true),
            lineThickness = 5,
            overlayOpacity = 0.5f,
            colorArgb = PoolAimThemes.THEMES[2].rgbInt,
            ballRadiusRatio = 0.0175f
        )
        PoolAimConfig.save(input, tmp)
        val out = PoolAimConfig.load(tmp, fallback)

        assertEquals(input.tableRect, out.tableRect)
        assertEquals(input.p1, out.p1)
        assertEquals(input.p2, out.p2)
        assertEquals(input.marker, out.marker)
        assertEquals("p1", out.lastTarget)
        assertEquals(input.flags, out.flags)
        assertEquals(5, out.lineThickness)
        assertEquals(0.5f, out.overlayOpacity, 1e-4f)
        assertEquals(input.colorArgb, out.colorArgb)
        assertEquals(0.0175f, out.ballRadiusRatio, 1e-4f)
    }

    @Test
    fun testRejectsGarbageAndClampsRanges() {
        val raw = """
            {
              "p1": ["a", 1],
              "visuals": {"thickness": 9999, "opacity": -4, "ball_radius_ratio": 9.9},
              "color": [999, -1, "x"],
              "table_rect": [0, 0, 1, 1],
              "last_target": "evil",
              "toggles": {"lines": "yes", "ghost": false}
            }
        """.trimIndent()
        val out = PoolAimConfig.sanitize(raw, fallback)
        assertEquals(10, out.lineThickness)
        assertEquals(0.3f, out.overlayOpacity, 1e-4f)
        assertEquals(PoolAimSettings.MAX_BALL_RADIUS_RATIO, out.ballRadiusRatio, 1e-4f)
        assertEquals(120f, out.tableRect.width, 1e-4f)
        assertEquals(80f, out.tableRect.height, 1e-4f)
        assertEquals(fallback.lastTarget, out.lastTarget)
        assertEquals(fallback.flags.lines, out.flags.lines)
        assertEquals(false, out.flags.ghost)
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
}
