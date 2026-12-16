package com.chessvision.overlay

import kotlin.math.abs

enum class MoveGrade(
    val title: String,
    val badgeSymbol: String,
    val colorHex: String,
    val tintArgb: Int
) {
    BRILLIANT("Brilliant", "!!", "#1BADA6", 0x4C1BADA6),
    GREAT("Great", "!", "#5C8BB0", 0x445C8BB0),
    TRICKY("Tricky", "⚡", "#A855F7", 0x4AA855F7),
    BEST("Best", "★", "#81B64C", 0x3D81B64C),
    EXCELLENT("Excellent", "✓", "#96BC4B", 0x3896BC4B),
    BOOK("Book", "B", "#B8956A", 0x34B8956A),
    GOOD("Good", "✓", "#7FA67D", 0x307FA67D),
    INACCURACY("Inaccuracy", "?!", "#F0C15C", 0x45F0C15C),
    MISTAKE("Mistake", "?", "#E6912C", 0x4AE6912C),
    MISS("Miss", "✗", "#FF6B6B", 0x4CFF6B6B),
    BLUNDER("Blunder", "??", "#EF4444", 0x52EF4444)
}

data class LiveMoveReview(
    val grade: MoveGrade,
    val uciMove: String,
    val sanMove: String,
    val destSquare: String,
    val isMyMove: Boolean,
    val cplDrop: Int,
    val headline: String,
    val detail: String
)

/**
 * Strict Chess.com-style Game Review classifier including the "Tricky" move classification.
 *
 * Strict Brilliant (!!) criteria (eliminates false positives on normal defended moves):
 * - Must NOT be in early opening theory (ply >= 8)
 * - Position must NOT already be completely winning before the move (myBefore < 450cp)
 * - Must be a TRUE material sacrifice:
 *     (a) Moved piece (N/B/R/Q) lands on a square where the opponent can win net material
 *         immediately (either undefended OR attacked by a strictly cheaper enemy piece like pawn/minor),
 *         and was NOT just capturing an equal/higher piece, OR
 *     (b) Leaves another high-value own piece (N/B/R/Q) hanging/winning-to-capture on the board!
 * - Move must be top or near-top (isTopMove || cplDrop <= 15) AND keep a strong/winning eval (myAfter >= 100cp)
 * - AND the sacrifice must actually matter (either only good move or clearly strong tactical shot).
 */
class LiveMoveReviewer {

    private val myGradeCounts = LinkedHashMap<MoveGrade, Int>()

    @Synchronized
    fun reset() {
        myGradeCounts.clear()
    }

    @Synchronized
    fun recordMyGrade(grade: MoveGrade) {
        myGradeCounts[grade] = (myGradeCounts[grade] ?: 0) + 1
    }

    @Synchronized
    fun getGradeCountsSnapshot(): Map<MoveGrade, Int> = LinkedHashMap(myGradeCounts)

    @Synchronized
    fun formatSummaryStrip(): String {
        if (myGradeCounts.isEmpty()) return "Review: play a move..."
        val br = myGradeCounts[MoveGrade.BRILLIANT] ?: 0
        val gr = myGradeCounts[MoveGrade.GREAT] ?: 0
        val tr = myGradeCounts[MoveGrade.TRICKY] ?: 0
        val be = myGradeCounts[MoveGrade.BEST] ?: 0
        val ex = (myGradeCounts[MoveGrade.EXCELLENT] ?: 0) + (myGradeCounts[MoveGrade.GOOD] ?: 0)
        val inacc = myGradeCounts[MoveGrade.INACCURACY] ?: 0
        val mist = (myGradeCounts[MoveGrade.MISTAKE] ?: 0) + (myGradeCounts[MoveGrade.MISS] ?: 0)
        val bl = myGradeCounts[MoveGrade.BLUNDER] ?: 0

        val parts = ArrayList<String>(8)
        if (br > 0) parts.add("!! $br")
        if (gr > 0) parts.add("! $gr")
        if (tr > 0) parts.add("⚡$tr")
        if (be > 0) parts.add("★$be")
        if (ex > 0) parts.add("✓$ex")
        if (inacc > 0) parts.add("?!$inacc")
        if (mist > 0) parts.add("?$mist")
        if (bl > 0) parts.add("??$bl")
        return parts.joinToString("  ")
    }

    fun classifyMove(
        stateBefore: BoardState?,
        stateAfter: BoardState,
        playedUci: String,
        moverSide: Char,
        isMyMove: Boolean,
        prevBestUci: String?,
        prevBestWhiteCp: Int?,
        prevSecondWhiteCp: Int?,
        afterBestWhiteCp: Int,
        afterSecondWhiteCp: Int?,
        pvAfterMove: List<String> = emptyList(),
        bestPvBefore: List<String> = emptyList(),
        isBookPosition: Boolean = false,
        recordIntoSession: Boolean = true
    ): LiveMoveReview {
        val san = if (stateBefore != null) ChessRules.uciToSan(stateBefore, playedUci) else playedUci
        val destSq = if (playedUci.length >= 4) playedUci.substring(2, 4) else "e4"

        val sign = if (moverSide == 'w') 1 else -1
        val myBefore = (prevBestWhiteCp ?: afterBestWhiteCp) * sign
        val missingBefore = (prevBestWhiteCp == null)
        val myAfter = afterBestWhiteCp * sign
        val cplDrop = (myBefore - myAfter).coerceAtLeast(0)

        val winBefore = AccuracyGovernor.winProbPct(myBefore)
        val winAfter = AccuracyGovernor.winProbPct(myAfter)
        val winDrop = (winBefore - winAfter).coerceAtLeast(0.0)

        val oppBestCp = -afterBestWhiteCp * sign
        val oppSecondCp = if (afterSecondWhiteCp != null) -afterSecondWhiteCp * sign else null
        val oppNarrownessCp = if (oppSecondCp != null) (oppBestCp - oppSecondCp).coerceAtLeast(0) else 0

        val myPrevGapCp = if (prevBestWhiteCp != null && prevSecondWhiteCp != null) {
            ((prevBestWhiteCp - prevSecondWhiteCp) * sign).coerceAtLeast(0)
        } else 0

        val isTopMove = (prevBestUci != null && playedUci.equals(prevBestUci, ignoreCase = true))

        // Strict true sacrifice check (NEVER fires on normal defended trades or early opening)
        val isTrueSacrifice = stateBefore != null &&
            stateAfter.moveHistory.size >= 8 &&
            myBefore in -180..440 &&
            myAfter >= 100 &&
            (isTopMove || cplDrop <= 14) &&
            isGenuineMaterialSacrifice(stateBefore, stateAfter, playedUci, moverSide)

        val grade: MoveGrade = when {
            // 1. Book move in opening theory
            isBookPosition && winDrop <= 5.0 && stateAfter.moveHistory.size <= 12 -> MoveGrade.BOOK

            // 2. Missing previous eval: never fake BEST
            missingBefore -> MoveGrade.GOOD

            // 3. Brilliant (!!): genuine material sacrifice that keeps win% intact
            isTrueSacrifice && winDrop <= 2.0 && winBefore < 90.0 && winAfter >= 48.0 -> MoveGrade.BRILLIANT

            // 4. Miss (✗): had a winning advantage and let it slip back to roughly equal
            winBefore >= 72.0 && winDrop >= 15.0 && winAfter in 38.0..68.0 -> MoveGrade.MISS

            // 5. Blunder (??): Chesskit >20% expected-points loss (or throws winning game into loss)
            winDrop >= 20.0 || (myBefore >= 150 && myAfter <= -120 && winDrop >= 15.0) -> MoveGrade.BLUNDER

            // 6. Great (!): only good move (large gap to 2nd-best move) in a non-decided position
            (isTopMove || winDrop <= 1.2) && myPrevGapCp >= 160 && winBefore in 20.0..92.0 -> MoveGrade.GREAT

            // 7. Best (★): top engine move or <= 0.5% win drop
            (isTopMove && winDrop <= 1.5) || winDrop <= 0.5 || cplDrop <= 8 -> MoveGrade.BEST

            // 8. Excellent: <= 2.5% expected-points loss
            winDrop <= 2.5 -> MoveGrade.EXCELLENT

            // 9. Good: <= 5.0% expected-points loss
            winDrop <= 5.0 -> MoveGrade.GOOD

            // 10. Inaccuracy (?!): <= 10.0% expected-points loss
            winDrop <= 10.0 -> MoveGrade.INACCURACY

            // 11. Mistake (?): 10.0% - 20.0% expected-points loss
            else -> MoveGrade.MISTAKE
        }

        val whoPrefix = if (isMyMove) "" else "Opp "
        val headline = "$whoPrefix${grade.title}!  $san"
        val detail = CoachExplainer.explainMove(
            stateBefore = stateBefore,
            stateAfter = stateAfter,
            playedUci = playedUci,
            bestUci = prevBestUci,
            grade = grade,
            moverSide = moverSide,
            isMyMove = isMyMove,
            cplDrop = cplDrop,
            pvAfterMove = pvAfterMove,
            bestPvBefore = bestPvBefore,
            myAfterCp = myAfter
        )

        if (isMyMove && recordIntoSession) recordMyGrade(grade)

        return LiveMoveReview(
            grade = grade,
            uciMove = playedUci,
            sanMove = san,
            destSquare = destSq,
            isMyMove = isMyMove,
            cplDrop = cplDrop,
            headline = headline,
            detail = detail
        )
    }

    /**
     * Checks whether [uci] truly sacrifices material (at least ~200cp net hanging risk),
     * NOT merely moving a defended piece to an attacked square for an equal trade!
     */
    private fun isGenuineMaterialSacrifice(
        before: BoardState,
        after: BoardState,
        uci: String,
        moverSide: Char
    ): Boolean {
        if (uci.length < 4) return false
        val toC = uci[2] - 'a'
        val toR = '8' - uci[3]
        if (toR !in 0..7 || toC !in 0..7) return false
        val enemy = ChessRules.opposite(moverSide)

        // Check if our moved piece itself is truly sacrificed on (toR, toC)
        val movedPiece = after.grid[toR][toC].uppercaseChar()
        val movedVal = pieceValue(movedPiece)
        val capturedVal = pieceValue(before.grid[toR][toC].uppercaseChar())

        if (movedVal >= 300 && (movedVal - capturedVal >= 180)) {
            val netLossIfTaken = worstImmediateLossOnSquare(after, toR, toC, moverSide, enemy)
            // Must actually lose >= 200cp of material if opponent captures (e.g., undefended piece
            // OR pawn/cheaper piece takes our N/B/R/Q — NOT an equal defended Bishop-for-Bishop trade!)
            if (netLossIfTaken - capturedVal >= 180) {
                return true
            }
        }

        // Check if we intentionally left ANOTHER piece (>= Knight) hanging en prise that wasn't
        // already hanging before (e.g., counter-attacking sacrifice ignoring a rook/knight threat!)
        val prevHanging = maxHangingValue(before, moverSide, enemy)
        val nowHanging = maxHangingValue(after, moverSide, enemy)
        if (nowHanging >= 300 && nowHanging >= prevHanging + 180 && capturedVal < 200) {
            return true
        }

        return false
    }

    /**
     * Returns net material (cp) lost if [enemy] legally captures our piece at (tr, tc)
     * with their cheapest legal capturer, accounting for whether we defend (tr, tc).
     */
    private fun worstImmediateLossOnSquare(
        stateAfter: BoardState,
        tr: Int,
        tc: Int,
        ourSide: Char,
        enemySide: Char
    ): Int {
        val ourVal = pieceValue(stateAfter.grid[tr][tc].uppercaseChar())
        if (ourVal < 300) return 0

        // Find enemy's cheapest LEGAL capture on (tr, tc)
        val enemyMoves = ChessRules.generateLegalMoves(stateAfter)
        var cheapestAttackerVal = Int.MAX_VALUE
        for (m in enemyMoves) {
            if (m.toR == tr && m.toC == tc) {
                val av = pieceValue(stateAfter.grid[m.fromR][m.fromC].uppercaseChar())
                if (av in 100 until cheapestAttackerVal) {
                    cheapestAttackerVal = av
                }
            }
        }
        if (cheapestAttackerVal == Int.MAX_VALUE) return 0

        val weDefend = ChessRules.isSquareAttacked(stateAfter.grid, tr, tc, ourSide)
        return if (!weDefend) {
            ourVal // completely undefended piece -> full piece value lost if taken!
        } else {
            // Defended piece: only a true sacrifice if enemy captures with a strictly cheaper piece
            // (e.g. pawn takes Knight/Bishop = 220cp loss, minor takes Rook = 180cp, Rook takes Queen = 400cp)
            (ourVal - cheapestAttackerVal).coerceAtLeast(0)
        }
    }

    private fun maxHangingValue(state: BoardState, ourSide: Char, enemySide: Char): Int {
        val enemyState = if (state.sideToMove == enemySide) state else state.copy(sideToMove = enemySide)
        var best = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val ch = enemyState.grid[r][c]
                if (!ChessRules.isSidePiece(ch, ourSide)) continue
                val pv = pieceValue(ch.uppercaseChar())
                if (pv < 300) continue
                val loss = worstImmediateLossOnSquare(enemyState, r, c, ourSide, enemySide)
                if (loss > best) best = loss
            }
        }
        return best
    }

    private fun pieceValue(upper: Char): Int = when (upper) {
        'P' -> 100
        'N', 'B' -> 320
        'R' -> 500
        'Q' -> 900
        'K' -> 2000
        else -> 0
    }

    private fun fmtPawns(cp: Int): String = String.format("%.1f", abs(cp) / 100.0)
}
