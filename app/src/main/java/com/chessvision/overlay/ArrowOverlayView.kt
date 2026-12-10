package com.chessvision.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class ArrowOverlayView(context: Context) : View(context) {

    var boardRect: RectF = RectF(60f, 450f, 1020f, 1410f)
        set(value) { field = value; invalidate() }

    var whiteOnBottom: Boolean = true
        set(value) { field = value; invalidate() }

    var bestMoveUci: String? = null
        set(value) { field = value; invalidate() }

    var evalText: String? = null
        set(value) { field = value; invalidate() }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 34, 197, 94); style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val fromSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 250, 204, 21); style = Paint.Style.FILL
    }
    private val toSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(105, 34, 197, 94); style = Paint.Style.FILL
    }
    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 34, 197, 94); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 18f
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 34, 197, 94); style = Paint.Style.FILL
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 15, 23, 42); style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 36f; isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(boardRect, borderPaint)

        val move = bestMoveUci
        if (move != null && move.length >= 4) {
            val from = uciSquareToScreenRect(move.substring(0, 2))
            val to = uciSquareToScreenRect(move.substring(2, 4))
            if (from != null && to != null) {
                canvas.drawRect(from, fromSquarePaint)
                canvas.drawRect(to, toSquarePaint)
                drawGuideArrow(canvas, from.centerX(), from.centerY(), to.centerX(), to.centerY())
            }
        }

        val label = evalText
        if (!label.isNullOrBlank()) {
            val textWidth = badgeTextPaint.measureText(label)
            val padH = 22f
            val badgeRect = RectF(
                boardRect.left,
                (boardRect.top - 66f).coerceAtLeast(80f),
                boardRect.left + textWidth + padH * 2,
                (boardRect.top - 10f).coerceAtLeast(136f)
            )
            canvas.drawRoundRect(badgeRect, 14f, 14f, badgeBgPaint)
            canvas.drawText(label, badgeRect.left + padH, badgeRect.bottom - 16f, badgeTextPaint)
        }
    }

    private fun uciSquareToScreenRect(sq: String): RectF? {
        if (sq.length != 2) return null
        val file = sq[0] - 'a'
        val rank = sq[1] - '1'
        if (file !in 0..7 || rank !in 0..7) return null
        val col = if (whiteOnBottom) file else 7 - file
        val row = if (whiteOnBottom) 7 - rank else rank
        val sqW = boardRect.width() / 8f
        val sqH = boardRect.height() / 8f
        return RectF(
            boardRect.left + col * sqW,
            boardRect.top + row * sqH,
            boardRect.left + (col + 1) * sqW,
            boardRect.top + (row + 1) * sqH
        )
    }

    private fun drawGuideArrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val headLen = 44f
        val headAngle = Math.toRadians(28.0)
        canvas.drawLine(
            x1, y1,
            x2 - (headLen * 0.72f * cos(angle)).toFloat(),
            y2 - (headLen * 0.72f * sin(angle)).toFloat(),
            arrowLinePaint
        )
        val path = Path().apply {
            moveTo(x2, y2)
            lineTo(x2 - (headLen * cos(angle - headAngle)).toFloat(), y2 - (headLen * sin(angle - headAngle)).toFloat())
            lineTo(x2 - (headLen * cos(angle + headAngle)).toFloat(), y2 - (headLen * sin(angle + headAngle)).toFloat())
            close()
        }
        canvas.drawPath(path, arrowHeadPaint)
    }
}
