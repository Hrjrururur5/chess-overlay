package com.chessvision.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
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

    var secondMoveUci: String? = null
        set(value) { field = value; invalidate() }

    /** White advantage fraction in [0f, 1f], or null to hide eval bar. */
    var whiteAdvantage: Float? = null
        set(value) { field = value; invalidate() }

    var evalText: String? = null
        set(value) { field = value; invalidate() }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }
    private val fromSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(75, 0, 242, 255)
        style = Paint.Style.FILL
    }
    private val toSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 16, 185, 129)
        style = Paint.Style.FILL
    }
    private val primaryGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(80, 0, 242, 255)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 30f
    }
    private val primaryLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 16f
    }
    private val primaryHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 16, 185, 129)
        style = Paint.Style.FILL
    }
    private val secondaryLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 11f
    }
    private val secondaryHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 139, 92, 246)
        style = Paint.Style.FILL
    }
    private val evalDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 15, 23, 42)
        style = Paint.Style.FILL
    }
    private val evalWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 241, 245, 249)
        style = Paint.Style.FILL
    }
    private val evalBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 71, 85, 105)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val evalMidTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 11, 17, 32)
        style = Paint.Style.FILL
    }
    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 51, 65, 85)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val badgeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        textSize = 34f
        isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawCornerBrackets(canvas, boardRect)
        drawEvalBar(canvas)

        // Draw #2 alternative move underneath #1 best move
        val alt = secondMoveUci
        if (alt != null && alt.length >= 4 && alt != bestMoveUci) {
            val from = uciSquareToScreenRect(alt.substring(0, 2))
            val to = uciSquareToScreenRect(alt.substring(2, 4))
            if (from != null && to != null) {
                drawGradientArrow(
                    canvas,
                    from.centerX(), from.centerY(),
                    to.centerX(), to.centerY(),
                    isPrimary = false
                )
            }
        }

        // Draw #1 best move on top
        val move = bestMoveUci
        if (move != null && move.length >= 4) {
            val from = uciSquareToScreenRect(move.substring(0, 2))
            val to = uciSquareToScreenRect(move.substring(2, 4))
            if (from != null && to != null) {
                canvas.drawRoundRect(from, 10f, 10f, fromSquarePaint)
                canvas.drawRoundRect(to, 10f, 10f, toSquarePaint)
                drawGradientArrow(
                    canvas,
                    from.centerX(), from.centerY(),
                    to.centerX(), to.centerY(),
                    isPrimary = true
                )
            }
        }

        val label = evalText
        if (!label.isNullOrBlank()) {
            val textWidth = badgeTextPaint.measureText(label)
            val dotSpace = 28f
            val padH = 22f
            val badgeH = 56f
            val topY = (boardRect.top - badgeH - 12f).coerceAtLeast(80f)
            val badgeRect = RectF(
                boardRect.left,
                topY,
                boardRect.left + padH + dotSpace + textWidth + padH,
                topY + badgeH
            )
            badgeDotPaint.color = when {
                bestMoveUci != null -> Color.parseColor("#10B981")
                label.contains("Thinking", true) || label.contains("Reading", true) || label.contains("Finding", true) ->
                    Color.parseColor("#F59E0B")
                label.contains("Error", true) -> Color.parseColor("#EF4444")
                else -> Color.parseColor("#64748B")
            }
            canvas.drawRoundRect(badgeRect, 28f, 28f, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, 28f, 28f, badgeStrokePaint)
            canvas.drawCircle(badgeRect.left + padH + 6f, badgeRect.centerY(), 7f, badgeDotPaint)
            val fm = badgeTextPaint.fontMetrics
            val baseline = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, badgeRect.left + padH + dotSpace, baseline, badgeTextPaint)
        }
    }

    private fun drawEvalBar(canvas: Canvas) {
        val whiteFrac = whiteAdvantage ?: return
        val barW = 12f
        val barLeft = if (boardRect.left >= barW + 8f) boardRect.left - barW - 6f else boardRect.left + 4f
        val barRect = RectF(barLeft, boardRect.top, barLeft + barW, boardRect.bottom)
        val radius = barW / 2f

        val clipPath = Path().apply { addRoundRect(barRect, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)

        // Base dark fill
        canvas.drawRect(barRect, evalDarkPaint)

        // White portion grows from bottom when White is on bottom, or from top when flipped
        val whiteH = barRect.height() * whiteFrac.coerceIn(0.02f, 0.98f)
        if (whiteOnBottom) {
            canvas.drawRect(barRect.left, barRect.bottom - whiteH, barRect.right, barRect.bottom, evalWhitePaint)
        } else {
            canvas.drawRect(barRect.left, barRect.top, barRect.right, barRect.top + whiteH, evalWhitePaint)
        }

        // Center 0.0 tick
        val midY = barRect.centerY()
        canvas.drawLine(barRect.left, midY, barRect.right, midY, evalMidTickPaint)
        canvas.restore()

        canvas.drawRoundRect(barRect, radius, radius, evalBorderPaint)
    }

    private fun drawCornerBrackets(canvas: Canvas, r: RectF) {
        val len = (r.width() * 0.055f).coerceIn(22f, 44f)
        canvas.drawLine(r.left, r.top, r.left + len, r.top, bracketPaint)
        canvas.drawLine(r.left, r.top, r.left, r.top + len, bracketPaint)
        canvas.drawLine(r.right, r.top, r.right - len, r.top, bracketPaint)
        canvas.drawLine(r.right, r.top, r.right, r.top + len, bracketPaint)
        canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, bracketPaint)
        canvas.drawLine(r.left, r.bottom, r.left, r.bottom - len, bracketPaint)
        canvas.drawLine(r.right, r.bottom, r.right - len, r.bottom, bracketPaint)
        canvas.drawLine(r.right, r.bottom, r.right, r.bottom - len, bracketPaint)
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

    private fun drawGradientArrow(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        isPrimary: Boolean
    ) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val headLen = if (isPrimary) 46f else 36f
        val headAngle = Math.toRadians(28.0)
        val endX = x2 - (headLen * 0.72f * cos(angle)).toFloat()
        val endY = y2 - (headLen * 0.72f * sin(angle)).toFloat()

        if (isPrimary) {
            primaryLinePaint.shader = LinearGradient(
                x1, y1, x2, y2,
                Color.argb(235, 0, 242, 255),
                Color.argb(245, 16, 185, 129),
                Shader.TileMode.CLAMP
            )
            canvas.drawLine(x1, y1, endX, endY, primaryGlowPaint)
            canvas.drawLine(x1, y1, endX, endY, primaryLinePaint)
        } else {
            secondaryLinePaint.shader = LinearGradient(
                x1, y1, x2, y2,
                Color.argb(155, 56, 189, 248),
                Color.argb(175, 139, 92, 246),
                Shader.TileMode.CLAMP
            )
            canvas.drawLine(x1, y1, endX, endY, secondaryLinePaint)
        }

        val path = Path().apply {
            moveTo(x2, y2)
            lineTo(x2 - (headLen * cos(angle - headAngle)).toFloat(), y2 - (headLen * sin(angle - headAngle)).toFloat())
            lineTo(x2 - (headLen * cos(angle + headAngle)).toFloat(), y2 - (headLen * sin(angle + headAngle)).toFloat())
            close()
        }
        canvas.drawPath(path, if (isPrimary) primaryHeadPaint else secondaryHeadPaint)
    }
}
