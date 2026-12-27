package com.example.pooline.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import com.example.pooline.core.DetectedBall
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
 * Clean, passive, touch-passthrough Pocket Lines overlay canvas:
 * - Calibrated table cushion outline + 6 pocket entry-mouth rings
 * - 6 pocket lines radiating from the selected ball (`settings.marker`) straight into each pocket's entry mouth
 * - Redline warnings when a shot cannot reach a pocket due to an obstructing ball or hitting the rail/jaw
 * - Subtle glow + optional animated light pulses along clear pocket lines
 * - Minimal top HUD pill + bottom toast notifications
 */
class PoolAimOverlayView(context: Context) : View(context) {

    var settings: PoolAimSettings = PoolAimSettings.defaultForScreen(1920, 1080)
        set(value) {
            field = value
            alpha = value.overlayOpacity.coerceIn(0.3f, 1.0f)
            syncAnimationLoop()
            postInvalidate()
        }

    var scannedBalls: List<DetectedBall> = emptyList()
        set(value) {
            field = value
            postInvalidate()
        }

    var locked: Boolean = true
        set(value) {
            field = value
            postInvalidate()
        }

    var activeHandle: Boolean = false
        set(value) {
            field = value
            postInvalidate()
        }

    private data class ToastEntry(val text: String, val bornMs: Long)
    private val toasts = ArrayList<ToastEntry>()

    private val startMs = SystemClock.uptimeMillis()
    private var animating = false

    private val density = resources.displayMetrics.density
    private val cornerRadius = 10f * density
    private val pocketRadius = 10f * density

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
        color = Color.argb(120, 255, 76, 76)
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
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
        color = Color.argb(165, 255, 82, 82)
    }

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

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating) return
            val now = SystemClock.uptimeMillis()
            toasts.removeAll { now - it.bornMs >= 2000L }
            invalidate()
            if (settings.flags.animate || toasts.isNotEmpty()) {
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
        val shouldRun = isAttachedToWindow && (settings.flags.animate || toasts.isNotEmpty())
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
        if (settings.flags.animate) 0.5f + 0.5f * sin(t * 4.0).toFloat() else 0.5f

    private fun rgba(alpha: Int): Int = PoolAimThemes.withAlpha(settings.colorArgb, alpha)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = settings
        val flags = s.flags
        val t = elapsedSeconds()
        val p = pulse(t)
        val thickPx = max(1.2f * density, s.lineThickness * 0.85f * density)
        val ballR = (s.tableRect.width * 0.0148f).coerceAtLeast(5f * density)
        val obstacleCenters = scannedBalls.map { it.center }

        // 1. Table cushion outline
        tempRect.set(s.tableRect.left, s.tableRect.top, s.tableRect.right, s.tableRect.bottom)
        canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, borderPaint)

        // 2. Pocket entry-mouth rings (centered on the actual ball entry throat, not deep in the hole)
        val entries = PoolAimGeometry.pocketEntryCenters(s.tableRect, ballR)
        ringPaint.color = rgba(195)
        ringPaint.strokeWidth = 1.4f * density
        entryDotPaint.color = rgba(215)
        for (e in entries) {
            canvas.drawCircle(e.x, e.y, pocketRadius, ringPaint)
            canvas.drawCircle(e.x, e.y, 2.0f * density, entryDotPaint)
        }

        // 3. Pocket lines radiating from selected ball center (marker) to all 6 pocket entry mouths
        if (flags.lines) {
            // 3a. Optional 1-rail bank shot pocket lines (dashed emerald when clear, dim dashed red when blocked)
            if (flags.bank) {
                val banks = PoolAimGeometry.evaluateBankPocketLines(s.marker, s.tableRect, ballR, obstacleCenters)
                val dashPhase = if (flags.animate) -t * 22f * density else 0f
                bankLinePaint.strokeWidth = max(1.1f * density, thickPx * 0.65f)
                bankLinePaint.pathEffect = DashPathEffect(floatArrayOf(7f * density, 6f * density), dashPhase)

                for (ev in banks) {
                    val b = ev.bank
                    val blocked = flags.redline && ev.isBlocked
                    bankLinePaint.color = if (blocked) {
                        Color.argb(115, 255, 76, 76)
                    } else {
                        Color.argb(175, 52, 211, 153)
                    }
                    canvas.drawLine(s.marker.x, s.marker.y, b.railHit.x, b.railHit.y, bankLinePaint)
                    canvas.drawLine(b.railHit.x, b.railHit.y, ev.entry.x, ev.entry.y, bankLinePaint)
                    canvas.drawCircle(
                        b.railHit.x,
                        b.railHit.y,
                        3.0f * density,
                        if (blocked) bankBlockedDotPaint else bankDotPaint
                    )
                }
            }

            // 3b. Direct pocket lines targeting the 6 pocket entry mouths
            val directLines = PoolAimGeometry.evaluateDirectPocketLines(s.marker, s.tableRect, ballR, obstacleCenters)

            // Draw blocked (red) lines first so clear playable lines stand out cleanly on top
            if (flags.redline) {
                redLinePaint.strokeWidth = max(1.2f * density, thickPx * 0.9f)
                redTailPaint.strokeWidth = max(1.0f * density, thickPx * 0.65f)
                for (line in directLines) {
                    if (!line.isBlocked) continue
                    val bp = line.blockPoint
                    if (bp != null) {
                        drawRedShadowLine(canvas, s.marker, bp)
                        canvas.drawLine(s.marker.x, s.marker.y, bp.x, bp.y, redLinePaint)
                        canvas.drawLine(bp.x, bp.y, line.entry.x, line.entry.y, redTailPaint)
                        if (line.blockReason == ShotBlockReason.OBSTRUCTED_BY_BALL) {
                            canvas.drawCircle(bp.x, bp.y, ballR * 0.95f, redMarkerPaint)
                        } else {
                            // Crisp red "X" at the rail/jaw collision point
                            val xSz = 4.5f * density
                            canvas.drawLine(bp.x - xSz, bp.y - xSz, bp.x + xSz, bp.y + xSz, redMarkerPaint)
                            canvas.drawLine(bp.x - xSz, bp.y + xSz, bp.x + xSz, bp.y - xSz, redMarkerPaint)
                        }
                    } else {
                        drawRedShadowLine(canvas, s.marker, line.entry)
                        canvas.drawLine(s.marker.x, s.marker.y, line.entry.x, line.entry.y, redLinePaint)
                    }
                }
            }

            // Draw clear lines (or all lines if redline toggle is off)
            linePaint.color = rgba(225)
            linePaint.strokeWidth = thickPx
            for (line in directLines) {
                if (flags.redline && line.isBlocked) continue
                drawShadowLine(canvas, s.marker, line.entry)
                canvas.drawLine(s.marker.x, s.marker.y, line.entry.x, line.entry.y, linePaint)
                drawFlow(canvas, s.marker, line.entry, t, speed = 52f * density)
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

        // 4. Minimal HUD pill
        if (flags.hud) {
            drawHud(canvas)
        }

        // 5. Toasts
        drawToasts(canvas)
    }

    private fun drawShadowLine(canvas: Canvas, a: PointF2, b: PointF2) {
        val outer = max(2f * density, pocketRadius * 0.75f)
        val inner = max(1.5f * density, pocketRadius * 0.42f)
        shadowPaint.color = rgba(22)
        shadowPaint.strokeWidth = outer
        canvas.drawLine(a.x, a.y, b.x, b.y, shadowPaint)
        shadowPaint.color = rgba(52)
        shadowPaint.strokeWidth = inner
        canvas.drawLine(a.x, a.y, b.x, b.y, shadowPaint)
    }

    private fun drawRedShadowLine(canvas: Canvas, a: PointF2, b: PointF2) {
        val outer = max(2f * density, pocketRadius * 0.72f)
        redShadowPaint.color = Color.argb(46, 255, 45, 45)
        redShadowPaint.strokeWidth = outer
        canvas.drawLine(a.x, a.y, b.x, b.y, redShadowPaint)
    }

    private fun drawFlow(canvas: Canvas, a: PointF2, b: PointF2, t: Float, speed: Float) {
        if (!settings.flags.animate) return
        val w = max(1.2f * density, settings.lineThickness * 0.45f * density)
        flowPaint.color = Color.argb(200, 255, 255, 255)
        flowPaint.strokeWidth = w
        val phase = -(t * speed)
        flowPaint.pathEffect = DashPathEffect(floatArrayOf(2f * density, 24f * density), phase)
        canvas.drawLine(a.x, a.y, b.x, b.y, flowPaint)
    }

    private fun drawHud(canvas: Canvas) {
        val text = if (locked) {
            "🔒 Locked  ·  Pocket Lines  ·  Tap 🎯 on any ball"
        } else {
            "🔓 Unlocked  ·  Drag table or white grips"
        }
        val padH = 14f * density
        val h = 24f * density
        val w = hudTextPaint.measureText(text) + padH * 2f
        val left = (width - w) * 0.5f
        val top = 4f * density
        drawPill(canvas, left, top, w, h, text, hudTextPaint, alpha = 215, accent = true)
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
        accent: Boolean
    ) {
        tempRect.set(left, top, left + w, top + h)
        pillBgPaint.color = Color.argb(alpha.coerceIn(0, 255), 11, 15, 25)
        canvas.drawRoundRect(tempRect, h * 0.5f, h * 0.5f, pillBgPaint)
        if (accent) {
            pillBorderPaint.color = rgba((160 * (alpha / 235f)).roundToInt().coerceIn(0, 255))
            canvas.drawRoundRect(tempRect, h * 0.5f, h * 0.5f, pillBorderPaint)
        }
        val baseline = tempRect.centerY() - (paint.ascent() + paint.descent()) * 0.5f
        canvas.drawText(text, tempRect.centerX(), baseline, paint)
    }
}
