package com.chessvision.overlay

import kotlin.random.Random

/**
 * Dual-purpose human chess opening knowledge base:
 * 1. Opening Name Detector (ECO-style prefix matching over real games)
 * 2. Persona-Tailored Human Opening Repertoire Book (varied human moves 1-8 so openings
 *    feel genuinely human and varied rather than repeating the exact same engine line)
 */
object OpeningBook {

    data class BookMove(
        val uci: String,
        val weight: Int,
        val styles: Set<PlayerPersona> = emptySet() // empty = universal human move
    )

    // ==================== 1. Opening Name Detector ====================
    private val OPENING_LINES: List<Pair<String, String>> = listOf(
        // Sicilian Defense
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4 g8f6 b1c3 a7a6" to "Sicilian Najdorf",
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4 g8f6 b1c3 g7g6" to "Sicilian Dragon",
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4 g8f6 b1c3 b8c6" to "Sicilian Classical",
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4 g8f6 b1c3 e7e6" to "Sicilian Scheveningen",
        "e2e4 c7c5 g1f3 b8c6 d2d4 c5d4 f3d4 e7e5" to "Sicilian Sveshnikov",
        "e2e4 c7c5 g1f3 b8c6 d2d4 c5d4 f3d4 g7g6" to "Accelerated Dragon",
        "e2e4 c7c5 g1f3 e7e6 d2d4 c5d4 f3d4 a7a6" to "Sicilian Kan",
        "e2e4 c7c5 g1f3 e7e6 d2d4 c5d4 f3d4 b8c6" to "Sicilian Taimanov",
        "e2e4 c7c5 g1f3 d7d6 f1b5" to "Sicilian Moscow",
        "e2e4 c7c5 g1f3 b8c6 f1b5" to "Sicilian Rossolimo",
        "e2e4 c7c5 c2c3" to "Sicilian Alapin",
        "e2e4 c7c5 b1c3" to "Closed Sicilian",
        "e2e4 c7c5 d2d4 c5d4 c2c3" to "Smith-Morra Gambit",
        "e2e4 c7c5 f2f4" to "Grand Prix Attack",
        "e2e4 c7c5" to "Sicilian Defense",

        // Open Games (1.e4 e5)
        "e2e4 e7e5 g1f3 b8c6 f1b5 a7a6 f1a4 g8f6 e1g1 f8e7" to "Ruy Lopez Closed",
        "e2e4 e7e5 g1f3 b8c6 f1b5 g8f6" to "Ruy Lopez Berlin",
        "e2e4 e7e5 g1f3 b8c6 f1b5 a7a6" to "Ruy Lopez Morphy",
        "e2e4 e7e5 g1f3 b8c6 f1b5" to "Ruy Lopez",
        "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 b2b4" to "Evans Gambit",
        "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 c2c3" to "Giuoco Piano",
        "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 f3g5" to "Fried Liver / Two Knights",
        "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 d2d3" to "Italian Two Knights",
        "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5" to "Italian Game",
        "e2e4 e7e5 g1f3 b8c6 f1c4" to "Italian Game",
        "e2e4 e7e5 g1f3 b8c6 d2d4 e5d4 f3d4" to "Scotch Game",
        "e2e4 e7e5 g1f3 b8c6 d2d4 e5d4 f1c4" to "Scotch Gambit",
        "e2e4 e7e5 g1f3 b8c6 d2d4" to "Scotch Opening",
        "e2e4 e7e5 g1f3 b8c6 b1c3 g8f6" to "Four Knights Game",
        "e2e4 e7e5 g1f3 g8f6" to "Petrov's Defense",
        "e2e4 e7e5 g1f3 d7d6" to "Philidor Defense",
        "e2e4 e7e5 b1c3 g8f6 f2f4" to "Vienna Gambit",
        "e2e4 e7e5 b1c3" to "Vienna Game",
        "e2e4 e7e5 f2f4" to "King's Gambit",
        "e2e4 e7e5 f1c4" to "Bishop's Opening",
        "e2e4 e7e5" to "Open Game",

        // French, Caro-Kann, Scandinavian, Pirc, Alekhine
        "e2e4 e7e6 d2d4 d7d5 b1c3 f8b4" to "French Winawer",
        "e2e4 e7e6 d2d4 d7d5 b1d2" to "French Tarrasch",
        "e2e4 e7e6 d2d4 d7d5 e4e5" to "French Advance",
        "e2e4 e7e6 d2d4 d7d5 e4d5" to "French Exchange",
        "e2e4 e7e6" to "French Defense",
        "e2e4 c7c6 d2d4 d7d5 e4e5" to "Caro-Kann Advance",
        "e2e4 c7c6 d2d4 d7d5 b1c3" to "Caro-Kann Classical",
        "e2e4 c7c6 d2d4 d7d5 e4d5 c6d5 c2c4" to "Caro-Kann Panov",
        "e2e4 c7c6" to "Caro-Kann Defense",
        "e2e4 d7d5 e4d5 d8d5" to "Scandinavian Defense",
        "e2e4 d7d5" to "Scandinavian Defense",
        "e2e4 d7d6 d2d4 g8f6 b1c3 g7g6" to "Pirc Defense",
        "e2e4 g7g6" to "Modern Defense",
        "e2e4 g8f6" to "Alekhine's Defense",

        // 1.d4 Systems
        "d2d4 d7d5 c2c4 e7e6 b1c3 g8f6" to "Queen's Gambit Declined",
        "d2d4 d7d5 c2c4 e7e6" to "Queen's Gambit Declined",
        "d2d4 d7d5 c2c4 d5c4" to "Queen's Gambit Accepted",
        "d2d4 d7d5 c2c4 c7c6 g1f3 g8f6 b1c3 e7e6" to "Semi-Slav Defense",
        "d2d4 d7d5 c2c4 c7c6" to "Slav Defense",
        "d2d4 d7d5 c2c4" to "Queen's Gambit",
        "d2d4 d7d5 c1f4" to "London System",
        "d2d4 g8f6 c1f4" to "London System",
        "d2d4 d7d5 g1f3 g8f6 c1f4" to "London System",
        "d2d4 g8f6 c2c4 g7g6 b1c3 d7d5" to "Grünfeld Defense",
        "d2d4 g8f6 c2c4 g7g6 b1c3 f8g7 e2e4 d7d6" to "King's Indian Defense",
        "d2d4 g8f6 c2c4 g7g6" to "King's Indian Defense",
        "d2d4 g8f6 c2c4 e7e6 b1c3 f8b4" to "Nimzo-Indian Defense",
        "d2d4 g8f6 c2c4 e7e6 g1f3 b7b6" to "Queen's Indian Defense",
        "d2d4 g8f6 c2c4 e7e6 g2g3" to "Catalan Opening",
        "d2d4 g8f6 c2c4 c7c5 d4d5" to "Benoni Defense",
        "d2d4 g8f6 c1g5" to "Trompowsky Attack",
        "d2d4 f7f5" to "Dutch Defense",
        "d2d4 d7d5 b1c3 g8f6 c1f4" to "Jobava London",
        "d2d4" to "Queen's Pawn Opening",

        // Flank Openings
        "c2c4 e7e5" to "English Reversed Sicilian",
        "c2c4 c7c5" to "English Symmetrical",
        "c2c4" to "English Opening",
        "g1f3 d7d5 c2c4" to "Réti Opening",
        "g1f3 d7d5 g2g3" to "King's Indian Attack",
        "g1f3" to "Réti / Zukertort",
        "b2b3" to "Nimzo-Larsen Attack",
        "f2f4" to "Bird's Opening",
        "e2e4" to "King's Pawn Opening"
    ).sortedByDescending { it.first.length }

    fun detectOpeningName(initialFen: String, movesUci: List<String>): String {
        if (initialFen.trim() != ChessRules.START_FEN || movesUci.isEmpty()) return ""
        val joined = movesUci.take(14).joinToString(" ")
        for ((prefix, name) in OPENING_LINES) {
            if (joined == prefix || joined.startsWith("$prefix ")) {
                return name
            }
        }
        return ""
    }

    // ==================== 2. Persona-Tailored Human Opening Book ====================
    // Key = space-separated UCI moves from standard startpos
    private val BOOK: Map<String, List<BookMove>> = mapOf(
        // Move 1 (White)
        "" to listOf(
            BookMove("e2e4", 46, setOf(PlayerPersona.FISCHER, PlayerPersona.TAL, PlayerPersona.GAMBIT, PlayerPersona.KASPAROV, PlayerPersona.HUMAN)),
            BookMove("d2d4", 34, setOf(PlayerPersona.MAGNUS, PlayerPersona.KARPOV, PlayerPersona.KASPAROV, PlayerPersona.HUMAN)),
            BookMove("c2c4", 12, setOf(PlayerPersona.MAGNUS, PlayerPersona.KARPOV, PlayerPersona.HIKARU)),
            BookMove("g1f3", 10, setOf(PlayerPersona.HIKARU, PlayerPersona.MAGNUS, PlayerPersona.KARPOV))
        ),

        // 1.e4 replies (Black)
        "e2e4" to listOf(
            BookMove("c7c5", 38, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.TAL, PlayerPersona.MAGNUS, PlayerPersona.GAMBIT)),
            BookMove("e7e5", 34, setOf(PlayerPersona.MAGNUS, PlayerPersona.KARPOV, PlayerPersona.HIKARU, PlayerPersona.HUMAN)),
            BookMove("c7c6", 15, setOf(PlayerPersona.KARPOV, PlayerPersona.HUMAN, PlayerPersona.HIKARU)),
            BookMove("e7e6", 13, setOf(PlayerPersona.HUMAN, PlayerPersona.TAL))
        ),

        // 1.d4 replies (Black)
        "d2d4" to listOf(
            BookMove("g8f6", 44, setOf(PlayerPersona.KASPAROV, PlayerPersona.FISCHER, PlayerPersona.TAL, PlayerPersona.MAGNUS, PlayerPersona.HIKARU)),
            BookMove("d7d5", 40, setOf(PlayerPersona.KARPOV, PlayerPersona.MAGNUS, PlayerPersona.HUMAN)),
            BookMove("e7e6", 10, setOf(PlayerPersona.HUMAN)),
            BookMove("f7f5", 8, setOf(PlayerPersona.GAMBIT, PlayerPersona.TAL))
        ),

        // 1.c4 replies
        "c2c4" to listOf(
            BookMove("e7e5", 38, setOf(PlayerPersona.TAL, PlayerPersona.KASPAROV, PlayerPersona.HUMAN)),
            BookMove("g8f6", 34, setOf(PlayerPersona.MAGNUS, PlayerPersona.KARPOV, PlayerPersona.HIKARU)),
            BookMove("c7c5", 22, setOf(PlayerPersona.KARPOV, PlayerPersona.MAGNUS))
        ),

        // 1.Nf3 replies
        "g1f3" to listOf(
            BookMove("d7d5", 45),
            BookMove("g8f6", 38),
            BookMove("c7c5", 18)
        ),

        // 1.e4 e5 (White)
        "e2e4 e7e5" to listOf(
            BookMove("g1f3", 62, setOf(PlayerPersona.MAGNUS, PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.KARPOV, PlayerPersona.HUMAN)),
            BookMove("b1c3", 16, setOf(PlayerPersona.HIKARU, PlayerPersona.GAMBIT, PlayerPersona.HUMAN)),
            BookMove("f2f4", 14, setOf(PlayerPersona.GAMBIT, PlayerPersona.TAL)),
            BookMove("f1c4", 10, setOf(PlayerPersona.HUMAN, PlayerPersona.HIKARU))
        ),
        "e2e4 e7e5 g1f3" to listOf(
            BookMove("b8c6", 72),
            BookMove("g8f6", 20, setOf(PlayerPersona.KARPOV, PlayerPersona.MAGNUS)),
            BookMove("d7d6", 8, setOf(PlayerPersona.HUMAN))
        ),
        "e2e4 e7e5 g1f3 b8c6" to listOf(
            BookMove("f1c4", 40, setOf(PlayerPersona.MAGNUS, PlayerPersona.HUMAN, PlayerPersona.HIKARU, PlayerPersona.GAMBIT)),
            BookMove("f1b5", 38, setOf(PlayerPersona.FISCHER, PlayerPersona.KARPOV, PlayerPersona.KASPAROV, PlayerPersona.MAGNUS)),
            BookMove("d2d4", 18, setOf(PlayerPersona.KASPAROV, PlayerPersona.TAL, PlayerPersona.GAMBIT))
        ),
        "e2e4 e7e5 g1f3 b8c6 f1c4" to listOf(
            BookMove("f8c5", 52),
            BookMove("g8f6", 44)
        ),
        "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5" to listOf(
            BookMove("c2c3", 45, setOf(PlayerPersona.MAGNUS, PlayerPersona.KARPOV, PlayerPersona.HUMAN)),
            BookMove("d2d3", 30, setOf(PlayerPersona.MAGNUS, PlayerPersona.HIKARU)),
            BookMove("b2b4", 18, setOf(PlayerPersona.GAMBIT, PlayerPersona.TAL, PlayerPersona.KASPAROV)),
            BookMove("e1g1", 15, setOf(PlayerPersona.HUMAN))
        ),
        "e2e4 e7e5 g1f3 b8c6 f1b5" to listOf(
            BookMove("a7a6", 62, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.KARPOV, PlayerPersona.HUMAN)),
            BookMove("g8f6", 32, setOf(PlayerPersona.MAGNUS, PlayerPersona.HIKARU))
        ),
        "e2e4 e7e5 g1f3 b8c6 f1b5 a7a6" to listOf(
            BookMove("b5a4", 78),
            BookMove("b5c6", 22, setOf(PlayerPersona.FISCHER, PlayerPersona.HUMAN))
        ),

        // 1.e4 c5 Sicilian (White)
        "e2e4 c7c5" to listOf(
            BookMove("g1f3", 64, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.TAL, PlayerPersona.MAGNUS)),
            BookMove("b1c3", 16, setOf(PlayerPersona.HIKARU, PlayerPersona.HUMAN)),
            BookMove("c2c3", 14, setOf(PlayerPersona.KARPOV, PlayerPersona.HUMAN)),
            BookMove("d2d4", 12, setOf(PlayerPersona.GAMBIT, PlayerPersona.TAL))
        ),
        "e2e4 c7c5 g1f3" to listOf(
            BookMove("d7d6", 44, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.TAL)),
            BookMove("b8c6", 34, setOf(PlayerPersona.MAGNUS, PlayerPersona.HIKARU, PlayerPersona.HUMAN)),
            BookMove("e7e6", 22, setOf(PlayerPersona.KARPOV, PlayerPersona.HUMAN))
        ),
        "e2e4 c7c5 g1f3 d7d6" to listOf(
            BookMove("d2d4", 76),
            BookMove("f1b5", 24, setOf(PlayerPersona.MAGNUS, PlayerPersona.KARPOV))
        ),
        "e2e4 c7c5 g1f3 d7d6 d2d4" to listOf(BookMove("c5d4", 95)),
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4" to listOf(BookMove("f3d4", 95)),
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4" to listOf(BookMove("g8f6", 95)),
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4 g8f6" to listOf(BookMove("b1c3", 92)),
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4 g8f6 b1c3" to listOf(
            BookMove("a7a6", 48, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.MAGNUS)),
            BookMove("g7g6", 28, setOf(PlayerPersona.TAL, PlayerPersona.GAMBIT, PlayerPersona.HIKARU)),
            BookMove("b8c6", 24, setOf(PlayerPersona.HUMAN, PlayerPersona.KARPOV))
        ),

        // 1.e4 c6 Caro-Kann & 1.e4 e6 French
        "e2e4 c7c6" to listOf(BookMove("d2d4", 82), BookMove("b1c3", 18)),
        "e2e4 c7c6 d2d4" to listOf(BookMove("d7d5", 95)),
        "e2e4 c7c6 d2d4 d7d5" to listOf(
            BookMove("e4e5", 38, setOf(PlayerPersona.TAL, PlayerPersona.MAGNUS, PlayerPersona.HUMAN)),
            BookMove("b1c3", 36, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV)),
            BookMove("e4d5", 20, setOf(PlayerPersona.KARPOV, PlayerPersona.HUMAN))
        ),
        "e2e4 e7e6" to listOf(BookMove("d2d4", 88), BookMove("g1f3", 12)),
        "e2e4 e7e6 d2d4" to listOf(BookMove("d7d5", 95)),
        "e2e4 e7e6 d2d4 d7d5" to listOf(
            BookMove("b1c3", 40, setOf(PlayerPersona.FISCHER, PlayerPersona.TAL, PlayerPersona.KASPAROV)),
            BookMove("b1d2", 30, setOf(PlayerPersona.KARPOV, PlayerPersona.MAGNUS)),
            BookMove("e4e5", 30, setOf(PlayerPersona.HUMAN, PlayerPersona.GAMBIT))
        ),

        // 1.d4 d5 & 1.d4 Nf6
        "d2d4 d7d5" to listOf(
            BookMove("c2c4", 66, setOf(PlayerPersona.KASPAROV, PlayerPersona.KARPOV, PlayerPersona.MAGNUS, PlayerPersona.FISCHER)),
            BookMove("c1f4", 26, setOf(PlayerPersona.MAGNUS, PlayerPersona.HIKARU, PlayerPersona.HUMAN)),
            BookMove("g1f3", 14, setOf(PlayerPersona.HUMAN))
        ),
        "d2d4 d7d5 c2c4" to listOf(
            BookMove("e7e6", 52, setOf(PlayerPersona.KARPOV, PlayerPersona.MAGNUS, PlayerPersona.HUMAN)),
            BookMove("c7c6", 34, setOf(PlayerPersona.MAGNUS, PlayerPersona.HIKARU, PlayerPersona.HUMAN)),
            BookMove("d5c4", 14, setOf(PlayerPersona.TAL, PlayerPersona.GAMBIT))
        ),
        "d2d4 g8f6" to listOf(
            BookMove("c2c4", 68, setOf(PlayerPersona.KASPAROV, PlayerPersona.KARPOV, PlayerPersona.MAGNUS)),
            BookMove("c1f4", 22, setOf(PlayerPersona.MAGNUS, PlayerPersona.HUMAN, PlayerPersona.HIKARU)),
            BookMove("g1f3", 15, setOf(PlayerPersona.HUMAN))
        ),
        "d2d4 g8f6 c2c4" to listOf(
            BookMove("e7e6", 52, setOf(PlayerPersona.KARPOV, PlayerPersona.MAGNUS, PlayerPersona.HUMAN)),
            BookMove("g7g6", 44, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.TAL, PlayerPersona.GAMBIT))
        ),
        "d2d4 g8f6 c2c4 g7g6" to listOf(
            BookMove("b1c3", 82),
            BookMove("g1f3", 18)
        ),
        "d2d4 g8f6 c2c4 g7g6 b1c3" to listOf(
            BookMove("f8g7", 62, setOf(PlayerPersona.FISCHER, PlayerPersona.KASPAROV, PlayerPersona.TAL, PlayerPersona.HUMAN)),
            BookMove("d7d5", 38, setOf(PlayerPersona.KASPAROV, PlayerPersona.MAGNUS, PlayerPersona.HIKARU))
        ),
        "d2d4 g8f6 c2c4 e7e6" to listOf(
            BookMove("b1c3", 48),
            BookMove("g1f3", 40),
            BookMove("g2g3", 16, setOf(PlayerPersona.MAGNUS, PlayerPersona.KARPOV))
        )
    )

    /**
     * Picks a varied, legal human opening book move tailored to [persona].
     * Returns null once out of book or when playing from a custom FEN.
     */
    fun pickBookMove(state: BoardState, persona: PlayerPersona): String? {
        if (persona == PlayerPersona.MAX) return null
        if (state.initialFen.trim() != ChessRules.START_FEN) return null
        if (state.moveHistory.size > 12) return null

        val key = state.moveHistory.joinToString(" ")
        val entries = BOOK[key] ?: return null
        val legalUcis = ChessRules.generateLegalMoves(state).map { it.uci }.toSet()
        val valid = entries.filter { it.uci in legalUcis }
        if (valid.isEmpty()) return null

        // Boost weights for moves matching the chosen GM persona's repertoire
        val weighted = valid.map { entry ->
            val mult = when {
                entry.styles.isEmpty() -> 1.0
                persona in entry.styles -> 2.4
                else -> 0.55
            }
            entry.uci to (entry.weight * mult).coerceAtLeast(1.0)
        }

        val total = weighted.sumOf { it.second }
        var r = Random.nextDouble() * total
        for ((uci, w) in weighted) {
            r -= w
            if (r <= 0.0) return uci
        }
        return weighted.first().first
    }
}
