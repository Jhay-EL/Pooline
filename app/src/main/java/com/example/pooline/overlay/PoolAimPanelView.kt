package com.example.pooline.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.example.pooline.core.CueProfile
import com.example.pooline.core.PoolAimFlags
import com.example.pooline.core.PoolAimSettings
import com.example.pooline.core.PoolAimTheme
import com.example.pooline.core.PoolAimThemes
import kotlin.math.roundToInt

/**
 * Clean dark glassmorphic settings drawer for Pooline Pocket Lines & Ghost-Ball aiming.
 */
class PoolAimPanelView(
    context: Context,
    initialSettings: PoolAimSettings,
    private val onFlagsChanged: (PoolAimFlags) -> Unit,
    private val onCueProfileChanged: (CueProfile) -> Unit,
    private val onThicknessChanged: (Int) -> Unit,
    private val onLineOpacityChanged: (Float) -> Unit,
    private val onOpacityChanged: (Float) -> Unit,
    private val onThemeSelected: (PoolAimTheme) -> Unit,
    private val onPickBall: () -> Unit,
    private val onAutoAlign: () -> Unit,
    private val onReset: () -> Unit,
    private val onSave: () -> Unit,
    private val onLoad: () -> Unit,
    private val onClosePanel: () -> Unit,
    private val onStopOverlay: () -> Unit
) : ScrollView(context) {

    private val density = resources.displayMetrics.density
    private var flags: PoolAimFlags = initialSettings.flags
    private var cueProfile: CueProfile = initialSettings.cueProfile.sanitized()

    private val switches = LinkedHashMap<String, Switch>()
    private var syncing = false
    private lateinit var forceLabel: TextView
    private lateinit var forceSeek: SeekBar
    private lateinit var aimLabel: TextView
    private lateinit var aimSeek: SeekBar
    private lateinit var spinLabel: TextView
    private lateinit var spinSeek: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var timeSeek: SeekBar
    private lateinit var reboundLabel: TextView
    private lateinit var reboundSeek: SeekBar
    private val sideSpinChips = LinkedHashMap<Int, TextView>()
    private lateinit var thickSeek: SeekBar
    private lateinit var lineOpacitySeek: SeekBar
    private lateinit var opacitySeek: SeekBar

    init {
        isVerticalScrollBarEnabled = false
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(Color.argb(242, 13, 18, 30))
            setStroke((1 * density).toInt(), Color.argb(65, 56, 189, 248))
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (14 * density).toInt()
            setPadding(p, (12 * density).toInt(), p, (12 * density).toInt())
        }

        // Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "🎱  Pooline"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(241, 245, 249))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(context).apply {
            text = "✕"
            textSize = 15f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
            setOnClickListener { onClosePanel() }
        }
        header.addView(title)
        header.addView(closeBtn)
        container.addView(header)

        // Toggles
        container.addView(sectionLabel("SHOT GUIDES"))
        addToggleRow(container, "lines", "Show pocket lines", flags.lines) { flags = flags.copy(lines = it) }
        addToggleRow(container, "tableOverlay", "Show table outline", flags.tableOverlay) { flags = flags.copy(tableOverlay = it) }
        addToggleRow(container, "playableOnly", "✅ Possible shots only", flags.playableOnly) { flags = flags.copy(playableOnly = it) }
        addToggleRow(container, "combo", "🔗 Combination (plant) shots", flags.combo) { flags = flags.copy(combo = it) }
        addToggleRow(container, "ghost", "👻 Ghost ball & deflection", flags.ghost) { flags = flags.copy(ghost = it) }
        addToggleRow(container, "single", "✨ Focus best shot", flags.single) { flags = flags.copy(single = it) }
        addToggleRow(container, "redline", "🔴 Redline / amber warnings", flags.redline) { flags = flags.copy(redline = it) }
        addToggleRow(container, "bank", "Bank shot pocket lines", flags.bank) { flags = flags.copy(bank = it) }
        addToggleRow(container, "kick", "⚡ Snooker kick & escape", flags.kick) { flags = flags.copy(kick = it) }
        addToggleRow(container, "multiRail", "🔥 Full-power multi-rail (1–8)", flags.multiRail) { flags = flags.copy(multiRail = it) }
        addToggleRow(container, "snap", "🎯 1-shot Shizuku table scan", flags.snap) { flags = flags.copy(snap = it) }
        addToggleRow(container, "suitFilter", "🎱 Filter Solids / Stripes", flags.suitFilter) { flags = flags.copy(suitFilter = it) }
        addToggleRow(container, "hud", "Top status pill", flags.hud) { flags = flags.copy(hud = it) }
        addToggleRow(container, "animate", "Animated flow pulses", flags.animate && !flags.solidLines) { checked ->
            flags = if (checked) flags.copy(animate = true, solidLines = false) else flags.copy(animate = false)
            if (checked) {
                syncing = true
                switches["solidLines"]?.isChecked = false
                syncing = false
            }
        }

        // Cue Stick Stats & Physics Calibration
        container.addView(sectionLabel("CUE STICK & PHYSICS"))
        addLabeledSliderRow(
            container,
            labelText = formatForceLabel(cueProfile.force),
            minVal = CueProfile.MIN_STAT,
            maxVal = CueProfile.MAX_STAT,
            current = cueProfile.force
        ) { v ->
            cueProfile = cueProfile.copy(force = v).sanitized()
            forceLabel.text = formatForceLabel(cueProfile.force)
            onCueProfileChanged(cueProfile)
        }.also { (lbl, sb) -> forceLabel = lbl; forceSeek = sb }

        addLabeledSliderRow(
            container,
            labelText = "Aim: ${cueProfile.aim}/13",
            minVal = CueProfile.MIN_STAT,
            maxVal = CueProfile.MAX_STAT,
            current = cueProfile.aim
        ) { v ->
            cueProfile = cueProfile.copy(aim = v).sanitized()
            aimLabel.text = "Aim: ${cueProfile.aim}/13"
            onCueProfileChanged(cueProfile)
        }.also { (lbl, sb) -> aimLabel = lbl; aimSeek = sb }

        addLabeledSliderRow(
            container,
            labelText = "Spin: ${cueProfile.spin}/13",
            minVal = CueProfile.MIN_STAT,
            maxVal = CueProfile.MAX_STAT,
            current = cueProfile.spin
        ) { v ->
            cueProfile = cueProfile.copy(spin = v).sanitized()
            spinLabel.text = "Spin: ${cueProfile.spin}/13"
            onCueProfileChanged(cueProfile)
        }.also { (lbl, sb) -> spinLabel = lbl; spinSeek = sb }

        addLabeledSliderRow(
            container,
            labelText = formatTimeLabel(cueProfile),
            minVal = CueProfile.MIN_STAT,
            maxVal = CueProfile.MAX_STAT,
            current = cueProfile.time
        ) { v ->
            cueProfile = cueProfile.copy(time = v).sanitized()
            timeLabel.text = formatTimeLabel(cueProfile)
            onCueProfileChanged(cueProfile)
        }.also { (lbl, sb) -> timeLabel = lbl; timeSeek = sb }

        addLabeledSliderRow(
            container,
            labelText = formatReboundLabel(cueProfile.cushionRebound),
            minVal = 85,
            maxVal = 115,
            current = (cueProfile.cushionRebound * 100f).roundToInt()
        ) { pct ->
            cueProfile = cueProfile.copy(cushionRebound = pct / 100f).sanitized()
            reboundLabel.text = formatReboundLabel(cueProfile.cushionRebound)
            onCueProfileChanged(cueProfile)
        }.also { (lbl, sb) -> reboundLabel = lbl; reboundSeek = sb }

        // 1-tap Active Side Spin (English) chip bar: L3 L2 L1 C R1 R2 R3
        val englishRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (5 * density).toInt(), 0, (4 * density).toInt())
        }
        val englishTitle = TextView(context).apply {
            text = "English"
            textSize = 11.5f
            setTextColor(Color.rgb(203, 213, 225))
            setPadding(0, 0, (6 * density).toInt(), 0)
        }
        englishRow.addView(englishTitle)
        for (level in -CueProfile.MAX_SIDE_SPIN..CueProfile.MAX_SIDE_SPIN) {
            val chipLabel = when {
                level < 0 -> "L${-level}"
                level > 0 -> "R$level"
                else -> "C"
            }
            val chip = TextView(context).apply {
                text = chipLabel
                textSize = 10.5f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (level < CueProfile.MAX_SIDE_SPIN) (3 * density).toInt() else 0
                }
                setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
                setOnClickListener {
                    cueProfile = cueProfile.copy(shotSideSpin = level).sanitized()
                    updateSideSpinChipStyles()
                    onCueProfileChanged(cueProfile)
                }
            }
            sideSpinChips[level] = chip
            englishRow.addView(chip)
        }
        container.addView(englishRow)
        updateSideSpinChipStyles()

        // Appearance sliders & straight-line toggle
        container.addView(sectionLabel("APPEARANCE"))
        addToggleRow(container, "solidLines", "📏 Straight solid lines", flags.solidLines) { checked ->
            flags = if (checked) flags.copy(solidLines = true, animate = false) else flags.copy(solidLines = false)
            if (checked) {
                syncing = true
                switches["animate"]?.isChecked = false
                syncing = false
            }
        }
        thickSeek = addSliderRow(container, "Line thickness", 1, 10, initialSettings.lineThickness) {
            onThicknessChanged(it)
        }
        lineOpacitySeek = addSliderRow(container, "Line opacity", 15, 100, (initialSettings.lineOpacity * 100).toInt()) {
            onLineOpacityChanged((it / 100f).coerceIn(0.15f, 1.0f))
        }
        opacitySeek = addSliderRow(container, "Overlay opacity", 30, 100, (initialSettings.overlayOpacity * 100).toInt()) {
            onOpacityChanged((it / 100f).coerceIn(0.3f, 1.0f))
        }

        // Theme Swatches
        container.addView(sectionLabel("COLOUR THEME"))
        val swatchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * density).toInt(), 0, (8 * density).toInt())
        }
        for (theme in PoolAimThemes.THEMES) {
            val swatch = View(context).apply {
                val sz = (26 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginEnd = (7 * density).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.rgbInt)
                    setStroke((2 * density).toInt(), Color.argb(140, 255, 255, 255))
                }
                setOnClickListener { onThemeSelected(theme) }
            }
            swatchRow.addView(swatch)
        }
        container.addView(swatchRow)

        // Actions
        addActionRow(
            container,
            makeGridButton("🎯 Tap Ball", Color.rgb(52, 211, 153)) { onPickBall() },
            makeGridButton("✨ Align Table", Color.rgb(56, 189, 248)) { onAutoAlign() }
        )
        addActionRow(container, makeGridButton("Save") { onSave() }, makeGridButton("Load") { onLoad() })
        addActionRow(
            container,
            makeGridButton("Reset Defaults") { onReset() },
            makeGridButton("Stop Overlay", Color.rgb(248, 113, 113)) { onStopOverlay() }
        )

        val footer = TextView(context).apply {
            text = "Passive Pocket Lines · 1-shot Shizuku · offline only"
            textSize = 10.5f
            setTextColor(Color.rgb(100, 116, 139))
            setPadding(0, (8 * density).toInt(), 0, 0)
        }
        container.addView(footer)

        addView(container)
    }

    fun syncFromSettings(settings: PoolAimSettings) {
        syncing = true
        flags = settings.flags
        switches["lines"]?.isChecked = flags.lines
        switches["tableOverlay"]?.isChecked = flags.tableOverlay
        switches["playableOnly"]?.isChecked = flags.playableOnly
        switches["combo"]?.isChecked = flags.combo
        switches["ghost"]?.isChecked = flags.ghost
        switches["single"]?.isChecked = flags.single
        switches["redline"]?.isChecked = flags.redline
        switches["bank"]?.isChecked = flags.bank
        switches["kick"]?.isChecked = flags.kick
        switches["multiRail"]?.isChecked = flags.multiRail
        switches["snap"]?.isChecked = flags.snap
        switches["suitFilter"]?.isChecked = flags.suitFilter
        switches["hud"]?.isChecked = flags.hud
        switches["animate"]?.isChecked = flags.animate && !flags.solidLines
        switches["solidLines"]?.isChecked = flags.solidLines
        thickSeek.progress = (settings.lineThickness - 1).coerceIn(0, 9)
        lineOpacitySeek.progress = ((settings.lineOpacity * 100).toInt() - 15).coerceIn(0, 85)
        opacitySeek.progress = ((settings.overlayOpacity * 100).toInt() - 30).coerceIn(0, 70)
        cueProfile = settings.cueProfile.sanitized()
        forceLabel.text = formatForceLabel(cueProfile.force)
        forceSeek.progress = (cueProfile.force - CueProfile.MIN_STAT).coerceIn(0, CueProfile.MAX_STAT - CueProfile.MIN_STAT)
        aimLabel.text = "Aim: ${cueProfile.aim}/13"
        aimSeek.progress = (cueProfile.aim - CueProfile.MIN_STAT).coerceIn(0, CueProfile.MAX_STAT - CueProfile.MIN_STAT)
        spinLabel.text = "Spin: ${cueProfile.spin}/13"
        spinSeek.progress = (cueProfile.spin - CueProfile.MIN_STAT).coerceIn(0, CueProfile.MAX_STAT - CueProfile.MIN_STAT)
        timeLabel.text = formatTimeLabel(cueProfile)
        timeSeek.progress = (cueProfile.time - CueProfile.MIN_STAT).coerceIn(0, CueProfile.MAX_STAT - CueProfile.MIN_STAT)
        reboundLabel.text = formatReboundLabel(cueProfile.cushionRebound)
        reboundSeek.progress = ((cueProfile.cushionRebound * 100f).roundToInt() - 85).coerceIn(0, 30)
        updateSideSpinChipStyles()
        syncing = false
    }

    private fun formatForceLabel(force: Int): String = "Force: $force/13"

    private fun formatTimeLabel(cp: CueProfile): String = "Time: ${cp.time}/13 (${cp.turnTimeSeconds}s)"

    private fun formatReboundLabel(rebound: Float): String =
        String.format("Rebound: %.2f×", rebound)

    private fun updateSideSpinChipStyles() {
        for ((level, tv) in sideSpinChips) {
            val active = level == cueProfile.shotSideSpin
            tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.setTextColor(if (active) Color.rgb(4, 18, 11) else Color.rgb(203, 213, 225))
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 6f * density
                if (active) {
                    val accent = if (level == 0) Color.rgb(56, 189, 248) else Color.rgb(244, 114, 182)
                    setColor(accent)
                } else {
                    setColor(Color.argb(26, 255, 255, 255))
                    setStroke((1 * density).toInt(), Color.argb(40, 148, 163, 184))
                }
            }
        }
    }

    private fun addLabeledSliderRow(
        parent: LinearLayout,
        labelText: String,
        minVal: Int,
        maxVal: Int,
        current: Int,
        onChanged: (Int) -> Unit
    ): Pair<TextView, SeekBar> {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (3 * density).toInt(), 0, (3 * density).toInt())
        }
        val tv = TextView(context).apply {
            text = labelText
            textSize = 11.5f
            setTextColor(Color.rgb(232, 234, 240))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sb = SeekBar(context).apply {
            max = maxVal - minVal
            progress = (current - minVal).coerceIn(0, max)
            layoutParams = LinearLayout.LayoutParams((118 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && !syncing) onChanged(minVal + progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        row.addView(tv)
        row.addView(sb)
        parent.addView(row)
        return tv to sb
    }

    private fun sectionLabel(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 10.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(56, 189, 248))
        setPadding(0, (8 * density).toInt(), 0, (2 * density).toInt())
    }

    private fun addToggleRow(
        parent: LinearLayout,
        key: String,
        label: String,
        checked: Boolean,
        update: (Boolean) -> Unit
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (3 * density).toInt(), 0, (3 * density).toInt())
        }
        val tv = TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.rgb(232, 234, 240))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = Switch(context).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked ->
                if (syncing) return@setOnCheckedChangeListener
                update(isChecked)
                onFlagsChanged(flags)
            }
        }
        switches[key] = sw
        row.addView(tv)
        row.addView(sw)
        parent.addView(row)
    }

    private fun addSliderRow(
        parent: LinearLayout,
        label: String,
        minVal: Int,
        maxVal: Int,
        current: Int,
        onChanged: (Int) -> Unit
    ): SeekBar {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
        }
        val tv = TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.rgb(232, 234, 240))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sb = SeekBar(context).apply {
            max = maxVal - minVal
            progress = (current - minVal).coerceIn(0, max)
            layoutParams = LinearLayout.LayoutParams((125 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) onChanged(minVal + progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        row.addView(tv)
        row.addView(sb)
        parent.addView(row)
        return sb
    }

    private fun addActionRow(parent: LinearLayout, left: View, right: View) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (3 * density).toInt(), 0, (3 * density).toInt())
        }
        left.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = (6 * density).toInt()
        }
        right.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(left)
        row.addView(right)
        parent.addView(row)
    }

    private fun makeGridButton(
        label: String,
        textColor: Int = Color.rgb(232, 234, 240),
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(textColor)
        setPadding((6 * density).toInt(), (7 * density).toInt(), (6 * density).toInt(), (7 * density).toInt())
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * density
            setColor(Color.argb(24, 255, 255, 255))
            setStroke((1 * density).toInt(), Color.argb(38, 255, 255, 255))
        }
        setOnClickListener { onClick() }
    }
}
