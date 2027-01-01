package com.example.pooline.core

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * Feature toggle flags matching `8-Ball-Pool-Aim-tool` (`DEFAULT_FLAGS`).
 */
data class PoolAimFlags(
    val lines: Boolean = true,
    val single: Boolean = false,
    val bank: Boolean = true,
    val doubleBank: Boolean = false,
    val ghost: Boolean = true,
    val kick: Boolean = true,
    val hud: Boolean = true,
    val animate: Boolean = true,
    val snap: Boolean = true,
    val autoFollow: Boolean = false,
    val redline: Boolean = true,
    val suitFilter: Boolean = true,
    val playableOnly: Boolean = true,
    val combo: Boolean = true,
    val solidLines: Boolean = false,
    val tableOverlay: Boolean = true,
    val multiRail: Boolean = true
)

/**
 * Equipped 8 Ball Pool cue stick stats (1..13 bars: 1..10 base cue + 11..13 Cue Collection Power)
 * plus live cushion-rebound and side-spin (English) physics parameters.
 */
data class CueProfile(
    val force: Int = 8,
    val aim: Int = 8,
    val spin: Int = 8,
    val time: Int = 8,
    val cushionRebound: Float = 1.00f,
    val shotSideSpin: Int = 0
) {
    /** Max single-shot cue travel distance in table widths at 100% power for this Force stat. */
    val maxReachTableWidths: Float
        get() = 2.4f + force.coerceIn(1, MAX_STAT) * 0.34f

    /** Max feasible multi-rail bounce count reachable by this cue's Force stat. */
    val maxFeasibleRails: Int
        get() = when {
            force <= 2 -> 3
            force <= 4 -> 5
            force <= 6 -> 6
            force <= 8 -> 7
            else -> PoolAimGeometry.MAX_MULTI_RAIL_BOUNCES
        }

    /** Max playable direct cut angle adjusted by the cue's Aim stat (72°..80°). */
    val maxPlayableCutDeg: Float
        get() = (71.5f + aim.coerceIn(1, MAX_STAT) * 0.65f).coerceIn(72f, 80f)

    /** Max playable bank/kick cut angle adjusted by the cue's Aim stat (66°..75°). */
    val maxBankCutDeg: Float
        get() = (65.5f + aim.coerceIn(1, MAX_STAT) * 0.72f).coerceIn(66f, 75f)

    /** Estimated turn shot-clock budget in seconds (~22s base + ~2.5s per Time bar). */
    val turnTimeSeconds: Int
        get() = (22f + time.coerceIn(1, MAX_STAT) * 2.5f).toInt()

    /**
     * Effective tangential-to-normal cushion rebound multiplier (`tan(out) / tan(in)`).
     * Combines the user's [cushionRebound] calibration with subtle cushion compression on
     * high-power / high-Force shots.
     */
    fun effectiveReboundRatio(powerPct: Int = 60): Float {
        val highPower = ((powerPct - 70).coerceAtLeast(0) / 30f) * (force.coerceIn(1, MAX_STAT) / MAX_STAT.toFloat())
        val compressionShift = -0.025f * highPower
        return (cushionRebound + compressionShift).coerceIn(MIN_REBOUND, MAX_REBOUND)
    }

    /**
     * Tangential velocity kick imparted on cushion contact by active Left/Right English
     * (`-3..+3`), scaled by this cue's [spin] stat (`1..13`).
     * Negative = Left English (counter-clockwise from above); Positive = Right English (clockwise).
     */
    fun railSpinKick(): Float {
        if (shotSideSpin == 0) return 0f
        val spinScale = 0.45f + (spin.coerceIn(1, MAX_STAT) / MAX_STAT.toFloat()) * 0.85f
        return (shotSideSpin.coerceIn(-MAX_SIDE_SPIN, MAX_SIDE_SPIN) / MAX_SIDE_SPIN.toFloat()) * 0.24f * spinScale
    }

    fun sanitized(): CueProfile = CueProfile(
        force = force.coerceIn(MIN_STAT, MAX_STAT),
        aim = aim.coerceIn(MIN_STAT, MAX_STAT),
        spin = spin.coerceIn(MIN_STAT, MAX_STAT),
        time = time.coerceIn(MIN_STAT, MAX_STAT),
        cushionRebound = if (cushionRebound.isFinite()) cushionRebound.coerceIn(MIN_REBOUND, MAX_REBOUND) else 1.00f,
        shotSideSpin = shotSideSpin.coerceIn(-MAX_SIDE_SPIN, MAX_SIDE_SPIN)
    )

    companion object {
        const val MIN_STAT = 1
        const val MAX_STAT = 13
        const val MIN_REBOUND = 0.85f
        const val MAX_REBOUND = 1.15f
        const val MAX_SIDE_SPIN = 3
    }
}

/**
 * Full persisted overlay state.
 */
data class PoolAimSettings(
    val tableRect: Rect4,
    val p1: PointF2,
    val p2: PointF2,
    val marker: PointF2,
    val lastTarget: String = "p2",
    val flags: PoolAimFlags = PoolAimFlags(),
    val cueProfile: CueProfile = CueProfile(),
    val lineThickness: Int = 3,
    val overlayOpacity: Float = 0.95f,
    val lineOpacity: Float = 1.0f,
    val colorArgb: Int = PoolAimThemes.THEMES[2].rgbInt // Cyber Cyan: high-contrast & ignored by white cue tracker
) {
    /** Unified fixed source of truth for ball radius across geometry, vision, and overlay rendering. */
    val ballRadius: Float
        get() = (tableRect.width * DEFAULT_BALL_RADIUS_RATIO).coerceAtLeast(4f)

    companion object {
        // Measured directly from real 8 Ball Pool gameplay frames (3D rendered balls & in-game
        // white aim circle against exact 2.000:1 inner cushion noses: 36.25/2452 = 0.01478,
        // 17.5/1186 = 0.01476, 26.8/1801 = 0.01488).
        const val DEFAULT_BALL_RADIUS_RATIO = 0.01480f
        const val TABLE_ASPECT_RATIO = 2.000f
        private const val MIN_VALID_TABLE_ASPECT = 1.92f
        private const val MAX_VALID_TABLE_ASPECT = 2.08f

        fun isValidTableAspect(rect: Rect4): Boolean {
            val aspect = rect.width / rect.height
            return aspect in MIN_VALID_TABLE_ASPECT..MAX_VALID_TABLE_ASPECT
        }

        fun defaultForScreen(screenWidth: Int, screenHeight: Int): PoolAimSettings {
            val w = screenWidth.coerceAtLeast(320).toFloat()
            val h = screenHeight.coerceAtLeast(240).toFloat()
            val screenAspect = w / h

            val rect = if (screenAspect < 1.55f) {
                // Tablet / 4:3–16:10 layout (iPad/iPadHD pack from resolutionSettings.plist:
                // playable width = 793.5 / 1024 = 77.49% of width, exact 2.000:1 aspect).
                val tableW = (w * 0.7749f).coerceAtLeast(120f)
                val tableH = (tableW / TABLE_ASPECT_RATIO).coerceAtLeast(80f)
                val left = ((w - tableW) * 0.5f).coerceIn(0f, (w - tableW).coerceAtLeast(0f))
                val top = ((h - tableH) * 0.58f).coerceIn(0f, (h - tableH).coerceAtLeast(0f))
                Rect4(left, top, left + tableW, top + tableH)
            } else {
                // Phone landscape layout (HD pack from resolutionSettings.plist:
                // top=24.63%, bottom=89.94% (height=65.31%), aspect=2.000:1, centerX=49.65%).
                val top = h * 0.2463f
                val maxTableW = w * 0.86f
                val tableH = (h * 0.6531f).coerceAtMost(maxTableW / TABLE_ASPECT_RATIO).coerceAtLeast(80f)
                val tableW = (tableH * TABLE_ASPECT_RATIO).coerceAtMost(maxTableW).coerceAtLeast(120f)
                val left = (w * 0.4965f - tableW * 0.5f).coerceIn(0f, (w - tableW).coerceAtLeast(0f))
                Rect4(left, top, left + tableW, top + tableH)
            }
            return PoolAimSettings(
                tableRect = rect,
                p1 = PointF2(rect.left + rect.width * 0.25f, rect.centerY),
                p2 = PointF2(rect.right - rect.width * 0.25f, rect.centerY),
                marker = rect.center,
                lastTarget = "p2"
            )
        }
    }
}

/**
 * Safe, validated, atomic JSON config persistence ported from `src/pool_aim/config.py`.
 * Uses pure Kotlin serialization/parsing so it runs cleanly in JVM unit tests without Android JSON stubs.
 */
object PoolAimConfig {

    const val MAX_CONFIG_BYTES = 64 * 1024
    const val MAX_COORD = 20000f

    fun save(settings: PoolAimSettings, file: File): File {
        file.parentFile?.mkdirs()
        val json = serialize(settings)
        val tmp = File(file.parentFile, ".config-${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(json.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
        return file
    }

    fun load(file: File, fallback: PoolAimSettings): PoolAimSettings {
        if (!file.isFile || file.length() > MAX_CONFIG_BYTES) return fallback
        return try {
            val text = file.readText(StandardCharsets.UTF_8)
            sanitize(text, fallback)
        } catch (_: Throwable) {
            fallback
        }
    }

    internal fun serialize(s: PoolAimSettings): String {
        val r = (s.colorArgb ushr 16) and 0xFF
        val g = (s.colorArgb ushr 8) and 0xFF
        val b = s.colorArgb and 0xFF
        val a = (s.colorArgb ushr 24) and 0xFF
        return buildString {
            appendLine("{")
            appendLine("  \"table_rect\": [${s.tableRect.left}, ${s.tableRect.top}, ${s.tableRect.width}, ${s.tableRect.height}],")
            appendLine("  \"p1\": [${s.p1.x}, ${s.p1.y}],")
            appendLine("  \"p2\": [${s.p2.x}, ${s.p2.y}],")
            appendLine("  \"marker\": [${s.marker.x}, ${s.marker.y}],")
            appendLine("  \"last_target\": \"${if (s.lastTarget == "p1") "p1" else "p2"}\",")
            appendLine("  \"toggles\": {")
            appendLine("    \"lines\": ${s.flags.lines},")
            appendLine("    \"single\": ${s.flags.single},")
            appendLine("    \"bank\": ${s.flags.bank},")
            appendLine("    \"double_bank\": ${s.flags.doubleBank},")
            appendLine("    \"ghost\": ${s.flags.ghost},")
            appendLine("    \"kick\": ${s.flags.kick},")
            appendLine("    \"hud\": ${s.flags.hud},")
            appendLine("    \"animate\": ${s.flags.animate},")
            appendLine("    \"snap\": ${s.flags.snap},")
            appendLine("    \"auto_follow\": ${s.flags.autoFollow},")
            appendLine("    \"redline\": ${s.flags.redline},")
            appendLine("    \"suit_filter\": ${s.flags.suitFilter},")
            appendLine("    \"playable_only\": ${s.flags.playableOnly},")
            appendLine("    \"combo\": ${s.flags.combo},")
            appendLine("    \"solid_lines\": ${s.flags.solidLines},")
            appendLine("    \"table_overlay\": ${s.flags.tableOverlay},")
            appendLine("    \"multi_rail\": ${s.flags.multiRail}")
            appendLine("  },")
            appendLine("  \"cue_profile\": {")
            val cp = s.cueProfile.sanitized()
            appendLine("    \"force\": ${cp.force},")
            appendLine("    \"aim\": ${cp.aim},")
            appendLine("    \"spin\": ${cp.spin},")
            appendLine("    \"time\": ${cp.time},")
            appendLine("    \"cushion_rebound\": ${cp.cushionRebound},")
            appendLine("    \"shot_side_spin\": ${cp.shotSideSpin}")
            appendLine("  },")
            appendLine("  \"visuals\": {")
            appendLine("    \"thickness\": ${s.lineThickness.coerceIn(1, 10)},")
            appendLine("    \"opacity\": ${s.overlayOpacity.coerceIn(0.3f, 1.0f)},")
            appendLine("    \"line_opacity\": ${s.lineOpacity.coerceIn(0.15f, 1.0f)}")
            appendLine("  },")
            appendLine("  \"color\": [$r, $g, $b, $a]")
            append("}")
        }
    }

    internal fun sanitize(rawJson: String, fallback: PoolAimSettings): PoolAimSettings {
        if (rawJson.length > MAX_CONFIG_BYTES) return fallback
        val root = SimpleJson.parseObject(rawJson) ?: return fallback

        val tableRect = parseRect4(root["table_rect"]) ?: fallback.tableRect
        val p1 = PoolAimGeometry.clampToRect(parsePair(root["p1"]) ?: fallback.p1, tableRect)
        val p2 = PoolAimGeometry.clampToRect(parsePair(root["p2"]) ?: fallback.p2, tableRect)
        val marker = PoolAimGeometry.clampToRect(parsePair(root["marker"]) ?: fallback.marker, tableRect)

        val lastTarget = when (root["last_target"]) {
            "p1" -> "p1"
            "p2" -> "p2"
            else -> fallback.lastTarget
        }

        val togglesMap = root["toggles"] as? Map<*, *>
        val flags = if (togglesMap != null) {
            PoolAimFlags(
                lines = togglesMap["lines"] as? Boolean ?: fallback.flags.lines,
                single = togglesMap["single"] as? Boolean ?: fallback.flags.single,
                bank = togglesMap["bank"] as? Boolean ?: fallback.flags.bank,
                doubleBank = togglesMap["double_bank"] as? Boolean ?: fallback.flags.doubleBank,
                ghost = togglesMap["ghost"] as? Boolean ?: fallback.flags.ghost,
                kick = togglesMap["kick"] as? Boolean ?: fallback.flags.kick,
                hud = togglesMap["hud"] as? Boolean ?: fallback.flags.hud,
                animate = togglesMap["animate"] as? Boolean ?: fallback.flags.animate,
                snap = togglesMap["snap"] as? Boolean ?: fallback.flags.snap,
                autoFollow = togglesMap["auto_follow"] as? Boolean ?: fallback.flags.autoFollow,
                redline = togglesMap["redline"] as? Boolean ?: fallback.flags.redline,
                suitFilter = togglesMap["suit_filter"] as? Boolean ?: fallback.flags.suitFilter,
                playableOnly = togglesMap["playable_only"] as? Boolean ?: fallback.flags.playableOnly,
                combo = togglesMap["combo"] as? Boolean ?: fallback.flags.combo,
                solidLines = togglesMap["solid_lines"] as? Boolean ?: fallback.flags.solidLines,
                tableOverlay = togglesMap["table_overlay"] as? Boolean ?: fallback.flags.tableOverlay,
                multiRail = togglesMap["multi_rail"] as? Boolean ?: fallback.flags.multiRail
            )
        } else {
            fallback.flags
        }

        val cueMap = root["cue_profile"] as? Map<*, *>
        val cueProfile = if (cueMap != null) {
            CueProfile(
                force = parseNum(cueMap["force"], CueProfile.MIN_STAT.toFloat(), CueProfile.MAX_STAT.toFloat())?.toInt()
                    ?: fallback.cueProfile.force,
                aim = parseNum(cueMap["aim"], CueProfile.MIN_STAT.toFloat(), CueProfile.MAX_STAT.toFloat())?.toInt()
                    ?: fallback.cueProfile.aim,
                spin = parseNum(cueMap["spin"], CueProfile.MIN_STAT.toFloat(), CueProfile.MAX_STAT.toFloat())?.toInt()
                    ?: fallback.cueProfile.spin,
                time = parseNum(cueMap["time"], CueProfile.MIN_STAT.toFloat(), CueProfile.MAX_STAT.toFloat())?.toInt()
                    ?: fallback.cueProfile.time,
                cushionRebound = parseNum(cueMap["cushion_rebound"], CueProfile.MIN_REBOUND, CueProfile.MAX_REBOUND)
                    ?: fallback.cueProfile.cushionRebound,
                shotSideSpin = parseNum(
                    cueMap["shot_side_spin"],
                    -CueProfile.MAX_SIDE_SPIN.toFloat(),
                    CueProfile.MAX_SIDE_SPIN.toFloat()
                )?.toInt() ?: fallback.cueProfile.shotSideSpin
            ).sanitized()
        } else {
            fallback.cueProfile
        }

        val visualsMap = root["visuals"] as? Map<*, *>
        val thickness = parseNum(visualsMap?.get("thickness"), 1f, 10f)?.toInt() ?: fallback.lineThickness
        val opacity = parseNum(visualsMap?.get("opacity"), 0.3f, 1.0f) ?: fallback.overlayOpacity
        val lineOpacity = parseNum(visualsMap?.get("line_opacity"), 0.15f, 1.0f) ?: fallback.lineOpacity
        val colorArgb = parseColor(root["color"]) ?: fallback.colorArgb

        return PoolAimSettings(
            tableRect = tableRect,
            p1 = p1,
            p2 = p2,
            marker = marker,
            lastTarget = lastTarget,
            flags = flags,
            cueProfile = cueProfile,
            lineThickness = thickness,
            overlayOpacity = opacity,
            lineOpacity = lineOpacity,
            colorArgb = colorArgb
        )
    }

    private fun parseNum(v: Any?, lo: Float, hi: Float): Float? {
        if (v !is Number) return null
        val f = v.toFloat()
        if (!f.isFinite()) return null
        return f.coerceIn(lo, hi)
    }

    private fun parsePair(v: Any?): PointF2? {
        val list = v as? List<*> ?: return null
        if (list.size != 2) return null
        val x = parseNum(list[0], -MAX_COORD, MAX_COORD) ?: return null
        val y = parseNum(list[1], -MAX_COORD, MAX_COORD) ?: return null
        return PointF2(x, y)
    }

    private fun parseRect4(v: Any?): Rect4? {
        val list = v as? List<*> ?: return null
        if (list.size != 4) return null
        val left = parseNum(list[0], -MAX_COORD, MAX_COORD) ?: return null
        val top = parseNum(list[1], -MAX_COORD, MAX_COORD) ?: return null
        val width = parseNum(list[2], 120f, MAX_COORD) ?: return null
        val height = parseNum(list[3], 80f, MAX_COORD) ?: return null
        return Rect4(left, top, left + width, top + height)
    }

    private fun parseColor(v: Any?): Int? {
        val list = v as? List<*> ?: return null
        if (list.size != 3 && list.size != 4) return null
        val r = parseNum(list[0], 0f, 255f)?.toInt() ?: return null
        val g = parseNum(list[1], 0f, 255f)?.toInt() ?: return null
        val b = parseNum(list[2], 0f, 255f)?.toInt() ?: return null
        val a = if (list.size == 4) parseNum(list[3], 0f, 255f)?.toInt() ?: return null else 255
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * Minimal, safe recursive-descent JSON parser with depth limit so config loading
 * works identically on JVM tests and Android runtime without external dependencies.
 */
internal object SimpleJson {
    private const val MAX_DEPTH = 16

    fun parseObject(input: String): Map<String, Any?>? {
        val parser = Parser(input)
        val result = parser.parseValue(0) as? Map<*, *> ?: return null
        parser.skipWhitespace()
        if (!parser.isEof()) return null
        @Suppress("UNCHECKED_CAST")
        return result as Map<String, Any?>
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun isEof(): Boolean = i >= s.length

        fun skipWhitespace() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) return null
            skipWhitespace()
            if (i >= s.length) return null
            return when (s[i]) {
                '{' -> parseObj(depth + 1)
                '[' -> parseArr(depth + 1)
                '"' -> parseStr()
                't', 'f' -> parseBool()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseObj(depth: Int): Map<String, Any?>? {
            i++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (i < s.length && s[i] == '}') {
                i++
                return map
            }
            while (i < s.length) {
                skipWhitespace()
                if (i >= s.length || s[i] != '"') return null
                val key = parseStr() ?: return null
                skipWhitespace()
                if (i >= s.length || s[i] != ':') return null
                i++
                val value = parseValue(depth) ?: return null
                map[key] = value
                skipWhitespace()
                if (i >= s.length) return null
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return map
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseArr(depth: Int): List<Any?>? {
            i++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (i < s.length && s[i] == ']') {
                i++
                return list
            }
            while (i < s.length) {
                val v = parseValue(depth) ?: return null
                list.add(v)
                skipWhitespace()
                if (i >= s.length) return null
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return list
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseStr(): String? {
            i++ // '"'
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) return null
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }

        private fun parseBool(): Boolean? {
            return when {
                s.startsWith("true", i) -> {
                    i += 4
                    true
                }
                s.startsWith("false", i) -> {
                    i += 5
                    false
                }
                else -> null
            }
        }

        private fun parseNull(): Any? {
            if (s.startsWith("null", i)) {
                i += 4
                return Unit // sentinel not matched by any type
            }
            return null
        }

        private fun parseNumber(): Double? {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) {
                if ((s[i] == '+' || s[i] == '-') && i > start && s[i - 1] != 'e' && s[i - 1] != 'E') break
                i++
            }
            val token = s.substring(start, i)
            val d = token.toDoubleOrNull() ?: return null
            return if (d.isFinite()) d else null
        }
    }
}
