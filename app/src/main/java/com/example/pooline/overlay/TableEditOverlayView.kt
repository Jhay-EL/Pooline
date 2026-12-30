package com.example.pooline.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.pooline.core.PointF2
import com.example.pooline.core.PoolAimGeometry
import com.example.pooline.core.Rect4
import kotlin.math.hypot

/**
 * Interactive full-screen table alignment view (active when unlocked):
 * - Drag inside the table to move it, or drag any of the 8 white grips to resize.
 * - Floating offset crosshair reticle appears above your finger while dragging a grip
 *   so your thumb never blocks the cushion nose.
 * - Includes 1-tap Shizuku **Auto-Align**, **1.99:1 Aspect Lock**, and **1 px micro-nudge**
 *   controls for exact rail calibration.
 */
class TableEditOverlayView(
    context: Context,
    initialRect: Rect4,
    private val ballRadiusProvider: () -> Float,
    private val overlayOrigin: () -> Pair<Int, Int>,
    private val onRectChanged: (Rect4) -> Unit,
    private val onAutoAlign: () -> Unit,
    private val onLock: () -> Unit,
    private val onReset: () -> Unit
) : FrameLayout(context) {

    private var rect: Rect4 = initialRect
    private var aspectLocked: Boolean = false
    private var selectedGrip: Int = 8 // 0..7 = grip, 8 = whole table
    private val editCanvas = EditCanvasView(context)
    private lateinit var aspectBtn: TextView
    private lateinit var targetLabel: TextView

    init {
        addView(editCanvas, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val density = resources.displayMetrics.density
        // Top action bar
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * density).toInt(), (7 * density).toInt(), (12 * density).toInt(), (7 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 22 * density
                setColor(Color.argb(235, 16, 20, 30))
                setStroke((1 * density).toInt(), Color.argb(90, 255, 255, 255))
            }
        }

        val autoBtn = makeButton("✨ Auto-Align", Color.rgb(56, 189, 248)) { onAutoAlign() }
        aspectBtn = makeButton("Free", Color.rgb(203, 213, 225)) {
            aspectLocked = !aspectLocked
            aspectBtn.text = if (aspectLocked) "🔒 1.99:1" else "Free"
            aspectBtn.setTextColor(if (aspectLocked) Color.rgb(251, 191, 36) else Color.rgb(203, 213, 225))
            if (aspectLocked) {
                val targetW = rect.height * TABLE_ASPECT
                val cx = rect.centerX
                rect = Rect4(cx - targetW * 0.5f, rect.top, cx + targetW * 0.5f, rect.bottom).normalized()
                onRectChanged(rect)
                editCanvas.invalidate()
            }
        }
        val resetBtn = makeButton("Reset", Color.rgb(255, 193, 7)) { onReset() }
        val lockBtn = makeButton("🔒 Lock", Color.rgb(76, 217, 100)) { onLock() }

        bar.addView(autoBtn)
        bar.addView(aspectBtn)
        bar.addView(resetBtn)
        bar.addView(lockBtn)

        val topParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = (28 * density).toInt()
        }
        addView(bar, topParams)

        // Bottom 1-px micro-nudge bar for pixel-exact cushion alignment
        val nudgeBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18 * density
                setColor(Color.argb(225, 16, 20, 30))
                setStroke((1 * density).toInt(), Color.argb(70, 56, 189, 248))
            }
        }
        targetLabel = TextView(context).apply {
            text = "Nudge Table"
            textSize = 11f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding((4 * density).toInt(), 0, (8 * density).toInt(), 0)
        }
        nudgeBar.addView(targetLabel)
        nudgeBar.addView(makeNudgeBtn("◀") { nudgeSelected(-1f, 0f) })
        nudgeBar.addView(makeNudgeBtn("▲") { nudgeSelected(0f, -1f) })
        nudgeBar.addView(makeNudgeBtn("▼") { nudgeSelected(0f, 1f) })
        nudgeBar.addView(makeNudgeBtn("▶") { nudgeSelected(1f, 0f) })

        val botParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = (14 * density).toInt()
        }
        addView(nudgeBar, botParams)
    }

    fun updateRect(newRect: Rect4) {
        rect = newRect
        editCanvas.invalidate()
    }

    private fun updateTargetLabel() {
        targetLabel.text = when (selectedGrip) {
            0 -> "Nudge TL"
            1 -> "Nudge Top"
            2 -> "Nudge TR"
            3 -> "Nudge Left"
            4 -> "Nudge Right"
            5 -> "Nudge BL"
            6 -> "Nudge Bottom"
            7 -> "Nudge BR"
            else -> "Nudge Table"
        }
    }

    private fun nudgeSelected(dx: Float, dy: Float) {
        val minW = 140f * resources.displayMetrics.density
        val minH = 90f * resources.displayMetrics.density
        var l = rect.left
        var t = rect.top
        var r = rect.right
        var b = rect.bottom
        when (selectedGrip) {
            0 -> { l = (l + dx).coerceAtMost(r - minW); t = (t + dy).coerceAtMost(b - minH) }
            1 -> { t = (t + dy).coerceAtMost(b - minH) }
            2 -> { r = (r + dx).coerceAtLeast(l + minW); t = (t + dy).coerceAtMost(b - minH) }
            3 -> { l = (l + dx).coerceAtMost(r - minW) }
            4 -> { r = (r + dx).coerceAtLeast(l + minW) }
            5 -> { l = (l + dx).coerceAtMost(r - minW); b = (b + dy).coerceAtLeast(t + minH) }
            6 -> { b = (b + dy).coerceAtLeast(t + minH) }
            7 -> { r = (r + dx).coerceAtLeast(l + minW); b = (b + dy).coerceAtLeast(t + minH) }
            else -> { l += dx; r += dx; t += dy; b += dy }
        }
        rect = Rect4(l, t, r, b)
        onRectChanged(rect)
        editCanvas.invalidate()
    }

    private fun makeButton(label: String, color: Int, onClick: () -> Unit): TextView {
        val density = resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(color)
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            setOnClickListener { onClick() }
        }
    }

    private fun makeNudgeBtn(label: String, onClick: () -> Unit): TextView {
        val density = resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            setOnClickListener { onClick() }
        }
    }

    private inner class EditCanvasView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val gripSize = 14f * density
        private val touchSlop = 34f * density

        private val scrimPaint = Paint().apply {
            color = Color.argb(46, 0, 0, 0)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f * density
            color = Color.rgb(76, 217, 100)
        }
        private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
            color = Color.argb(215, 56, 189, 248)
        }
        private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val activeGripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(56, 189, 248)
        }
        private val loupeCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            color = Color.argb(230, 255, 255, 255)
        }
        private val loupeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(175, 11, 15, 25)
        }
        private val loupeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 10.5f * density
            color = Color.rgb(241, 245, 249)
        }
        private val tempRect = RectF()

        // -1 = none, 0..7 = grip index, 8 = dragging whole table
        private var dragMode = -1
        private var tableOffsetX = 0f
        private var tableOffsetY = 0f

        private fun gripPositions(): List<PointF2> = listOf(
            PointF2(rect.left, rect.top),           // 0 TL
            PointF2(rect.centerX, rect.top),        // 1 TM
            PointF2(rect.right, rect.top),          // 2 TR
            PointF2(rect.left, rect.centerY),       // 3 ML
            PointF2(rect.right, rect.centerY),      // 4 MR
            PointF2(rect.left, rect.bottom),        // 5 BL
            PointF2(rect.centerX, rect.bottom),     // 6 BM
            PointF2(rect.right, rect.bottom)        // 7 BR
        )

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

            tempRect.set(rect.left, rect.top, rect.right, rect.bottom)
            canvas.drawRoundRect(tempRect, 10f * density, 10f * density, borderPaint)

            // Draw exact pocket entry mouths + sample ball-radius reference ring
            val ballR = ballRadiusProvider().coerceAtLeast(5f * density)
            for (p in PoolAimGeometry.pocketEntryCenters(rect, ballR)) {
                canvas.drawCircle(p.x, p.y, 10f * density, pocketPaint)
            }
            // Reference ball-size circle at table center so user can check ball scale
            canvas.drawCircle(rect.centerX, rect.centerY, ballR, pocketPaint)

            val half = gripSize * 0.5f
            val grips = gripPositions()
            for (i in grips.indices) {
                val g = grips[i]
                tempRect.set(g.x - half, g.y - half, g.x + half, g.y + half)
                canvas.drawRoundRect(
                    tempRect,
                    3f * density,
                    3f * density,
                    if (i == selectedGrip) activeGripPaint else gripPaint
                )
            }

            // Precision crosshair guide + floating coordinate badge while dragging a grip
            if (dragMode in 0..7) {
                val g = grips[dragMode]
                val span = 38f * density
                canvas.drawLine(g.x - span, g.y, g.x + span, g.y, loupeCrossPaint)
                canvas.drawLine(g.x, g.y - span, g.x, g.y + span, loupeCrossPaint)

                val badgeW = 92f * density
                val badgeH = 22f * density
                val bx = (g.x - badgeW * 0.5f).coerceIn(8f * density, width - badgeW - 8f * density)
                val by = if (g.y > 76f * density) g.y - 54f * density else g.y + 34f * density
                tempRect.set(bx, by, bx + badgeW, by + badgeH)
                canvas.drawRoundRect(tempRect, 11f * density, 11f * density, loupeBgPaint)
                canvas.drawRoundRect(tempRect, 11f * density, 11f * density, loupeCrossPaint)
                val ratioStr = String.format("%.2f:1", rect.width / rect.height)
                val baseline = tempRect.centerY() - (loupeTextPaint.ascent() + loupeTextPaint.descent()) * 0.5f
                canvas.drawText(
                    "${g.x.toInt()},${g.y.toInt()} · $ratioStr",
                    tempRect.centerX(),
                    baseline,
                    loupeTextPaint
                )
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val (ox, oy) = overlayOrigin()
            val x = (event.rawX - ox).coerceIn(0f, width.toFloat())
            val y = (event.rawY - oy).coerceIn(0f, height.toFloat())
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val grips = gripPositions()
                    var bestIdx = -1
                    var bestDist = touchSlop
                    for (i in grips.indices) {
                        val d = hypot(x - grips[i].x, y - grips[i].y)
                        if (d < bestDist) {
                            bestDist = d
                            bestIdx = i
                        }
                    }
                    if (bestIdx >= 0) {
                        dragMode = bestIdx
                        selectedGrip = bestIdx
                        updateTargetLabel()
                        invalidate()
                        return true
                    }
                    if (rect.contains(PointF2(x, y))) {
                        dragMode = 8
                        selectedGrip = 8
                        tableOffsetX = x - rect.left
                        tableOffsetY = y - rect.top
                        updateTargetLabel()
                        invalidate()
                        return true
                    }
                    dragMode = -1
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragMode < 0) return false
                    val minW = 140f * density
                    val minH = 90f * density
                    var l = rect.left
                    var t = rect.top
                    var r = rect.right
                    var b = rect.bottom

                    when (dragMode) {
                        0 -> {
                            l = x.coerceAtMost(r - minW)
                            t = if (aspectLocked) (b - (r - l) / TABLE_ASPECT).coerceAtMost(b - minH) else y.coerceAtMost(b - minH)
                        }
                        1 -> {
                            t = y.coerceAtMost(b - minH)
                            if (aspectLocked) {
                                val w = (b - t) * TABLE_ASPECT
                                val cx = (l + r) * 0.5f
                                l = cx - w * 0.5f
                                r = cx + w * 0.5f
                            }
                        }
                        2 -> {
                            r = x.coerceAtLeast(l + minW)
                            t = if (aspectLocked) (b - (r - l) / TABLE_ASPECT).coerceAtMost(b - minH) else y.coerceAtMost(b - minH)
                        }
                        3 -> {
                            l = x.coerceAtMost(r - minW)
                            if (aspectLocked) {
                                val h = (r - l) / TABLE_ASPECT
                                val cy = (t + b) * 0.5f
                                t = cy - h * 0.5f
                                b = cy + h * 0.5f
                            }
                        }
                        4 -> {
                            r = x.coerceAtLeast(l + minW)
                            if (aspectLocked) {
                                val h = (r - l) / TABLE_ASPECT
                                val cy = (t + b) * 0.5f
                                t = cy - h * 0.5f
                                b = cy + h * 0.5f
                            }
                        }
                        5 -> {
                            l = x.coerceAtMost(r - minW)
                            b = if (aspectLocked) (t + (r - l) / TABLE_ASPECT).coerceAtLeast(t + minH) else y.coerceAtLeast(t + minH)
                        }
                        6 -> {
                            b = y.coerceAtLeast(t + minH)
                            if (aspectLocked) {
                                val w = (b - t) * TABLE_ASPECT
                                val cx = (l + r) * 0.5f
                                l = cx - w * 0.5f
                                r = cx + w * 0.5f
                            }
                        }
                        7 -> {
                            r = x.coerceAtLeast(l + minW)
                            b = if (aspectLocked) (t + (r - l) / TABLE_ASPECT).coerceAtLeast(t + minH) else y.coerceAtLeast(t + minH)
                        }
                        8 -> {
                            val w = rect.width
                            val h = rect.height
                            l = (x - tableOffsetX).coerceIn(0f, (width - w).coerceAtLeast(0f))
                            t = (y - tableOffsetY).coerceIn(0f, (height - h).coerceAtLeast(0f))
                            r = l + w
                            b = t + h
                        }
                    }
                    rect = Rect4(l, t, r, b)
                    onRectChanged(rect)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = -1
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    companion object {
        private const val TABLE_ASPECT = 1.990f
    }
}
