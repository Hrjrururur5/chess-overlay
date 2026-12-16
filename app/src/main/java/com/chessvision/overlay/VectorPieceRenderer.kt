package com.chessvision.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Crisp Chess.com Neo/Staunton-inspired vector piece renderer drawn cleanly on Canvas
 * (normalized 0..100 coordinate space scaled to any square size — zero blurry Unicode fonts!).
 */
object VectorPieceRenderer {

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        style = Paint.Style.FILL
    }
    private val whiteShade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E4E4E7")
        style = Paint.Style.FILL
    }
    private val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2B2927")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val blackFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E2B29")
        style = Paint.Style.FILL
    }
    private val blackHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#54514E")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val blackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#11100F")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun drawPiece(canvas: Canvas, piece: Char, left: Float, top: Float, size: Float) {
        if (piece == '1' || size <= 4f) return
        val isWhite = piece in 'A'..'Z'
        val upper = piece.uppercaseChar()

        canvas.save()
        canvas.translate(left, top)
        val sc = size / 100f
        canvas.scale(sc, sc)

        val fill = if (isWhite) whiteFill else blackFill
        val stroke = if (isWhite) whiteStroke else blackStroke
        stroke.strokeWidth = 3.8f
        blackHighlight.strokeWidth = 2.6f

        // Subtle grounded base shadow
        canvas.drawOval(RectF(20f, 84f, 80f, 94f), shadowPaint)

        when (upper) {
            'P' -> drawPawn(canvas, fill, stroke, isWhite)
            'R' -> drawRook(canvas, fill, stroke, isWhite)
            'N' -> drawKnight(canvas, fill, stroke, isWhite)
            'B' -> drawBishop(canvas, fill, stroke, isWhite)
            'Q' -> drawQueen(canvas, fill, stroke, isWhite)
            'K' -> drawKing(canvas, fill, stroke, isWhite)
        }
        canvas.restore()
    }

    private fun drawPawn(canvas: Canvas, fill: Paint, stroke: Paint, isWhite: Boolean) {
        val body = Path().apply {
            moveTo(24f, 86f)
            lineTo(76f, 86f)
            quadTo(76f, 75f, 65f, 72f)
            quadTo(59f, 58f, 56f, 48f)
            lineTo(62f, 44f)
            lineTo(38f, 44f)
            lineTo(44f, 48f)
            quadTo(41f, 58f, 35f, 72f)
            quadTo(24f, 75f, 24f, 86f)
            close()
        }
        canvas.drawPath(body, fill)
        canvas.drawPath(body, stroke)
        // Head sphere
        canvas.drawCircle(50f, 31f, 13.5f, fill)
        canvas.drawCircle(50f, 31f, 13.5f, stroke)
        if (!isWhite) {
            canvas.drawLine(32f, 79f, 68f, 79f, blackHighlight)
        }
    }

    private fun drawRook(canvas: Canvas, fill: Paint, stroke: Paint, isWhite: Boolean) {
        val path = Path().apply {
            // Base
            moveTo(20f, 87f)
            lineTo(80f, 87f)
            lineTo(77f, 76f)
            lineTo(68f, 71f)
            lineTo(65f, 40f)
            lineTo(73f, 33f)
            lineTo(73f, 17f)
            // Crenellations
            lineTo(61f, 17f)
            lineTo(61f, 25f)
            lineTo(54f, 25f)
            lineTo(54f, 17f)
            lineTo(46f, 17f)
            lineTo(46f, 25f)
            lineTo(39f, 25f)
            lineTo(39f, 17f)
            lineTo(27f, 17f)
            lineTo(27f, 33f)
            lineTo(35f, 40f)
            lineTo(32f, 71f)
            lineTo(23f, 76f)
            close()
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, stroke)
        val detail = if (isWhite) stroke else blackHighlight
        canvas.drawLine(34f, 39f, 66f, 39f, detail)
        canvas.drawLine(31f, 72f, 69f, 72f, detail)
    }

    private fun drawKnight(canvas: Canvas, fill: Paint, stroke: Paint, isWhite: Boolean) {
        val path = Path().apply {
            moveTo(22f, 87f)
            lineTo(79f, 87f)
            quadTo(79f, 75f, 71f, 72f)
            // Sweeping mane back
            cubicTo(77f, 52f, 74f, 26f, 52f, 18f)
            // Ear
            lineTo(46f, 11f)
            lineTo(41f, 20f)
            // Forehead & snout
            cubicTo(30f, 26f, 22f, 39f, 20f, 49f)
            quadTo(22f, 55f, 30f, 54f)
            lineTo(44f, 46f)
            // Jawline curving down into chest
            cubicTo(42f, 58f, 31f, 65f, 27f, 74f)
            quadTo(22f, 78f, 22f, 87f)
            close()
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, stroke)
        // Eye & base line
        val eyePaint = if (isWhite) blackFill else whiteFill
        canvas.drawCircle(37f, 34f, 3.0f, eyePaint)
        val detail = if (isWhite) stroke else blackHighlight
        canvas.drawLine(27f, 78f, 73f, 78f, detail)
    }

    private fun drawBishop(canvas: Canvas, fill: Paint, stroke: Paint, isWhite: Boolean) {
        val path = Path().apply {
            moveTo(21f, 87f)
            lineTo(79f, 87f)
            quadTo(76f, 76f, 64f, 72f)
            quadTo(62f, 64f, 58f, 60f)
            cubicTo(72f, 47f, 68f, 27f, 50f, 19f)
            cubicTo(32f, 27f, 28f, 47f, 42f, 60f)
            quadTo(38f, 64f, 36f, 72f)
            quadTo(24f, 76f, 21f, 87f)
            close()
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, stroke)
        // Top finial knob
        canvas.drawCircle(50f, 14f, 5.2f, fill)
        canvas.drawCircle(50f, 14f, 5.2f, stroke)
        // Iconic mitre cross/cut
        val detail = if (isWhite) stroke else blackHighlight
        canvas.drawLine(50f, 32f, 50f, 48f, detail)
        canvas.drawLine(43f, 40f, 57f, 40f, detail)
        canvas.drawLine(36f, 72f, 64f, 72f, detail)
    }

    private fun drawQueen(canvas: Canvas, fill: Paint, stroke: Paint, isWhite: Boolean) {
        val path = Path().apply {
            moveTo(20f, 87f)
            lineTo(80f, 87f)
            lineTo(76f, 74f)
            lineTo(86f, 32f)
            lineTo(66f, 52f)
            lineTo(68f, 24f)
            lineTo(54f, 49f)
            lineTo(50f, 20f)
            lineTo(46f, 49f)
            lineTo(32f, 24f)
            lineTo(34f, 52f)
            lineTo(14f, 32f)
            lineTo(24f, 74f)
            close()
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, stroke)
        // Crown pearls
        val pearls = arrayOf(14f to 29f, 32f to 21f, 50f to 17f, 68f to 21f, 86f to 29f)
        for ((px, py) in pearls) {
            canvas.drawCircle(px, py, 4.4f, fill)
            canvas.drawCircle(px, py, 4.4f, stroke)
        }
        val detail = if (isWhite) stroke else blackHighlight
        canvas.drawLine(25f, 75f, 75f, 75f, detail)
        canvas.drawLine(23f, 81f, 77f, 81f, detail)
    }

    private fun drawKing(canvas: Canvas, fill: Paint, stroke: Paint, isWhite: Boolean) {
        // Cross on top
        val cross = Path().apply {
            moveTo(46f, 8f); lineTo(54f, 8f); lineTo(54f, 15f)
            lineTo(61f, 15f); lineTo(61f, 22f); lineTo(54f, 22f)
            lineTo(54f, 31f); lineTo(46f, 31f); lineTo(46f, 22f)
            lineTo(39f, 22f); lineTo(39f, 15f); lineTo(46f, 15f)
            close()
        }
        canvas.drawPath(cross, fill)
        canvas.drawPath(cross, stroke)

        // Royal crown lobes + base
        val body = Path().apply {
            moveTo(21f, 87f)
            lineTo(79f, 87f)
            lineTo(75f, 73f)
            cubicTo(88f, 55f, 83f, 32f, 64f, 33f)
            quadTo(55f, 34f, 50f, 44f)
            quadTo(45f, 34f, 36f, 33f)
            cubicTo(17f, 32f, 12f, 55f, 25f, 73f)
            close()
        }
        canvas.drawPath(body, fill)
        canvas.drawPath(body, stroke)
        val detail = if (isWhite) stroke else blackHighlight
        canvas.drawLine(50f, 44f, 50f, 70f, detail)
        canvas.drawLine(26f, 74f, 74f, 74f, detail)
        canvas.drawLine(24f, 81f, 76f, 81f, detail)
    }
}
