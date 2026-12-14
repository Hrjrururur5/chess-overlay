package com.chessvision.overlay

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random

enum class PlayerPersona(val label: String, val shortTag: String) {
    MAX("Stockfish Max", "MAX"),
    MAGNUS("Magnus", "MAG"),
    TAL("Mikhail Tal", "TAL"),
    HIKARU("Hikaru", "HIK"),
    HUMAN("Humanized", "HUM")
}

data class CandidateMove(
    val uci: String,
    val evalCp: Int?,
    val mateIn: Int?,
    val depth: Int
) {
    fun scoreCp(): Int = when {
        mateIn != null -> if (mateIn > 0) 10000 - mateIn * 10 else -10000 - mateIn * 10
        evalCp != null -> evalCp
        else -> 0
    }
}

data class EngineResult(
    val bestMove: String,
    val secondMove: String?,
    val ponder: String?,
    val evalCp: Int?,
    val mateIn: Int?,
    val depth: Int
) {
    fun formatEval(): String = when {
        mateIn != null -> if (mateIn > 0) "M$mateIn" else "-M${-mateIn}"
        evalCp != null -> {
            val pawns = evalCp / 100.0
            if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns)
        }
        else -> "--"
    }

    fun whiteAdvantageFraction(sideToMove: Char): Float {
        val sign = if (sideToMove == 'w') 1 else -1
        mateIn?.let { m ->
            val whiteMate = m * sign
            return if (whiteMate > 0) 0.98f else 0.02f
        }
        val cp = (evalCp ?: 0) * sign
        val prob = 1.0 / (1.0 + exp(-cp / 320.0))
        return prob.toFloat().coerceIn(0.03f, 0.97f)
    }
}

class StockfishEngine(private val context: Context) {

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private val mutex = Mutex()

    @Volatile var persona: PlayerPersona = PlayerPersona.MAX
    @Volatile var humanElo: Int = 1500
    private var appliedPersona: PlayerPersona? = null
    private var appliedElo: Int = 1500

    suspend fun start(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (process?.isAlive == true) return@withLock true
            startUnlocked()
        }
    }

    suspend fun analyze(fen: String, moveTimeMs: Long = 800L): EngineResult? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (process?.isAlive != true && !startUnlocked()) return@withLock null
                val firstTry = runSearchUnlocked(fen, moveTimeMs)
                if (firstTry != null) return@withLock firstTry

                stopInternal()
                if (!startUnlocked()) return@withLock null
                runSearchUnlocked(fen, moveTimeMs)
            }
        }

    private fun syncStrengthOptionsUnlocked() {
        val p = persona
        val clampedElo = humanElo.coerceIn(1320, 3190)
        if (p != appliedPersona || (p == PlayerPersona.HUMAN && clampedElo != appliedElo)) {
            when (p) {
                PlayerPersona.MAX -> {
                    sendCommand("setoption name UCI_LimitStrength value false")
                    sendCommand("setoption name Skill Level value 20")
                    sendCommand("setoption name HumanStyle value Off")
                    sendCommand("setoption name Contempt value 0")
                    sendCommand("setoption name HumanMargin value 0")
                    sendCommand("setoption name HumanRandomness value 0")
                }
                PlayerPersona.MAGNUS -> {
                    sendCommand("setoption name UCI_LimitStrength value false")
                    sendCommand("setoption name Skill Level value 20")
                    sendCommand("setoption name HumanStyle value Magnus")
                    sendCommand("setoption name Contempt value 24")
                    sendCommand("setoption name HumanMargin value 20")
                    sendCommand("setoption name HumanRandomness value 18")
                }
                PlayerPersona.TAL -> {
                    sendCommand("setoption name UCI_LimitStrength value false")
                    sendCommand("setoption name Skill Level value 20")
                    sendCommand("setoption name HumanStyle value Tal")
                    sendCommand("setoption name Contempt value 32")
                    sendCommand("setoption name HumanMargin value 28")
                    sendCommand("setoption name HumanRandomness value 22")
                }
                PlayerPersona.HIKARU -> {
                    sendCommand("setoption name UCI_LimitStrength value false")
                    sendCommand("setoption name Skill Level value 20")
                    sendCommand("setoption name HumanStyle value Hikaru")
                    sendCommand("setoption name Contempt value 20")
                    sendCommand("setoption name HumanMargin value 24")
                    sendCommand("setoption name HumanRandomness value 24")
                }
                PlayerPersona.HUMAN -> {
                    sendCommand("setoption name UCI_LimitStrength value true")
                    sendCommand("setoption name UCI_Elo value $clampedElo")
                    sendCommand("setoption name HumanStyle value Human")
                    sendCommand("setoption name Contempt value 12")
                    sendCommand("setoption name HumanMargin value 26")
                    sendCommand("setoption name HumanRandomness value 25")
                }
            }
            appliedPersona = p
            appliedElo = clampedElo
        }
    }

    private fun runSearchUnlocked(fen: String, moveTimeMs: Long): EngineResult? {
        return try {
            sendCommand("stop")
            syncStrengthOptionsUnlocked()
            sendCommand("isready")
            if (!waitForToken("readyok", 1500)) return null

            sendCommand("position fen $fen")
            sendCommand("go movetime $moveTimeMs")

            val pvMap = LinkedHashMap<Int, CandidateMove>()
            val r = reader ?: return null
            val deadline = System.currentTimeMillis() + moveTimeMs + 3000L

            while (System.currentTimeMillis() < deadline) {
                val line = r.readLine() ?: break
                if (line.startsWith("info ") && line.contains(" score ") && line.contains(" pv ")) {
                    val tokens = line.split(" ")
                    val mpvIdx = tokens.indexOf("multipv")
                    val mpv = if (mpvIdx != -1 && mpvIdx + 1 < tokens.size) {
                        tokens[mpvIdx + 1].toIntOrNull() ?: 1
                    } else 1

                    val depthIdx = tokens.indexOf("depth")
                    val depth = if (depthIdx != -1 && depthIdx + 1 < tokens.size) {
                        tokens[depthIdx + 1].toIntOrNull() ?: 0
                    } else 0

                    var cp: Int? = null
                    var mate: Int? = null
                    val scoreIdx = tokens.indexOf("score")
                    if (scoreIdx != -1 && scoreIdx + 2 < tokens.size) {
                        when (tokens[scoreIdx + 1]) {
                            "cp" -> cp = tokens[scoreIdx + 2].toIntOrNull()
                            "mate" -> mate = tokens[scoreIdx + 2].toIntOrNull()
                        }
                    }

                    val pvIdx = tokens.indexOf("pv")
                    val move = if (pvIdx != -1 && pvIdx + 1 < tokens.size) tokens[pvIdx + 1] else null
                    if (move != null && move.length >= 4) {
                        pvMap[mpv] = CandidateMove(move, cp, mate, depth)
                    }
                } else if (line.startsWith("bestmove ")) {
                    val parts = line.split(" ")
                    val rawBest = parts.getOrNull(1) ?: return null
                    if (rawBest == "(none)" || rawBest.length < 4) return null
                    val ponder = if (parts.getOrNull(2) == "ponder") parts.getOrNull(3) else null

                    val candidates = pvMap.entries.sortedBy { it.key }.map { it.value }
                    if (candidates.isEmpty()) {
                        return EngineResult(rawBest, null, ponder, null, null, 0)
                    }

                    // MagnusStockfish already runs native C++ HumanStyle move selection at root
                    val chosen = candidates.firstOrNull { it.uci == rawBest }
                        ?: selectMoveByPersona(candidates, fen)
                    val alt = candidates.firstOrNull { it.uci != chosen.uci }?.uci
                    return EngineResult(
                        bestMove = chosen.uci,
                        secondMove = alt,
                        ponder = ponder,
                        evalCp = chosen.evalCp,
                        mateIn = chosen.mateIn,
                        depth = chosen.depth
                    )
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun selectMoveByPersona(candidates: List<CandidateMove>, fen: String): CandidateMove {
        val top = candidates.first()
        if (candidates.size == 1 || persona == PlayerPersona.MAX) return top
        // Always play forced mates
        if (top.mateIn != null && top.mateIn > 0) return top

        val topScore = top.scoreCp()
        val isWhite = fen.split(" ").getOrNull(1) != "b"

        return when (persona) {
            PlayerPersona.MAX -> top

            PlayerPersona.TAL -> {
                // Aggressive/tactical: prefer forward pushes & dynamic moves within 50cp of best
                val pool = candidates.filter { topScore - it.scoreCp() <= 50 }
                pool.maxByOrNull { cand ->
                    val fromRank = cand.uci[1] - '1'
                    val toRank = cand.uci[3] - '1'
                    val advance = if (isWhite) (toRank - fromRank) else (fromRank - toRank)
                    val centerBonus = if (cand.uci[2] in 'c'..'f' && cand.uci[3] in '3'..'6') 12 else 0
                    val targetBonus = if (isWhite && toRank >= 5 || !isWhite && toRank <= 2) 18 else 0
                    cand.scoreCp() + advance * 9 + centerBonus + targetBonus
                } ?: top
            }

            PlayerPersona.MAGNUS -> {
                // Universal/positional: tight 18cp tolerance, subtle central/solid preference
                val pool = candidates.filter { topScore - it.scoreCp() <= 18 }
                if (pool.size <= 1) top else pool[Random.nextInt(pool.size)]
            }

            PlayerPersona.HIKARU -> {
                // Practical blitz: 28cp tolerance with quick varied practical choices
                val pool = candidates.filter { topScore - it.scoreCp() <= 28 }
                if (pool.size <= 1) top else pool[Random.nextInt(pool.size)]
            }

            PlayerPersona.HUMAN -> {
                // Softmax temperature sampling scaled to humanElo (lower Elo = wider variety)
                val temp = when {
                    humanElo <= 1000 -> 140.0
                    humanElo <= 1400 -> 90.0
                    humanElo <= 1800 -> 55.0
                    humanElo <= 2200 -> 30.0
                    else -> 16.0
                }
                val weights = candidates.map { c ->
                    val diff = (c.scoreCp() - topScore).coerceAtLeast(-250)
                    exp(diff / temp)
                }
                val sum = weights.sum()
                var r = Random.nextDouble() * sum
                for (i in candidates.indices) {
                    r -= weights[i]
                    if (r <= 0.0) return candidates[i]
                }
                top
            }
        }
    }

    fun stop() = stopInternal()

    private fun startUnlocked(): Boolean {
        val bin = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
        if (!bin.exists()) return false
        return try {
            val proc = ProcessBuilder(bin.absolutePath).redirectErrorStream(true).start()
            process = proc
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
            reader = BufferedReader(InputStreamReader(proc.inputStream))
            sendCommand("uci")
            if (!waitForToken("uciok", 3000)) { stopInternal(); return false }
            sendCommand("setoption name Threads value 2")
            sendCommand("setoption name Hash value 64")
            sendCommand("setoption name Skill Level value 20")
            sendCommand("setoption name MultiPV value 4")
            appliedPersona = null
            syncStrengthOptionsUnlocked()
            sendCommand("isready")
            if (!waitForToken("readyok", 3000)) { stopInternal(); return false }
            true
        } catch (_: Exception) {
            stopInternal()
            false
        }
    }

    private fun sendCommand(cmd: String) {
        writer?.apply { write(cmd); newLine(); flush() }
    }

    private fun waitForToken(token: String, maxLines: Int): Boolean {
        val r = reader ?: return false
        var count = 0
        while (count++ < maxLines) {
            val line = r.readLine() ?: return false
            if (line.contains(token)) return true
        }
        return false
    }

    private fun stopInternal() {
        runCatching { sendCommand("quit") }
        runCatching { process?.destroy() }
        process = null; writer = null; reader = null
    }
}
