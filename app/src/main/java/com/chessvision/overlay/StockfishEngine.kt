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
    FISCHER("Fischer", "FIS"),
    KASPAROV("Kasparov", "KAS"),
    KARPOV("Karpov", "KAR"),
    TAL("Mikhail Tal", "TAL"),
    HIKARU("Hikaru", "HIK"),
    GAMBIT("Gambit", "GAM"),
    HUMAN("Humanized", "HUM")
}

data class CandidateMove(
    val uci: String,
    val evalCp: Int?,
    val mateIn: Int?,
    val depth: Int,
    val pvMoves: List<String> = listOf(uci)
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
    val qualityTag: String = "",
    val pvMoves: List<String> = listOf(bestMove),
    val topEngineMove: String = bestMove,
    val topEngineCp: Int? = evalCp,
    val secondEngineCp: Int? = null,
    val isBookMove: Boolean = false
) {
    fun scoreWhiteCp(sideToMove: Char): Int {
        val raw = when {
            mateIn != null -> if (mateIn > 0) 10000 - mateIn * 10 else -10000 - mateIn * 10
            evalCp != null -> evalCp
            else -> 0
        }
        return if (sideToMove == 'w') raw else -raw
    }

    fun topWhiteCp(sideToMove: Char): Int {
        val raw = topEngineCp ?: when {
            mateIn != null -> if (mateIn > 0) 10000 - mateIn * 10 else -10000 - mateIn * 10
            evalCp != null -> evalCp
            else -> 0
        }
        return if (sideToMove == 'w') raw else -raw
    }

    fun secondWhiteCp(sideToMove: Char): Int? {
        val raw = secondEngineCp ?: return null
        return if (sideToMove == 'w') raw else -raw
    }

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
    @Volatile var targetAccuracy: Int = 94
    @Volatile var useOpeningBook: Boolean = true
    @Volatile private var pendingNewGame: Boolean = false

    val governor = AccuracyGovernor()

    private var lastAppliedParams: DynamicHumanParams? = null
    private var lastAppliedMultiPv: Int = -1
    private var searchInFlight: Boolean = false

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

    /**
     * Full humanized/max analysis with optional live streaming PV progress callback
     * (emits early arrows once depth >= 8 so the HUD feels instant!).
     */
    suspend fun analyze(
        positionCmd: String,
        fen: String,
        moveTimeMs: Long = 800L,
        boardState: BoardState? = null,
        onProgress: ((EngineResult) -> Unit)? = null
    ): EngineResult? = withContext(Dispatchers.IO) {
        // Optional instant human opening book (varied real human repertoire for moves 1-8)
        if (useOpeningBook && boardState != null && persona != PlayerPersona.MAX && targetAccuracy < 100) {
            val bookMove = OpeningBook.pickBookMove(boardState, persona)
            if (bookMove != null) {
                return@withContext EngineResult(
                    bestMove = bookMove,
                    secondMove = null,
                    ponder = null,
                    evalCp = 15,
                    mateIn = null,
                    depth = 0,
                    cpl = 0,
                    qualityTag = "Book",
                    pvMoves = listOf(bookMove),
                    topEngineMove = bookMove,
                    topEngineCp = 15,
                    isBookMove = true
                )
            }
        }

        mutex.withLock {
            if (process?.isAlive != true && !startUnlocked()) return@withLock null
            val firstTry = runSearchUnlocked(
                positionCmd = positionCmd,
                fen = fen,
                moveTimeMs = moveTimeMs,
                forceObjective = false,
                onProgress = onProgress
            )
            if (firstTry != null) return@withLock firstTry

            stopInternal()
            if (!startUnlocked()) return@withLock null
            runSearchUnlocked(
                positionCmd = positionCmd,
                fen = fen,
                moveTimeMs = moveTimeMs,
                forceObjective = false,
                onProgress = onProgress
            )
        }
    }

    /**
     * Fast objective analysis used for:
     * - Enemy turn Threat Vision (finds opponent's strongest threat / reply)
     * - In-App Analysis Board & Mistake Trainer evaluation
     */
    suspend fun analyzeObjective(
        positionCmd: String,
        fen: String,
        moveTimeMs: Long = 220L,
        onProgress: ((EngineResult) -> Unit)? = null
    ): EngineResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (process?.isAlive != true && !startUnlocked()) return@withLock null
            runSearchUnlocked(
                positionCmd = positionCmd,
                fen = fen,
                moveTimeMs = moveTimeMs,
                forceObjective = true,
                onProgress = onProgress
            )
        }
    }

    private fun syncDynamicOptionsUnlocked(forceObjective: Boolean): DynamicHumanParams {
        val params = if (forceObjective) {
            DynamicHumanParams("Off", 100, 0, 0, 0, 0)
        } else {
            governor.computeParams(persona, targetAccuracy, humanElo)
        }
        val desiredMultiPv = when {
            forceObjective -> 2
            params.styleName == "Off" || params.accuracy >= 100 -> 4
            params.accuracy <= 76 -> 4
            params.accuracy <= 88 -> 3
            else -> 2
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
        moveTimeMs: Long,
        forceObjective: Boolean,
        onProgress: ((EngineResult) -> Unit)?
    ): EngineResult? {
        return try {
            // If a prior search didn't finish cleanly with bestmove, restart engine so no stale
            // bestmove from an interrupted search can ever abort this new search prematurely!
            if (searchInFlight) {
                stopInternal()
                if (!startUnlocked()) return null
            }
            if (pendingNewGame && !forceObjective) {
                sendCommand("ucinewgame")
                pendingNewGame = false
            }
            val params = syncDynamicOptionsUnlocked(forceObjective)
            sendCommand("isready")
            if (!waitForToken("readyok", 1500)) return null

            val effectiveTimeMs = if (forceObjective) moveTimeMs.coerceAtLeast(100L) else moveTimeMs.coerceAtLeast(350L)
            sendCommand(if (positionCmd.startsWith("position ")) positionCmd else "position fen $fen")
            sendCommand("go movetime $effectiveTimeMs")
            searchInFlight = true

            val pvMap = LinkedHashMap<Int, CandidateMove>()
            val r = reader ?: return null
            val searchStartMs = System.currentTimeMillis()
            val deadline = searchStartMs + effectiveTimeMs + 3500L
            var lastStreamDepth = 11
            var lastStreamTimeMs = 0L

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
                    if (pvIdx != -1 && pvIdx + 1 < tokens.size) {
                        val pvMoves = tokens.subList(pvIdx + 1, minOf(tokens.size, pvIdx + 9))
                            .filter { it.length >= 4 && it[0] in 'a'..'h' }
                        val move = pvMoves.firstOrNull()
                        if (move != null) {
                            pvMap[mpv] = CandidateMove(move, cp, mate, depth, pvMoves)
                            // Emit live streaming preview only for Max/Objective mode so humanized pick
                            // doesn't flash a #1 engine move before choosing a human alternative
                            if (onProgress != null &&
                                (forceObjective || params.styleName == "Off" || params.accuracy >= 98) &&
                                mpv == 1 && depth > lastStreamDepth
                            ) {
                                val now = System.currentTimeMillis()
                                if (now - searchStartMs >= 220L && now - lastStreamTimeMs >= 160L) {
                                    lastStreamDepth = depth
                                    lastStreamTimeMs = now
                                    val altUci = pvMap[2]?.uci?.takeIf { it != move }
                                    onProgress(
                                        EngineResult(
                                            bestMove = move,
                                            secondMove = altUci,
                                            ponder = pvMoves.getOrNull(1),
                                            evalCp = cp,
                                            mateIn = mate,
                                            depth = depth,
                                            pvMoves = pvMoves,
                                            topEngineMove = move,
                                            topEngineCp = cp
                                        )
                                    )
                                }
                            }
                        }
                    }
                } else if (line.startsWith("bestmove ")) {
                    searchInFlight = false
                    val parts = line.split(" ")
                    val rawBest = parts.getOrNull(1) ?: return null
                    if (rawBest == "(none)" || rawBest.length < 4) return null
                    val ponder = if (parts.getOrNull(2) == "ponder") parts.getOrNull(3) else null

                    val candidates = pvMap.entries.sortedBy { it.key }.map { it.value }
                    if (candidates.isEmpty()) {
                        return EngineResult(rawBest, null, ponder, null, null, 0)
                    }

                    val topCand = candidates.first()
                    val secondCand = candidates.getOrNull(1)
                    val chosen = candidates.firstOrNull { it.uci == rawBest } ?: topCand
                    val alt = candidates.firstOrNull { it.uci != chosen.uci }?.uci

                    val cpl = (topCand.scoreCp() - chosen.scoreCp()).coerceAtLeast(0)
                    val qualityTag = if (!forceObjective && params.styleName != "Off" && params.accuracy < 100) {
                        governor.recordSuggestion(topCand.scoreCp(), chosen.scoreCp())
                        governor.lastMoveQualityTag
                    } else {
                        "Best"
                    }

                    return EngineResult(
                        bestMove = chosen.uci,
                        secondMove = alt,
                        ponder = ponder ?: chosen.pvMoves.getOrNull(1),
                        evalCp = chosen.evalCp,
                        mateIn = chosen.mateIn,
                        depth = chosen.depth,
                        cpl = cpl,
                        qualityTag = qualityTag,
                        pvMoves = chosen.pvMoves,
                        topEngineMove = topCand.uci,
                        topEngineCp = topCand.scoreCp(),
                        secondEngineCp = secondCand?.scoreCp()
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
            ensureNnueOptions()
            sendCommand("setoption name Threads value 2")
            sendCommand("setoption name Hash value 64")
            sendCommand("setoption name Skill Level value 20")
            lastAppliedParams = null
            lastAppliedMultiPv = -1
            syncDynamicOptionsUnlocked(false)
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
        searchInFlight = false
        runCatching { sendCommand("quit") }
        runCatching { process?.destroy() }
        process = null; writer = null; reader = null
    }

    private fun ensureNnueOptions() {
        try {
            val nnueDir = java.io.File(context.filesDir, "nnue").apply { mkdirs() }
            val assetList = context.assets.list("nnue") ?: emptyArray()
            for (f in assetList) {
                if (f.endsWith(".nnue")) {
                    val out = java.io.File(nnueDir, f)
                    if (!out.exists() || out.length() < 100_000L) {
                        context.assets.open("nnue/$f").use { inp ->
                            out.outputStream().use { inp.copyTo(it) }
                        }
                    }
                    sendCommand("setoption name EvalFileSmall value ${out.absolutePath}")
                }
            }
            if ("big_net_name.txt" in assetList) {
                val bigName = context.assets.open("nnue/big_net_name.txt").bufferedReader().readText().trim()
                if (bigName.endsWith(".nnue")) {
                    val bigFile = java.io.File(nnueDir, bigName)
                    if (!bigFile.exists() || bigFile.length() < 1_000_000L) {
                        val url = java.net.URL("https://tests.stockfishchess.org/api/nn/$bigName")
                        val tmp = java.io.File(nnueDir, "$bigName.tmp")
                        url.openStream().use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                        tmp.renameTo(bigFile)
                    }
                    if (bigFile.exists() && bigFile.length() > 1_000_000L) {
                        sendCommand("setoption name EvalFile value ${bigFile.absolutePath}")
                    }
                }
            }
        } catch (_: Exception) {}
    }

}
