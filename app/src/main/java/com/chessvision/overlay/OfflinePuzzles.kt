package com.chessvision.overlay

import android.content.Context

data class TacticalPuzzle(
    val id: String,
    val title: String,
    val theme: String,
    val rating: Int,
    val fen: String,
    val solutionUci: List<String> // alternating: user move, opponent reply, user move...
)

/**
 * 100% Offline Tactical Puzzle Bank + Personalized Mistakes from GameVault.
 * Zero internet required; persists Offline Puzzle Elo & Streak in SharedPreferences.
 */
object OfflinePuzzles {

    private const val KEY_PUZZLE_ELO = "offline_puzzle_elo"
    private const val KEY_PUZZLE_STREAK = "offline_puzzle_streak"
    private const val KEY_PUZZLE_SOLVED = "offline_puzzle_solved"
    private const val KEY_RUSH_BEST = "offline_rush_best"

    val BUILTIN_PUZZLES: List<TacticalPuzzle> = listOf(
        // Mate in 1 & Back Rank
        TacticalPuzzle("p1", "Back Rank Strike", "Back Rank Mate", 900,
            "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", listOf("d1d8")),
        TacticalPuzzle("p2", "Queen Kiss Mate", "Mate in 1", 850,
            "5rk1/5ppp/8/8/2B5/8/5PPP/4Q1K1 w - - 0 1", listOf("e1e8")),
        TacticalPuzzle("p3", "Arabian Corner Mate", "Mate in 1", 1050,
            "7k/5N1p/8/8/8/8/6PP/R5K1 w - - 0 1", listOf("a1a8")),
        TacticalPuzzle("p4", "Scholar's Finish", "Mate in 1", 800,
            "r1bqkbnr/pppp1ppp/2n5/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4", listOf("h5f7")),
        TacticalPuzzle("p5", "Smothered Knight", "Smothered Mate", 1150,
            "6rk/6pp/7N/8/8/8/6PP/6K1 w - - 0 1", listOf("h6f7")),

        // Forks & Double Attacks
        TacticalPuzzle("p6", "Royal Knight Fork", "Fork", 1100,
            "r3k2r/ppp2ppp/8/4N3/8/8/PPP2PPP/R3K2R w KQkq - 0 1", listOf("e5f7")),
        TacticalPuzzle("p7", "Family Fork on c7", "Fork", 1150,
            "r1bqk2r/ppp2ppp/2n5/1N2p3/4P3/8/PPP2PPP/R1BQKB1R w KQkq - 0 1", listOf("b5c7")),
        TacticalPuzzle("p8", "Queen Double Attack", "Double Attack", 1200,
            "r3k1nr/ppp2ppp/2n5/3q4/3P4/8/PPP2PPP/RNBQK2R w KQkq - 0 1", listOf("b1c3")),
        TacticalPuzzle("p9", "Knight Forks King & Queen", "Fork", 1250,
            "4k3/8/3q4/8/4N3/8/6PP/6K1 w - - 0 1", listOf("e4d6")),
        TacticalPuzzle("p10", "Pawn Fork Breakthrough", "Fork", 1050,
            "r1bqk2r/pppp1ppp/2n2n2/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4", listOf("c2c3")),

        // Pins, Skewers & Discovered Attacks
        TacticalPuzzle("p11", "Skewer the King", "Skewer", 1200,
            "4k3/8/8/8/8/8/4r3/R3K3 w Q - 0 1", listOf("a1a8", "e8d7", "a8a7")),
        TacticalPuzzle("p12", "Pin to the Queen", "Pin", 1250,
            "r1b1k2r/ppp2ppp/2n2q2/3p4/3P4/2N5/PPP1BPPP/R1BQK2R w KQkq - 0 1", listOf("c1g5")),
        TacticalPuzzle("p13", "Deadly Diagonal Pin", "Pin", 1300,
            "r2qk2r/ppp2ppp/2n2n2/3pp3/1b1PP3/2N2N2/PPP2PPP/R1BQKB1R w KQkq - 0 1", listOf("c1g5")),
        TacticalPuzzle("p14", "Bishop Skewer on f7", "Skewer", 1350,
            "r3k2r/ppp2ppp/8/8/2B5/8/PPP2PPP/R3K2R w KQkq - 0 1", listOf("c4f7", "e8f7")),

        // Mate in 2 & Sacrifices
        TacticalPuzzle("p15", "Queen Sacrifice Back Rank", "Queen Sacrifice", 1500,
            "3r2k1/5ppp/8/8/8/8/5PPP/3Q1RK1 w - - 0 1", listOf("d1d8")),
        TacticalPuzzle("p16", "Anastasia's Mate", "Mate in 2", 1550,
            "5rk1/1p3ppp/8/3N4/8/8/1PP2PPP/4R1K1 w - - 0 1", listOf("d5e7", "g8h8", "e1e8")),
        TacticalPuzzle("p17", "Damiano's Queen Sac", "Sacrifice", 1600,
            "5rk1/5p1p/5Bp1/8/8/8/5PPP/3Q2K1 w - - 0 1", listOf("d1d8", "f8d8", "f6d8")),
        TacticalPuzzle("p18", "Deflection on e8", "Deflection", 1450,
            "3rr1k1/5ppp/8/8/8/8/5PPP/3RR1K1 w - - 0 1", listOf("e1e8", "d8e8", "d1d8")),
        TacticalPuzzle("p19", "Rook Lift Mate in 2", "Mate in 2", 1400,
            "6k1/5p1p/6p1/8/8/7Q/5PPP/4R1K1 w - - 0 1", listOf("e1e8", "g8g7", "h3c3")),
        TacticalPuzzle("p20", "Greek Gift Sacrifice", "Brilliant Sacrifice", 1650,
            "r1bq1rk1/pppn1ppp/4pn2/3p4/2PP4/2NBPN2/PP3PPP/R1BQK2R w KQ - 0 7", listOf("d3h7", "g8h7", "f3g5")),

        // Endgames & Promotions
        TacticalPuzzle("p21", "Promotion Breakthrough", "Endgame", 1250,
            "8/5P1k/8/8/8/8/6PP/6K1 w - - 0 1", listOf("f7f8q")),
        TacticalPuzzle("p22", "Underpromotion Knight Fork", "Underpromotion", 1750,
            "3q2k1/4P3/8/8/8/8/6PP/6K1 w - - 0 1", listOf("e7d8q")),
        TacticalPuzzle("p23", "King Opposition Push", "Endgame", 1300,
            "4k3/8/4K3/4P3/8/8/8/8 w - - 0 1", listOf("e6d6")),
        TacticalPuzzle("p24", "Clearance Check", "Tactic", 1450,
            "2r3k1/5ppp/8/3N4/8/8/5PPP/2R3K1 w - - 0 1", listOf("c1c8"))
    )

    fun loadAllPuzzles(context: Context): List<TacticalPuzzle> {
        val out = ArrayList<TacticalPuzzle>(BUILTIN_PUZZLES.size + 16)
        // Add user's own mistakes from GameVault first as high-value personalized puzzles!
        val games = GameVault.loadAll(context)
        var idx = 1
        for (g in games) {
            for (m in g.mistakes) {
                if (m.fenBefore.isNotBlank() && m.bestUci.length >= 4) {
                    out.add(
                        TacticalPuzzle(
                            id = "mist_${g.id}_${m.plyIndex}",
                            title = "Your Game Mistake #${idx++}",
                            theme = g.openingName.ifBlank { "Your Match" },
                            rating = 1400,
                            fen = m.fenBefore,
                            solutionUci = listOf(m.bestUci)
                        )
                    )
                }
            }
        }
        out.addAll(BUILTIN_PUZZLES)
        return out
    }

    fun getPuzzleElo(context: Context): Int =
        context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PUZZLE_ELO, 1200)

    fun getStreak(context: Context): Int =
        context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PUZZLE_STREAK, 0)

    fun getSolvedCount(context: Context): Int =
        context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PUZZLE_SOLVED, 0)

    fun getRushBest(context: Context): Int =
        context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_RUSH_BEST, 0)

    fun recordResult(context: Context, solved: Boolean, puzzleRating: Int): Int {
        val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val cur = prefs.getInt(KEY_PUZZLE_ELO, 1200)
        val delta = if (solved) {
            ((puzzleRating - cur) / 35 + 16).coerceIn(8, 32)
        } else {
            -((cur - puzzleRating) / 35 + 14).coerceIn(8, 28)
        }
        val next = (cur + delta).coerceIn(400, 3000)
        val nextStreak = if (solved) prefs.getInt(KEY_PUZZLE_STREAK, 0) + 1 else 0
        val nextSolved = if (solved) prefs.getInt(KEY_PUZZLE_SOLVED, 0) + 1 else prefs.getInt(KEY_PUZZLE_SOLVED, 0)
        prefs.edit()
            .putInt(KEY_PUZZLE_ELO, next)
            .putInt(KEY_PUZZLE_STREAK, nextStreak)
            .putInt(KEY_PUZZLE_SOLVED, nextSolved)
            .apply()
        return delta
    }

    fun updateRushBest(context: Context, score: Int) {
        val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        if (score > prefs.getInt(KEY_RUSH_BEST, 0)) {
            prefs.edit().putInt(KEY_RUSH_BEST, score).apply()
        }
    }
}
