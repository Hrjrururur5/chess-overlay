package com.chessvision.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

class ArrowOverlayView(context: Context) : View(context) {

    var boardRect: RectF = RectF(60f, 450f, 1020f, 1410f)
        set(value) { field = value; invalidate() }

    var whiteOnBottom: Boolean = true
        set(value) { field = value; invalidate() }

    var showAltArrow: Boolean = true
        set(value) { field = value; invalidate() }

    var showEvalBar: Boolean = true
        set(value) { field = value; invalidate() }

    var showThreatArrow: Boolean = true
        set(value) { field = value; invalidate() }

    var showPvBar: Boolean = true
        set(value) { field = value; invalidate() }

    var stealthHidden: Boolean = false
        set(value) { field = value; invalidate() }

    var hintOnlyOrigin: Boolean = false
        set(value) { field = value; invalidate() }

    var alignMode: Boolean = false
        set(value) { field = value; invalidate() }

    var onBoardRectAdjusted: ((RectF) -> Unit)? = null

    private var arrowProgress: Float = 1f
    private var arrowAnimator: ValueAnimator? = null

    var bestMoveUci: String? = null
        set(value) {
            val changed = field != value
            field = value
            if (changed && value != null) {
                animateArrowIn()
            } else {
                invalidate()
            }
        }

    var secondMoveUci: String? = null
        set(value) { field = value; invalidate() }

    var threatMoveUci: String? = null
        set(value) { field = value; invalidate() }

    var pvInfoText: String? = null
        set(value) { field = value; invalidate() }

    var alertBannerText: String? = null
        set(value) { field = value; invalidate() }

    private var displayedWhiteAdv: Float = 0.5f
    private var evalAnimator: ValueAnimator? = null

    var whiteAdvantage: Float? = null
        set(value) {
            field = value
            if (value != null) {
                evalAnimator?.cancel()
                evalAnimator = ValueAnimator.ofFloat(displayedWhiteAdv, value).apply {
                    duration = 280L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        displayedWhiteAdv = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else {
                invalidate()
            }
        }

    var evalText: String? = null
        set(value) { field = value; invalidate() }

    private var dragMode = 0 // 0=none, 1=move, 2=resize
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!alignMode) return false
        val x = event.x
        val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                val distCorner = hypot((x - boardRect.right).toDouble(), (y - boardRect.bottom).toDouble()).toFloat()
                dragMode = when {
                    distCorner < 90f -> 2
                    boardRect.contains(x, y) -> 1
                    else -> 0
                }
                lastTouchX = x
                lastTouchY = y
                return dragMode != 0
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastTouchX
                val dy = y - lastTouchY
                if (dragMode == 1) {
                    val w = boardRect.width()
                    val h = boardRect.height()
                    val newLeft = (boardRect.left + dx).coerceIn(0f, (width - w).coerceAtLeast(0f))
                    val newTop = (boardRect.top + dy).coerceIn(0f, (height - h).coerceAtLeast(0f))
                    boardRect = RectF(newLeft, newTop, newLeft + w, newTop + h)
                    onBoardRectAdjusted?.invoke(RectF(boardRect))
                } else if (dragMode == 2) {
                    val delta = (dx + dy) * 0.5f
                    val maxS = max(240f, kotlin.math.min(width - boardRect.left, height - boardRect.top))
                    val newS = (boardRect.width() + delta).coerceIn(200f, maxS)
                    boardRect = RectF(boardRect.left, boardRect.top, boardRect.left + newS, boardRect.top + newS)
                    onBoardRectAdjusted?.invoke(RectF(boardRect))
                }
                lastTouchX = x
                lastTouchY = y
                return dragMode != 0
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragMode = 0
                return true
            }
        }
        return false
    }

    private fun animateArrowIn() {
        arrowAnimator?.cancel()
        arrowProgress = 0.08f
        arrowAnimator = ValueAnimator.ofFloat(0.08f, 1f).apply {
            duration = 190L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                arrowProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 168, 85, 247)
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }
    private val alignFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(40, 236, 72, 153)
        style = Paint.Style.FILL
    }
    private val alignGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 244, 114, 182)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val alignBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 236, 72, 153)
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val alignHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EC4899")
        style = Paint.Style.FILL
    }

    private val fromSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 254, 240, 138)
        style = Paint.Style.FILL
    }
    private val hintSquareStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 52, 211, 153)
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val originDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 236, 72, 153)
        style = Paint.Style.FILL
    }
    private val originRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 244, 114, 182)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val reticleOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(135, 165, 180, 252)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }
    private val reticleInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 196, 181, 253)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    private val reticleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 165, 180, 252)
        style = Paint.Style.FILL
    }
    private val primaryOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 107, 33, 168)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = 26f
    }
    private val promoBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 236, 72, 153)
        style = Paint.Style.FILL
    }
    private val promoTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val primaryFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 19f
    }
    private val primaryHeadFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 168, 85, 247)
        style = Paint.Style.FILL
    }
    private val primaryHeadStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 107, 33, 168)
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeJoin = Paint.Join.ROUND
    }
    private val altLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 249, 115, 22)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 9f
        pathEffect = DashPathEffect(floatArrayOf(18f, 13f), 0f)
    }
    private val altHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 249, 115, 22)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 9f
    }
    private val threatLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 239, 68, 68)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 10f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val threatHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 239, 68, 68)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 10f
    }
    private val threatRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 239, 68, 68)
        style = Paint.Style.STROKE
        strokeWidth = 5f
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
        color = Color.argb(210, 168, 85, 247)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 11, 17, 32)
        style = Paint.Style.FILL
    }
    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 168, 85, 247)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val alertBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 127, 29, 29)
        style = Paint.Style.FILL
    }
    private val alertStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 248, 113, 113)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val badgeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A855F7")
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        textSize = 31f
        isFakeBoldText = true
    }
    private val pvTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 26f
        isFakeBoldText = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (alignMode) {
            canvas.drawRect(boardRect, alignFillPaint)
            val sqW = boardRect.width() / 8f
            val sqH = boardRect.height() / 8f
            for (i in 1..7) {
                canvas.drawLine(boardRect.left + i * sqW, boardRect.top, boardRect.left + i * sqW, boardRect.bottom, alignGridPaint)
                canvas.drawLine(boardRect.left, boardRect.top + i * sqH, boardRect.right, boardRect.top + i * sqH, alignGridPaint)
            }
            canvas.drawRect(boardRect, alignBorderPaint)
            canvas.drawCircle(boardRect.right, boardRect.bottom, 26f, alignHandlePaint)
            drawBadge(canvas, "Drag box to fit • Drag corner • Tap Lock")
            return
        }

        if (stealthHidden) return

        drawCornerBrackets(canvas, boardRect)
        if (showEvalBar) drawEvalBar(canvas)

        // Enemy-turn Threat Vision arrow
        val threat = threatMoveUci
        if (showThreatArrow && threat != null && threat.length >= 4 && bestMoveUci == null) {
            val from = uciSquareToScreenRect(threat.substring(0, 2))
            val to = uciSquareToScreenRect(threat.substring(2, 4))
            if (from != null && to != null) {
                drawThreatArrow(canvas, from.centerX(), from.centerY(), to.centerX(), to.centerY(), to.width() * 0.34f)
            }
        }

        val alt = secondMoveUci
        if (showAltArrow && !hintOnlyOrigin && alt != null && alt.length >= 4 && alt != bestMoveUci) {
            val from = uciSquareToScreenRect(alt.substring(0, 2))
            val to = uciSquareToScreenRect(alt.substring(2, 4))
            if (from != null && to != null) {
                drawDashedAltArrow(canvas, from.centerX(), from.centerY(), to.centerX(), to.centerY())
            }
        }

        val move = bestMoveUci
        if (move != null && move.length >= 4) {
            val fromSq = move.substring(0, 2)
            val toSq = move.substring(2, 4)
            val from = uciSquareToScreenRect(fromSq)
            val to = uciSquareToScreenRect(toSq)
            if (from != null && to != null) {
                if (hintOnlyOrigin) {
                    // Coach Hint Stage 1: highlight only the piece to move!
                    canvas.drawRoundRect(from, 10f, 10f, fromSquarePaint)
                    canvas.drawRoundRect(from, 10f, 10f, hintSquareStrokePaint)
                    drawOriginRing(canvas, from.centerX(), from.centerY(), from.width() * 0.25f)
                } else {
                    canvas.drawRoundRect(from, 8f, 8f, fromSquarePaint)
                    drawTargetReticle(canvas, to.centerX(), to.centerY(), to.width() * 0.36f)
                    drawOriginRing(canvas, from.centerX(), from.centerY(), from.width() * 0.19f)
                    val df = abs(toSq[0] - fromSq[0])
                    val dr = abs(toSq[1] - fromSq[1])
                    if ((df == 1 && dr == 2) || (df == 2 && dr == 1)) {
                        drawKnightGradientArrow(
                            canvas,
                            from.centerX(), from.centerY(),
                            to.centerX(), to.centerY(),
                            df == 2,
                            to.width() * 0.32f
                        )
                    } else {
                        drawPrimaryGradientArrow(
                            canvas,
                            from.centerX(), from.centerY(),
                            to.centerX(), to.centerY(),
                            to.width() * 0.34f
                        )
                    }
                    if (move.length >= 5) {
                        drawPromotionBadge(canvas, to, move[4].uppercaseChar())
                    }
                }
            }
        }

        val label = evalText
        if (!label.isNullOrBlank()) {
            drawBadge(canvas, label)
        }

        val alert = alertBannerText
        if (!alert.isNullOrBlank()) {
            drawAlertBanner(canvas, alert)
        } else if (showPvBar && !pvInfoText.isNullOrBlank()) {
            drawPvFooter(canvas, pvInfoText!!)
        }
    }

    private fun drawBadge(canvas: Canvas, label: String) {
        val maxW = (width - boardRect.left - 24f).coerceAtLeast(220f)
        val clipped = clipText(label, badgeTextPaint, maxW - 66f)
        val textWidth = badgeTextPaint.measureText(clipped)
        val dotSpace = 26f
        val padH = 18f
        val badgeH = 52f
        val topY = (boardRect.top - badgeH - 10f).coerceAtLeast(78f)
        val badgeRect = RectF(
            boardRect.left,
            topY,
            boardRect.left + padH + dotSpace + textWidth + padH,
            topY + badgeH
        )
        badgeDotPaint.color = when {
            alignMode -> Color.parseColor("#EC4899")
            hintOnlyOrigin -> Color.parseColor("#34D399")
            bestMoveUci != null -> Color.parseColor("#EC4899")
            threatMoveUci != null -> Color.parseColor("#EF4444")
            label.contains("Thinking", true) || label.contains("Reading", true) || label.contains("Finding", true) ->
                Color.parseColor("#F59E0B")
            label.contains("Error", true) -> Color.parseColor("#EF4444")
            else -> Color.parseColor("#64748B")
        }
        canvas.drawRoundRect(badgeRect, 26f, 26f, badgeBgPaint)
        canvas.drawRoundRect(badgeRect, 26f, 26f, badgeStrokePaint)
        canvas.drawCircle(badgeRect.left + padH + 6f, badgeRect.centerY(), 7f, badgeDotPaint)
        val fm = badgeTextPaint.fontMetrics
        val baseline = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(clipped, badgeRect.left + padH + dotSpace, baseline, badgeTextPaint)
    }

    private fun drawPvFooter(canvas: Canvas, text: String) {
        val maxW = boardRect.width().coerceAtLeast(240f)
        val clipped = clipText(text, pvTextPaint, maxW - 36f)
        val tw = pvTextPaint.measureText(clipped)
        val h = 42f
        val topY = (boardRect.bottom + 10f).coerceAtMost(height - h - 16f)
        val rect = RectF(boardRect.left, topY, boardRect.left + tw + 34f, topY + h)
        canvas.drawRoundRect(rect, 21f, 21f, badgeBgPaint)
        canvas.drawRoundRect(rect, 21f, 21f, evalBorderPaint)
        val fm = pvTextPaint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(clipped, rect.left + 17f, baseline, pvTextPaint)
    }

    private fun drawAlertBanner(canvas: Canvas, text: String) {
        val isPositive = text.contains("Opp", ignoreCase = true) || text.contains("Brilliant", ignoreCase = true)
        alertBgPaint.color = if (isPositive) Color.argb(238, 6, 78, 59) else Color.argb(238, 127, 29, 29)
        alertStrokePaint.color = if (isPositive) Color.argb(225, 52, 211, 153) else Color.argb(225, 248, 113, 113)
        val maxW = boardRect.width().coerceAtLeast(240f)
        val clipped = clipText(text, badgeTextPaint, maxW - 36f)
        val tw = badgeTextPaint.measureText(clipped)
        val h = 48f
        val topY = (boardRect.bottom + 10f).coerceAtMost(height - h - 16f)
        val rect = RectF(boardRect.left, topY, boardRect.left + tw + 36f, topY + h)
        canvas.drawRoundRect(rect, 24f, 24f, alertBgPaint)
        canvas.drawRoundRect(rect, 24f, 24f, alertStrokePaint)
        val fm = badgeTextPaint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(clipped, rect.left + 18f, baseline, badgeTextPaint)
    }

    private fun clipText(s: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(s) <= maxWidth) return s
        var end = s.length
        while (end > 3 && paint.measureText(s.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return s.substring(0, end) + "…"
    }

    private fun drawOriginRing(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        canvas.drawCircle(cx, cy, radius, originRingPaint)
        canvas.drawCircle(cx, cy, radius * 0.38f, originDotPaint)
    }

    private fun drawTargetReticle(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val r = radius * arrowProgress.coerceAtLeast(0.4f)
        canvas.drawCircle(cx, cy, r, reticleOuterPaint)
        canvas.drawCircle(cx, cy, r * 0.65f, reticleInnerPaint)
        canvas.drawCircle(cx, cy, r * 0.16f, reticleDotPaint)
        val tickIn = r * 0.42f
        val tickOut = r * 1.12f
        canvas.drawLine(cx, cy - tickOut, cx, cy - tickIn, reticleOuterPaint)
        canvas.drawLine(cx, cy + tickIn, cx, cy + tickOut, reticleOuterPaint)
        canvas.drawLine(cx - tickOut, cy, cx - tickIn, cy, reticleOuterPaint)
        canvas.drawLine(cx + tickIn, cy, cx + tickOut, cy, reticleOuterPaint)
    }

    private fun drawThreatArrow(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        ringR: Float
    ) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val tipX = x2 - (ringR * 0.72f * cos(angle)).toFloat()
        val tipY = y2 - (ringR * 0.72f * sin(angle)).toFloat()
        val headLen = 30f
        val headAngle = Math.toRadians(32.0)

        canvas.drawCircle(x2, y2, ringR, threatRingPaint)
        canvas.drawLine(x1, y1, tipX, tipY, threatLinePaint)

        val chevron = Path().apply {
            moveTo(tipX - (headLen * cos(angle - headAngle)).toFloat(), tipY - (headLen * sin(angle - headAngle)).toFloat())
            lineTo(tipX, tipY)
            lineTo(tipX - (headLen * cos(angle + headAngle)).toFloat(), tipY - (headLen * sin(angle + headAngle)).toFloat())
        }
        canvas.drawPath(chevron, threatHeadPaint)
    }

    private fun drawPrimaryGradientArrow(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        stopShort: Float
    ) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val tipX = x2 - (stopShort * cos(angle)).toFloat()
        val tipY = y2 - (stopShort * sin(angle)).toFloat()

        val curTipX = x1 + (tipX - x1) * arrowProgress
        val curTipY = y1 + (tipY - y1) * arrowProgress

        val headLen = 38f
        val headAngle = Math.toRadians(34.0)
        val shaftEndX = curTipX - (headLen * 0.68f * cos(angle)).toFloat()
        val shaftEndY = curTipY - (headLen * 0.68f * sin(angle)).toFloat()

        primaryFillPaint.shader = LinearGradient(
            x1, y1, curTipX, curTipY,
            Color.argb(245, 249, 168, 212),
            Color.argb(245, 168, 85, 247),
            Shader.TileMode.CLAMP
        )

        canvas.drawLine(x1, y1, shaftEndX, shaftEndY, primaryOutlinePaint)
        canvas.drawLine(x1, y1, shaftEndX, shaftEndY, primaryFillPaint)

        val head = Path().apply {
            moveTo(curTipX, curTipY)
            lineTo(curTipX - (headLen * cos(angle - headAngle)).toFloat(), curTipY - (headLen * sin(angle - headAngle)).toFloat())
            lineTo(curTipX - (headLen * cos(angle + headAngle)).toFloat(), curTipY - (headLen * sin(angle + headAngle)).toFloat())
            close()
        }
        canvas.drawPath(head, primaryHeadFillPaint)
        canvas.drawPath(head, primaryHeadStrokePaint)
    }

    private fun drawKnightGradientArrow(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        horizontalLong: Boolean,
        stopShort: Float
    ) {
        val elbowX = if (horizontalLong) x2 else x1
        val elbowY = if (horizontalLong) y1 else y2

        val angle2 = atan2((y2 - elbowY).toDouble(), (x2 - elbowX).toDouble())
        val tipX = x2 - (stopShort * cos(angle2)).toFloat()
        val tipY = y2 - (stopShort * sin(angle2)).toFloat()

        val headLen = 36f
        val headAngle = Math.toRadians(34.0)
        val shaftEndX = tipX - (headLen * 0.65f * cos(angle2)).toFloat()
        val shaftEndY = tipY - (headLen * 0.65f * sin(angle2)).toFloat()

        primaryFillPaint.shader = LinearGradient(
            x1, y1, tipX, tipY,
            Color.argb(245, 249, 168, 212),
            Color.argb(245, 168, 85, 247),
            Shader.TileMode.CLAMP
        )

        val lPath = Path().apply {
            moveTo(x1, y1)
            if (arrowProgress < 0.65f) {
                val t = (arrowProgress / 0.65f).coerceIn(0f, 1f)
                lineTo(x1 + (elbowX - x1) * t, y1 + (elbowY - y1) * t)
            } else {
                val t = ((arrowProgress - 0.65f) / 0.35f).coerceIn(0f, 1f)
                lineTo(elbowX, elbowY)
                lineTo(elbowX + (shaftEndX - elbowX) * t, elbowY + (shaftEndY - elbowY) * t)
            }
        }

        val prevJoin = primaryOutlinePaint.strokeJoin
        val prevCap = primaryOutlinePaint.strokeCap
        primaryOutlinePaint.strokeJoin = Paint.Join.ROUND
        primaryOutlinePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawPath(lPath, primaryOutlinePaint)
        canvas.drawPath(lPath, primaryFillPaint)
        primaryOutlinePaint.strokeJoin = prevJoin
        primaryOutlinePaint.strokeCap = prevCap

        if (arrowProgress >= 0.72f) {
            val head = Path().apply {
                moveTo(tipX, tipY)
                lineTo(tipX - (headLen * cos(angle2 - headAngle)).toFloat(), tipY - (headLen * sin(angle2 - headAngle)).toFloat())
                lineTo(tipX - (headLen * cos(angle2 + headAngle)).toFloat(), tipY - (headLen * sin(angle2 + headAngle)).toFloat())
                close()
            }
            canvas.drawPath(head, primaryHeadFillPaint)
            canvas.drawPath(head, primaryHeadStrokePaint)
        }
    }

    private fun drawPromotionBadge(canvas: Canvas, toRect: RectF, promoPiece: Char) {
        val label = "=$promoPiece"
        val badgeW = 52f
        val badgeH = 34f
        val cx = toRect.right - badgeW * 0.42f
        val cy = toRect.top + badgeH * 0.48f
        val pill = RectF(cx - badgeW / 2f, cy - badgeH / 2f, cx + badgeW / 2f, cy + badgeH / 2f)
        canvas.drawRoundRect(pill, 17f, 17f, promoBgPaint)
        val fm = promoTextPaint.fontMetrics
        val baseline = pill.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, pill.centerX(), baseline, promoTextPaint)
    }

    private fun drawDashedAltArrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val curX = x1 + (x2 - x1) * arrowProgress
        val curY = y1 + (y2 - y1) * arrowProgress
        val headLen = 30f
        val headAngle = Math.toRadians(32.0)

        canvas.drawLine(x1, y1, curX, curY, altLinePaint)

        val chevron = Path().apply {
            moveTo(curX - (headLen * cos(angle - headAngle)).toFloat(), curY - (headLen * sin(angle - headAngle)).toFloat())
            lineTo(curX, curY)
            lineTo(curX - (headLen * cos(angle + headAngle)).toFloat(), curY - (headLen * sin(angle + headAngle)).toFloat())
        }
        canvas.drawPath(chevron, altHeadPaint)
    }

    private fun drawEvalBar(canvas: Canvas) {
        if (whiteAdvantage == null) return
        val barW = 12f
        val barLeft = if (boardRect.left >= barW + 8f) boardRect.left - barW - 6f else boardRect.left + 4f
        val barRect = RectF(barLeft, boardRect.top, barLeft + barW, boardRect.bottom)
        val radius = barW / 2f

        val clipPath = Path().apply { addRoundRect(barRect, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(barRect, evalDarkPaint)

        val whiteH = barRect.height() * displayedWhiteAdv.coerceIn(0.02f, 0.98f)
        if (whiteOnBottom) {
            canvas.drawRect(barRect.left, barRect.bottom - whiteH, barRect.right, barRect.bottom, evalWhitePaint)
        } else {
            canvas.drawRect(barRect.left, barRect.top, barRect.right, barRect.top + whiteH, evalWhitePaint)
        }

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
}
