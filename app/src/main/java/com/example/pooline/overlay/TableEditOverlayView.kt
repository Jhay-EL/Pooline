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
 * Interactive full-screen table alignment view (active when unlocked).
 * Supports dragging inside the table to move it, or dragging any of the 8 white grips
 * (4 corners + 4 edge midpoints) to resize the table, matching `8-Ball-Pool-Aim-tool`
 * with the corner-drag inversion bug fixed.
 */
class TableEditOverlayView(
    context: Context,
    initialRect: Rect4,
    private val onRectChanged: (Rect4) -> Unit,
    private val onLock: () -> Unit,
    private val onReset: () -> Unit
) : FrameLayout(context) {

    private var rect: Rect4 = initialRect
    private val editCanvas = EditCanvasView(context)

    init {
        addView(editCanvas, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val density = resources.displayMetrics.density
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 22 * density
                setColor(Color.argb(235, 24, 26, 33))
                setStroke((1 * density).toInt(), Color.argb(80, 255, 255, 255))
            }
        }

        val hint = TextView(context).apply {
            text = "Drag table or white grips"
            textSize = 12f
            setTextColor(Color.rgb(200, 205, 218))
            setPadding(0, 0, (12 * density).toInt(), 0)
        }
        val resetBtn = makeButton("Reset", Color.rgb(255, 193, 7)) { onReset() }
        val lockBtn = makeButton("🔒 Lock Table", Color.rgb(76, 217, 100)) { onLock() }

        bar.addView(hint)
        bar.addView(resetBtn)
        bar.addView(lockBtn)

        val params = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = (48 * density).toInt()
        }
        addView(bar, params)
    }

    fun updateRect(newRect: Rect4) {
        rect = newRect
        editCanvas.invalidate()
    }

    private fun makeButton(label: String, color: Int, onClick: () -> Unit): TextView {
        val density = resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            textSize = 12.5f
            setTextColor(color)
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
            setOnClickListener { onClick() }
        }
    }

    private inner class EditCanvasView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val gripSize = 14f * density
        private val touchSlop = 34f * density

        private val scrimPaint = Paint().apply {
            color = Color.argb(55, 0, 0, 0)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            color = Color.rgb(76, 217, 100)
        }
        private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            color = Color.argb(200, 255, 255, 255)
        }
        private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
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

            for (p in PoolAimGeometry.pocketCenters(rect)) {
                canvas.drawCircle(p.x, p.y, 12f * density, pocketPaint)
            }

            val half = gripSize * 0.5f
            for (g in gripPositions()) {
                tempRect.set(g.x - half, g.y - half, g.x + half, g.y + half)
                canvas.drawRoundRect(tempRect, 3f * density, 3f * density, gripPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x.coerceIn(0f, width.toFloat())
            val y = event.y.coerceIn(0f, height.toFloat())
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
                        return true
                    }
                    if (rect.contains(PointF2(x, y))) {
                        dragMode = 8
                        tableOffsetX = x - rect.left
                        tableOffsetY = y - rect.top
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
                        0 -> { l = x.coerceAtMost(r - minW); t = y.coerceAtMost(b - minH) }
                        1 -> { t = y.coerceAtMost(b - minH) }
                        2 -> { r = x.coerceAtLeast(l + minW); t = y.coerceAtMost(b - minH) }
                        3 -> { l = x.coerceAtMost(r - minW) }
                        4 -> { r = x.coerceAtLeast(l + minW) }
                        5 -> { l = x.coerceAtMost(r - minW); b = y.coerceAtLeast(t + minH) }
                        6 -> { b = y.coerceAtLeast(t + minH) }
                        7 -> { r = x.coerceAtLeast(l + minW); b = y.coerceAtLeast(t + minH) }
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
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
