package com.example.pooline.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.pooline.core.DetectedBall
import com.example.pooline.core.PointF2
import com.example.pooline.core.Rect4
import kotlin.math.hypot

/**
 * Precision 1-shot scanned ball selector & micro-nudge overlay:
 * - Highlights every ball found during the 1-time Shizuku table scan with subtle target rings.
 * - Quick tap snaps dead-center onto the tapped ball (using scanned centers or local magnet).
 * - Hold & slide engages 0.45× fine-precision micro-nudge for manual pixel-level positioning.
 */
class BallPickOverlayView(
    context: Context,
    private val tableRect: Rect4,
    private val ballRadius: Float,
    private val accentColor: Int,
    private val detectedBalls: List<DetectedBall> = emptyList(),
    private val overlayOrigin: () -> Pair<Int, Int>,
    private val onPreviewPoint: (PointF2, Boolean) -> PointF2,
    private val onConfirmPoint: (PointF2, Boolean) -> Unit,
    private val onCancel: () -> Unit
) : FrameLayout(context) {

    init {
        addView(PickCanvasView(context), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val density = resources.displayMetrics.density
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 22 * density
                setColor(Color.argb(235, 13, 18, 30))
                setStroke((1 * density).toInt(), Color.argb(160, 16, 185, 129))
            }
        }

        val hintText = if (detectedBalls.isNotEmpty()) {
            "🎯 ${detectedBalls.size} balls scanned · Tap a ball to lock · Slide to nudge"
        } else {
            "🎯 Tap a ball · Hold & slide to micro-center · Release to lock"
        }

        val hint = TextView(context).apply {
            text = hintText
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(0, 0, (12 * density).toInt(), 0)
        }
        val cancel = TextView(context).apply {
            text = "Cancel"
            textSize = 12f
            setTextColor(Color.rgb(248, 113, 113))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
            setOnClickListener { onCancel() }
        }
        bar.addView(hint)
        bar.addView(cancel)

        val params = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = (34 * density).toInt()
        }
        addView(bar, params)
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
        private val cueLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 9.5f * density
            color = Color.argb(235, 56, 189, 248)
            setShadowLayer(2f * density, 0f, 0f, Color.BLACK)
        }
        private val detectedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            color = Color.argb(200, 52, 211, 153)
        }
        private val detectedDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(210, 52, 211, 153)
        }
        private val cueRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f * density
            color = Color.argb(235, 56, 189, 248)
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
            // Draw crisp rings around every ball found by the 1-shot table scan
            for (ball in detectedBalls) {
                val p = if (ball.isCueBall) cueRingPaint else detectedRingPaint
                canvas.drawCircle(ball.center.x, ball.center.y, r * 1.15f, p)
                canvas.drawCircle(ball.center.x, ball.center.y, 2.2f * density, detectedDotPaint)
                if (ball.isCueBall) {
                    canvas.drawText("CUE", ball.center.x, ball.center.y - r * 1.35f, cueLabelPaint)
                }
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
