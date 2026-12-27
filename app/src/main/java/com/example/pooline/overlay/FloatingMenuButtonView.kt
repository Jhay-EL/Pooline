package com.example.pooline.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.widget.TextView
import kotlin.math.abs

/**
 * Draggable circular "☰" menu button matching `8-Ball-Pool-Aim-tool`.
 * Tap to toggle the settings panel; drag to reposition anywhere on screen.
 */
class FloatingMenuButtonView(
    context: Context,
    iconText: String = "☰",
    strokeColor: Int = Color.argb(100, 255, 255, 255),
    private val onDragBy: (dx: Int, dy: Int) -> Unit,
    private val onDragEnd: () -> Unit = {},
    private val onToggleMenu: () -> Unit
) : TextView(context) {

    private val density = resources.displayMetrics.density
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragged = false

    init {
        text = iconText
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(235, 24, 26, 33))
            setStroke((1.5f * density).toInt(), strokeColor)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                dragged = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - lastRawX).toInt()
                val dy = (event.rawY - lastRawY).toInt()
                if (!dragged && (abs(event.rawX - downRawX) > 10f || abs(event.rawY - downRawY) > 10f)) {
                    dragged = true
                }
                if (dragged && (dx != 0 || dy != 0)) {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    onDragBy(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) {
                    onToggleMenu()
                } else {
                    onDragEnd()
                }
                dragged = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragged) {
                    onDragEnd()
                }
                dragged = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
