package com.chessvision.overlay

import kotlin.math.abs
import kotlin.math.ln

data class LegalMove(
    val fromR: Int,
    val fromC: Int,
    val toR: Int,
    val toC: Int,
    val promo: Char? = null,
    val isCastle: Boolean = false,
    val isEnPassant: Boolean = false
) {
    val uci: String
        get() {
            val f1 = ('a'.code + fromC).toChar()
            val r1 = ('8'.code - fromR).toChar()
            val f2 = ('a'.code + toC).toChar()
            val r2 = ('8'.code - toR).toChar()
            return if (promo != null) "$f1$r1$f2$r2$promo" else "$f1$r1$f2$r2"
        }
}

data class BoardState(
    val grid: Array<CharArray>,
    val sideToMove: Char,
    val castling: String,
    val enPassant: String,
    val halfMoveClock: Int,
    val fullMoveNumber: Int,
    val initialFen: String,
    val moveHistory: List<String>
) {
    fun toPlacement(): String = ChessRules.gridToPlacement(grid)

    fun toFen(): String =
        "${toPlacement()} $sideToMove $castling $enPassant $halfMoveClock $fullMoveNumber"

    fun toUciPositionCommand(): String {
        return if (moveHistory.isEmpty()) {
            "position fen ${toFen()}"
        } else {
            "position fen $initialFen moves ${moveHistory.joinToString(" ")}"
        }
    }

    fun copyGrid(): Array<CharArray> = Array(8) { r -> grid[r].clone() }
}

data class TransitionMatch(
    val nextState: BoardState,
    val matchedMoves: List<String>,
    val repairedTiles: Int
)

object ChessRules {

    // Exact label index map matching scoriiu/fenshot: "1KQRBNPkqrbnp"
    private const val LABELS = "1KQRBNPkqrbnp"
    const val START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
    const val START_FEN = "$START_PLACEMENT w KQkq - 0 1"

    fun pieceToClassIdx(ch: Char): Int = LABELS.indexOf(ch).coerceAtLeast(0)

    fun isWhitePiece(ch: Char): Boolean = ch in 'A'..'Z'
    fun isBlackPiece(ch: Char): Boolean = ch in 'a'..'z'
    fun isSidePiece(ch: Char, side: Char): Boolean =
        if (side == 'w') isWhitePiece(ch) else isBlackPiece(ch)
    fun isEnemyPiece(ch: Char, side: Char): Boolean =
        if (side == 'w') isBlackPiece(ch) else isWhitePiece(ch)

    fun opposite(side: Char): Char = if (side == 'w') 'b' else 'w'

    fun inferInitialCastling(grid: Array<CharArray>): String {
        val sb = StringBuilder(4)
        if (grid[7][4] == 'K') {
            if (grid[7][7] == 'R') sb.append('K')
            if (grid[7][0] == 'R') sb.append('Q')
        }
        if (grid[0][4] == 'k') {
            if (grid[0][7] == 'r') sb.append('k')
            if (grid[0][0] == 'r') sb.append('q')
        }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    fun createInitialState(grid: Array<CharArray>, sideToMove: Char): BoardState {
        val cloned = Array(8) { r -> grid[r].clone() }
        val placement = gridToPlacement(cloned)
        val castling = inferInitialCastling(cloned)
        val effectiveSide = if (placement == START_PLACEMENT) 'w' else sideToMove
        val fen = "$placement $effectiveSide $castling - 0 1"
        return BoardState(
            grid = cloned,
            sideToMove = effectiveSide,
            castling = castling,
            enPassant = "-",
            halfMoveClock = 0,
            fullMoveNumber = 1,
            initialFen = fen,
            moveHistory = emptyList()
        )
    }

    fun gridToPlacement(grid: Array<CharArray>): String {
        val sb = StringBuilder(72)
        for (r in 0 until 8) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (c in 0 until 8) {
                val ch = grid[r][c]
                if (ch == '1') {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(ch)
                }
            }
            if (empty > 0) sb.append(empty)
        }
        return sb.toString()
    }

    fun diffCount(a: Array<CharArray>, b: Array<CharArray>): Int {
        var d = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                if (a[r][c] != b[r][c]) d++
            }
        }
        return d
    }

    /**
     * Checks if observedGrid is legally reachable from [state] in 1 move (or 2 moves for fast-AI),
     * with CNN probability-guided single/double-tile misread auto-repair.
     *
     * [fenProbs] is indexed as [(fenRow * 8 + fenCol) * 13 + classIdx].
     */
    fun matchTransition(
        state: BoardState,
        observedGrid: Array<CharArray>,
        fenProbs: FloatArray?
    ): TransitionMatch? {
        // 1. Try 1-ply legal move from current sideToMove
        val onePly = matchOnePly(state, observedGrid, fenProbs)
        if (onePly != null) return onePly

        // 2. If game just started mid-game (no history yet), our initial sideToMove guess might be
        //    flipped — test 1-ply legal move from the opposite side to self-correct immediately!
        if (state.moveHistory.isEmpty() && state.toPlacement() != START_PLACEMENT) {
            val flipped = state.copy(
                sideToMove = opposite(state.sideToMove),
                initialFen = "${state.toPlacement()} ${opposite(state.sideToMove)} ${state.castling} - 0 1"
            )
            val flippedMatch = matchOnePly(flipped, observedGrid, fenProbs)
            if (flippedMatch != null) return flippedMatch
        }

        // 3. Try 2-ply legal match (e.g., user moved + fast AI replied between two capture frames)
        val twoPly = matchTwoPly(state, observedGrid, fenProbs)
        if (twoPly != null) return twoPly

        return null
    }

    private fun matchOnePly(
        state: BoardState,
        observedGrid: Array<CharArray>,
        fenProbs: FloatArray?
    ): TransitionMatch? {
        val moves = generateLegalMoves(state)
        if (moves.isEmpty()) return null

        // Exact match fast-path
        for (m in moves) {
            val next = applyMove(state, m)
            if (diffCount(next.grid, observedGrid) == 0) {
                return TransitionMatch(next, listOf(m.uci), repairedTiles = 0)
            }
        }

        // Probability-guided auto-repair (1 to 2 misread tiles, e.g., cursor/highlight/badge)
        if (fenProbs == null) return null

        val stayLL = gridLogLikelihood(state.grid, fenProbs)
        var bestMatch: TransitionMatch? = null
        var bestLL = Double.NEGATIVE_INFINITY

        for (m in moves) {
            // Require the moving piece to have visibly left its origin square before repairing
            if (observedGrid[m.fromR][m.fromC] == state.grid[m.fromR][m.fromC]) continue
            val next = applyMove(state, m)
            val mismatches = diffCount(next.grid, observedGrid)
            if (mismatches !in 1..2) continue

            // Verify every mismatching tile has plausible probability for the expected piece
            var plausible = true
            for (r in 0 until 8) {
                for (c in 0 until 8) {
                    if (next.grid[r][c] != observedGrid[r][c]) {
                        val expectedIdx = pieceToClassIdx(next.grid[r][c])
                        val p = fenProbs[(r * 8 + c) * 13 + expectedIdx]
                        if (p < 0.12f) {
                            plausible = false
                            break
                        }
                    }
                }
                if (!plausible) break
            }
            if (!plausible) continue

            val nextLL = gridLogLikelihood(next.grid, fenProbs)
            // Must beat "board didn't move" convincingly so a single-tile flicker never fakes a move
            val minGain = if (mismatches == 1) 2.6 else 4.8
            if (nextLL > stayLL + minGain && nextLL > bestLL) {
                bestLL = nextLL
                bestMatch = TransitionMatch(next, listOf(m.uci), repairedTiles = mismatches)
            }
        }
        return bestMatch
    }

    private fun matchTwoPly(
        state: BoardState,
        observedGrid: Array<CharArray>,
        fenProbs: FloatArray?
    ): TransitionMatch? {
        val firstMoves = generateLegalMoves(state)
        if (firstMoves.isEmpty()) return null

        // Prune 1st-ply moves: after 2 plies, at most 6 squares can differ from state.grid
        val totalDiff = diffCount(state.grid, observedGrid)
        if (totalDiff !in 2..8) return null

        // Prioritize 1st moves whose origin square changed (either empty or occupied by a different piece)
        val candidateFirsts = firstMoves.filter { m ->
            observedGrid[m.fromR][m.fromC] != state.grid[m.fromR][m.fromC]
        }

        // Exact 2-ply check
        for (m1 in candidateFirsts) {
            val mid = applyMove(state, m1)
            val replies = generateLegalMoves(mid)
            for (m2 in replies) {
                val end = applyMove(mid, m2)
                if (diffCount(end.grid, observedGrid) == 0) {
                    return TransitionMatch(end, listOf(m1.uci, m2.uci), repairedTiles = 0)
                }
            }
        }

        // 1-tile repairable 2-ply check
        if (fenProbs == null) return null
        val stayLL = gridLogLikelihood(state.grid, fenProbs)
        var bestMatch: TransitionMatch? = null
        var bestLL = Double.NEGATIVE_INFINITY

        for (m1 in candidateFirsts) {
            val mid = applyMove(state, m1)
            val replies = generateLegalMoves(mid)
            for (m2 in replies) {
                val end = applyMove(mid, m2)
                if (diffCount(end.grid, observedGrid) != 1) continue
                val ll = gridLogLikelihood(end.grid, fenProbs)
                if (ll > stayLL + 4.5 && ll > bestLL) {
                    bestLL = ll
                    bestMatch = TransitionMatch(end, listOf(m1.uci, m2.uci), repairedTiles = 1)
                }
            }
        }
        return bestMatch
    }

    private fun gridLogLikelihood(grid: Array<CharArray>, fenProbs: FloatArray): Double {
        var ll = 0.0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val idx = pieceToClassIdx(grid[r][c])
                val p = fenProbs[(r * 8 + c) * 13 + idx].coerceAtLeast(1e-5f)
                ll += ln(p.toDouble())
            }
        }
        return ll
    }

    fun applyMove(state: BoardState, move: LegalMove): BoardState {
        val next = state.copyGrid()
        val moving = next[move.fromR][move.fromC]
        val captured = next[move.toR][move.toC]

        next[move.fromR][move.fromC] = '1'
        val placed = if (move.promo != null) {
            if (state.sideToMove == 'w') move.promo.uppercaseChar() else move.promo.lowercaseChar()
        } else {
            moving
        }
        next[move.toR][move.toC] = placed

        if (move.isEnPassant) {
            // Captured pawn sits on (fromR, toC)
            next[move.fromR][move.toC] = '1'
        } else if (move.isCastle) {
            if (move.toC == 6) {
                // Kingside
                next[move.fromR][5] = next[move.fromR][7]
                next[move.fromR][7] = '1'
            } else if (move.toC == 2) {
                // Queenside
                next[move.fromR][3] = next[move.fromR][0]
                next[move.fromR][0] = '1'
            }
        }

        // Update castling rights permanently
        var wk = state.castling.contains('K')
        var wq = state.castling.contains('Q')
        var bk = state.castling.contains('k')
        var bq = state.castling.contains('q')

        if (moving == 'K') { wk = false; wq = false }
        if (moving == 'k') { bk = false; bq = false }
        if ((move.fromR == 7 && move.fromC == 7) || (move.toR == 7 && move.toC == 7)) wk = false
        if ((move.fromR == 7 && move.fromC == 0) || (move.toR == 7 && move.toC == 0)) wq = false
        if ((move.fromR == 0 && move.fromC == 7) || (move.toR == 0 && move.toC == 7)) bk = false
        if ((move.fromR == 0 && move.fromC == 0) || (move.toR == 0 && move.toC == 0)) bq = false

        val castlingSb = StringBuilder(4)
        if (wk) castlingSb.append('K')
        if (wq) castlingSb.append('Q')
        if (bk) castlingSb.append('k')
        if (bq) castlingSb.append('q')
        val nextCastling = if (castlingSb.isEmpty()) "-" else castlingSb.toString()

        // En passant square on double pawn push
        val nextEp = if ((moving == 'P' || moving == 'p') && abs(move.toR - move.fromR) == 2) {
            val epRow = (move.fromR + move.toR) / 2
            val fileCh = ('a'.code + move.fromC).toChar()
            val rankCh = ('8'.code - epRow).toChar()
            "$fileCh$rankCh"
        } else {
            "-"
        }

        val resetHalf = (moving == 'P' || moving == 'p' || captured != '1' || move.isEnPassant)
        val nextHalf = if (resetHalf) 0 else state.halfMoveClock + 1
        val nextFull = if (state.sideToMove == 'b') state.fullMoveNumber + 1 else state.fullMoveNumber

        return BoardState(
            grid = next,
            sideToMove = opposite(state.sideToMove),
            castling = nextCastling,
            enPassant = nextEp,
            halfMoveClock = nextHalf,
            fullMoveNumber = nextFull,
            initialFen = state.initialFen,
            moveHistory = state.moveHistory + move.uci
        )
    }

    fun generateLegalMoves(state: BoardState): List<LegalMove> {
        val pseudo = ArrayList<LegalMove>(48)
        val side = state.sideToMove
        val grid = state.grid

        var epR = -1
        var epC = -1
        if (state.enPassant.length == 2) {
            epC = state.enPassant[0] - 'a'
            epR = '8' - state.enPassant[1]
            if (epR !in 0..7 || epC !in 0..7) { epR = -1; epC = -1 }
        }

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val p = grid[r][c]
                if (!isSidePiece(p, side)) continue
                when (p.uppercaseChar()) {
                    'P' -> genPawnMoves(grid, r, c, side, epR, epC, pseudo)
                    'N' -> genKnightMoves(grid, r, c, side, pseudo)
                    'B' -> genSliderMoves(grid, r, c, side, BISHOP_DIRS, pseudo)
                    'R' -> genSliderMoves(grid, r, c, side, ROOK_DIRS, pseudo)
                    'Q' -> {
                        genSliderMoves(grid, r, c, side, BISHOP_DIRS, pseudo)
                        genSliderMoves(grid, r, c, side, ROOK_DIRS, pseudo)
                    }
                    'K' -> genKingMoves(grid, r, c, side, state.castling, pseudo)
                }
            }
        }

        val legal = ArrayList<LegalMove>(pseudo.size)
        for (m in pseudo) {
            val nextGrid = applyMoveToGridOnly(grid, m, side)
            if (!isKingInCheck(nextGrid, side)) {
                legal.add(m)
            }
        }
        return legal
    }

    private fun applyMoveToGridOnly(
        grid: Array<CharArray>,
        move: LegalMove,
        side: Char
    ): Array<CharArray> {
        val next = Array(8) { r -> grid[r].clone() }
        val moving = next[move.fromR][move.fromC]
        next[move.fromR][move.fromC] = '1'
        next[move.toR][move.toC] = if (move.promo != null) {
            if (side == 'w') move.promo.uppercaseChar() else move.promo.lowercaseChar()
        } else {
            moving
        }
        if (move.isEnPassant) {
            next[move.fromR][move.toC] = '1'
        } else if (move.isCastle) {
            if (move.toC == 6) {
                next[move.fromR][5] = next[move.fromR][7]
                next[move.fromR][7] = '1'
            } else if (move.toC == 2) {
                next[move.fromR][3] = next[move.fromR][0]
                next[move.fromR][0] = '1'
            }
        }
        return next
    }

    private fun genPawnMoves(
        grid: Array<CharArray>,
        r: Int,
        c: Int,
        side: Char,
        epR: Int,
        epC: Int,
        out: MutableList<LegalMove>
    ) {
        val dir = if (side == 'w') -1 else 1
        val startRow = if (side == 'w') 6 else 1
        val promoRow = if (side == 'w') 0 else 7
        val r1 = r + dir
        if (r1 !in 0..7) return

        // Single push
        if (grid[r1][c] == '1') {
            addPawnOrPromo(r, c, r1, c, promoRow, out)
            // Double push
            val r2 = r + 2 * dir
            if (r == startRow && r2 in 0..7 && grid[r2][c] == '1') {
                out.add(LegalMove(r, c, r2, c))
            }
        }

        // Diagonal captures + en passant
        for (dc in intArrayOf(-1, 1)) {
            val nc = c + dc
            if (nc !in 0..7) continue
            if (isEnemyPiece(grid[r1][nc], side)) {
                addPawnOrPromo(r, c, r1, nc, promoRow, out)
            } else if (r1 == epR && nc == epC) {
                val enemyPawn = if (side == 'w') 'p' else 'P'
                if (grid[r][nc] == enemyPawn) {
                    out.add(LegalMove(r, c, r1, nc, isEnPassant = true))
                }
            }
        }
    }

    private fun addPawnOrPromo(
        r: Int,
        c: Int,
        tr: Int,
        tc: Int,
        promoRow: Int,
        out: MutableList<LegalMove>
    ) {
        if (tr == promoRow) {
            out.add(LegalMove(r, c, tr, tc, promo = 'q'))
            out.add(LegalMove(r, c, tr, tc, promo = 'r'))
            out.add(LegalMove(r, c, tr, tc, promo = 'b'))
            out.add(LegalMove(r, c, tr, tc, promo = 'n'))
        } else {
            out.add(LegalMove(r, c, tr, tc))
        }
    }

    private fun genKnightMoves(
        grid: Array<CharArray>,
        r: Int,
        c: Int,
        side: Char,
        out: MutableList<LegalMove>
    ) {
        for (d in KNIGHT_DIRS) {
            val nr = r + d[0]
            val nc = c + d[1]
            if (nr in 0..7 && nc in 0..7 && !isSidePiece(grid[nr][nc], side)) {
                out.add(LegalMove(r, c, nr, nc))
            }
        }
    }

    private fun genSliderMoves(
        grid: Array<CharArray>,
        r: Int,
        c: Int,
        side: Char,
        dirs: Array<IntArray>,
        out: MutableList<LegalMove>
    ) {
        for (d in dirs) {
            var nr = r + d[0]
            var nc = c + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val target = grid[nr][nc]
                if (target == '1') {
                    out.add(LegalMove(r, c, nr, nc))
                } else {
                    if (isEnemyPiece(target, side)) {
                        out.add(LegalMove(r, c, nr, nc))
                    }
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }
    }

    private fun genKingMoves(
        grid: Array<CharArray>,
        r: Int,
        c: Int,
        side: Char,
        castling: String,
        out: MutableList<LegalMove>
    ) {
        for (dr in -1..1) {
            for (dc in -1..1) {
                if (dr == 0 && dc == 0) continue
                val nr = r + dr
                val nc = c + dc
                if (nr in 0..7 && nc in 0..7 && !isSidePiece(grid[nr][nc], side)) {
                    out.add(LegalMove(r, c, nr, nc))
                }
            }
        }

        // Castling
        val homeRow = if (side == 'w') 7 else 0
        val rookChar = if (side == 'w') 'R' else 'r'
        val enemy = opposite(side)
        if (r == homeRow && c == 4 && !isSquareAttacked(grid, homeRow, 4, enemy)) {
            val ksChar = if (side == 'w') 'K' else 'k'
            if (castling.contains(ksChar) &&
                grid[homeRow][5] == '1' && grid[homeRow][6] == '1' &&
                grid[homeRow][7] == rookChar &&
                !isSquareAttacked(grid, homeRow, 5, enemy) &&
                !isSquareAttacked(grid, homeRow, 6, enemy)
            ) {
                out.add(LegalMove(homeRow, 4, homeRow, 6, isCastle = true))
            }
            val qsChar = if (side == 'w') 'Q' else 'q'
            if (castling.contains(qsChar) &&
                grid[homeRow][3] == '1' && grid[homeRow][2] == '1' && grid[homeRow][1] == '1' &&
                grid[homeRow][0] == rookChar &&
                !isSquareAttacked(grid, homeRow, 3, enemy) &&
                !isSquareAttacked(grid, homeRow, 2, enemy)
            ) {
                out.add(LegalMove(homeRow, 4, homeRow, 2, isCastle = true))
            }
        }
    }

    fun isKingInCheck(grid: Array<CharArray>, side: Char): Boolean {
        val king = if (side == 'w') 'K' else 'k'
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                if (grid[r][c] == king) {
                    return isSquareAttacked(grid, r, c, opposite(side))
                }
            }
        }
        return false
    }

    fun isSquareAttacked(grid: Array<CharArray>, tr: Int, tc: Int, bySide: Char): Boolean {
        // Pawns
        val pawn = if (bySide == 'w') 'P' else 'p'
        val pawnSourceRow = if (bySide == 'w') tr + 1 else tr - 1
        if (pawnSourceRow in 0..7) {
            if (tc - 1 >= 0 && grid[pawnSourceRow][tc - 1] == pawn) return true
            if (tc + 1 <= 7 && grid[pawnSourceRow][tc + 1] == pawn) return true
        }

        // Knights
        val knight = if (bySide == 'w') 'N' else 'n'
        for (d in KNIGHT_DIRS) {
            val nr = tr + d[0]
            val nc = tc + d[1]
            if (nr in 0..7 && nc in 0..7 && grid[nr][nc] == knight) return true
        }

        // King
        val king = if (bySide == 'w') 'K' else 'k'
        for (dr in -1..1) {
            for (dc in -1..1) {
                if (dr == 0 && dc == 0) continue
                val nr = tr + dr
                val nc = tc + dc
                if (nr in 0..7 && nc in 0..7 && grid[nr][nc] == king) return true
            }
        }

        // Diagonals (Bishop / Queen)
        val bishop = if (bySide == 'w') 'B' else 'b'
        val queen = if (bySide == 'w') 'Q' else 'q'
        for (d in BISHOP_DIRS) {
            var nr = tr + d[0]
            var nc = tc + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val p = grid[nr][nc]
                if (p != '1') {
                    if (p == bishop || p == queen) return true
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }

        // Orthogonals (Rook / Queen)
        val rook = if (bySide == 'w') 'R' else 'r'
        for (d in ROOK_DIRS) {
            var nr = tr + d[0]
            var nc = tc + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val p = grid[nr][nc]
                if (p != '1') {
                    if (p == rook || p == queen) return true
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }

        return false
    }

    fun parseFen(fen: String): BoardState? {
        val parts = fen.trim().split(Regex("\\s+"))
        if (parts.isEmpty()) return null
        val rows = parts[0].split("/")
        if (rows.size != 8) return null

        val grid = Array(8) { CharArray(8) { '1' } }
        for (r in 0 until 8) {
            var c = 0
            for (ch in rows[r]) {
                if (ch in '1'..'8') {
                    c += (ch - '0')
                } else if (ch in "KQRBNPkqrbnp") {
                    if (c >= 8) return null
                    grid[r][c++] = ch
                } else {
                    return null
                }
            }
            if (c != 8) return null
        }

        val side = if (parts.getOrNull(1) == "b") 'b' else 'w'
        val castling = parts.getOrNull(2)?.ifEmpty { "-" } ?: "-"
        val ep = parts.getOrNull(3)?.ifEmpty { "-" } ?: "-"
        val half = parts.getOrNull(4)?.toIntOrNull() ?: 0
        val full = parts.getOrNull(5)?.toIntOrNull() ?: 1

        return BoardState(
            grid = grid,
            sideToMove = side,
            castling = castling,
            enPassant = ep,
            halfMoveClock = half,
            fullMoveNumber = full,
            initialFen = fen.trim(),
            moveHistory = emptyList()
        )
    }

    fun findLegalMove(state: BoardState, uci: String): LegalMove? {
        if (uci.length < 4) return null
        val clean = uci.lowercase()
        return generateLegalMoves(state).firstOrNull { it.uci == clean }
    }

    fun uciToSan(state: BoardState, uci: String): String {
        val legal = generateLegalMoves(state)
        val move = legal.firstOrNull { it.uci == uci.lowercase() } ?: return uci
        return moveToSan(state, move, legal)
    }

    fun moveToSan(state: BoardState, move: LegalMove, allLegal: List<LegalMove> = generateLegalMoves(state)): String {
        val next = applyMove(state, move)
        val oppSide = next.sideToMove
        val inCheck = isKingInCheck(next.grid, oppSide)
        val suffix = when {
            inCheck && generateLegalMoves(next).isEmpty() -> "#"
            inCheck -> "+"
            else -> ""
        }

        if (move.isCastle) {
            return (if (move.toC == 6) "O-O" else "O-O-O") + suffix
        }

        val piece = state.grid[move.fromR][move.fromC]
        val upper = piece.uppercaseChar()
        val isCapture = state.grid[move.toR][move.toC] != '1' || move.isEnPassant
        val destFile = ('a'.code + move.toC).toChar()
        val destRank = ('8'.code - move.toR).toChar()
        val fromFile = ('a'.code + move.fromC).toChar()
        val fromRank = ('8'.code - move.fromR).toChar()

        val sb = StringBuilder(8)
        if (upper == 'P') {
            if (isCapture) sb.append(fromFile).append('x')
            sb.append(destFile).append(destRank)
            if (move.promo != null) sb.append('=').append(move.promo.uppercaseChar())
        } else {
            sb.append(upper)
            val ambiguous = allLegal.filter {
                it != move &&
                    it.toR == move.toR && it.toC == move.toC &&
                    state.grid[it.fromR][it.fromC] == piece
            }
            if (ambiguous.isNotEmpty()) {
                val sameFile = ambiguous.any { it.fromC == move.fromC }
                val sameRank = ambiguous.any { it.fromR == move.fromR }
                when {
                    !sameFile -> sb.append(fromFile)
                    !sameRank -> sb.append(fromRank)
                    else -> sb.append(fromFile).append(fromRank)
                }
            }
            if (isCapture) sb.append('x')
            sb.append(destFile).append(destRank)
        }
        sb.append(suffix)
        return sb.toString()
    }

    fun pvToSanLine(state: BoardState, pvMoves: List<String>, maxPlies: Int = 5): String {
        if (pvMoves.isEmpty()) return ""
        val sb = StringBuilder()
        var cur = state
        val limit = minOf(maxPlies, pvMoves.size)
        for (i in 0 until limit) {
            val uci = pvMoves[i]
            val legal = generateLegalMoves(cur)
            val m = legal.firstOrNull { it.uci == uci.lowercase() } ?: break
            if (i > 0) sb.append(' ')
            sb.append(moveToSan(cur, m, legal))
            cur = applyMove(cur, m)
        }
        return sb.toString()
    }

    fun replayMoves(initialFen: String, movesUci: List<String>): Pair<List<BoardState>, List<String>> {
        val start = parseFen(initialFen) ?: parseFen(START_FEN)!!
        val states = ArrayList<BoardState>(movesUci.size + 1)
        val sans = ArrayList<String>(movesUci.size)
        states.add(start)
        var cur = start
        for (uci in movesUci) {
            val legal = generateLegalMoves(cur)
            val m = legal.firstOrNull { it.uci == uci.lowercase() } ?: break
            sans.add(moveToSan(cur, m, legal))
            cur = applyMove(cur, m)
            states.add(cur)
        }
        return Pair(states, sans)
    }

    fun buildPgn(
        initialFen: String,
        movesUci: List<String>,
        whiteName: String = "White",
        blackName: String = "Black",
        opening: String = "",
        dateStr: String = "????.??.??"
    ): String {
        val (states, sans) = replayMoves(initialFen, movesUci)
        val sb = StringBuilder()
        sb.appendLine("[Event \"ChessVision Match\"]")
        sb.appendLine("[Site \"ChessVision Overlay\"]")
        sb.appendLine("[Date \"$dateStr\"]")
        sb.appendLine("[White \"$whiteName\"]")
        sb.appendLine("[Black \"$blackName\"]")
        if (opening.isNotBlank()) sb.appendLine("[Opening \"$opening\"]")
        if (initialFen.trim() != START_FEN) {
            sb.appendLine("[SetUp \"1\"]")
            sb.appendLine("[FEN \"$initialFen\"]")
        }
        sb.appendLine("[Result \"*\"]")
        sb.appendLine()

        for (i in sans.indices) {
            val stBefore = states[i]
            if (stBefore.sideToMove == 'w') {
                if (i > 0) sb.append(' ')
                sb.append(stBefore.fullMoveNumber).append(". ").append(sans[i])
            } else {
                if (i == 0) {
                    sb.append(stBefore.fullMoveNumber).append("... ").append(sans[i])
                } else {
                    sb.append(' ').append(sans[i])
                }
            }
        }
        sb.append(" *")
        return sb.toString()
    }

    data class ParsedPgn(
        val initialFen: String,
        val movesUci: List<String>,
        val whiteName: String,
        val blackName: String,
        val opening: String
    )

    /**
     * Parses any pasted PGN (Chess.com / Lichess / standard PGN) or raw FEN string
     * into an initial FEN + validated UCI move list for offline Game Review.
     */
    fun parsePgnOrFen(rawText: String): ParsedPgn? {
        val text = rawText.trim()
        if (text.isEmpty()) return null

        // Check if user pasted a raw FEN directly
        if (!text.contains("[") && text.count { it == '/' } == 7 && !text.contains("1.")) {
            val parsed = parseFen(text) ?: return null
            return ParsedPgn(parsed.toFen(), emptyList(), "White", "Black", "Custom Position")
        }

        var initialFen = START_FEN
        var whiteName = "White"
        var blackName = "Black"
        var opening = ""

        val headerRegex = Regex("""\[(\w+)\s+"([^"]*)"\]""")
        for (m in headerRegex.findAll(text)) {
            when (m.groupValues[1]) {
                "FEN" -> initialFen = m.groupValues[2].trim()
                "White" -> whiteName = m.groupValues[2].trim().ifEmpty { "White" }
                "Black" -> blackName = m.groupValues[2].trim().ifEmpty { "Black" }
                "Opening", "ECOUrl" -> if (opening.isEmpty()) opening = m.groupValues[2].trim()
            }
        }

        // Strip headers, comments {...}, semicolon comments, NAGs $1, and recursive variations (...)
        var body = text.replace(headerRegex, " ")
        body = body.replace(Regex("""\{[^}]*\}"""), " ")
        body = body.replace(Regex(""";[^\n]*"""), " ")
        // Strip nested parentheses variations
        repeat(4) { body = body.replace(Regex("""\([^()]*\)"""), " ") }
        body = body.replace(Regex("""\$\d+"""), " ")

        val startState = parseFen(initialFen) ?: parseFen(START_FEN)!!
        var cur = startState
        val uciList = ArrayList<String>(80)

        val tokens = body.split(Regex("\\s+"))
        for (rawTok in tokens) {
            var tok = rawTok.trim()
            if (tok.isEmpty()) continue
            if (tok in setOf("1-0", "0-1", "1/2-1/2", "*")) break
            // Strip leading move numbers like "1." or "12..." or "1.e4"
            if (tok.matches(Regex("""^\d+\.+$"""))) continue
            tok = tok.replace(Regex("""^\d+\.+"""), "")
            if (tok.isEmpty()) continue
            // Strip trailing annotations like !, ?, !?, !!, ??, +/#
            val clean = tok.trimEnd('!', '?')
            if (clean.isEmpty()) continue

            val move = sanToLegalMove(cur, clean) ?: break
            uciList.add(move.uci)
            cur = applyMove(cur, move)
        }

        val detectedOpening = OpeningBook.detectOpeningName(startState.toFen(), uciList)
            .ifBlank { opening.substringAfterLast('/').replace('-', ' ') }

        return ParsedPgn(
            initialFen = startState.toFen(),
            movesUci = uciList,
            whiteName = whiteName,
            blackName = blackName,
            opening = detectedOpening
        )
    }

    fun sanToLegalMove(state: BoardState, sanInput: String): LegalMove? {
        val legal = generateLegalMoves(state)
        val norm = sanInput.replace("+", "").replace("#", "").replace("0", "O").trim()
        // Also accept raw UCI move like "e2e4"
        legal.firstOrNull { it.uci.equals(norm, ignoreCase = true) }?.let { return it }

        for (m in legal) {
            val s = moveToSan(state, m, legal).replace("+", "").replace("#", "")
            if (s == norm) return m
        }
        return null
    }

    private val KNIGHT_DIRS = arrayOf(
        intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
        intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
    )
    private val BISHOP_DIRS = arrayOf(
        intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1)
    )
    private val ROOK_DIRS = arrayOf(
        intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1)
    )
}
