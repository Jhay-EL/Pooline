package com.example.pooline.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import com.example.pooline.core.BallSuitClassifier
import com.example.pooline.core.CombinationShotInfo
import com.example.pooline.core.DetectedBall
import com.example.pooline.core.DirectPocketLine
import com.example.pooline.core.EvaluatedBankPocketLine
import com.example.pooline.core.GhostShotInfo
import com.example.pooline.core.PlayerSuit
import com.example.pooline.core.PointF2
import com.example.pooline.core.PoolAimGeometry
import com.example.pooline.core.PoolAimSettings
import com.example.pooline.core.PoolAimThemes
import com.example.pooline.core.ShotBlockReason
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Clean, passive, touch-passthrough Pocket Lines & Ghost-Ball overlay canvas:
 * - Calibrated table cushion outline + 6 pocket entry-mouth rings
 * - Direct pocket lines with exact swept collision points, amber tight-squeeze warnings,
 *   jaw-knuckle redlines, and cut-angle dimming when the cue ball is detected
 * - Ghost-ball contact ring, cue-to-ghost aiming ray (plus 1-rail kick fallback),
 *   pocket acceptance margin cone, and 90° post-impact tangent deflection + scratch warning
 * - Focus mode (`flags.single`) to declutter the table around the highest-percentage shot
 * - Zero-allocation animation loop via pre-baked DashPathEffect phase tables
 */
class PoolAimOverlayView(context: Context) : View(context) {

    var settings: PoolAimSettings = PoolAimSettings.defaultForScreen(1920, 1080)
        set(value) {
            field = value
            alpha = value.overlayOpacity.coerceIn(0.3f, 1.0f)
            cachedGeometry = null
            syncAnimationLoop()
            postInvalidate()
        }

    var scannedBalls: List<DetectedBall> = emptyList()
        set(value) {
            field = value
            cachedGeometry = null
            postInvalidate()
        }

    var scanStale: Boolean = false
        set(value) {
            field = value
            cachedGeometry = null
            postInvalidate()
        }

    var activeSuit: PlayerSuit = PlayerSuit.OPEN
        set(value) {
            field = value
            cachedGeometry = null
            postInvalidate()
        }

    var activeHandle: Boolean = false
        set(value) {
            field = value
            postInvalidate()
        }

    private data class CachedShotGeometry(
        val cueBall: PointF2?,
        val directLines: List<DirectPocketLine>,
        val comboShots: List<CombinationShotInfo>,
        val allBanks: List<EvaluatedBankPocketLine>,
        val bestShot: GhostShotInfo?
    )
    private var cachedGeometry: CachedShotGeometry? = null

    private data class ToastEntry(val text: String, val bornMs: Long)
    private val toasts = ArrayList<ToastEntry>()

    private val startMs = SystemClock.uptimeMillis()
    private var animating = false

    private val density = resources.displayMetrics.density
    private val cornerRadius = 10f * density
    private val pocketRadius = 10f * density

    // Pre-baked DashPathEffect tables (zero allocations per frame during 30 fps animation)
    private val flowPeriod = 26f * density
    private val flowEffects = Array(26) { i ->
        DashPathEffect(floatArrayOf(2f * density, 24f * density), -(i.toFloat() / 26f) * flowPeriod)
    }
    private val bankPeriod = 13f * density
    private val bankEffects = Array(16) { i ->
        DashPathEffect(floatArrayOf(7f * density, 6f * density), -(i.toFloat() / 16f) * bankPeriod)
    }
    private val staticBankEffect = DashPathEffect(floatArrayOf(7f * density, 6f * density), 0f)
    private val cueRayEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    private val deflectEffect = DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    private val kickEffect = DashPathEffect(floatArrayOf(8f * density, 5f * density), 0f)
    private val redTailEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(150, 255, 255, 255)
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val flowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val amberLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(230, 251, 191, 36)
    }

    private val amberRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = Color.argb(215, 251, 191, 36)
    }

    private val redLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(220, 255, 68, 68)
    }

    private val redShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val redTailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(115, 255, 76, 76)
        pathEffect = redTailEffect
    }

    private val redMarkerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.8f * density
        color = Color.argb(230, 255, 72, 72)
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val entryDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val bankLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val bankDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(230, 52, 211, 153)
    }

    private val bankBlockedDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(135, 255, 82, 82)
    }

    private val ghostRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
        color = Color.argb(245, 255, 255, 255)
    }

    private val ghostFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(38, 255, 255, 255)
    }

    private val cueRayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(225, 255, 255, 255)
        pathEffect = cueRayEffect
    }

    private val kickRayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(230, 168, 85, 247)
        pathEffect = kickEffect
    }

    private val kickDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(240, 192, 132, 252)
    }

    private val comboLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(235, 245, 158, 11)
    }

    private val comboShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(46, 245, 158, 11)
    }

    private val comboGhostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.7f * density
        color = Color.argb(230, 251, 191, 36)
    }

    private val comboDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(240, 251, 191, 36)
    }

    private val deflectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        pathEffect = deflectEffect
    }

    private val coneFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val conePath = Path()

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        color = Color.rgb(240, 242, 248)
    }

    private val toastTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12.5f * density
        color = Color.rgb(240, 242, 248)
    }

    private val tempRect = RectF()

    private val animationsActive: Boolean
        get() = settings.flags.animate && !settings.flags.solidLines

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating) return
            val now = SystemClock.uptimeMillis()
            toasts.removeAll { now - it.bornMs >= 2000L }
            invalidate()
            if (animationsActive || toasts.isNotEmpty()) {
                postDelayed(this, 33L)
            } else {
                animating = false
            }
        }
    }

    fun showToast(message: String) {
        val now = SystemClock.uptimeMillis()
        toasts.add(ToastEntry(message, now))
        while (toasts.size > 3) toasts.removeAt(0)
        syncAnimationLoop()
        postInvalidate()
    }

    private fun syncAnimationLoop() {
        val shouldRun = isAttachedToWindow && (animationsActive || toasts.isNotEmpty())
        if (shouldRun && !animating) {
            animating = true
            removeCallbacks(frameRunnable)
            post(frameRunnable)
        } else if (!shouldRun && animating) {
            animating = false
            removeCallbacks(frameRunnable)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimationLoop()
    }

    override fun onDetachedFromWindow() {
        animating = false
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    private fun elapsedSeconds(): Float = (SystemClock.uptimeMillis() - startMs) / 1000f

    private fun pulse(t: Float): Float =
        if (animationsActive) 0.5f + 0.5f * sin(t * 4.0).toFloat() else 0.5f

    private fun rgba(alpha: Int): Int = PoolAimThemes.withAlpha(settings.colorArgb, alpha)

    private fun scaleLineAlpha(baseAlpha: Int): Int =
        (baseAlpha * settings.lineOpacity.coerceIn(0.15f, 1.0f)).roundToInt().coerceIn(0, 255)

    private fun lineRgba(baseAlpha: Int): Int = rgba(scaleLineAlpha(baseAlpha))

    private fun flowEffectFor(t: Float, speed: Float): DashPathEffect {
        val raw = ((t * speed) % flowPeriod + flowPeriod) % flowPeriod
        val idx = ((raw / flowPeriod) * flowEffects.size).toInt().coerceIn(0, flowEffects.lastIndex)
        return flowEffects[idx]
    }

    private fun bankEffectFor(t: Float): DashPathEffect? {
        if (settings.flags.solidLines) return null
        if (!settings.flags.animate) return staticBankEffect
        val speed = 22f * density
        val raw = ((t * speed) % bankPeriod + bankPeriod) % bankPeriod
        val idx = ((raw / bankPeriod) * bankEffects.size).toInt().coerceIn(0, bankEffects.lastIndex)
        return bankEffects[idx]
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = settings
        val flags = s.flags
        val t = elapsedSeconds()
        val p = pulse(t)
        val thickPx = max(1.2f * density, s.lineThickness * 0.85f * density)
        val ballR = s.ballRadius

        // Compute or reuse cached shot geometry (keeps 30 fps animation frames zero-cost even for 8-rail searches)
        val geom = cachedGeometry ?: computeCachedGeometry(s, ballR).also { cachedGeometry = it }
        val cueBall = geom.cueBall

        // 1 & 2. Optional table cushion outline + 6 pocket entry-mouth rings
        if (flags.tableOverlay) {
            tempRect.set(s.tableRect.left, s.tableRect.top, s.tableRect.right, s.tableRect.bottom)
            canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, borderPaint)

            val entries = PoolAimGeometry.pocketEntryCenters(s.tableRect, ballR)
            ringPaint.color = rgba(195)
            ringPaint.strokeWidth = 1.4f * density
            entryDotPaint.color = rgba(215)
            for (e in entries) {
                canvas.drawCircle(e.x, e.y, pocketRadius, ringPaint)
                canvas.drawCircle(e.x, e.y, 2.0f * density, entryDotPaint)
            }
        }

        val bestShot = geom.bestShot
        var anyPlayableShot = false

        // 3. Pocket lines, combinations, banks, ghost ball, cue deflection & multi-rail kick/escape
        if (flags.lines) {
            val strictCueFilter = flags.playableOnly && cueBall != null
            val directLines = geom.directLines
            val comboShots = geom.comboShots

            val anyDirectPlayable = directLines.any { it.isPlayableWithCue }
            val focusedPocketIdx = bestShot
                ?.takeIf { it.bankRailHit == null && it.combination == null && it.kickRailHit == null }
                ?.pocketIndex
                ?: directLines.firstOrNull { it.isPlayableWithCue }?.pocketIndex

            if (anyDirectPlayable || comboShots.isNotEmpty() || bestShot != null) {
                anyPlayableShot = true
            }

            // 3a. Optional 1-rail bank shot pocket lines
            if (flags.bank) {
                val allBanks = geom.allBanks
                val banksToDraw = if (strictCueFilter) {
                    val playableBanks = allBanks
                        .filter { it.isPlayableWithCue }
                        .sortedBy { it.cutAngleDeg ?: 90f }
                    if (playableBanks.isNotEmpty()) anyPlayableShot = true
                    playableBanks.take(MAX_PLAYABLE_BANKS)
                } else {
                    allBanks
                }

                bankLinePaint.strokeWidth = max(1.1f * density, thickPx * 0.65f)
                bankLinePaint.pathEffect = bankEffectFor(t)

                for (ev in banksToDraw) {
                    val b = ev.bank
                    val isBestBank = bestShot?.bankRailHit != null &&
                        bestShot.bankRailHits.size <= 1 &&
                        bestShot.pocketIndex == b.pocketIndex &&
                        PoolAimGeometry.dist(bestShot.bankRailHit, b.railHit) < 2f

                    // In Focus mode (`flags.single`), only show clear banks when no direct/combo shot is playable
                    if (flags.single && (anyDirectPlayable || comboShots.isNotEmpty()) && !isBestBank) continue

                    val blocked = flags.redline && (ev.isBlocked || ev.cueBlocked)
                    if (flags.single && blocked && !isBestBank) continue

                    val impossibleCut = ev.cutAngleDeg != null && ev.cutAngleDeg > PoolAimGeometry.MAX_BANK_CUT_DEG
                    if (impossibleCut && !isBestBank && flags.single) continue

                    bankLinePaint.color = when {
                        isBestBank -> Color.argb(scaleLineAlpha(235), 52, 211, 153)
                        blocked -> Color.argb(scaleLineAlpha(72), 255, 76, 76)
                        impossibleCut -> Color.argb(scaleLineAlpha(48), 52, 211, 153)
                        ev.isTightSqueeze -> Color.argb(scaleLineAlpha(190), 251, 191, 36)
                        else -> Color.argb(scaleLineAlpha(180), 52, 211, 153)
                    }
                    bankDotPaint.color = Color.argb(scaleLineAlpha(230), 52, 211, 153)
                    bankBlockedDotPaint.color = Color.argb(scaleLineAlpha(135), 255, 82, 82)
                    canvas.drawLine(s.marker.x, s.marker.y, b.railHit.x, b.railHit.y, bankLinePaint)
                    canvas.drawLine(b.railHit.x, b.railHit.y, ev.entry.x, ev.entry.y, bankLinePaint)
                    canvas.drawCircle(
                        b.railHit.x,
                        b.railHit.y,
                        if (isBestBank) 4.0f * density else 2.8f * density,
                        if (blocked) bankBlockedDotPaint else bankDotPaint
                    )
                }
            }

            // 3a-2. Multi-rail full-power bank chain (2..8 cushions) when selected as bestShot
            if (bestShot != null && bestShot.bankRailHits.size >= 2) {
                bankLinePaint.strokeWidth = max(1.3f * density, thickPx * 0.85f)
                bankLinePaint.pathEffect = bankEffectFor(t)
                bankLinePaint.color = Color.argb(scaleLineAlpha(240), 52, 211, 153)
                bankDotPaint.color = Color.argb(scaleLineAlpha(245), 52, 211, 153)
                var prev = s.marker
                for (hit in bestShot.bankRailHits) {
                    canvas.drawLine(prev.x, prev.y, hit.x, hit.y, bankLinePaint)
                    canvas.drawCircle(hit.x, hit.y, 3.6f * density, bankDotPaint)
                    prev = hit
                }
                canvas.drawLine(prev.x, prev.y, bestShot.pocket.x, bestShot.pocket.y, bankLinePaint)
            }

            // 3b. Draw blocked (red) direct lines ONLY when playableOnly is OFF (diagnostic mode)
            if (flags.redline && !flags.single && !strictCueFilter) {
                redLinePaint.strokeWidth = max(1.2f * density, thickPx * 0.9f)
                redTailPaint.strokeWidth = max(1.0f * density, thickPx * 0.65f)
                redTailPaint.pathEffect = if (flags.solidLines) null else redTailEffect
                redMarkerPaint.color = Color.argb(scaleLineAlpha(230), 255, 72, 72)
                for (line in directLines) {
                    if (!line.isBlocked) continue
                    val impossibleCut = line.cutAngleDeg != null &&
                        line.cutAngleDeg > PoolAimGeometry.MAX_PLAYABLE_CUT_DEG
                    val redAlpha = if (impossibleCut) 95 else 215
                    redLinePaint.color = Color.argb(scaleLineAlpha(redAlpha), 255, 68, 68)
                    redTailPaint.color = Color.argb(scaleLineAlpha(redAlpha / 2), 255, 76, 76)

                    val bp = line.blockPoint
                    if (bp != null) {
                        if (!impossibleCut) drawRedShadowLine(canvas, s.marker, bp)
                        canvas.drawLine(s.marker.x, s.marker.y, bp.x, bp.y, redLinePaint)
                        canvas.drawLine(bp.x, bp.y, line.entry.x, line.entry.y, redTailPaint)
                        if (line.blockReason == ShotBlockReason.OBSTRUCTED_BY_BALL) {
                            val ringCenter = line.blockingBallCenter ?: bp
                            canvas.drawCircle(ringCenter.x, ringCenter.y, ballR * 0.98f, redMarkerPaint)
                        } else {
                            // Crisp red "X" at the pocket jaw / rail collision point
                            val xSz = 4.5f * density
                            canvas.drawLine(bp.x - xSz, bp.y - xSz, bp.x + xSz, bp.y + xSz, redMarkerPaint)
                            canvas.drawLine(bp.x - xSz, bp.y + xSz, bp.x + xSz, bp.y - xSz, redMarkerPaint)
                        }
                    } else {
                        if (!impossibleCut) drawRedShadowLine(canvas, s.marker, line.entry)
                        canvas.drawLine(s.marker.x, s.marker.y, line.entry.x, line.entry.y, redLinePaint)
                    }
                }
            }

            // 3c. Draw clear direct lines (strictly hiding impossible back-cuts & cue-blocked shots when playableOnly is ON)
            for (line in directLines) {
                if (strictCueFilter && !line.isPlayableWithCue) continue
                if (flags.redline && line.isBlocked) continue

                val isFocused = line.pocketIndex == focusedPocketIdx &&
                    bestShot?.bankRailHit == null &&
                    bestShot?.combination == null
                val impossibleCut = line.cutAngleDeg != null &&
                    line.cutAngleDeg > PoolAimGeometry.MAX_PLAYABLE_CUT_DEG
                val isSecondary = flags.single && !isFocused

                // Draw pocket acceptance tolerance cone for the active/focused direct shot
                if (isFocused && !impossibleCut && !line.cueBlocked) {
                    drawPocketAcceptanceCone(canvas, s.marker, line.pocketIndex, s.tableRect, ballR)
                }

                when {
                    line.cueBlocked && !impossibleCut -> {
                        linePaint.color = Color.argb(scaleLineAlpha(if (isSecondary) 45 else 115), 255, 138, 76)
                        linePaint.strokeWidth = max(1.0f * density, thickPx * 0.78f)
                        canvas.drawLine(s.marker.x, s.marker.y, line.entry.x, line.entry.y, linePaint)
                    }
                    impossibleCut -> {
                        if (!flags.single) {
                            linePaint.color = lineRgba(52)
                            linePaint.strokeWidth = max(1.0f * density, thickPx * 0.65f)
                            canvas.drawLine(s.marker.x, s.marker.y, line.entry.x, line.entry.y, linePaint)
                        }
                    }
                    line.isTightSqueeze -> {
                        amberLinePaint.color = Color.argb(scaleLineAlpha(if (isSecondary) 75 else 230), 251, 191, 36)
                        amberRingPaint.color = Color.argb(scaleLineAlpha(215), 251, 191, 36)
                        amberLinePaint.strokeWidth = if (isFocused) thickPx * 1.05f else thickPx * 0.9f
                        canvas.drawLine(s.marker.x, s.marker.y, line.entry.x, line.entry.y, amberLinePaint)
                        if (!isSecondary) {
                            drawFlow(canvas, s.marker, line.entry, t, speed = 44f * density)
                            line.tightBallCenter?.let { tb ->
                                canvas.drawCircle(tb.x, tb.y, ballR * 1.02f, amberRingPaint)
                            }
                        }
                    }
                    else -> {
                        val alphaLine = if (isSecondary) 58 else if (isFocused) 245 else 220
                        linePaint.color = lineRgba(alphaLine)
                        linePaint.strokeWidth = if (isFocused) thickPx * 1.08f else thickPx
                        if (!isSecondary) {
                            drawShadowLine(canvas, s.marker, line.entry)
                        }
                        canvas.drawLine(s.marker.x, s.marker.y, line.entry.x, line.entry.y, linePaint)
                        if (!isSecondary) {
                            drawFlow(canvas, s.marker, line.entry, t, speed = 52f * density)
                        }
                    }
                }
            }

            // 3c-2. Draw legal clear 2-ball combination (plant) shots in warm gold
            if (comboShots.isNotEmpty() && !(flags.single && anyDirectPlayable)) {
                for (combo in comboShots) {
                    val isPrimaryCombo = bestShot?.combination == combo
                    drawCombinationShot(canvas, combo, ballR, thickPx, t, isPrimaryCombo)
                }
            }

            // 3d. Ghost-Ball Contact Ring, Cue Aiming Ray, Kick Ray & 90° Cue Deflection
            if (flags.ghost && cueBall != null && bestShot != null) {
                val activeObj = bestShot.combination?.firstBall ?: s.marker
                drawGhostShotOverlay(canvas, cueBall, activeObj, bestShot, ballR, thickPx, p)
            } else if (cueBall != null) {
                // Subtle ring on the detected cue ball so the user knows Pooline sees it
                ringPaint.color = Color.argb(125, 56, 189, 248)
                ringPaint.strokeWidth = 1.3f * density
                canvas.drawCircle(cueBall.x, cueBall.y, ballR * 1.05f, ringPaint)
            }

            // Exact ball-sized hollow alignment ring around marker so the ball fits snugly inside
            ringPaint.color = rgba(245)
            ringPaint.strokeWidth = 1.6f * density
            canvas.drawCircle(s.marker.x, s.marker.y, ballR, ringPaint)

            if (activeHandle) {
                ringPaint.color = rgba(190)
                ringPaint.strokeWidth = 1.6f * density
                canvas.drawCircle(s.marker.x, s.marker.y, ballR + (4f + 3f * p) * density, ringPaint)
            }
        }

        // 4. Actionable HUD pill
        if (flags.hud) {
            drawHud(canvas, bestShot, cueBall != null, anyPlayableShot)
        }

        // 5. Toasts
        drawToasts(canvas)
    }

    private fun drawPocketAcceptanceCone(
        canvas: Canvas,
        start: PointF2,
        pocketIndex: Int,
        rect: com.example.pooline.core.Rect4,
        ballR: Float
    ) {
        val bounds = PoolAimGeometry.pocketAcceptanceBounds(start, pocketIndex, rect, ballR) ?: return
        val (leftPt, rightPt) = bounds
        conePath.reset()
        conePath.moveTo(start.x, start.y)
        conePath.lineTo(leftPt.x, leftPt.y)
        conePath.lineTo(rightPt.x, rightPt.y)
        conePath.close()
        coneFillPaint.color = lineRgba(26)
        canvas.drawPath(conePath, coneFillPaint)
    }

    private fun drawGhostShotOverlay(
        canvas: Canvas,
        cueBall: PointF2,
        objBall: PointF2,
        shot: GhostShotInfo,
        ballR: Float,
        thickPx: Float,
        pulse: Float
    ) {
        val ghost = shot.ghostBall
        val straightSolid = settings.flags.solidLines

        // Cue ball indicator ring
        ringPaint.color = Color.argb(200, 56, 189, 248)
        ringPaint.strokeWidth = 1.6f * density
        canvas.drawCircle(cueBall.x, cueBall.y, ballR * 1.05f, ringPaint)

        // Cue aiming line -> ghost ball (direct or 1..8-rail kick / snooker escape)
        val kickHits = shot.kickRailHits.ifEmpty { listOfNotNull(shot.kickRailHit) }
        if (kickHits.isNotEmpty()) {
            kickRayPaint.strokeWidth = max(1.3f * density, thickPx * 0.85f)
            kickRayPaint.pathEffect = if (straightSolid) null else kickEffect
            kickRayPaint.color = if (shot.isEscapeOnly) {
                Color.argb(scaleLineAlpha(235), 244, 114, 182)
            } else {
                Color.argb(scaleLineAlpha(235), 168, 85, 247)
            }
            kickDotPaint.color = if (shot.isEscapeOnly) {
                Color.argb(scaleLineAlpha(245), 249, 168, 212)
            } else {
                Color.argb(scaleLineAlpha(245), 192, 132, 252)
            }
            var prev = cueBall
            for (hit in kickHits) {
                canvas.drawLine(prev.x, prev.y, hit.x, hit.y, kickRayPaint)
                canvas.drawCircle(hit.x, hit.y, 3.8f * density, kickDotPaint)
                prev = hit
            }
            canvas.drawLine(prev.x, prev.y, ghost.x, ghost.y, kickRayPaint)

            // When kicking to pot a snookered ball, always draw the obj -> pocket line clearly
            if (!shot.isEscapeOnly && shot.pocketIndex >= 0) {
                linePaint.color = lineRgba(240)
                linePaint.strokeWidth = thickPx * 1.05f
                drawShadowLine(canvas, objBall, shot.pocket)
                canvas.drawLine(objBall.x, objBall.y, shot.pocket.x, shot.pocket.y, linePaint)
            }
        } else {
            cueRayPaint.strokeWidth = max(1.3f * density, thickPx * 0.82f)
            cueRayPaint.pathEffect = if (straightSolid) null else cueRayEffect
            cueRayPaint.color = Color.argb(scaleLineAlpha(225), 255, 255, 255)
            canvas.drawLine(cueBall.x, cueBall.y, ghost.x, ghost.y, cueRayPaint)
        }

        // 90° post-impact stun deflection line + scratch warning
        val deflectEnd = shot.cueDeflectionEnd
        if (deflectEnd != null) {
            deflectPaint.strokeWidth = max(1.2f * density, thickPx * 0.72f)
            deflectPaint.pathEffect = if (straightSolid) null else deflectEffect
            deflectPaint.color = if (shot.scratchRisk) {
                val baseA = (180 + 75 * pulse).roundToInt().coerceIn(0, 255)
                Color.argb(scaleLineAlpha(baseA), 255, 72, 72)
            } else {
                Color.argb(scaleLineAlpha(165), 56, 189, 248)
            }
            canvas.drawLine(ghost.x, ghost.y, deflectEnd.x, deflectEnd.y, deflectPaint)
            if (shot.scratchRisk) {
                redMarkerPaint.color = Color.argb(scaleLineAlpha(230), 255, 72, 72)
                val xSz = 4.5f * density
                canvas.drawLine(deflectEnd.x - xSz, deflectEnd.y - xSz, deflectEnd.x + xSz, deflectEnd.y + xSz, redMarkerPaint)
                canvas.drawLine(deflectEnd.x - xSz, deflectEnd.y + xSz, deflectEnd.x + xSz, deflectEnd.y - xSz, redMarkerPaint)
            }
        }

        // Ghost ball contact circle (player overlaps 8BP's white aim circle right on top of this!)
        canvas.drawCircle(ghost.x, ghost.y, ballR, ghostFillPaint)
        canvas.drawCircle(ghost.x, ghost.y, ballR, ghostRingPaint)
        // Tiny center alignment dot inside ghost ball
        entryDotPaint.color = Color.argb(245, 255, 255, 255)
        canvas.drawCircle(ghost.x, ghost.y, 2.2f * density, entryDotPaint)

        // Subtle contact tick between ghost ball and object ball
        val contactX = (ghost.x + objBall.x) * 0.5f
        val contactY = (ghost.y + objBall.y) * 0.5f
        entryDotPaint.color = rgba(235)
        canvas.drawCircle(contactX, contactY, 2.0f * density, entryDotPaint)
    }

    private fun drawShadowLine(canvas: Canvas, a: PointF2, b: PointF2) {
        val outer = max(2f * density, pocketRadius * 0.75f)
        val inner = max(1.5f * density, pocketRadius * 0.42f)
        shadowPaint.color = lineRgba(22)
        shadowPaint.strokeWidth = outer
        canvas.drawLine(a.x, a.y, b.x, b.y, shadowPaint)
        shadowPaint.color = lineRgba(52)
        shadowPaint.strokeWidth = inner
        canvas.drawLine(a.x, a.y, b.x, b.y, shadowPaint)
    }

    private fun drawRedShadowLine(canvas: Canvas, a: PointF2, b: PointF2) {
        val outer = max(2f * density, pocketRadius * 0.72f)
        redShadowPaint.color = Color.argb(scaleLineAlpha(46), 255, 45, 45)
        redShadowPaint.strokeWidth = outer
        canvas.drawLine(a.x, a.y, b.x, b.y, redShadowPaint)
    }

    private fun drawFlow(canvas: Canvas, a: PointF2, b: PointF2, t: Float, speed: Float) {
        if (!animationsActive) return
        val w = max(1.2f * density, settings.lineThickness * 0.45f * density)
        flowPaint.color = Color.argb(scaleLineAlpha(200), 255, 255, 255)
        flowPaint.strokeWidth = w
        flowPaint.pathEffect = flowEffectFor(t, speed)
        canvas.drawLine(a.x, a.y, b.x, b.y, flowPaint)
    }

    private fun drawCombinationShot(
        canvas: Canvas,
        combo: CombinationShotInfo,
        ballR: Float,
        thickPx: Float,
        t: Float,
        isPrimary: Boolean
    ) {
        val alpha = scaleLineAlpha(if (isPrimary) 240 else 185)
        comboLinePaint.color = Color.argb(alpha, 245, 158, 11)
        comboLinePaint.strokeWidth = if (isPrimary) thickPx * 1.02f else max(1.2f * density, thickPx * 0.85f)
        comboShadowPaint.color = Color.argb(scaleLineAlpha(46), 245, 158, 11)
        comboShadowPaint.strokeWidth = max(2f * density, pocketRadius * 0.65f)
        comboGhostPaint.color = Color.argb(alpha, 251, 191, 36)
        comboDotPaint.color = Color.argb(scaleLineAlpha(240), 251, 191, 36)

        // Leg 2: firstBall -> secondGhostBall (skip tiny zero-length segment on frozen dead-wired plants)
        if (PoolAimGeometry.dist(combo.firstBall, combo.secondGhostBall) > ballR * 0.30f) {
            if (isPrimary) {
                canvas.drawLine(
                    combo.firstBall.x, combo.firstBall.y,
                    combo.secondGhostBall.x, combo.secondGhostBall.y,
                    comboShadowPaint
                )
            }
            canvas.drawLine(
                combo.firstBall.x, combo.firstBall.y,
                combo.secondGhostBall.x, combo.secondGhostBall.y,
                comboLinePaint
            )
            // Secondary ghost-ball contact ring where firstBall must strike targetBall
            canvas.drawCircle(combo.secondGhostBall.x, combo.secondGhostBall.y, ballR * 0.92f, comboGhostPaint)
            canvas.drawCircle(combo.secondGhostBall.x, combo.secondGhostBall.y, 2.0f * density, comboDotPaint)
        }

        // Leg 3: targetBall -> pocketEntry
        if (isPrimary) {
            canvas.drawLine(
                combo.targetBall.x, combo.targetBall.y,
                combo.pocketEntry.x, combo.pocketEntry.y,
                comboShadowPaint
            )
        }
        canvas.drawLine(
            combo.targetBall.x, combo.targetBall.y,
            combo.pocketEntry.x, combo.pocketEntry.y,
            comboLinePaint
        )
        drawFlow(canvas, combo.targetBall, combo.pocketEntry, t, speed = 48f * density)

        // Highlight the partner ball so both balls in the plant are immediately clear
        val partner = if (combo.isIncoming) combo.firstBall else combo.targetBall
        canvas.drawCircle(partner.x, partner.y, ballR * 1.08f, comboGhostPaint)
    }

    private fun computeCachedGeometry(s: PoolAimSettings, ballR: Float): CachedShotGeometry {
        val flags = s.flags
        val activeBalls = if (scanStale) emptyList() else scannedBalls
        val obstacleCenters = activeBalls.map { it.center }
        val cueBall = activeBalls.firstOrNull { it.isCueBall }?.center?.takeIf {
            PoolAimGeometry.dist(it, s.marker) > ballR * 1.45f
        }
        if (!flags.lines) {
            return CachedShotGeometry(cueBall, emptyList(), emptyList(), emptyList(), null)
        }

        val directLines = PoolAimGeometry.evaluateDirectPocketLines(
            ball = s.marker,
            rect = s.tableRect,
            ballRadius = ballR,
            obstacles = obstacleCenters,
            cueBall = cueBall
        )
        val eligibleComboPartners = if (flags.combo && cueBall != null) {
            BallSuitClassifier.eligibleComboPartners(
                balls = activeBalls,
                selectedBall = s.marker,
                suit = activeSuit,
                filterEnabled = flags.suitFilter,
                ballRadius = ballR
            )
        } else {
            emptyList()
        }
        val comboShots = if (flags.combo && cueBall != null && eligibleComboPartners.isNotEmpty()) {
            PoolAimGeometry.evaluateCombinationShots(
                cue = cueBall,
                selectedBall = s.marker,
                eligiblePartnerBalls = eligibleComboPartners,
                rect = s.tableRect,
                ballRadius = ballR,
                allObstacles = obstacleCenters,
                maxResults = if (flags.single) 1 else 2
            )
        } else {
            emptyList()
        }
        val allBanks = if (flags.bank) {
            PoolAimGeometry.evaluateBankPocketLines(
                ball = s.marker,
                rect = s.tableRect,
                ballRadius = ballR,
                obstacles = obstacleCenters,
                cueBall = cueBall,
                reboundRatio = s.cueProfile.cushionRebound
            )
        } else {
            emptyList()
        }
        val maxRails = if (flags.multiRail) PoolAimGeometry.MAX_MULTI_RAIL_BOUNCES else 1
        val bestShot = if (flags.ghost && cueBall != null) {
            PoolAimGeometry.computeGhostShot(
                cue = cueBall,
                obj = s.marker,
                rect = s.tableRect,
                ballRadius = ballR,
                obstacles = obstacleCenters,
                allowKickFallback = flags.kick,
                eligibleComboPartners = eligibleComboPartners,
                allowComboFallback = flags.combo,
                maxMultiRails = maxRails,
                cueProfile = s.cueProfile
            )
        } else {
            null
        }
        return CachedShotGeometry(cueBall, directLines, comboShots, allBanks, bestShot)
    }

    private fun formatPowerBadge(powerPct: Int?): String {
        if (powerPct == null) return ""
        return if (powerPct >= 92) "  ·  FULL POWER" else "  ·  ${powerPct}% Power"
    }

    private fun formatSpinBadge(sideSpin: Int): String = when {
        sideSpin < 0 -> "  ·  L${-sideSpin} Spin"
        sideSpin > 0 -> "  ·  R$sideSpin Spin"
        else -> ""
    }

    private fun drawHud(
        canvas: Canvas,
        bestShot: GhostShotInfo?,
        hasCueBall: Boolean,
        anyPlayableShot: Boolean
    ) {
        val isWarning = bestShot?.scratchRisk == true
        val suitPrefix = if (settings.flags.suitFilter && !scanStale && scannedBalls.isNotEmpty()) {
            when (activeSuit) {
                PlayerSuit.SOLIDS -> "● Solids  ·  "
                PlayerSuit.STRIPES -> "◐ Stripes  ·  "
                PlayerSuit.EIGHT_BALL -> "🎱 8-Ball  ·  "
                PlayerSuit.OPEN -> ""
            }
        } else {
            ""
        }
        val spinTag = formatSpinBadge(settings.cueProfile.shotSideSpin)
        val text = when {
            bestShot != null -> {
                val deg = bestShot.cutAngleDeg.roundToInt()
                val combo = bestShot.combination
                val kickCount = bestShot.kickRailHits.size.coerceAtLeast(if (bestShot.kickRailHit != null) 1 else 0)
                val bankCount = bestShot.bankRailHits.size.coerceAtLeast(if (bestShot.bankRailHit != null) 1 else 0)
                val pwr = formatPowerBadge(bestShot.recommendedPowerPct)
                when {
                    bestShot.scratchRisk -> "${suitPrefix}⚠️ Scratch Risk  ·  Cut ${deg}°  ·  ${bestShot.difficulty}"
                    combo != null -> {
                        val c1 = combo.firstCutDeg.roundToInt()
                        val c2 = combo.secondCutDeg.roundToInt()
                        "${suitPrefix}🔗 Combo ${c1}°→${c2}°  ·  ${bestShot.difficulty}"
                    }
                    kickCount > 0 && bestShot.isEscapeOnly ->
                        "${suitPrefix}⚡ ${kickCount}-Rail Escape${pwr}${spinTag}"
                    kickCount > 0 ->
                        "${suitPrefix}⚡ ${kickCount}-Rail Kick${pwr}${spinTag}  ·  Cut ${deg}°"
                    bankCount >= 2 ->
                        "${suitPrefix}↗ ${bankCount}-Rail Bank${pwr}  ·  Cut ${deg}°"
                    bankCount == 1 ->
                        "${suitPrefix}↗ Bank Shot${pwr}  ·  Cut ${deg}°"
                    else -> "${suitPrefix}🎯 Cut ${deg}°  ·  ${bestShot.difficulty}${spinTag}"
                }
            }
            scanStale -> "Manual position  ·  Tap 🎯 to rescan"
            scannedBalls.isNotEmpty() && settings.flags.playableOnly && hasCueBall && !anyPlayableShot ->
                "${suitPrefix}No clear shot  ·  Tap 🎯 to switch ball"
            scannedBalls.isNotEmpty() && !hasCueBall ->
                "${suitPrefix}No cue ball found  ·  Showing open pockets"
            scannedBalls.isNotEmpty() -> {
                if (suitPrefix.isNotEmpty()) {
                    "${suitPrefix}Tap 🎯 to switch"
                } else {
                    "${scannedBalls.size} balls scanned  ·  Tap 🎯 to switch"
                }
            }
            else -> "Pocket Lines  ·  Tap 🎯 on any ball"
        }
        val padH = 14f * density
        val h = 24f * density
        val w = hudTextPaint.measureText(text) + padH * 2f
        val left = (width - w) * 0.5f
        val top = 4f * density
        val borderOverride = if (isWarning) Color.argb(235, 255, 72, 72) else null
        drawPill(canvas, left, top, w, h, text, hudTextPaint, alpha = 215, accent = true, borderColorOverride = borderOverride)
    }

    private fun drawToasts(canvas: Canvas) {
        if (toasts.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        val padH = 16f * density
        val h = 28f * density
        var idx = 0
        for (i in toasts.lastIndex downTo 0) {
            val entry = toasts[i]
            val ageSec = (now - entry.bornMs) / 1000f
            if (ageSec >= 2.0f) continue
            val a = if (ageSec < 1.4f) 1f else max(0f, 1f - (ageSec - 1.4f) / 0.6f)
            val rise = min(ageSec / 0.2f, 1f)
            val w = toastTextPaint.measureText(entry.text) + padH * 2f
            val y = height - (56f + idx * 36f) * density + (1f - rise) * 12f * density
            val bgAlpha = (235 * a).roundToInt()
            toastTextPaint.alpha = (255 * a).roundToInt()
            drawPill(canvas, (width - w) * 0.5f, y, w, h, entry.text, toastTextPaint, bgAlpha, accent = true)
            idx++
        }
        toastTextPaint.alpha = 255
    }

    private fun drawPill(
        canvas: Canvas,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        text: String,
        paint: Paint,
        alpha: Int,
        accent: Boolean,
        borderColorOverride: Int? = null
    ) {
        tempRect.set(left, top, left + w, top + h)
        pillBgPaint.color = Color.argb(alpha.coerceIn(0, 255), 11, 15, 25)
        canvas.drawRoundRect(tempRect, h * 0.5f, h * 0.5f, pillBgPaint)
        if (accent) {
            pillBorderPaint.color = borderColorOverride
                ?: rgba((160 * (alpha / 235f)).roundToInt().coerceIn(0, 255))
            canvas.drawRoundRect(tempRect, h * 0.5f, h * 0.5f, pillBorderPaint)
        }
        val baseline = tempRect.centerY() - (paint.ascent() + paint.descent()) * 0.5f
        canvas.drawText(text, tempRect.centerX(), baseline, paint)
    }

    companion object {
        private const val MAX_PLAYABLE_BANKS = 3
    }
}
