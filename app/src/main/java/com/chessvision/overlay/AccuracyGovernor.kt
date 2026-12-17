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
        val cpCeiled = cp.coerceIn(-1500, 1500).toDouble()
        val winChances = 2.0 / (1.0 + kotlin.math.exp(-0.00368208 * cpCeiled)) - 1.0
        return 50.0 + 50.0 * winChances
    }

        fun moveAccuracyPct(topCp: Int, chosenCp: Int): Double {
            val winDrop = (winProbPct(topCp) - winProbPct(chosenCp)).coerceAtLeast(0.0)
            if (winDrop <= 0.5) return 100.0
            return (103.1668 * exp(-0.0385 * winDrop) - 3.1669).coerceIn(0.0, 100.0)
        }

        fun eloToSuggestedAccuracy(elo: Int): Int {
            val mapped = 75.0 + ((elo - 1350) / 1500.0) * 19.0
            return mapped.toInt().coerceIn(68, 95)
        }

        fun defaultAccuracyForPersona(persona: PlayerPersona, humanElo: Int): Int = when (persona) {
            PlayerPersona.MAX -> 100
            PlayerPersona.MAGNUS -> 94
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
        if (persona == PlayerPersona.MAX || targetAccuracy >= 98) {
            return DynamicHumanParams(
                styleName = "Off",
                accuracy = 100,
                imperfection = 0,
                marginCp = 0,
                randomness = 0,
                contempt = 0
            )
        }

        val target = targetAccuracy.coerceIn(65, 97)
        val gap = (100 - target).coerceAtLeast(0)

        val maxMargin = when (persona) {
            PlayerPersona.MAGNUS, PlayerPersona.KARPOV -> 55
            PlayerPersona.FISCHER, PlayerPersona.KASPAROV -> 65
            PlayerPersona.HIKARU, PlayerPersona.TAL -> 80
            PlayerPersona.GAMBIT -> 110
            PlayerPersona.HUMAN -> if (humanElo < 1500) 220 else 130
            PlayerPersona.MAX -> 0
        }

        var effAcc = target
        var baseImp = (gap * 1.4).toInt().coerceIn(0, 45)
        var baseMargin = (gap * 4.5).toInt().coerceIn(0, maxMargin)
        var baseRand = (gap * 1.5).toInt().coerceIn(0, 40)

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

        if (moveAccuracies.size >= 3) {
            val error = runningAccuracy - target.toDouble()
            if (error > 3.0) {
                val gentle = ((error - 3.0) * 0.4).coerceAtMost(4.0)
                effAcc = (target - gentle.toInt()).coerceAtLeast(target - 4)
                baseImp = (baseImp + (gentle * 2.0).toInt()).coerceAtMost(50)
                baseMargin = (baseMargin + (gentle * 4.0).toInt()).coerceAtMost(maxMargin)
            } else if (error < -2.0) {
                effAcc = (target + 4).coerceAtMost(98)
                baseImp = (baseImp / 2).coerceAtLeast(0)
                baseMargin = (baseMargin / 2).coerceAtLeast(0)
                baseRand = (baseRand / 2).coerceAtLeast(0)
            }
        } else if (persona == PlayerPersona.HUMAN && humanElo < 1500) {
            baseMargin = (baseMargin + 25).coerceAtMost(maxMargin)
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
