package com.example.pooline.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/**
 * Small standalone draggable ball/marker handle window ("C", "8", or "◎").
 * Because each handle is its own compact WindowManager view, all touches outside
 * the handle pass directly through to the pool game underneath.
 */
class BallHandleView(
    context: Context,
    private val label: String,
    ringColor: Int,
    private val onDragStart: () -> Unit,
    private val onDragMove: (dx: Float, dy: Float) -> Unit,
    private val onDragEnd: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density

    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        color = ringColor
    }

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(14, Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor))
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255)
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setShadowLayer(3f * density, 0f, 0f, Color.BLACK)
    }

    private var lastRawX = 0f
    private var lastRawY = 0f

    fun setAccentColor(color: Int) {
        outerRingPaint.color = color
        haloPaint.color = Color.argb(38, Color.red(color), Color.green(color), Color.blue(color))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (label.isEmpty()) return // PoolAimOverlayView already draws the exact ball-sized ring
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = minOf(width, height) * 0.40f

        canvas.drawCircle(cx, cy, r, haloPaint)
        canvas.drawCircle(cx, cy, r, outerRingPaint)

        val baseline = cy - (labelPaint.ascent() + labelPaint.descent()) * 0.5f
        canvas.drawText(label, cx, baseline, labelPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastRawX = event.rawX
                lastRawY = event.rawY
                onDragStart()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastRawX
                val dy = event.rawY - lastRawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                if (dx != 0f || dy != 0f) {
                    onDragMove(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                onDragEnd()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
