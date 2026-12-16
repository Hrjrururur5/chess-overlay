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
import kotlin.math.exp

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
    val depth: Int,
    val cpl: Int = 0,
    val qualityTag: String = ""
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

    @Volatile var persona: PlayerPersona = PlayerPersona.MAGNUS
    @Volatile var humanElo: Int = 1550
    @Volatile var targetAccuracy: Int = 86
    @Volatile private var pendingNewGame: Boolean = false

    val governor = AccuracyGovernor()

    private var lastAppliedParams: DynamicHumanParams? = null
    private var lastAppliedMultiPv: Int = -1

    fun resetGameSession() {
        governor.resetGame()
        pendingNewGame = true
    }

    suspend fun start(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (process?.isAlive == true) return@withLock true
            startUnlocked()
        }
    }

    suspend fun analyze(
        positionCmd: String,
        fen: String,
        moveTimeMs: Long = 800L
    ): EngineResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (process?.isAlive != true && !startUnlocked()) return@withLock null
            val firstTry = runSearchUnlocked(positionCmd, fen, moveTimeMs)
            if (firstTry != null) return@withLock firstTry

            stopInternal()
            if (!startUnlocked()) return@withLock null
            runSearchUnlocked(positionCmd, fen, moveTimeMs)
        }
    }

    private fun syncDynamicOptionsUnlocked(): DynamicHumanParams {
        val params = governor.computeParams(persona, targetAccuracy, humanElo)
        val desiredMultiPv = when {
            params.styleName == "Off" || params.accuracy >= 100 -> 4
            params.accuracy <= 78 -> 16
            params.accuracy <= 88 -> 12
            else -> 8
        }

        if (params != lastAppliedParams) {
            sendCommand("setoption name UCI_LimitStrength value false")
            sendCommand("setoption name Skill Level value 20")
            sendCommand("setoption name HumanStyle value ${params.styleName}")
            sendCommand("setoption name Contempt value ${params.contempt}")
            sendCommand("setoption name HumanAccuracy value ${params.accuracy}")
            sendCommand("setoption name HumanImperfection value ${params.imperfection}")
            sendCommand("setoption name HumanMargin value ${params.marginCp}")
            sendCommand("setoption name HumanRandomness value ${params.randomness}")
            lastAppliedParams = params
        }

        if (desiredMultiPv != lastAppliedMultiPv) {
            sendCommand("setoption name MultiPV value $desiredMultiPv")
            lastAppliedMultiPv = desiredMultiPv
        }
        return params
    }

    private fun runSearchUnlocked(
        positionCmd: String,
        fen: String,
        moveTimeMs: Long
    ): EngineResult? {
        return try {
            sendCommand("stop")
            if (pendingNewGame) {
                sendCommand("ucinewgame")
                pendingNewGame = false
            }
            val params = syncDynamicOptionsUnlocked()
            sendCommand("isready")
            if (!waitForToken("readyok", 1500)) return null

            // Prefer full game history (enables real ply, en passant, castling & 3-fold repetition)
            sendCommand(if (positionCmd.startsWith("position ")) positionCmd else "position fen $fen")
            sendCommand("go movetime $moveTimeMs")

            val pvMap = LinkedHashMap<Int, CandidateMove>()
            val r = reader ?: return null
            val deadline = System.currentTimeMillis() + moveTimeMs + 3500L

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

                    val topCand = candidates.first()
                    val chosen = candidates.firstOrNull { it.uci == rawBest } ?: topCand
                    val alt = candidates.firstOrNull { it.uci != chosen.uci }?.uci

                    val cpl = (topCand.scoreCp() - chosen.scoreCp()).coerceAtLeast(0)
                    val qualityTag = if (params.styleName != "Off" && params.accuracy < 100) {
                        governor.recordSuggestion(topCand.scoreCp(), chosen.scoreCp())
                        governor.lastMoveQualityTag
                    } else {
                        "Best"
                    }

                    return EngineResult(
                        bestMove = chosen.uci,
                        secondMove = alt,
                        ponder = ponder,
                        evalCp = chosen.evalCp,
                        mateIn = chosen.mateIn,
                        depth = chosen.depth,
                        cpl = cpl,
                        qualityTag = qualityTag
                    )
                }
            }
            null
        } catch (_: Exception) {
            null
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
            lastAppliedParams = null
            lastAppliedMultiPv = -1
            syncDynamicOptionsUnlocked()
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
