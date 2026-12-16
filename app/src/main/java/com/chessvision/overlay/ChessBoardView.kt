package com.chessvision.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Interactive Canvas chessboard used by AnalysisActivity & Mistake Trainer.
 * Supports tap-to-move with legal move dots, last-move highlight, best-move arrow, and flip.
 */
class ChessBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var boardState: BoardState = ChessRules.parseFen(ChessRules.START_FEN)!!
        set(value) {
            field = value
            selectedSquare = null
            legalMovesFromSelected = emptyList()
            invalidate()
        }

    var whiteOnBottom: Boolean = true
        set(value) { field = value; invalidate() }

    var lastMoveUci: String? = null
        set(value) { field = value; invalidate() }

    var bestArrowUci: String? = null
        set(value) { field = value; invalidate() }

    var hintOriginSquare: Pair<Int, Int>? = null
        set(value) { field = value; invalidate() }

    var moveGradeBadge: Pair<String, MoveGrade>? = null
        set(value) { field = value; invalidate() }

    var interactive: Boolean = true
    var onUserMove: ((LegalMove) -> Unit)? = null

    private var selectedSquare: Pair<Int, Int>? = null
    private var legalMovesFromSelected: List<LegalMove> = emptyList()

    private val lightSqPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CBD5E1") }
    private val darkSqPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#475569") }
    private val lastMovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(120, 250, 204, 21) }
    private val selectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(135, 168, 85, 247) }
    private val hintRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#34D399")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val legalDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 16, 185, 129) }
    private val legalCapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val whitePieceFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textAlign = Paint.Align.CENTER
    }
    private val whitePieceStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.STROKE
        strokeWidth = 3.2f
        textAlign = Paint.Align.CENTER
    }
    private val blackPieceFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textAlign = Paint.Align.CENTER
    }
    private val blackPieceStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        textAlign = Paint.Align.CENTER
    }
    private val coordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 22f
        isFakeBoldText = true
    }
    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 168, 85, 247)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 16f
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 168, 85, 247)
        style = Paint.Style.FILL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = if (h > 0 && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) min(w, h) else w
        setMeasuredDimension(size, size)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive || width <= 0) return false
        if (event.action != MotionEvent.ACTION_DOWN) return true

        val sq = width / 8f
        val colVis = (event.x / sq).toInt().coerceIn(0, 7)
        val rowVis = (event.y / sq).toInt().coerceIn(0, 7)
        val r = if (whiteOnBottom) rowVis else 7 - rowVis
        val c = if (whiteOnBottom) colVis else 7 - colVis

        // Check if tapping a legal target for the currently selected piece
        val targetMoves = legalMovesFromSelected.filter { it.toR == r && it.toC == c }
        if (targetMoves.isNotEmpty()) {
            // Auto-choose queen promotion if promoting
            val chosen = targetMoves.firstOrNull { it.promo == 'q' } ?: targetMoves.first()
            selectedSquare = null
            legalMovesFromSelected = emptyList()
            invalidate()
            onUserMove?.invoke(chosen)
            return true
        }

        // Select a piece of sideToMove
        val piece = boardState.grid[r][c]
        if (ChessRules.isSidePiece(piece, boardState.sideToMove)) {
            selectedSquare = r to c
            legalMovesFromSelected = ChessRules.generateLegalMoves(boardState)
                .filter { it.fromR == r && it.fromC == c }
        } else {
            selectedSquare = null
            legalMovesFromSelected = emptyList()
        }
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val sq = size / 8f

        whitePieceFill.textSize = sq * 0.74f
        whitePieceStroke.textSize = sq * 0.74f
        blackPieceFill.textSize = sq * 0.74f
        blackPieceStroke.textSize = sq * 0.74f
        coordPaint.textSize = (sq * 0.20f).coerceIn(16f, 24f)

        val lastFrom = parseSq(lastMoveUci?.take(2))
        val lastTo = parseSq(lastMoveUci?.drop(2)?.take(2))

        for (visR in 0 until 8) {
            for (visC in 0 until 8) {
                val r = if (whiteOnBottom) visR else 7 - visR
                val c = if (whiteOnBottom) visC else 7 - visC
                val left = visC * sq
                val top = visR * sq
                val rect = RectF(left, top, left + sq, top + sq)

                val isLight = (r + c) % 2 == 0
                canvas.drawRect(rect, if (isLight) lightSqPaint else darkSqPaint)

                if ((lastFrom != null && lastFrom.first == r && lastFrom.second == c) ||
                    (lastTo != null && lastTo.first == r && lastTo.second == c)
                ) {
                    canvas.drawRect(rect, lastMovePaint)
                }

                if (selectedSquare?.first == r && selectedSquare?.second == c) {
                    canvas.drawRect(rect, selectPaint)
                }

                if (hintOriginSquare?.first == r && hintOriginSquare?.second == c) {
                    canvas.drawRoundRect(
                        RectF(left + 4f, top + 4f, left + sq - 4f, top + sq - 4f),
                        8f, 8f, hintRingPaint
                    )
                }

                // Rank & file labels along edges
                if (visC == 0) {
                    coordPaint.color = if (isLight) Color.parseColor("#334155") else Color.parseColor("#E2E8F0")
                    canvas.drawText(('8' - r).toString(), left + 5f, top + coordPaint.textSize + 2f, coordPaint)
                }
                if (visR == 7) {
                    coordPaint.color = if (isLight) Color.parseColor("#334155") else Color.parseColor("#E2E8F0")
                    val fStr = ('a' + c).toString()
                    canvas.drawText(fStr, left + sq - coordPaint.measureText(fStr) - 5f, top + sq - 6f, coordPaint)
                }

                // Piece glyph
                val ch = boardState.grid[r][c]
                if (ch != '1') {
                    val glyph = pieceGlyph(ch)
                    val cx = left + sq / 2f
                    val fm = whitePieceFill.fontMetrics
                    val cy = top + sq / 2f - (fm.ascent + fm.descent) / 2f
                    if (ch in 'A'..'Z') {
                        canvas.drawText(glyph, cx, cy, whitePieceFill)
                        canvas.drawText(glyph, cx, cy, whitePieceStroke)
                    } else {
                        canvas.drawText(glyph, cx, cy, blackPieceStroke)
                        canvas.drawText(glyph, cx, cy, blackPieceFill)
                    }
                }
            }
        }

        // Legal move target indicators
        for (m in legalMovesFromSelected) {
            val visR = if (whiteOnBottom) m.toR else 7 - m.toR
            val visC = if (whiteOnBottom) m.toC else 7 - m.toC
            val cx = visC * sq + sq / 2f
            val cy = visR * sq + sq / 2f
            val occupied = boardState.grid[m.toR][m.toC] != '1'
            if (occupied) {
                canvas.drawCircle(cx, cy, sq * 0.42f, legalCapPaint)
            } else {
                canvas.drawCircle(cx, cy, sq * 0.16f, legalDotPaint)
            }
        }

        // Best move arrow
        val arrow = bestArrowUci
        if (arrow != null && arrow.length >= 4) {
            val f = parseSq(arrow.substring(0, 2))
            val t = parseSq(arrow.substring(2, 4))
            if (f != null && t != null) {
                val x1 = (if (whiteOnBottom) f.second else 7 - f.second) * sq + sq / 2f
                val y1 = (if (whiteOnBottom) f.first else 7 - f.first) * sq + sq / 2f
                val x2 = (if (whiteOnBottom) t.second else 7 - t.second) * sq + sq / 2f
                val y2 = (if (whiteOnBottom) t.first else 7 - t.first) * sq + sq / 2f
                drawArrow(canvas, x1, y1, x2, y2, sq * 0.25f)
            }
        }

        // Vector Chess.com-style move classification badge on destination square
        val badge = moveGradeBadge
        if (badge != null) {
            val sqCoord = parseSq(badge.first)
            if (sqCoord != null) {
                val visR = if (whiteOnBottom) sqCoord.first else 7 - sqCoord.first
                val visC = if (whiteOnBottom) sqCoord.second else 7 - sqCoord.second
                val r = (sq * 0.24f).coerceIn(15f, 30f)
                val cx = (visC + 1) * sq - r * 0.42f
                val cy = visR * sq + r * 0.42f
                MoveGradeIconRenderer.drawBadge(canvas, cx, cy, r, badge.second)
            }
        }
    }

    private fun drawArrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, stop: Float) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val tipX = x2 - (stop * cos(angle)).toFloat()
        val tipY = y2 - (stop * sin(angle)).toFloat()
        val headLen = 30f
        val headAngle = Math.toRadians(32.0)
        val endX = tipX - (headLen * 0.65f * cos(angle)).toFloat()
        val endY = tipY - (headLen * 0.65f * sin(angle)).toFloat()

        canvas.drawLine(x1, y1, endX, endY, arrowLinePaint)
        val head = Path().apply {
            moveTo(tipX, tipY)
            lineTo(tipX - (headLen * cos(angle - headAngle)).toFloat(), tipY - (headLen * sin(angle - headAngle)).toFloat())
            lineTo(tipX - (headLen * cos(angle + headAngle)).toFloat(), tipY - (headLen * sin(angle + headAngle)).toFloat())
            close()
        }
        canvas.drawPath(head, arrowHeadPaint)
    }

    private fun parseSq(sq: String?): Pair<Int, Int>? {
        if (sq == null || sq.length != 2) return null
        val c = sq[0] - 'a'
        val r = '8' - sq[1]
        return if (r in 0..7 && c in 0..7) r to c else null
    }

    private fun pieceGlyph(ch: Char): String = when (ch) {
        'K', 'k' -> "♚"
        'Q', 'q' -> "♛"
        'R', 'r' -> "♜"
        'B', 'b' -> "♝"
        'N', 'n' -> "♞"
        'P', 'p' -> "♟"
        else -> ""
    }
}
