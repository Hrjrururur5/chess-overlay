package com.chessvision.overlay

import kotlin.math.exp
import kotlin.math.min

data class DynamicHumanParams(
    val styleName: String,
    val accuracy: Int,
    val imperfection: Int,
    val marginCp: Int,
    val randomness: Int,
    val contempt: Int
)

/**
 * Closed-loop live game accuracy governor.
 * Tracks our suggested moves' win-probability accuracy (same logistic curve used by
 * Chess.com & Lichess post-game reviews) and dynamically tunes MagnusStockfish's
 * HumanAccuracy / HumanImperfection / HumanMargin parameters move-by-move so the
 * final game review lands naturally around the target accuracy without feeling robotic.
 */
class AccuracyGovernor {

    companion object {
        fun winProbPct(cp: Int): Double {
            val clamped = cp.coerceIn(-2500, 2500).toDouble()
            return 50.0 + 50.0 * (2.0 / (1.0 + exp(-0.00368208 * clamped)) - 1.0)
        }

        fun moveAccuracyPct(topCp: Int, chosenCp: Int): Double {
            val winDrop = (winProbPct(topCp) - winProbPct(chosenCp)).coerceAtLeast(0.0)
            return (103.1668 * exp(-0.04354 * winDrop) - 3.1669).coerceIn(0.0, 100.0)
        }

        fun eloToSuggestedAccuracy(elo: Int): Int {
            val mapped = 75.0 + ((elo - 1350) / 1500.0) * 19.0
            return mapped.toInt().coerceIn(68, 95)
        }

        fun defaultAccuracyForPersona(persona: PlayerPersona, humanElo: Int): Int = when (persona) {
            PlayerPersona.MAX -> 100
            PlayerPersona.MAGNUS -> 90
            PlayerPersona.FISCHER -> 91
            PlayerPersona.KASPAROV -> 89
            PlayerPersona.KARPOV -> 90
            PlayerPersona.TAL -> 86
            PlayerPersona.HIKARU -> 87
            PlayerPersona.GAMBIT -> 83
            PlayerPersona.HUMAN -> eloToSuggestedAccuracy(humanElo)
        }
    }

    private val moveAccuracies = ArrayList<Double>(64)
    private val moveCpls = ArrayList<Int>(64)

    @Volatile
    var lastMoveQualityTag: String = ""
        private set

    val moveCount: Int
        @Synchronized get() = moveAccuracies.size

    val runningAccuracy: Double
        @Synchronized get() = if (moveAccuracies.isEmpty()) 0.0 else moveAccuracies.sum() / moveAccuracies.size

    val averageCpl: Double
        @Synchronized get() = if (moveCpls.isEmpty()) 0.0 else moveCpls.sum().toDouble() / moveCpls.size

    @Synchronized
    fun resetGame() {
        moveAccuracies.clear()
        moveCpls.clear()
        lastMoveQualityTag = ""
    }

    @Synchronized
    fun recordSuggestion(topCp: Int, chosenCp: Int) {
        val cpl = (topCp - chosenCp).coerceAtLeast(0)
        val acc = moveAccuracyPct(topCp, chosenCp)
        moveAccuracies.add(acc)
        moveCpls.add(cpl)
        lastMoveQualityTag = when {
            cpl <= 15 -> "Best"
            cpl <= 55 -> "Good"
            cpl <= 115 -> "Inacc"
            else -> "Mistake"
        }
    }

    @Synchronized
    fun computeParams(
        persona: PlayerPersona,
        targetAccuracy: Int,
        humanElo: Int
    ): DynamicHumanParams {
        if (persona == PlayerPersona.MAX || targetAccuracy >= 100) {
            return DynamicHumanParams(
                styleName = "Off",
                accuracy = 100,
                imperfection = 0,
                marginCp = 0,
                randomness = 0,
                contempt = 0
            )
        }

        val target = targetAccuracy.coerceIn(62, 99)
        val gap = 100 - target

        var effAcc = target
        var baseImp = (gap * 2.7).toInt().coerceIn(8, 82)
        var baseMargin = (35 + gap * 10).coerceIn(40, 310)
        var baseRand = (18 + gap * 2).coerceIn(18, 78)

        val (styleName, contempt) = when (persona) {
            PlayerPersona.MAGNUS -> "Magnus" to 24
            PlayerPersona.TAL -> "Tal" to 32
            PlayerPersona.HIKARU -> "Hikaru" to 20
            PlayerPersona.FISCHER -> "Fischer" to 26
            PlayerPersona.KASPAROV -> "Kasparov" to 30
            PlayerPersona.KARPOV -> "Karpov" to 16
            PlayerPersona.GAMBIT -> "Gambit" to 38
            PlayerPersona.HUMAN -> "Human" to 12
            PlayerPersona.MAX -> "Off" to 0
        }

        if (moveAccuracies.size >= 2) {
            val current = runningAccuracy
            val error = current - target.toDouble()
            val weight = min(1.0, moveAccuracies.size / 5.0)

            if (error > 1.5) {
                val accShift = (error * 1.45 * weight).toInt().coerceIn(1, 16)
                effAcc = (effAcc - accShift).coerceIn(58, 97)
                baseImp = (baseImp + (error * 3.8 * weight).toInt()).coerceIn(10, 92)
                baseMargin = (baseMargin + (error * 11.0 * weight).toInt()).coerceIn(55, 330)
                baseRand = (baseRand + (error * 2.2 * weight).toInt()).coerceIn(22, 85)
            } else if (error < -1.5) {
                val accShift = (-error * 1.35 * weight).toInt().coerceIn(1, 12)
                effAcc = (effAcc + accShift).coerceIn(65, 97)
                baseImp = (baseImp - (-error * 3.5 * weight).toInt()).coerceIn(4, 80)
                baseMargin = (baseMargin - (-error * 8.0 * weight).toInt()).coerceIn(35, 280)
            }
        }

        if (persona == PlayerPersona.HUMAN && humanElo < 1500) {
            baseMargin = (baseMargin + 25).coerceAtMost(330)
        }

        return DynamicHumanParams(
            styleName = styleName,
            accuracy = effAcc,
            imperfection = baseImp,
            marginCp = baseMargin,
            randomness = baseRand,
            contempt = contempt
        )
    }

    @Synchronized
    fun formatHudSummary(): String {
        if (moveAccuracies.isEmpty()) return "Game Acc: -- (0 moves)"
        return String.format("Game Acc: ~%.0f%% (%d mv • %.0f cpl)", runningAccuracy, moveAccuracies.size, averageCpl)
    }
}
