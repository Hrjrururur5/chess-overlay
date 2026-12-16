package com.chessvision.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Interactive evaluation area graph across all plies of a game.
 * White area = White advantage, Dark area = Black advantage, Crimson dots = recorded mistakes.
 */
class EvalGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var evalsWhiteCp: List<Int?> = emptyList()
        set(value) { field = value; invalidate() }

    var mistakePlies: Set<Int> = emptySet()
        set(value) { field = value; invalidate() }

    var currentPly: Int = 0
        set(value) { field = value; invalidate() }

    var onPlySelected: ((Int) -> Unit)? = null

    private val darkBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
    private val whiteAreaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") }
    private val midLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 148, 163, 184)
        strokeWidth = 2f
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EC4899")
        strokeWidth = 4f
    }
    private val blunderDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EF4444")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (evalsWhiteCp.size <= 1 || width <= 0) return false
        if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
            val frac = (event.x / width.toFloat()).coerceIn(0f, 1f)
            val ply = (frac * (evalsWhiteCp.size - 1)).roundToInt()
            onPlySelected?.invoke(ply)
            return true
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRoundRect(0f, 0f, w, h, 14f, 14f, darkBgPaint)

        val n = evalsWhiteCp.size
        if (n >= 2) {
            val path = Path()
            var lastKnown = 0
            path.moveTo(0f, h)
            for (i in 0 until n) {
                val cp = evalsWhiteCp[i] ?: lastKnown
                lastKnown = cp
                val x = (i.toFloat() / (n - 1)) * w
                val adv = (1.0 / (1.0 + exp(-cp / 350.0))).toFloat().coerceIn(0.04f, 0.96f)
                val y = h * (1f - adv)
                path.lineTo(x, y)
            }
            path.lineTo(w, h)
            path.close()
            canvas.drawPath(path, whiteAreaPaint)

            // Mistake dots
            lastKnown = 0
            for (i in 0 until n) {
                val cp = evalsWhiteCp[i] ?: lastKnown
                lastKnown = cp
                if (i in mistakePlies) {
                    val x = (i.toFloat() / (n - 1)) * w
                    val adv = (1.0 / (1.0 + exp(-cp / 350.0))).toFloat().coerceIn(0.08f, 0.92f)
                    val y = h * (1f - adv)
                    canvas.drawCircle(x, y, 7f, blunderDotPaint)
                }
            }

            // Current ply cursor
            val cx = (currentPly.coerceIn(0, n - 1).toFloat() / (n - 1)) * w
            canvas.drawLine(cx, 0f, cx, h, cursorPaint)
        }

        canvas.drawLine(0f, h / 2f, w, h / 2f, midLinePaint)
        canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, 14f, 14f, borderPaint)
    }
}
