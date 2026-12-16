package com.chessvision.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class BoardTheme(val label: String, val lightHex: String, val darkHex: String) {
    CHESS_COM("Green", "#EEEED2", "#769656"),
    WALNUT("Wood", "#F0D9B5", "#B58863"),
    TOURNAMENT("Blue", "#DEE3E6", "#8CA2AD"),
    MIDNIGHT("Slate", "#CBD5E1", "#475569")
}

/**
 * Interactive Chess.com-style Canvas chessboard with:
 * - Vector Staunton pieces (VectorPieceRenderer)
 * - Classic Chess.com Green/Cream + Wood/Blue/Slate board themes
 * - Smooth piece slide animation & Brilliant/Great/Tricky celebration VFX
 * - Tap-to-move with legal move dots, check glow, best-move arrow, and vector grade badges
 */
class ChessBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var boardTheme: BoardTheme = BoardTheme.CHESS_COM
        set(value) {
            field = value
            lightSqPaint.color = Color.parseColor(value.lightHex)
            darkSqPaint.color = Color.parseColor(value.darkHex)
            invalidate()
        }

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
        set(value) {
            val changed = field != value
            field = value
            if (changed && value != null && value.length >= 4) {
                startSlideAnimation(value)
            } else {
                slideProgress = 1f
                invalidate()
            }
        }

    var bestArrowUci: String? = null
        set(value) { field = value; invalidate() }

    var hintOriginSquare: Pair<Int, Int>? = null
        set(value) { field = value; invalidate() }

    var moveGradeBadge: Pair<String, MoveGrade>? = null
        set(value) {
            val changed = field != value
            field = value
            if (changed && value != null) {
                startGradeAnimations(value.second)
            } else {
                invalidate()
            }
        }

    var interactive: Boolean = true
    var onUserMove: ((LegalMove) -> Unit)? = null

    private var selectedSquare: Pair<Int, Int>? = null
    private var legalMovesFromSelected: List<LegalMove> = emptyList()

    // Piece slide animation state
    private var slideFrom: Pair<Int, Int>? = null
    private var slideTo: Pair<Int, Int>? = null
    private var slideProgress: Float = 1f
    private var slideAnimator: ValueAnimator? = null

    // Grade pop & celebration VFX animation state
    private var badgeScale: Float = 1f
    private var badgeAnimator: ValueAnimator? = null
    private var fxProgress: Float = 1f
    private var fxAnimator: ValueAnimator? = null

    private val lightSqPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(BoardTheme.CHESS_COM.lightHex) }
    private val darkSqPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(BoardTheme.CHESS_COM.darkHex) }
    private val lastMoveLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F6F669") }
    private val lastMoveDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#BACA2B") }
    private val selectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(130, 129, 182, 76) }
    private val checkGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 239, 68, 68) }
    private val hintRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1BADA6")
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val legalDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(85, 0, 0, 0) }
    private val legalCapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = 9f
    }
    private val coordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 21f
        isFakeBoldText = true
    }
    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 129, 182, 76)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 17f
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 129, 182, 76)
        style = Paint.Style.FILL
    }

    init {
        val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val savedTheme = prefs.getString("board_theme", BoardTheme.CHESS_COM.name) ?: BoardTheme.CHESS_COM.name
        boardTheme = runCatching { BoardTheme.valueOf(savedTheme) }.getOrDefault(BoardTheme.CHESS_COM)
    }

    private fun startSlideAnimation(uci: String) {
        slideFrom = parseSq(uci.substring(0, 2))
        slideTo = parseSq(uci.substring(2, 4))
        slideAnimator?.cancel()
        slideProgress = 0.05f
        slideAnimator = ValueAnimator.ofFloat(0.05f, 1f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                slideProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun startGradeAnimations(grade: MoveGrade) {
        badgeAnimator?.cancel()
        badgeScale = 0.15f
        badgeAnimator = ValueAnimator.ofFloat(0.15f, 1f).apply {
            duration = 320L
            interpolator = OvershootInterpolator(2.2f)
            addUpdateListener {
                badgeScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        fxAnimator?.cancel()
        if (grade == MoveGrade.BRILLIANT || grade == MoveGrade.GREAT || grade == MoveGrade.TRICKY) {
            fxProgress = 0.01f
            fxAnimator = ValueAnimator.ofFloat(0.01f, 1f).apply {
                duration = 850L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    fxProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            fxProgress = 1f
        }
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

        val targetMoves = legalMovesFromSelected.filter { it.toR == r && it.toC == c }
        if (targetMoves.isNotEmpty()) {
            val chosen = targetMoves.firstOrNull { it.promo == 'q' } ?: targetMoves.first()
            selectedSquare = null
            legalMovesFromSelected = emptyList()
            invalidate()
            onUserMove?.invoke(chosen)
            return true
        }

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
        coordPaint.textSize = (sq * 0.19f).coerceIn(15f, 22f)

        val lastFrom = parseSq(lastMoveUci?.take(2))
        val lastTo = parseSq(lastMoveUci?.drop(2)?.take(2))

        val inCheckSide = if (ChessRules.isKingInCheck(boardState.grid, boardState.sideToMove)) boardState.sideToMove else null
        val checkKingChar = if (inCheckSide == 'w') 'K' else if (inCheckSide == 'b') 'k' else null

        // 1. Draw squares, highlights, coordinates, and static pieces
        var animatedPieceChar = '1'
        for (visR in 0 until 8) {
            for (visC in 0 until 8) {
                val r = if (whiteOnBottom) visR else 7 - visR
                val c = if (whiteOnBottom) visC else 7 - visC
                val left = visC * sq
                val top = visR * sq
                val rect = RectF(left, top, left + sq, top + sq)

                val isLight = (r + c) % 2 == 0
                val isLastSq = (lastFrom != null && lastFrom.first == r && lastFrom.second == c) ||
                    (lastTo != null && lastTo.first == r && lastTo.second == c)

                canvas.drawRect(
                    rect,
                    when {
                        isLastSq && isLight -> lastMoveLightPaint
                        isLastSq && !isLight -> lastMoveDarkPaint
                        isLight -> lightSqPaint
                        else -> darkSqPaint
                    }
                )

                if (selectedSquare?.first == r && selectedSquare?.second == c) {
                    canvas.drawRect(rect, selectPaint)
                }

                val ch = boardState.grid[r][c]
                if (checkKingChar != null && ch == checkKingChar) {
                    canvas.drawRect(rect, checkGlowPaint)
                }

                if (hintOriginSquare?.first == r && hintOriginSquare?.second == c) {
                    canvas.drawRoundRect(
                        RectF(left + 4f, top + 4f, left + sq - 4f, top + sq - 4f),
                        8f, 8f, hintRingPaint
                    )
                }

                // Rank & file labels in Chess.com contrasting board colors
                if (visC == 0) {
                    coordPaint.color = if (isLight) Color.parseColor(boardTheme.darkHex) else Color.parseColor(boardTheme.lightHex)
                    canvas.drawText(('8' - r).toString(), left + 4f, top + coordPaint.textSize + 1f, coordPaint)
                }
                if (visR == 7) {
                    coordPaint.color = if (isLight) Color.parseColor(boardTheme.darkHex) else Color.parseColor(boardTheme.lightHex)
                    val fStr = ('a' + c).toString()
                    canvas.drawText(fStr, left + sq - coordPaint.measureText(fStr) - 4f, top + sq - 5f, coordPaint)
                }

                if (ch != '1') {
                    if (slideProgress < 0.99f && slideTo != null && slideTo!!.first == r && slideTo!!.second == c) {
                        animatedPieceChar = ch
                    } else {
                        VectorPieceRenderer.drawPiece(canvas, ch, left, top, sq)
                    }
                }
            }
        }

        // Draw sliding piece on top during animation
        if (animatedPieceChar != '1' && slideFrom != null && slideTo != null && slideProgress < 0.99f) {
            val fVisC = if (whiteOnBottom) slideFrom!!.second else 7 - slideFrom!!.second
            val fVisR = if (whiteOnBottom) slideFrom!!.first else 7 - slideFrom!!.first
            val tVisC = if (whiteOnBottom) slideTo!!.second else 7 - slideTo!!.second
            val tVisR = if (whiteOnBottom) slideTo!!.first else 7 - slideTo!!.first
            val curLeft = (fVisC + (tVisC - fVisC) * slideProgress) * sq
            val curTop = (fVisR + (tVisR - fVisR) * slideProgress) * sq
            VectorPieceRenderer.drawPiece(canvas, animatedPieceChar, curLeft, curTop, sq)
        }

        // 2. Legal move target indicators (Chess.com subtle dark dots / capture rings)
        for (m in legalMovesFromSelected) {
            val visR = if (whiteOnBottom) m.toR else 7 - m.toR
            val visC = if (whiteOnBottom) m.toC else 7 - m.toC
            val cx = visC * sq + sq / 2f
            val cy = visR * sq + sq / 2f
            val occupied = boardState.grid[m.toR][m.toC] != '1'
            if (occupied) {
                canvas.drawCircle(cx, cy, sq * 0.43f, legalCapPaint)
            } else {
                canvas.drawCircle(cx, cy, sq * 0.16f, legalDotPaint)
            }
        }

        // 3. Best move arrow
        val arrow = bestArrowUci
        if (arrow != null && arrow.length >= 4) {
            val f = parseSq(arrow.substring(0, 2))
            val t = parseSq(arrow.substring(2, 4))
            if (f != null && t != null) {
                val x1 = (if (whiteOnBottom) f.second else 7 - f.second) * sq + sq / 2f
                val y1 = (if (whiteOnBottom) f.first else 7 - f.first) * sq + sq / 2f
                val x2 = (if (whiteOnBottom) t.second else 7 - t.second) * sq + sq / 2f
                val y2 = (if (whiteOnBottom) t.first else 7 - t.first) * sq + sq / 2f
                drawArrow(canvas, x1, y1, x2, y2, sq * 0.24f)
            }
        }

        // 4. Vector Chess.com move classification badge + Brilliant/Great/Tricky VFX
        val badge = moveGradeBadge
        if (badge != null) {
            val sqCoord = parseSq(badge.first)
            if (sqCoord != null) {
                val visR = if (whiteOnBottom) sqCoord.first else 7 - sqCoord.first
                val visC = if (whiteOnBottom) sqCoord.second else 7 - sqCoord.second
                val sqRect = RectF(visC * sq, visR * sq, (visC + 1) * sq, (visR + 1) * sq)
                if (fxProgress in 0.005f..0.995f) {
                    MoveGradeIconRenderer.drawSpecialEffect(canvas, sqRect, badge.second, fxProgress)
                }
                val r = (sq * 0.25f).coerceIn(16f, 30f) * badgeScale.coerceAtLeast(0.15f)
                val cx = (sqRect.right - r * 0.34f).coerceAtMost(size - r - 3f)
                val cy = (sqRect.top + r * 0.34f).coerceAtLeast(r + 3f)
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
        val endX = tipX - (headLen * 0.62f * cos(angle)).toFloat()
        val endY = tipY - (headLen * 0.62f * sin(angle)).toFloat()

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
}
