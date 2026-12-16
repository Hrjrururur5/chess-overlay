package com.chessvision.overlay

import kotlin.math.abs

enum class MoveGrade(
    val title: String,
    val badgeSymbol: String,
    val colorHex: String,
    val tintArgb: Int
) {
    BRILLIANT("Brilliant", "!!", "#1BADA6", 0x451BADA6),
    GREAT("Great", "!", "#5C8BB0", 0x405C8BB0),
    TRICKY("Tricky", "⚡", "#A855F7", 0x48A855F7),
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
 * Live Chess.com-style Game Review classifier including the "Tricky" move classification.
 * Classifies every move right as it happens using pre-move & post-move Stockfish MultiPV data:
 * - Brilliant (!!): material sacrifice that keeps/improves a winning evaluation
 * - Great (!): found the sole critical move when #2 dropped >= 180cp
 * - Tricky (⚡): creates a razor-thin trap where opponent has only 1 safe reply (#1 - #2 >= 190cp)
 * - Best (★), Excellent (✓), Good (✓), Book, Inaccuracy (?!), Mistake (?), Miss (✗), Blunder (??)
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

        val parts = ArrayList<String>(7)
        if (br > 0) parts.add("!!$br")
        if (gr > 0) parts.add("!$gr")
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
        isBookPosition: Boolean = false
    ): LiveMoveReview {
        val san = if (stateBefore != null) ChessRules.uciToSan(stateBefore, playedUci) else playedUci
        val destSq = if (playedUci.length >= 4) playedUci.substring(2, 4) else "e4"

        // Convert White-POV scores to mover's POV
        val sign = if (moverSide == 'w') 1 else -1
        val myBefore = (prevBestWhiteCp ?: afterBestWhiteCp) * sign
        val myAfter = afterBestWhiteCp * sign
        val cplDrop = (myBefore - myAfter).coerceAtLeast(0)

        val winBefore = AccuracyGovernor.winProbPct(myBefore)
        val winAfter = AccuracyGovernor.winProbPct(myAfter)
        val winDrop = (winBefore - winAfter).coerceAtLeast(0.0)

        // How narrow is the opponent's survival path AFTER our move? (Key signal for "Tricky"!)
        // In afterState, opponent is to move, so opponent's best score = -afterBestWhiteCp * sign
        val oppBestCp = -afterBestWhiteCp * sign
        val oppSecondCp = if (afterSecondWhiteCp != null) -afterSecondWhiteCp * sign else null
        val oppNarrownessCp = if (oppSecondCp != null) (oppBestCp - oppSecondCp).coerceAtLeast(0) else 0

        // How narrow was OUR decision BEFORE the move? (Key signal for "Great"!)
        val myPrevGapCp = if (prevBestWhiteCp != null && prevSecondWhiteCp != null) {
            ((prevBestWhiteCp - prevSecondWhiteCp) * sign).coerceAtLeast(0)
        } else 0

        // Did mover leave a piece en prise / sacrifice material while keeping a strong position?
        val isSacrifice = stateBefore != null && isLikelySacrifice(stateBefore, stateAfter, playedUci, moverSide)
        val isTopMove = (prevBestUci != null && playedUci.equals(prevBestUci, ignoreCase = true))

        val grade: MoveGrade = when {
            // 1. Book move in early opening with minimal drop
            isBookPosition && cplDrop <= 35 && stateAfter.moveHistory.size <= 10 -> MoveGrade.BOOK

            // 2. Brilliant (!!): genuine sacrifice that is top/near-top and winning/strong
            isSacrifice && (isTopMove || cplDrop <= 22) && myAfter >= 60 -> MoveGrade.BRILLIANT

            // 3. Blunder (??): huge eval or win-prob collapse
            cplDrop >= 230 || (winDrop >= 20.0 && cplDrop >= 150) -> MoveGrade.BLUNDER

            // 4. Miss (✗): had a crushing advantage (>= +240) and let it slip to <= +80 without losing
            myBefore >= 240 && myAfter in -60..90 && cplDrop >= 170 -> MoveGrade.MISS

            // 5. TRICKY (⚡): sets a sharp trap where opponent has ONLY 1 safe reply (gap >= 190cp),
            //    and the move itself is playable (either sharp best or practical trap up to 135cp!)
            oppNarrownessCp >= 190 && cplDrop <= 135 && myAfter >= -200 && stateAfter.moveHistory.size >= 4 ->
                MoveGrade.TRICKY

            // 6. Great (!): found the only good move in a critical position
            (isTopMove || cplDrop <= 18) && myPrevGapCp >= 180 -> MoveGrade.GREAT

            // 7. Best (★)
            isTopMove || cplDrop <= 15 -> MoveGrade.BEST

            // 8. Excellent (✓)
            cplDrop <= 38 && winDrop <= 4.0 -> MoveGrade.EXCELLENT

            // 9. Good (✓)
            cplDrop <= 75 && winDrop <= 7.5 -> MoveGrade.GOOD

            // 10. Inaccuracy (?!)
            cplDrop <= 130 && winDrop <= 12.5 -> MoveGrade.INACCURACY

            // 11. Mistake (?)
            else -> MoveGrade.MISTAKE
        }

        val bestSan = if (stateBefore != null && prevBestUci != null) {
            ChessRules.uciToSan(stateBefore, prevBestUci)
        } else null

        val whoPrefix = if (isMyMove) "" else "Opp "
        val headline = "${grade.badgeSymbol} $whoPrefix${grade.title}!  $san"
        val detail = when (grade) {
            MoveGrade.BRILLIANT -> "Brilliant sacrifice!"
            MoveGrade.GREAT -> "Only winning move!"
            MoveGrade.TRICKY -> if (cplDrop <= 25) {
                "Sharp trap — only 1 safe reply!"
            } else {
                "Tricky trap! Opponent must find exact reply"
            }
            MoveGrade.BOOK -> "Standard opening theory"
            MoveGrade.BEST -> "Top engine move"
            MoveGrade.EXCELLENT -> "Strong practical move"
            MoveGrade.GOOD -> "Solid continuation"
            MoveGrade.INACCURACY -> if (bestSan != null) "Better was $bestSan" else "Slight inaccuracy"
            MoveGrade.MISTAKE -> if (bestSan != null) "Missed $bestSan (-${fmtPawns(cplDrop)})" else "Costly mistake"
            MoveGrade.MISS -> if (bestSan != null) "Missed winning $bestSan!" else "Missed a winning chance!"
            MoveGrade.BLUNDER -> if (!isMyMove) {
                "Punish it! (+${fmtPawns(cplDrop)})"
            } else if (bestSan != null) {
                "Blunder! Best was $bestSan"
            } else "Major blunder!"
        }

        if (isMyMove) recordMyGrade(grade)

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

    private fun isLikelySacrifice(
        before: BoardState,
        after: BoardState,
        uci: String,
        moverSide: Char
    ): Boolean {
        if (uci.length < 4) return false
        val toC = uci[2] - 'a'
        val toR = '8' - uci[3]
        if (toR !in 0..7 || toC !in 0..7) return false
        val movedPiece = after.grid[toR][toC].uppercaseChar()
        val movedVal = pieceValue(movedPiece)
        if (movedVal < 300) return false // pawn moves aren't brilliant sacrifices here

        val capturedPiece = before.grid[toR][toC].uppercaseChar()
        val capVal = pieceValue(capturedPiece)
        val enemy = ChessRules.opposite(moverSide)
        // Piece landed on a square attacked by enemy and is worth >= 200cp more than what it captured
        return ChessRules.isSquareAttacked(after.grid, toR, toC, enemy) && (movedVal - capVal >= 200)
    }

    private fun pieceValue(upper: Char): Int = when (upper) {
        'P' -> 100
        'N', 'B' -> 320
        'R' -> 500
        'Q' -> 900
        else -> 0
    }

    private fun fmtPawns(cp: Int): String = String.format("%.1f", abs(cp) / 100.0)
}
