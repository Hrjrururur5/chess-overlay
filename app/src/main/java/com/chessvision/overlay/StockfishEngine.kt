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

data class EngineResult(
    val bestMove: String,
    val ponder: String?,
    val evalCp: Int?,
    val mateIn: Int?
) {
    fun formatEval(): String = when {
        mateIn != null -> if (mateIn > 0) "M$mateIn" else "-M${-mateIn}"
        evalCp != null -> {
            val pawns = evalCp / 100.0
            if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns)
        }
        else -> "--"
    }
}

class StockfishEngine(private val context: Context) {

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private val mutex = Mutex()

    suspend fun start(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (process != null) return@withLock true
            startUnlocked()
        }
    }

    suspend fun analyze(fen: String, moveTimeMs: Long = 800L): EngineResult? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (process == null && !startUnlocked()) return@withLock null
                try {
                    sendCommand("stop")
                    sendCommand("position fen $fen")
                    sendCommand("go movetime $moveTimeMs")

                    var lastCp: Int? = null
                    var lastMate: Int? = null
                    val r = reader ?: return@withLock null

                    while (true) {
                        val line = r.readLine() ?: break
                        if (line.startsWith("info ") && line.contains(" score ")) {
                            val tokens = line.split(" ")
                            val scoreIdx = tokens.indexOf("score")
                            if (scoreIdx != -1 && scoreIdx + 2 < tokens.size) {
                                when (tokens[scoreIdx + 1]) {
                                    "cp" -> { lastCp = tokens[scoreIdx + 2].toIntOrNull(); lastMate = null }
                                    "mate" -> { lastMate = tokens[scoreIdx + 2].toIntOrNull(); lastCp = null }
                                }
                            }
                        } else if (line.startsWith("bestmove ")) {
                            val parts = line.split(" ")
                            val best = parts.getOrNull(1) ?: return@withLock null
                            if (best == "(none)") return@withLock null
                            val ponder = if (parts.getOrNull(2) == "ponder") parts.getOrNull(3) else null
                            return@withLock EngineResult(best, ponder, lastCp, lastMate)
                        }
                    }
                    null
                } catch (_: Exception) {
                    null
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
            waitForToken("uciok")
            sendCommand("setoption name Threads value 2")
            sendCommand("setoption name Hash value 64")
            sendCommand("setoption name Skill Level value 20")
            sendCommand("isready")
            waitForToken("readyok")
            true
        } catch (_: Exception) {
            stopInternal()
            false
        }
    }

    private fun sendCommand(cmd: String) {
        writer?.apply { write(cmd); newLine(); flush() }
    }

    private fun waitForToken(token: String) {
        val r = reader ?: return
        while (true) {
            val line = r.readLine() ?: break
            if (line.contains(token)) break
        }
    }

    private fun stopInternal() {
        runCatching { sendCommand("quit") }
        runCatching { process?.destroy() }
        process = null; writer = null; reader = null
    }
}
