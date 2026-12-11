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

    /**
     * Converts Stockfish's side-to-move score into White's advantage fraction in [0.02f, 0.98f]
     * for the vertical eval bar.
     */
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

                // Auto-restart once if engine stalled or exited
                stopInternal()
                if (!startUnlocked()) return@withLock null
                runSearchUnlocked(fen, moveTimeMs)
            }
        }

    private fun runSearchUnlocked(fen: String, moveTimeMs: Long): EngineResult? {
        return try {
            sendCommand("stop")
            sendCommand("isready")
            if (!waitForToken("readyok", 1500)) return null

            sendCommand("position fen $fen")
            sendCommand("go movetime $moveTimeMs")

            var lastCp: Int? = null
            var lastMate: Int? = null
            var lastDepth = 0
            var secondMove: String? = null
            val r = reader ?: return null
            val deadline = System.currentTimeMillis() + moveTimeMs + 3000L

            while (System.currentTimeMillis() < deadline) {
                val line = r.readLine() ?: break
                if (line.startsWith("info ") && line.contains(" score ")) {
                    val tokens = line.split(" ")
                    val mpvIdx = tokens.indexOf("multipv")
                    val mpv = if (mpvIdx != -1 && mpvIdx + 1 < tokens.size) {
                        tokens[mpvIdx + 1].toIntOrNull() ?: 1
                    } else 1

                    if (mpv == 1) {
                        val depthIdx = tokens.indexOf("depth")
                        if (depthIdx != -1 && depthIdx + 1 < tokens.size) {
                            tokens[depthIdx + 1].toIntOrNull()?.let { lastDepth = it }
                        }
                        val scoreIdx = tokens.indexOf("score")
                        if (scoreIdx != -1 && scoreIdx + 2 < tokens.size) {
                            when (tokens[scoreIdx + 1]) {
                                "cp" -> { lastCp = tokens[scoreIdx + 2].toIntOrNull(); lastMate = null }
                                "mate" -> { lastMate = tokens[scoreIdx + 2].toIntOrNull(); lastCp = null }
                            }
                        }
                    } else if (mpv == 2) {
                        val pvIdx = tokens.indexOf("pv")
                        if (pvIdx != -1 && pvIdx + 1 < tokens.size) {
                            val cand = tokens[pvIdx + 1]
                            if (cand.length >= 4) secondMove = cand
                        }
                    }
                } else if (line.startsWith("bestmove ")) {
                    val parts = line.split(" ")
                    val best = parts.getOrNull(1) ?: return null
                    if (best == "(none)" || best.length < 4) return null
                    val ponder = if (parts.getOrNull(2) == "ponder") parts.getOrNull(3) else null
                    val alt = secondMove?.takeIf { it != best }
                    return EngineResult(best, alt, ponder, lastCp, lastMate, lastDepth)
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
            sendCommand("setoption name MultiPV value 2")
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
