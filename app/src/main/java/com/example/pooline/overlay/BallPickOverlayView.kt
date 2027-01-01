package com.example.pooline.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.pooline.core.BallShotAvailability
import com.example.pooline.core.BallSuitClassifier
import com.example.pooline.core.BallType
import com.example.pooline.core.CueProfile
import com.example.pooline.core.DetectedBall
import com.example.pooline.core.PlayerSuit
import com.example.pooline.core.PointF2
import com.example.pooline.core.PoolAimGeometry
import com.example.pooline.core.Rect4
import com.example.pooline.core.SuitSource
import kotlin.math.hypot

/**
 * Precision 1-shot scanned ball selector & micro-nudge overlay:
 * - Highlights ONLY the active player's confidently matched playable object balls
 *   (hiding cue ball, opponent balls, non-target 8-ball, and low-confidence detections).
 * - Includes compact 1-tap override chips (Auto / All / Solids / Stripes / 8) that update
 *   highlights instantaneously without re-scanning.
 * - Quick tap snaps dead-center onto the tapped ball (preferring playable target balls).
 * - Hold & slide engages 0.45× fine-precision micro-nudge for manual pixel-level positioning.
 */
class BallPickOverlayView(
    context: Context,
    private val tableRect: Rect4,
    private val ballRadius: Float,
    private val accentColor: Int,
    private val detectedBalls: List<DetectedBall> = emptyList(),
    private val detectedSuit: PlayerSuit = PlayerSuit.OPEN,
    private val suitSource: SuitSource = SuitSource.FALLBACK_OPEN,
    private val initialManualOverride: PlayerSuit? = null,
    private val initialShowAllOverride: Boolean = false,
    private val suitFilterEnabled: Boolean = true,
    private val allowCombo: Boolean = true,
    private val allowBank: Boolean = true,
    private val allowKick: Boolean = true,
    private val maxMultiRails: Int = PoolAimGeometry.MAX_MULTI_RAIL_BOUNCES,
    private val cueProfile: CueProfile = CueProfile(),
    private val overlayOrigin: () -> Pair<Int, Int>,
    private val onSuitSelectionChanged: (manualOverride: PlayerSuit?, showAll: Boolean) -> Unit = { _, _ -> },
    private val onPreviewPoint: (PointF2, Boolean) -> PointF2,
    private val onConfirmPoint: (PointF2, Boolean) -> Unit,
    private val onCancel: () -> Unit
) : FrameLayout(context) {

    private var manualOverride: PlayerSuit? = initialManualOverride
    private var showAllOverride: Boolean = initialShowAllOverride

    private val pickCanvas = PickCanvasView(context)
    private lateinit var hintTextView: TextView
    private val chipViews = LinkedHashMap<String, TextView>()
    private var ballAvailability: Map<PointF2, BallShotAvailability> = emptyMap()

    private val effectiveSuit: PlayerSuit
        get() = manualOverride ?: detectedSuit

    init {
        addView(pickCanvas, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val density = resources.displayMetrics.density
        val barContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((14 * density).toInt(), (7 * density).toInt(), (14 * density).toInt(), (7 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20 * density
                setColor(Color.argb(235, 13, 18, 30))
                setStroke((1 * density).toInt(), Color.argb(160, 16, 185, 129))
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        hintTextView = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(0, 0, (12 * density).toInt(), 0)
        }
        val cancel = TextView(context).apply {
            text = "Cancel"
            textSize = 12f
            setTextColor(Color.rgb(248, 113, 113))
            setPadding((10 * density).toInt(), (3 * density).toInt(), (4 * density).toInt(), (3 * density).toInt())
            setOnClickListener { onCancel() }
        }
        topRow.addView(hintTextView)
        topRow.addView(cancel)
        barContainer.addView(topRow)

        if (suitFilterEnabled && detectedBalls.isNotEmpty()) {
            val chipRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (5 * density).toInt(), 0, (1 * density).toInt())
            }
            addChip(chipRow, "auto", autoChipLabel()) {
                manualOverride = null
                showAllOverride = false
                applySelectionChange()
            }
            addChip(chipRow, "all", "All") {
                manualOverride = null
                showAllOverride = true
                applySelectionChange()
            }
            addChip(chipRow, "solids", "● Solids") {
                manualOverride = PlayerSuit.SOLIDS
                showAllOverride = false
                applySelectionChange()
            }
            addChip(chipRow, "stripes", "◐ Stripes") {
                manualOverride = PlayerSuit.STRIPES
                showAllOverride = false
                applySelectionChange()
            }
            addChip(chipRow, "eight", "🎱 8") {
                manualOverride = PlayerSuit.EIGHT_BALL
                showAllOverride = false
                applySelectionChange()
            }
            barContainer.addView(chipRow)
        }

        val params = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = (26 * density).toInt()
        }
        addView(barContainer, params)
        refreshUi()
    }

    private fun autoChipLabel(): String {
        val prefix = if (suitSource == SuitSource.AUTO_HUD || suitSource == SuitSource.CACHED_RACK) "✨ Auto" else "Auto"
        return when (detectedSuit) {
            PlayerSuit.SOLIDS -> "$prefix: ●"
            PlayerSuit.STRIPES -> "$prefix: ◐"
            PlayerSuit.EIGHT_BALL -> "$prefix: 8"
            PlayerSuit.OPEN -> "$prefix: Open"
        }
    }

    private fun addChip(parent: LinearLayout, key: String, label: String, onClick: () -> Unit) {
        val density = resources.displayMetrics.density
        val tv = TextView(context).apply {
            text = label
            textSize = 10.5f
            setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (5 * density).toInt()
            }
            setOnClickListener { onClick() }
        }
        chipViews[key] = tv
        parent.addView(tv)
    }

    private fun applySelectionChange() {
        onSuitSelectionChanged(manualOverride, showAllOverride)
        refreshUi()
        pickCanvas.invalidate()
    }

    private fun recomputeShotAvailability() {
        val cue = detectedBalls.firstOrNull { it.isCueBall }?.center
        if (cue == null || detectedBalls.size < 2) {
            ballAvailability = emptyMap()
            return
        }
        val suit = effectiveSuit
        val filterForCombo = suitFilterEnabled && !showAllOverride
        val allObstacles = detectedBalls.map { it.center }
        val map = HashMap<PointF2, BallShotAvailability>(detectedBalls.size)
        for (ball in detectedBalls) {
            if (!BallSuitClassifier.isPlayableTarget(ball, suit, suitFilterEnabled, showAllOverride)) {
                continue
            }
            val partners = if (allowCombo) {
                BallSuitClassifier.eligibleComboPartners(
                    balls = detectedBalls,
                    selectedBall = ball.center,
                    suit = suit,
                    filterEnabled = filterForCombo,
                    ballRadius = ballRadius
                )
            } else {
                emptyList()
            }
            map[ball.center] = PoolAimGeometry.evaluateBallShotAvailability(
                cue = cue,
                ball = ball.center,
                eligibleComboPartners = partners,
                rect = tableRect,
                ballRadius = ballRadius,
                allObstacles = allObstacles,
                allowCombo = allowCombo,
                allowBank = allowBank,
                allowKick = allowKick,
                maxMultiRails = maxMultiRails,
                cueProfile = cueProfile
            )
        }
        ballAvailability = map
    }

    private fun refreshUi() {
        recomputeShotAvailability()
        val highlightedCount = detectedBalls.count {
            BallSuitClassifier.isPlayableTarget(it, effectiveSuit, suitFilterEnabled, showAllOverride)
        }
        hintTextView.text = when {
            detectedBalls.isEmpty() -> "🎯 Tap a ball · Hold & slide to micro-center · Release to lock"
            !suitFilterEnabled || showAllOverride -> "🎯 $highlightedCount balls · Tap a ball to lock · Slide to nudge"
            effectiveSuit == PlayerSuit.SOLIDS -> "● Solids ($highlightedCount) · Tap your ball · Slide to nudge"
            effectiveSuit == PlayerSuit.STRIPES -> "◐ Stripes ($highlightedCount) · Tap your ball · Slide to nudge"
            effectiveSuit == PlayerSuit.EIGHT_BALL -> "🎱 8-Ball ($highlightedCount) · Tap to lock · Slide to nudge"
            else -> "🎯 Open Table ($highlightedCount) · Tap a ball · Slide to nudge"
        }

        val activeKey = when {
            showAllOverride -> "all"
            manualOverride == null -> "auto"
            manualOverride == PlayerSuit.SOLIDS -> "solids"
            manualOverride == PlayerSuit.STRIPES -> "stripes"
            manualOverride == PlayerSuit.EIGHT_BALL -> "eight"
            else -> "auto"
        }
        val density = resources.displayMetrics.density
        for ((key, tv) in chipViews) {
            val active = key == activeKey
            tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.setTextColor(if (active) Color.rgb(4, 18, 11) else Color.rgb(203, 213, 225))
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 11f * density
                if (active) {
                    setColor(Color.rgb(52, 211, 153))
                } else {
                    setColor(Color.argb(36, 255, 255, 255))
                    setStroke((1 * density).toInt(), Color.argb(55, 148, 163, 184))
                }
            }
        }
    }

    private inner class PickCanvasView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private var anchorPt: PointF2? = null
        private var currentPt: PointF2? = null
        private var downRawX = 0f
        private var downRawY = 0f
        private var nudging = false

        private val scrimPaint = Paint().apply {
            color = Color.argb(10, 0, 0, 0)
        }
        private val detectedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
            color = Color.argb(220, 52, 211, 153)
        }
        private val detectedDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(225, 52, 211, 153)
        }
        private val eightBallRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            color = Color.argb(245, 251, 191, 36)
        }
        private val eightBallDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(245, 251, 191, 36)
        }
        private val comboBankRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
            color = Color.argb(230, 251, 191, 36)
        }
        private val comboBankDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(230, 251, 191, 36)
        }
        private val snookeredRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            color = Color.argb(95, 148, 163, 184)
        }
        private val snookeredDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(95, 148, 163, 184)
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
            color = accentColor
        }
        private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            color = Color.argb(220, 255, 255, 255)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

            val r = ballRadius.coerceAtLeast(6f * density)
            val suit = effectiveSuit
            // Strictly highlight ONLY the player's confidently matched playable object balls,
            // color-coded by cue-verified shot availability (emerald=direct, gold=combo/bank/kick, dim=snookered).
            for (ball in detectedBalls) {
                if (!BallSuitClassifier.isPlayableTarget(ball, suit, suitFilterEnabled, showAllOverride)) {
                    continue
                }
                val isEightTarget = ball.ballType == BallType.EIGHT_BALL &&
                    suit == PlayerSuit.EIGHT_BALL && !showAllOverride
                val avail = ballAvailability[ball.center]
                val (ringP, dotP) = when {
                    isEightTarget && avail != BallShotAvailability.NONE -> eightBallRingPaint to eightBallDotPaint
                    avail == BallShotAvailability.COMBO_OR_BANK -> comboBankRingPaint to comboBankDotPaint
                    avail == BallShotAvailability.NONE -> snookeredRingPaint to snookeredDotPaint
                    else -> detectedRingPaint to detectedDotPaint
                }
                canvas.drawCircle(ball.center.x, ball.center.y, r * 1.15f, ringP)
                canvas.drawCircle(ball.center.x, ball.center.y, 2.2f * density, dotP)
            }

            val pt = currentPt ?: return
            // Exact ball-sized inner ring + outer crosshair ticks so the ball stays 100% visible
            val outerR = r + 14f * density
            canvas.drawCircle(pt.x, pt.y, r, ringPaint)
            canvas.drawCircle(pt.x, pt.y, outerR, crosshairPaint)

            val tick = 7f * density
            canvas.drawLine(pt.x - outerR - tick, pt.y, pt.x - r - 2f, pt.y, crosshairPaint)
            canvas.drawLine(pt.x + r + 2f, pt.y, pt.x + outerR + tick, pt.y, crosshairPaint)
            canvas.drawLine(pt.x, pt.y - outerR - tick, pt.x, pt.y - r - 2f, crosshairPaint)
            canvas.drawLine(pt.x, pt.y + r + 2f, pt.x, pt.y + outerR + tick, crosshairPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val (ox, oy) = overlayOrigin()
            val mappedX = (event.rawX - ox).coerceIn(tableRect.left, tableRect.right)
            val mappedY = (event.rawY - oy).coerceIn(tableRect.top, tableRect.bottom)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    nudging = false
                    val rawPt = PointF2(mappedX, mappedY)
                    val resolved = onPreviewPoint(rawPt, true)
                    anchorPt = resolved
                    currentPt = resolved
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val anchor = anchorPt ?: return true
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!nudging && hypot(dx, dy) > 4f * density) {
                        nudging = true
                    }
                    if (nudging) {
                        // 0.45x fine micro-nudge speed so user can center dead-on manually
                        val pt = PointF2(
                            (anchor.x + dx * 0.45f).coerceIn(tableRect.left, tableRect.right),
                            (anchor.y + dy * 0.45f).coerceIn(tableRect.top, tableRect.bottom)
                        )
                        currentPt = onPreviewPoint(pt, false)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val finalPt = currentPt ?: PointF2(mappedX, mappedY)
                    onConfirmPoint(finalPt, !nudging)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    anchorPt = null
                    currentPt = null
                    nudging = false
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
