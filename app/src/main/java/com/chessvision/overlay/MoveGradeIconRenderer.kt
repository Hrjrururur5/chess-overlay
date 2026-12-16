package com.chessvision.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws crisp vector Chess.com-style move classification icons directly onto Canvas
 * (no blurry/inconsistent emoji or text fallbacks):
 * - Brilliant (!!), Great (!), Tricky (vector lightning bolt), Best (5-point star),
 *   Excellent (vector thumbs-up), Good (vector checkmark), Book (vector open book),
 *   Inaccuracy (?!), Mistake (?), Miss (vector X), Blunder (??)
 */
object MoveGradeIconRenderer {

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 6, 10, 20)
        style = Paint.Style.FILL
    }
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3.0f
    }
    private val glyphFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glyphStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val fxRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fxSparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    /**
     * Renders the circular vector badge for [grade] centered at ([cx], [cy]) with radius [radius].
     */
    fun drawBadge(canvas: Canvas, cx: Float, cy: Float, radius: Float, grade: MoveGrade) {
        if (radius <= 2f) return
        val bgColor = Color.parseColor(grade.colorHex)
        circlePaint.color = bgColor
        ringPaint.strokeWidth = (radius * 0.12f).coerceIn(2.0f, 3.6f)

        canvas.drawCircle(cx, cy, radius + ringPaint.strokeWidth + 2f, haloPaint)
        canvas.drawCircle(cx, cy, radius, circlePaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)

        when (grade) {
            MoveGrade.BRILLIANT -> drawExclamations(canvas, cx, cy, radius, count = 2)
            MoveGrade.GREAT -> drawExclamations(canvas, cx, cy, radius, count = 1)
            MoveGrade.TRICKY -> drawLightningBolt(canvas, cx, cy, radius)
            MoveGrade.BEST -> drawStar(canvas, cx, cy, radius * 0.62f, radius * 0.28f)
            MoveGrade.EXCELLENT -> drawThumbsUp(canvas, cx, cy, radius)
            MoveGrade.GOOD -> drawCheckmark(canvas, cx, cy, radius)
            MoveGrade.BOOK -> drawOpenBook(canvas, cx, cy, radius)
            MoveGrade.MISS -> drawCross(canvas, cx, cy, radius)
            MoveGrade.INACCURACY -> drawCrispText(canvas, cx, cy, radius, "?!", 0.96f)
            MoveGrade.MISTAKE -> drawCrispText(canvas, cx, cy, radius, "?", 1.18f)
            MoveGrade.BLUNDER -> drawCrispText(canvas, cx, cy, radius, "??", 0.92f)
        }
    }

    /**
     * Celebration VFX animation around the destination square [sqRect] when Brilliant, Great,
     * or Tricky lands. [progress] runs from 0f..1f over ~850ms.
     */
    fun drawSpecialEffect(canvas: Canvas, sqRect: RectF, grade: MoveGrade, progress: Float) {
        if (progress <= 0f || progress >= 1f) return
        if (grade != MoveGrade.BRILLIANT && grade != MoveGrade.GREAT && grade != MoveGrade.TRICKY) return

        val cx = sqRect.centerX()
        val cy = sqRect.centerY()
        val baseColor = Color.parseColor(grade.colorHex)
        val fade = (1f - progress).coerceIn(0f, 1f)
        val sqW = sqRect.width()

        // 1. Expanding dual shockwave rings
        val r1 = sqW * (0.30f + 0.72f * progress)
        fxRingPaint.color = applyAlpha(baseColor, (fade * 225f).toInt())
        fxRingPaint.strokeWidth = (8f * fade).coerceAtLeast(1.5f)
        canvas.drawCircle(cx, cy, r1, fxRingPaint)

        if (progress > 0.14f) {
            val p2 = ((progress - 0.14f) / 0.86f).coerceIn(0f, 1f)
            val fade2 = (1f - p2).coerceIn(0f, 1f)
            val r2 = sqW * (0.24f + 0.56f * p2)
            fxRingPaint.color = applyAlpha(Color.WHITE, (fade2 * 185f).toInt())
            fxRingPaint.strokeWidth = (5f * fade2).coerceAtLeast(1.2f)
            canvas.drawCircle(cx, cy, r2, fxRingPaint)
        }

        // 2. Grade-specific particle choreography
        when (grade) {
            MoveGrade.BRILLIANT -> {
                // 8 radiant teal + white 4-point diamond sparkles bursting outward
                val count = 8
                for (i in 0 until count) {
                    val angle = (i * (2.0 * PI / count)) + progress * 0.55
                    val dist = sqW * (0.28f + 0.62f * progress)
                    val sx = cx + (dist * cos(angle)).toFloat()
                    val sy = cy + (dist * sin(angle)).toFloat()
                    val starR = (sqW * 0.13f) * sin(progress * PI).toFloat().coerceAtLeast(0f)
                    fxSparklePaint.color = if (i % 2 == 0) {
                        applyAlpha(Color.parseColor("#5EEAD4"), (fade * 245f).toInt())
                    } else {
                        applyAlpha(Color.WHITE, (fade * 235f).toInt())
                    }
                    drawFourPointSparkle(canvas, sx, sy, starR)
                }
            }
            MoveGrade.GREAT -> {
                // 6 crisp sky-blue light burst rays + 4 corner glints
                val rays = 6
                fxRingPaint.color = applyAlpha(Color.parseColor("#93C5FD"), (fade * 230f).toInt())
                fxRingPaint.strokeWidth = (5.5f * fade).coerceAtLeast(1.5f)
                for (i in 0 until rays) {
                    val angle = i * (2.0 * PI / rays) - PI / 2.0
                    val inner = sqW * (0.30f + 0.25f * progress)
                    val outer = sqW * (0.45f + 0.55f * progress)
                    canvas.drawLine(
                        cx + (inner * cos(angle)).toFloat(),
                        cy + (inner * sin(angle)).toFloat(),
                        cx + (outer * cos(angle)).toFloat(),
                        cy + (outer * sin(angle)).toFloat(),
                        fxRingPaint
                    )
                }
            }
            MoveGrade.TRICKY -> {
                // 6 violet/fuchsia electric sparks orbiting the square
                val count = 6
                for (i in 0 until count) {
                    val angle = i * (2.0 * PI / count) + progress * 1.35
                    val dist = sqW * (0.34f + 0.48f * progress)
                    val sx = cx + (dist * cos(angle)).toFloat()
                    val sy = cy + (dist * sin(angle)).toFloat()
                    val spR = (sqW * 0.11f) * sin(progress * PI).toFloat().coerceAtLeast(0f)
                    fxSparklePaint.color = if (i % 2 == 0) {
                        applyAlpha(Color.parseColor("#E879F9"), (fade * 240f).toInt())
                    } else {
                        applyAlpha(Color.parseColor("#C084FC"), (fade * 230f).toInt())
                    }
                    drawFourPointSparkle(canvas, sx, sy, spR)
                }
            }
            else -> Unit
        }
    }

    private fun drawExclamations(canvas: Canvas, cx: Float, cy: Float, r: Float, count: Int) {
        val barW = r * (if (count == 2) 0.19f else 0.24f)
        val offsets = if (count == 2) floatArrayOf(-r * 0.22f, r * 0.22f) else floatArrayOf(0f)
        for (ox in offsets) {
            val x = cx + ox
            val top = cy - r * 0.52f
            val bot = cy + r * 0.10f
            val bar = RectF(x - barW / 2f, top, x + barW / 2f, bot)
            canvas.drawRoundRect(bar, barW / 2f, barW / 2f, glyphFillPaint)
            canvas.drawCircle(x, cy + r * 0.36f, barW * 0.62f, glyphFillPaint)
        }
    }

    private fun drawLightningBolt(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val path = Path().apply {
            moveTo(cx + r * 0.12f, cy - r * 0.56f)
            lineTo(cx - r * 0.36f, cy + r * 0.04f)
            lineTo(cx - r * 0.02f, cy + r * 0.04f)
            lineTo(cx - r * 0.16f, cy + r * 0.56f)
            lineTo(cx + r * 0.38f, cy - r * 0.06f)
            lineTo(cx + r * 0.04f, cy - r * 0.06f)
            close()
        }
        canvas.drawPath(path, glyphFillPaint)
    }

    private fun drawStar(canvas: Canvas, cx: Float, cy: Float, outerR: Float, innerR: Float) {
        val path = Path()
        for (i in 0 until 10) {
            val rad = if (i % 2 == 0) outerR else innerR
            val angle = -PI / 2.0 + i * (PI / 5.0)
            val x = cx + (rad * cos(angle)).toFloat()
            val y = cy + (rad * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        canvas.drawPath(path, glyphFillPaint)
    }

    private fun drawThumbsUp(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        // Left wrist cuff
        val cuff = RectF(cx - r * 0.46f, cy - r * 0.05f, cx - r * 0.22f, cy + r * 0.42f)
        canvas.drawRoundRect(cuff, r * 0.08f, r * 0.08f, glyphFillPaint)
        // Palm + raised thumb silhouette
        val path = Path().apply {
            moveTo(cx - r * 0.14f, cy - r * 0.04f)
            lineTo(cx + r * 0.02f, cy - r * 0.44f)
            quadTo(cx + r * 0.16f, cy - r * 0.48f, cx + r * 0.16f, cy - r * 0.28f)
            lineTo(cx + r * 0.12f, cy - r * 0.08f)
            lineTo(cx + r * 0.38f, cy - r * 0.08f)
            quadTo(cx + r * 0.48f, cy - r * 0.08f, cx + r * 0.45f, cy + r * 0.08f)
            lineTo(cx + r * 0.38f, cy + r * 0.34f)
            quadTo(cx + r * 0.34f, cy + r * 0.44f, cx + r * 0.20f, cy + r * 0.44f)
            lineTo(cx - r * 0.14f, cy + r * 0.42f)
            close()
        }
        canvas.drawPath(path, glyphFillPaint)
    }

    private fun drawCheckmark(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        glyphStrokePaint.strokeWidth = (r * 0.24f).coerceAtLeast(3f)
        val path = Path().apply {
            moveTo(cx - r * 0.40f, cy + r * 0.02f)
            lineTo(cx - r * 0.10f, cy + r * 0.32f)
            lineTo(cx + r * 0.44f, cy - r * 0.28f)
        }
        canvas.drawPath(path, glyphStrokePaint)
    }

    private fun drawOpenBook(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        glyphStrokePaint.strokeWidth = (r * 0.14f).coerceAtLeast(2.2f)
        val leftPage = Path().apply {
            moveTo(cx, cy - r * 0.28f)
            quadTo(cx - r * 0.24f, cy - r * 0.38f, cx - r * 0.46f, cy - r * 0.26f)
            lineTo(cx - r * 0.46f, cy + r * 0.32f)
            quadTo(cx - r * 0.24f, cy + r * 0.22f, cx, cy + r * 0.34f)
            close()
        }
        val rightPage = Path().apply {
            moveTo(cx, cy - r * 0.28f)
            quadTo(cx + r * 0.24f, cy - r * 0.38f, cx + r * 0.46f, cy - r * 0.26f)
            lineTo(cx + r * 0.46f, cy + r * 0.32f)
            quadTo(cx + r * 0.24f, cy + r * 0.22f, cx, cy + r * 0.34f)
            close()
        }
        canvas.drawPath(leftPage, glyphStrokePaint)
        canvas.drawPath(rightPage, glyphStrokePaint)
    }

    private fun drawCross(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        glyphStrokePaint.strokeWidth = (r * 0.24f).coerceAtLeast(3f)
        val d = r * 0.34f
        canvas.drawLine(cx - d, cy - d, cx + d, cy + d, glyphStrokePaint)
        canvas.drawLine(cx + d, cy - d, cx - d, cy + d, glyphStrokePaint)
    }

    private fun drawCrispText(canvas: Canvas, cx: Float, cy: Float, r: Float, txt: String, scale: Float) {
        textPaint.textSize = r * scale
        val fm = textPaint.fontMetrics
        canvas.drawText(txt, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
    }

    private fun drawFourPointSparkle(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        if (r <= 1.2f) return
        val inR = r * 0.28f
        val path = Path().apply {
            moveTo(cx, cy - r)
            lineTo(cx + inR, cy - inR)
            lineTo(cx + r, cy)
            lineTo(cx + inR, cy + inR)
            lineTo(cx, cy + r)
            lineTo(cx - inR, cy + inR)
            lineTo(cx - r, cy)
            lineTo(cx - inR, cy - inR)
            close()
        }
        canvas.drawPath(path, fxSparklePaint)
    }

    private fun applyAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
