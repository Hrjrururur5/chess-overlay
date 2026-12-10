package com.chessvision.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

class CalibrationBoxView(
    context: Context,
    initialRect: RectF,
    private val onRectChanged: (RectF) -> Unit
) : View(context) {

    private val rect = RectF(initialRect)
    private var lastX = 0f
    private var lastY = 0f
    private var resizing = false

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 56, 189, 248); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(34, 197, 94); style = Paint.Style.STROKE; strokeWidth = 6f
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(34, 197, 94); style = Paint.Style.FILL
    }
    private val shadePaint = Paint().apply {
        color = Color.argb(60, 15, 23, 42); style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(rect, shadePaint)
        canvas.drawRect(rect, outerPaint)
        val stepW = rect.width() / 8f
        val stepH = rect.height() / 8f
        for (i in 1..7) {
            canvas.drawLine(rect.left + i * stepW, rect.top, rect.left + i * stepW, rect.bottom, gridPaint)
            canvas.drawLine(rect.left, rect.top + i * stepH, rect.right, rect.top + i * stepH, gridPaint)
        }
        canvas.drawCircle(rect.right, rect.bottom, 28f, handlePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x; val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                resizing = hypot((x - rect.right).toDouble(), (y - rect.bottom).toDouble()) < 90.0
                if (!resizing && !rect.contains(x, y)) return false
                lastX = x; lastY = y; return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastX; val dy = y - lastY
                if (resizing) {
                    val newSize = max(240f, rect.width() + (dx + dy) / 2f)
                    rect.right = rect.left + newSize
                    rect.bottom = rect.top + newSize
                } else {
                    rect.offset(dx, dy)
                }
                lastX = x; lastY = y
                invalidate()
                onRectChanged(RectF(rect))
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
