package com.chessvision.overlay

import kotlin.math.abs
import kotlin.math.roundToInt

data class PhaseGrade(
    val phaseName: String,
    val accuracy: Int,
    val label: String,
    val colorHex: String
)

data class FullReviewStats(
    val whiteAccuracy: Int,
    val blackAccuracy: Int,
    val whiteEstElo: Int,
    val blackEstElo: Int,
    val whiteCounts: Map<MoveGrade, Int>,
    val blackCounts: Map<MoveGrade, Int>,
    val phases: List<PhaseGrade>
)

/**
 * Offline Chess.com-style Tactical & Positional Coach Explanation Engine.
 * Inspects actual board geometry + Stockfish's MultiPV lines to explain *why* a move
 * is Brilliant, Great, Tricky, Best, Inaccuracy, Mistake, Miss, or Blunder in plain English
 * (clean text — no cartoon coach face).
 */
object CoachExplainer {

    fun explainMove(
        stateBefore: BoardState?,
        stateAfter: BoardState,
        playedUci: String,
        bestUci: String?,
        grade: MoveGrade,
        moverSide: Char,
        isMyMove: Boolean,
        cplDrop: Int,
        pvAfterMove: List<String>,
        bestPvBefore: List<String>,
        myAfterCp: Int
    ): String {
        val enemySide = ChessRules.opposite(moverSide)
        val bestSan = if (stateBefore != null && bestUci != null) ChessRules.uciToSan(stateBefore, bestUci) else null
        val playedMove = if (stateBefore != null) ChessRules.findLegalMove(stateBefore, playedUci) else null

        // 1. Checkmate / Stalemate / Forced Mate
        val oppLegal = ChessRules.generateLegalMoves(stateAfter)
        val oppInCheck = ChessRules.isKingInCheck(stateAfter.grid, enemySide)
        if (oppLegal.isEmpty()) {
            return if (oppInCheck) "Delivers checkmate — game over!" else "Stalemate — the game is drawn!"
        }
        if (myAfterCp >= 9000) {
            val mMoves = ((10000 - myAfterCp) / 10).coerceAtLeast(1)
            return "Forces checkmate in $mMoves!"
        }
        if (myAfterCp <= -9000 && (grade == MoveGrade.BLUNDER || grade == MoveGrade.MISTAKE)) {
            return if (bestSan != null) {
                "Allows forced checkmate! $bestSan was needed to defend."
            } else {
                "Walks into a forced checkmate!"
            }
        }

        // 2. Brilliant (!!)
        if (grade == MoveGrade.BRILLIANT) {
            val sacPiece = movedPieceName(stateAfter, playedUci)
            val fork = detectForkTargetNames(stateAfter, playedUci, moverSide)
            return when {
                oppInCheck -> "Brilliant $sacPiece sacrifice with check — shatters the king's defense!"
                fork != null -> "Brilliant $sacPiece sacrifice creating a deadly fork on $fork!"
                else -> "Brilliant $sacPiece sacrifice! Leaves material en prise for a crushing attack."
            }
        }

        // 3. Tricky (⚡)
        if (grade == MoveGrade.TRICKY) {
            val fork = detectForkTargetNames(stateAfter, playedUci, moverSide)
            val refutationSan = pvAfterMove.firstOrNull()?.let { ChessRules.uciToSan(stateAfter, it) }
            return when {
                fork != null -> "Tricky! Threatens $fork — opponent has only one narrow defense."
                refutationSan != null -> "Tricky trap! Only $refutationSan holds for opponent — any other move collapses."
                else -> "Tricky move! Sets a sharp tactical problem with only one safe reply."
            }
        }

        // 4. Blunder (??) or Mistake (?)
        if (grade == MoveGrade.BLUNDER || grade == MoveGrade.MISTAKE) {
            val hungMoved = detectHungMovedPiece(stateAfter, playedUci, moverSide)
            val pvRefute = pvAfterMove.firstOrNull()
            val pvCapturesPiece = if (pvRefute != null) detectPvCapturePunishment(stateAfter, pvRefute, moverSide) else null
            val refSan = pvRefute?.let { ChessRules.uciToSan(stateAfter, it) }

            return when {
                hungMoved != null -> {
                    val base = "Hangs your $hungMoved!"
                    if (bestSan != null) "$base $bestSan kept you safe." else base
                }
                pvCapturesPiece != null && refSan != null -> {
                    val base = "Allows $refSan winning your $pvCapturesPiece."
                    if (bestSan != null) "$base Better was $bestSan." else base
                }
                !isMyMove -> {
                    val punish = refSan ?: bestSan
                    if (punish != null) "Opponent blundered — punish it with $punish (+${fmtPawns(cplDrop)})!"
                    else "Major opponent mistake (+${fmtPawns(cplDrop)})!"
                }
                bestSan != null -> "Loses ${fmtPawns(cplDrop)} pawns of advantage. $bestSan was much stronger."
                else -> "Costly mistake dropping ${fmtPawns(cplDrop)} pawns."
            }
        }

        // 5. Miss (✗)
        if (grade == MoveGrade.MISS) {
            return if (bestSan != null) {
                "Missed a winning chance! $bestSan would have seized a decisive advantage."
            } else {
                "Missed a winning tactical opportunity."
            }
        }

        // 6. Inaccuracy (?!)
        if (grade == MoveGrade.INACCURACY) {
            return if (bestSan != null) {
                "Slightly passive — $bestSan kept more pressure."
            } else {
                "Small inaccuracy giving opponent breathing room."
            }
        }

        // 7. Book
        if (grade == MoveGrade.BOOK) {
            val opening = OpeningBook.detectOpeningName(stateAfter.initialFen, stateAfter.moveHistory)
            return if (opening.isNotBlank()) "Book move in the $opening." else "Standard opening theory."
        }

        // 8. Great (!), Best (★), Excellent, Good — detect concrete tactical/positional reason!
        val fork = detectForkTargetNames(stateAfter, playedUci, moverSide)
        if (fork != null) {
            return "${if (grade == MoveGrade.GREAT) "Great move! " else ""}Forks the enemy $fork!"
        }

        if (stateBefore != null && playedMove != null) {
            val captured = stateBefore.grid[playedMove.toR][playedMove.toC]
            if (captured != '1') {
                val capName = pieceFullName(captured.uppercaseChar())
                val capVal = pieceVal(captured.uppercaseChar())
                val moverVal = pieceVal(stateAfter.grid[playedMove.toR][playedMove.toC].uppercaseChar())
                if (capVal >= 900) return "Captures the opponent's Queen!"
                if (capVal >= 500 && moverVal <= 350) return "Wins the exchange by taking the Rook!"
                if (!ChessRules.isSquareAttacked(stateAfter.grid, playedMove.toR, playedMove.toC, enemySide) && capVal >= 300) {
                    return "Picks up the free hanging $capName!"
                }
            }
            if (playedMove.isCastle) {
                return "Castles to get the King safe and connect the Rooks."
            }
            if (playedMove.promo != null) {
                return "Promotes the pawn into a ${pieceFullName(playedMove.promo.uppercaseChar())}!"
            }
        }

        val pinDesc = detectPin(stateAfter, playedUci, moverSide)
        if (pinDesc != null) return pinDesc

        if (oppInCheck) {
            return if (grade == MoveGrade.GREAT) "Great check — seizes the initiative!" else "Gives check and keeps up the initiative."
        }

        if (grade == MoveGrade.GREAT) {
            return "Only good move in a critical position!"
        }

        // Positional heuristics
        if (stateBefore != null && playedMove != null) {
            val piece = stateAfter.grid[playedMove.toR][playedMove.toC].uppercaseChar()
            val homeRow = if (moverSide == 'w') 7 else 0
            if ((piece == 'N' || piece == 'B') && playedMove.fromR == homeRow && stateAfter.moveHistory.size <= 16) {
                return "Develops the ${pieceFullName(piece)} to an active square."
            }
            if (piece == 'R' && isOpenFile(stateAfter.grid, playedMove.toC)) {
                val fileCh = ('a'.code + playedMove.toC).toChar()
                return "Activates the Rook onto the open $fileCh-file."
            }
            if (piece == 'R' && ((moverSide == 'w' && playedMove.toR == 1) || (moverSide == 'b' && playedMove.toR == 6))) {
                return "Invades the 7th rank with the Rook!"
            }
            if (piece == 'P' && playedMove.toC in 2..5 && playedMove.toR in 3..4 && stateAfter.moveHistory.size <= 14) {
                return "Fights for control of the center."
            }
            if (piece == 'P' && isPassedPawn(stateAfter.grid, playedMove.toR, playedMove.toC, moverSide)) {
                return "Advances a dangerous passed pawn!"
            }
        }

        return when (grade) {
            MoveGrade.BEST -> "Finds the strongest move in the position."
            MoveGrade.EXCELLENT -> "Strong, accurate continuation."
            else -> "Solid, playable move."
        }
    }

    /**
     * Computes full Chess.com-style Game Review stats: White/Black CAPS2 Accuracy,
     * Estimated Game Ratings, Move Classification Counts, and Opening/Middlegame/Endgame phase grades.
     */
    fun computeFullStats(
        initialFen: String,
        movesUci: List<String>,
        evalsWhiteCp: List<Int?>,
        moveGrades: List<String?>,
        states: List<BoardState>
    ): FullReviewStats {
        val wAccs = ArrayList<Double>()
        val bAccs = ArrayList<Double>()
        val wCounts = LinkedHashMap<MoveGrade, Int>()
        val bCounts = LinkedHashMap<MoveGrade, Int>()

        val openingAccs = ArrayList<Double>()
        val midAccs = ArrayList<Double>()
        val endAccs = ArrayList<Double>()

        for (i in movesUci.indices) {
            val stBefore = states.getOrNull(i) ?: continue
            val isWhite = stBefore.sideToMove == 'w'
            val gEnum = moveGrades.getOrNull(i)?.let { runCatching { MoveGrade.valueOf(it) }.getOrNull() }
            if (gEnum != null) {
                val map = if (isWhite) wCounts else bCounts
                map[gEnum] = (map[gEnum] ?: 0) + 1
            }

            val cpBeforeW = evalsWhiteCp.getOrNull(i)
            val cpAfterW = evalsWhiteCp.getOrNull(i + 1)
            if (cpBeforeW != null && cpAfterW != null) {
                val sign = if (isWhite) 1 else -1
                val acc = AccuracyGovernor.moveAccuracyPct(cpBeforeW * sign, cpAfterW * sign)
                if (isWhite) wAccs.add(acc) else bAccs.add(acc)

                val npm = nonPawnMaterial(stBefore.grid)
                when {
                    i < 16 && npm >= 4800 -> openingAccs.add(acc)
                    npm <= 2600 -> endAccs.add(acc)
                    else -> midAccs.add(acc)
                }
            }
        }

        // Exact Chesskit accuracy.ts: sliding-window volatility weights + (weightedMean + harmonicMean)/2
        val posWinPcts = evalsWhiteCp.map { cp ->
            AccuracyGovernor.winProbPct((cp ?: 0).coerceIn(-1000, 1000))
        }
        val winSize = kotlin.math.ceil(posWinPcts.size / 10.0).toInt().coerceIn(2, 8)
        val halfWin = (winSize + 1) / 2
        val moveWeights = ArrayList<Double>(movesUci.size)
        for (i in 1 until posWinPcts.size) {
            val sIdx = i - halfWin
            val eIdx = i + halfWin
            val slice = when {
                sIdx < 0 -> posWinPcts.subList(0, minOf(winSize, posWinPcts.size))
                eIdx > posWinPcts.size -> posWinPcts.subList(maxOf(0, posWinPcts.size - winSize), posWinPcts.size)
                else -> posWinPcts.subList(sIdx, eIdx)
            }
            val mean = slice.average()
            val variance = slice.sumOf { (it - mean) * (it - mean) } / slice.size.coerceAtLeast(1)
            moveWeights.add(kotlin.math.sqrt(variance).coerceIn(0.5, 12.0))
        }

        fun chesskitPlayerAccuracy(isWhite: Boolean): Int {
            val accList = ArrayList<Double>()
            val wtList = ArrayList<Double>()
            for (i in movesUci.indices) {
                val stB = states.getOrNull(i) ?: continue
                if ((stB.sideToMove == 'w') != isWhite) continue
                if (moveGrades.getOrNull(i) == MoveGrade.BOOK.name) continue
                val cpB = evalsWhiteCp.getOrNull(i) ?: continue
                val cpA = evalsWhiteCp.getOrNull(i + 1) ?: continue
                val sign = if (isWhite) 1 else -1
                accList.add(AccuracyGovernor.moveAccuracyPct(cpB * sign, cpA * sign))
                wtList.add(moveWeights.getOrElse(i) { 1.0 })
            }
            if (accList.isEmpty()) return 0
            val wSum = wtList.sum().coerceAtLeast(1e-6)
            val weightedMean = accList.indices.sumOf { accList[it] * wtList[it] } / wSum
            val harmonicMean = accList.size / accList.sumOf { 1.0 / maxOf(it, 10.0) }
            return ((weightedMean + harmonicMean) / 2.0).roundToInt().coerceIn(0, 100)
        }

        fun chesskitEstimatedElo(isWhite: Boolean): Int {
            var cplSum = 0.0
            var count = 0
            for (i in movesUci.indices) {
                val stB = states.getOrNull(i) ?: continue
                if ((stB.sideToMove == 'w') != isWhite) continue
                if (moveGrades.getOrNull(i) == MoveGrade.BOOK.name) continue
                val prevCp = (evalsWhiteCp.getOrNull(i) ?: continue).coerceIn(-1000, 1000)
                val cp = (evalsWhiteCp.getOrNull(i + 1) ?: continue).coerceIn(-1000, 1000)
                val loss = if (isWhite) {
                    if (cp > prevCp) 0 else minOf(prevCp - cp, 1000)
                } else {
                    if (cp < prevCp) 0 else minOf(cp - prevCp, 1000)
                }
                cplSum += loss
                count++
            }
            if (count == 0) return 0
            val avgCpl = cplSum / count
            return (3100.0 * kotlin.math.exp(-0.01 * avgCpl)).roundToInt().coerceIn(100, 3100)
        }

        val wAcc = chesskitPlayerAccuracy(true)
        val bAcc = chesskitPlayerAccuracy(false)
        val wElo = chesskitEstimatedElo(true)
        val bElo = chesskitEstimatedElo(false)

        val phases = ArrayList<PhaseGrade>(3)
        if (openingAccs.isNotEmpty()) phases.add(makePhaseGrade("Opening", openingAccs.average().roundToInt()))
        if (midAccs.isNotEmpty()) phases.add(makePhaseGrade("Middlegame", midAccs.average().roundToInt()))
        if (endAccs.isNotEmpty()) phases.add(makePhaseGrade("Endgame", endAccs.average().roundToInt()))

        return FullReviewStats(
            whiteAccuracy = wAcc,
            blackAccuracy = bAcc,
            whiteEstElo = wElo,
            blackEstElo = bElo,
            whiteCounts = wCounts,
            blackCounts = bCounts,
            phases = phases
        )
    }

    private fun estimateGameRating(acc: Int, counts: Map<MoveGrade, Int>): Int {
        if (acc <= 0) return 0
        val blunders = counts[MoveGrade.BLUNDER] ?: 0
        val mistakes = counts[MoveGrade.MISTAKE] ?: 0
        val brilliants = (counts[MoveGrade.BRILLIANT] ?: 0) + (counts[MoveGrade.GREAT] ?: 0)
        // Calibrated Chess.com-style game rating curve (rounded to nearest 50 Elo)
        val base = when {
            acc >= 96 -> 2550 + (acc - 96) * 80
            acc >= 90 -> 2150 + (acc - 90) * 65
            acc >= 82 -> 1650 + (acc - 82) * 60
            acc >= 72 -> 1150 + (acc - 72) * 50
            else -> 650 + (acc - 50).coerceAtLeast(0) * 22
        }
        val adjusted = (base - blunders * 110 - mistakes * 35 + brilliants * 60).coerceIn(400, 2950)
        return ((adjusted + 25) / 50) * 50
    }

    private fun makePhaseGrade(name: String, acc: Int): PhaseGrade = when {
        acc >= 92 -> PhaseGrade(name, acc, "Masterful", "#1BADA6")
        acc >= 84 -> PhaseGrade(name, acc, "Strong", "#81B64C")
        acc >= 74 -> PhaseGrade(name, acc, "Solid", "#96BC4B")
        acc >= 64 -> PhaseGrade(name, acc, "Shaky", "#F0C15C")
        else -> PhaseGrade(name, acc, "Rough", "#EF4444")
    }

    private fun detectForkTargetNames(after: BoardState, uci: String, moverSide: Char): String? {
        if (uci.length < 4) return null
        val c = uci[2] - 'a'
        val r = '8' - uci[3]
        if (r !in 0..7 || c !in 0..7) return null
        val piece = after.grid[r][c]
        if (!ChessRules.isSidePiece(piece, moverSide)) return null
        val ourVal = pieceVal(piece.uppercaseChar())
        val enemy = ChessRules.opposite(moverSide)

        // Generate attacks from (r, c) by simulating our turn
        val probeState = after.copy(sideToMove = moverSide)
        val attacks = ChessRules.generateLegalMoves(probeState).filter { it.fromR == r && it.fromC == c }
        val targets = ArrayList<String>()
        for (m in attacks) {
            val targetCh = after.grid[m.toR][m.toC]
            if (!ChessRules.isEnemyPiece(targetCh, moverSide)) continue
            val tv = pieceVal(targetCh.uppercaseChar())
            val targetDefended = ChessRules.isSquareAttacked(after.grid, m.toR, m.toC, enemy)
            if (targetCh.uppercaseChar() == 'K' || tv > ourVal || (!targetDefended && tv >= 300)) {
                targets.add(pieceFullName(targetCh.uppercaseChar()))
            }
        }
        return if (targets.size >= 2) "${targets[0]} and ${targets[1]}" else null
    }

    private fun detectPin(after: BoardState, uci: String, moverSide: Char): String? {
        if (uci.length < 4) return null
        val c = uci[2] - 'a'
        val r = '8' - uci[3]
        if (r !in 0..7 || c !in 0..7) return null
        val upper = after.grid[r][c].uppercaseChar()
        if (upper != 'B' && upper != 'R' && upper != 'Q') return null

        val dirs = when (upper) {
            'B' -> arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)
            'R' -> arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
            else -> arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1, -1 to 0, 1 to 0, 0 to -1, 0 to 1)
        }

        for ((dr, dc) in dirs) {
            var nr = r + dr
            var nc = c + dc
            var firstEnemy: Char? = null
            while (nr in 0..7 && nc in 0..7) {
                val p = after.grid[nr][nc]
                if (p != '1') {
                    if (ChessRules.isSidePiece(p, moverSide)) break
                    if (firstEnemy == null) {
                        firstEnemy = p.uppercaseChar()
                    } else {
                        val behind = p.uppercaseChar()
                        if ((behind == 'K' || behind == 'Q') && pieceVal(firstEnemy) < pieceVal(behind) && firstEnemy != 'P') {
                            return "Pins the ${pieceFullName(firstEnemy)} to the ${pieceFullName(behind)}!"
                        }
                        break
                    }
                }
                nr += dr
                nc += dc
            }
        }
        return null
    }

    private fun detectHungMovedPiece(after: BoardState, uci: String, moverSide: Char): String? {
        if (uci.length < 4) return null
        val c = uci[2] - 'a'
        val r = '8' - uci[3]
        if (r !in 0..7 || c !in 0..7) return null
        val upper = after.grid[r][c].uppercaseChar()
        val pv = pieceVal(upper)
        if (pv < 300) return null
        val enemy = ChessRules.opposite(moverSide)
        if (!ChessRules.isSquareAttacked(after.grid, r, c, enemy)) return null
        val defended = ChessRules.isSquareAttacked(after.grid, r, c, moverSide)
        if (!defended) return "${pieceFullName(upper)} on ${uci.substring(2, 4)}"
        return null
    }

    private fun detectPvCapturePunishment(after: BoardState, oppUci: String, victimSide: Char): String? {
        if (oppUci.length < 4) return null
        val c = oppUci[2] - 'a'
        val r = '8' - oppUci[3]
        if (r !in 0..7 || c !in 0..7) return null
        val p = after.grid[r][c]
        if (!ChessRules.isSidePiece(p, victimSide)) return null
        val upper = p.uppercaseChar()
        if (pieceVal(upper) >= 300) return "${pieceFullName(upper)} on ${oppUci.substring(2, 4)}"
        return null
    }

    private fun isOpenFile(grid: Array<CharArray>, col: Int): Boolean {
        for (r in 0 until 8) {
            if (grid[r][col] == 'P' || grid[r][col] == 'p') return false
        }
        return true
    }

    private fun isPassedPawn(grid: Array<CharArray>, r: Int, c: Int, side: Char): Boolean {
        val enemyPawn = if (side == 'w') 'p' else 'P'
        val rows = if (side == 'w') (0 until r) else ((r + 1) until 8)
        for (rr in rows) {
            for (cc in (c - 1).coerceAtLeast(0)..(c + 1).coerceAtMost(7)) {
                if (grid[rr][cc] == enemyPawn) return false
            }
        }
        return true
    }

    private fun nonPawnMaterial(grid: Array<CharArray>): Int {
        var total = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val u = grid[r][c].uppercaseChar()
                if (u in "NBRQ") total += pieceVal(u)
            }
        }
        return total
    }

    private fun movedPieceName(after: BoardState, uci: String): String {
        if (uci.length < 4) return "piece"
        val c = uci[2] - 'a'
        val r = '8' - uci[3]
        if (r !in 0..7 || c !in 0..7) return "piece"
        return pieceFullName(after.grid[r][c].uppercaseChar())
    }

    private fun pieceFullName(u: Char): String = when (u) {
        'P' -> "Pawn"
        'N' -> "Knight"
        'B' -> "Bishop"
        'R' -> "Rook"
        'Q' -> "Queen"
        'K' -> "King"
        else -> "piece"
    }

    private fun pieceVal(u: Char): Int = when (u) {
        'P' -> 100
        'N', 'B' -> 320
        'R' -> 500
        'Q' -> 900
        'K' -> 2000
        else -> 0
    }

    private fun fmtPawns(cp: Int): String = String.format("%.1f", abs(cp) / 100.0)
}
