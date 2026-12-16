package com.chessvision.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*

class AnalysisActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_GAME_ID = "game_id"
    }

    private lateinit var boardView: ChessBoardView
    private lateinit var evalGraph: EvalGraphView
    private lateinit var tvTitle: TextView
    private lateinit var tvSubtitle: TextView
    private lateinit var tvEval: TextView
    private lateinit var tvPv: TextView
    private lateinit var tvMoveList: TextView
    private lateinit var btnTrainer: TextView
    private lateinit var trainerCard: LinearLayout
    private lateinit var tvTrainerPrompt: TextView
    private lateinit var tvTrainerFeedback: TextView
    private lateinit var btnDeleteOrReset: TextView
    private lateinit var reviewSummaryCard: LinearLayout
    private lateinit var tvReviewHeader: TextView
    private lateinit var tvReviewGrades: TextView
    private lateinit var btnRunFullReview: TextView

    private lateinit var stockfish: StockfishEngine
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var evalJob: Job? = null
    private var fullReviewJob: Job? = null

    private var savedGame: SavedGame? = null
    private var initialFen: String = ChessRules.START_FEN
    private var movesUci = mutableListOf<String>()
    private var states = mutableListOf<BoardState>()
    private var sans = mutableListOf<String>()
    private var evalsWhiteCp = mutableListOf<Int?>()
    private var moveGrades = mutableListOf<String?>()
    private var currentPly: Int = 0

    // Mistake Trainer state
    private var trainerActive = false
    private var trainerIdx = 0
    private var trainerSolved = 0
    private var trainerMistakes: List<MistakeEntry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_analysis)

        boardView = findViewById(R.id.analysisBoard)
        evalGraph = findViewById(R.id.analysisEvalGraph)
        tvTitle = findViewById(R.id.tvAnalysisTitle)
        tvSubtitle = findViewById(R.id.tvAnalysisSubtitle)
        tvEval = findViewById(R.id.tvAnalysisEval)
        tvPv = findViewById(R.id.tvAnalysisPv)
        tvMoveList = findViewById(R.id.tvMoveList)
        btnTrainer = findViewById(R.id.btnAnalysisTrainer)
        trainerCard = findViewById(R.id.trainerBannerCard)
        tvTrainerPrompt = findViewById(R.id.tvTrainerPrompt)
        tvTrainerFeedback = findViewById(R.id.tvTrainerFeedback)
        btnDeleteOrReset = findViewById(R.id.btnDeleteGame)
        reviewSummaryCard = findViewById(R.id.reviewSummaryCard)
        tvReviewHeader = findViewById(R.id.tvReviewHeader)
        tvReviewGrades = findViewById(R.id.tvReviewGrades)
        btnRunFullReview = findViewById(R.id.btnRunFullReview)

        stockfish = StockfishEngine(this)

        val gameId = intent.getStringExtra(EXTRA_GAME_ID)
        savedGame = if (gameId != null) GameVault.getById(this, gameId) else null

        if (savedGame != null) {
            val g = savedGame!!
            GameVault.markReviewed(this, g.id)
            initialFen = g.initialFen
            movesUci = g.movesUci.toMutableList()
            evalsWhiteCp = g.evalsWhiteCp.toMutableList()
            moveGrades = g.moveGrades.toMutableList()
            boardView.whiteOnBottom = g.whiteOnBottom
            trainerMistakes = g.mistakes
            tvTitle.text = g.openingName.ifBlank { "Saved Game" }
            val accPart = if (g.avgAccuracy > 0) " • ~${g.avgAccuracy}% acc" else ""
            tvSubtitle.text = "${g.formattedDate()} • ${g.persona}$accPart • ${g.endReason}"
            btnDeleteOrReset.text = "Delete"
            reviewSummaryCard.visibility = View.VISIBLE
            refreshReviewSummaryCard(g)
            if (trainerMistakes.isNotEmpty()) {
                btnTrainer.visibility = View.VISIBLE
                btnTrainer.text = "Train (${trainerMistakes.size})"
            }
        } else {
            initialFen = ChessRules.START_FEN
            movesUci.clear()
            evalsWhiteCp = mutableListOf(0)
            tvTitle.text = "Free Analysis Board"
            tvSubtitle.text = "Tap pieces to analyze any line with Stockfish 19"
            btnDeleteOrReset.text = "Reset"
        }

        rebuildReplay()
        currentPly = if (savedGame != null) states.lastIndex else 0

        findViewById<TextView>(R.id.btnAnalysisBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnNavStart).setOnClickListener { exitTrainerIfActive(); goToPly(0) }
        findViewById<TextView>(R.id.btnNavPrev).setOnClickListener { exitTrainerIfActive(); goToPly(currentPly - 1) }
        findViewById<TextView>(R.id.btnNavNext).setOnClickListener { exitTrainerIfActive(); goToPly(currentPly + 1) }
        findViewById<TextView>(R.id.btnNavEnd).setOnClickListener { exitTrainerIfActive(); goToPly(states.lastIndex) }
        findViewById<TextView>(R.id.btnNavFlip).setOnClickListener {
            boardView.whiteOnBottom = !boardView.whiteOnBottom
        }

        findViewById<TextView>(R.id.btnCopyPgn).setOnClickListener {
            val pgn = savedGame?.buildPgn() ?: ChessRules.buildPgn(
                initialFen = initialFen,
                movesUci = movesUci,
                opening = OpeningBook.detectOpeningName(initialFen, movesUci)
            )
            copyToClipboard("ChessVision PGN", pgn, "PGN copied!")
        }

        findViewById<TextView>(R.id.btnCopyFen).setOnClickListener {
            val st = states.getOrNull(currentPly) ?: return@setOnClickListener
            copyToClipboard("ChessVision FEN", st.toFen(), "FEN copied!")
        }

        btnDeleteOrReset.setOnClickListener {
            val g = savedGame
            if (g != null) {
                GameVault.deleteGame(this, g.id)
                Toast.makeText(this, "Game deleted from Vault", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                movesUci.clear()
                evalsWhiteCp = mutableListOf(0)
                rebuildReplay()
                goToPly(0)
            }
        }

        btnTrainer.setOnClickListener {
            if (trainerActive) {
                exitTrainerIfActive()
                goToPly(currentPly)
            } else if (trainerMistakes.isNotEmpty()) {
                trainerActive = true
                trainerIdx = 0
                trainerSolved = 0
                btnTrainer.text = "Exit Trainer"
                trainerCard.visibility = View.VISIBLE
                loadCurrentMistakeDrill()
            }
        }

        findViewById<TextView>(R.id.btnTrainerHint).setOnClickListener {
            val m = trainerMistakes.getOrNull(trainerIdx) ?: return@setOnClickListener
            val sq = m.bestUci.take(2)
            val c = sq[0] - 'a'
            val r = '8' - sq[1]
            if (r in 0..7 && c in 0..7) {
                boardView.hintOriginSquare = r to c
                tvTrainerFeedback.text = "Hint: try moving the piece on $sq!"
                tvTrainerFeedback.setTextColor(Color.parseColor("#34D399"))
            }
        }

        findViewById<TextView>(R.id.btnTrainerReveal).setOnClickListener {
            val m = trainerMistakes.getOrNull(trainerIdx) ?: return@setOnClickListener
            val st = ChessRules.parseFen(m.fenBefore)
            val san = if (st != null) ChessRules.uciToSan(st, m.bestUci) else m.bestUci
            boardView.bestArrowUci = m.bestUci
            tvTrainerFeedback.text = "Best move was $san (saves ${String.format("%.1f", m.cplDrop / 100.0)} pawns)."
            tvTrainerFeedback.setTextColor(Color.parseColor("#F472B6"))
        }

        findViewById<TextView>(R.id.btnTrainerNext).setOnClickListener {
            if (trainerIdx + 1 < trainerMistakes.size) {
                trainerIdx++
                loadCurrentMistakeDrill()
            } else {
                Toast.makeText(
                    this,
                    "Mistake Trainer complete! Solved $trainerSolved/${trainerMistakes.size}",
                    Toast.LENGTH_LONG
                ).show()
                exitTrainerIfActive()
                goToPly(currentPly)
            }
        }

        btnRunFullReview.setOnClickListener {
            runFullStockfishGameReview()
        }

        evalGraph.mistakePlies = trainerMistakes.map { it.plyIndex + 1 }.toSet()
        evalGraph.onPlySelected = { ply ->
            exitTrainerIfActive()
            goToPly(ply)
        }

        boardView.onUserMove = { move ->
            if (trainerActive) {
                handleTrainerAttempt(move)
            } else {
                // Free exploration from current ply: truncate variation tail and append move
                while (movesUci.size > currentPly) movesUci.removeAt(movesUci.lastIndex)
                movesUci.add(move.uci)
                while (evalsWhiteCp.size > movesUci.size + 1) evalsWhiteCp.removeAt(evalsWhiteCp.lastIndex)
                while (evalsWhiteCp.size < movesUci.size + 1) evalsWhiteCp.add(null)
                rebuildReplay()
                goToPly(states.lastIndex)
            }
        }

        scope.launch {
            stockfish.start()
            goToPly(currentPly)
        }
    }

    private fun rebuildReplay() {
        val (stList, sanList) = ChessRules.replayMoves(initialFen, movesUci)
        states = stList.toMutableList()
        sans = sanList.toMutableList()
        while (evalsWhiteCp.size < states.size) evalsWhiteCp.add(null)
        evalGraph.evalsWhiteCp = evalsWhiteCp.take(states.size)
        renderMoveListText()
    }

    private fun renderMoveListText() {
        if (sans.isEmpty()) {
            tvMoveList.text = "No moves yet — tap pieces on the board to explore."
            return
        }
        val sb = StringBuilder()
        for (i in sans.indices) {
            val stBefore = states[i]
            if (stBefore.sideToMove == 'w') {
                if (i > 0) sb.append("  ")
                sb.append(stBefore.fullMoveNumber).append('.').append(' ')
            } else if (i == 0) {
                sb.append(stBefore.fullMoveNumber).append("... ")
            } else {
                sb.append(' ')
            }
            val mark = if (i == currentPly - 1) "[${sans[i]}]" else sans[i]
            sb.append(mark)
        }
        tvMoveList.text = sb.toString()
    }

    private fun goToPly(ply: Int) {
        currentPly = ply.coerceIn(0, states.lastIndex)
        val st = states[currentPly]
        boardView.boardState = st
        val lastUci = if (currentPly > 0) movesUci.getOrNull(currentPly - 1) else null
        boardView.lastMoveUci = lastUci
        boardView.hintOriginSquare = null
        boardView.bestArrowUci = null
        val gradeName = if (currentPly > 0) moveGrades.getOrNull(currentPly - 1) else null
        val gradeEnum = gradeName?.let { runCatching { MoveGrade.valueOf(it) }.getOrNull() }
        boardView.moveGradeBadge = if (lastUci != null && lastUci.length >= 4 && gradeEnum != null) {
            lastUci.substring(2, 4) to gradeEnum
        } else null
        evalGraph.currentPly = currentPly
        renderMoveListText()

        val opening = OpeningBook.detectOpeningName(initialFen, movesUci.take(currentPly))
        if (savedGame == null && opening.isNotBlank()) {
            tvTitle.text = opening
        }

        analyzeCurrentState(st)
    }

    private fun refreshReviewSummaryCard(g: SavedGame) {
        val accStr = if (g.avgAccuracy > 0) "${g.avgAccuracy}% ACC" else "UNGRADED"
        tvReviewHeader.text = "GAME REVIEW  •  $accStr  •  ${g.endReason.uppercase()}"
        val summary = g.formatGradeSummary()
        tvReviewGrades.text = if (summary.isNotBlank()) {
            summary
        } else {
            "Tap Deep Review to grade every move with Stockfish 19"
        }
    }

    private fun runFullStockfishGameReview() {
        val g = savedGame ?: return
        if (states.size <= 1) return
        evalJob?.cancel()
        fullReviewJob?.cancel()
        btnRunFullReview.isEnabled = false
        btnRunFullReview.text = "Reviewing..."

        fullReviewJob = scope.launch {
            val totalPlies = states.size
            val topCps = arrayOfNulls<Int>(totalPlies)
            val secCps = arrayOfNulls<Int>(totalPlies)
            val bestUcis = arrayOfNulls<String>(totalPlies)

            for (i in 0 until totalPlies) {
                if (!isActive) break
                tvReviewGrades.text = "Analyzing move ${i + 1}/$totalPlies with Stockfish 19..."
                val st = states[i]
                val res = stockfish.analyzeObjective(st.toUciPositionCommand(), st.toFen(), 130L)
                if (res != null) {
                    topCps[i] = res.topWhiteCp(st.sideToMove)
                    secCps[i] = res.secondWhiteCp(st.sideToMove)
                    bestUcis[i] = res.topEngineMove
                    if (i < evalsWhiteCp.size) evalsWhiteCp[i] = topCps[i]
                }
            }

            val reviewer = LiveMoveReviewer()
            val newGrades = ArrayList<String?>(movesUci.size)
            val newMistakes = ArrayList<MistakeEntry>()
            val myAccs = ArrayList<Double>()
            val myCpls = ArrayList<Int>()

            for (plyIdx in movesUci.indices) {
                val before = states[plyIdx]
                val after = states[plyIdx + 1]
                val played = movesUci[plyIdx]
                val moverSide = before.sideToMove
                val isMine = (moverSide == 'w') == g.whiteOnBottom
                val afterCp = topCps[plyIdx + 1] ?: topCps[plyIdx] ?: 0
                val isBook = plyIdx < 10 && OpeningBook.detectOpeningName(initialFen, movesUci.take(plyIdx + 1)).isNotBlank()

                val rev = reviewer.classifyMove(
                    stateBefore = before,
                    stateAfter = after,
                    playedUci = played,
                    moverSide = moverSide,
                    isMyMove = isMine,
                    prevBestUci = bestUcis[plyIdx],
                    prevBestWhiteCp = topCps[plyIdx],
                    prevSecondWhiteCp = secCps[plyIdx],
                    afterBestWhiteCp = afterCp,
                    afterSecondWhiteCp = secCps[plyIdx + 1],
                    isBookPosition = isBook,
                    recordIntoSession = isMine
                )
                newGrades.add(rev.grade.name)

                if (isMine && topCps[plyIdx] != null) {
                    val sign = if (moverSide == 'w') 1 else -1
                    val bCp = topCps[plyIdx]!! * sign
                    val aCp = afterCp * sign
                    myAccs.add(AccuracyGovernor.moveAccuracyPct(bCp, aCp))
                    myCpls.add((bCp - aCp).coerceAtLeast(0))

                    val bestUci = bestUcis[plyIdx]
                    if (bestUci != null && played != bestUci && rev.cplDrop >= 130) {
                        newMistakes.add(
                            MistakeEntry(
                                plyIndex = plyIdx,
                                fenBefore = before.toFen(),
                                playedUci = played,
                                bestUci = bestUci,
                                cplDrop = rev.cplDrop,
                                evalBeforeCp = topCps[plyIdx]!!,
                                evalAfterCp = afterCp
                            )
                        )
                    }
                }
            }

            moveGrades = newGrades
            trainerMistakes = newMistakes
            val finalAcc = if (myAccs.isNotEmpty()) myAccs.average().toInt() else g.avgAccuracy
            val finalCpl = if (myCpls.isNotEmpty()) myCpls.average().toInt() else g.avgCpl

            val updated = g.copy(
                evalsWhiteCp = evalsWhiteCp.take(states.size),
                avgAccuracy = finalAcc,
                avgCpl = finalCpl,
                mistakes = newMistakes,
                moveGrades = newGrades,
                needsReview = false
            )
            savedGame = updated
            GameVault.upsertGame(this@AnalysisActivity, updated)

            evalGraph.evalsWhiteCp = updated.evalsWhiteCp
            evalGraph.mistakePlies = newMistakes.map { it.plyIndex + 1 }.toSet()
            refreshReviewSummaryCard(updated)
            tvSubtitle.text = "${updated.formattedDate()} • ${updated.persona} • $finalAcc% acc • ${updated.endReason}"
            if (newMistakes.isNotEmpty()) {
                btnTrainer.visibility = View.VISIBLE
                btnTrainer.text = "Train (${newMistakes.size})"
            }
            btnRunFullReview.isEnabled = true
            btnRunFullReview.text = "Re-Review"
            goToPly(currentPly)
            Toast.makeText(this@AnalysisActivity, "Full Game Review complete: $finalAcc% accuracy!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun analyzeCurrentState(st: BoardState) {
        evalJob?.cancel()
        tvPv.text = "Analyzing..."
        evalJob = scope.launch {
            val res = stockfish.analyzeObjective(
                positionCmd = st.toUciPositionCommand(),
                fen = st.toFen(),
                moveTimeMs = 450L,
                onProgress = { partial ->
                    launch(Dispatchers.Main) {
                        if (!trainerActive) showEngineOutput(st, partial)
                    }
                }
            )
            if (res != null && !trainerActive) {
                val wCp = res.scoreWhiteCp(st.sideToMove)
                if (currentPly < evalsWhiteCp.size) {
                    evalsWhiteCp[currentPly] = wCp
                    evalGraph.evalsWhiteCp = evalsWhiteCp.take(states.size)
                }
                showEngineOutput(st, res)
            }
        }
    }

    private fun showEngineOutput(st: BoardState, res: EngineResult) {
        boardView.bestArrowUci = res.bestMove
        val wCp = res.scoreWhiteCp(st.sideToMove)
        val evalStr = if (res.mateIn != null) {
            val sign = if (st.sideToMove == 'w') 1 else -1
            val wm = res.mateIn * sign
            if (wm > 0) "+M$wm" else "-M${-wm}"
        } else {
            val p = wCp / 100.0
            if (p >= 0) String.format("+%.1f", p) else String.format("%.1f", p)
        }
        tvEval.text = evalStr
        tvEval.setTextColor(
            Color.parseColor(
                when {
                    wCp >= 80 -> "#34D399"
                    wCp <= -80 -> "#F87171"
                    else -> "#E2E8F0"
                }
            )
        )
        val pvSan = ChessRules.pvToSanLine(st, res.pvMoves, 6)
        tvPv.text = "d${res.depth}  •  $pvSan"
    }

    private fun loadCurrentMistakeDrill() {
        evalJob?.cancel()
        val m = trainerMistakes.getOrNull(trainerIdx) ?: return
        val st = ChessRules.parseFen(m.fenBefore) ?: return
        boardView.boardState = st
        boardView.lastMoveUci = null
        boardView.bestArrowUci = null
        boardView.hintOriginSquare = null

        val playedSan = ChessRules.uciToSan(st, m.playedUci)
        tvTrainerPrompt.text =
            "Mistake ${trainerIdx + 1}/${trainerMistakes.size}  •  You played $playedSan (-${String.format("%.1f", m.cplDrop / 100.0)})"
        tvTrainerFeedback.text = "Tap a piece to find a better move!"
        tvTrainerFeedback.setTextColor(Color.parseColor("#94A3B8"))
        tvEval.text = "?"
        tvPv.text = "Mistake Trainer active — arrow hidden"
    }

    private fun handleTrainerAttempt(move: LegalMove) {
        val m = trainerMistakes.getOrNull(trainerIdx) ?: return
        val st = ChessRules.parseFen(m.fenBefore) ?: return
        val attemptedSan = ChessRules.uciToSan(st, move.uci)
        val bestSan = ChessRules.uciToSan(st, m.bestUci)

        if (move.uci == m.bestUci) {
            trainerSolved++
            boardView.boardState = ChessRules.applyMove(st, move)
            boardView.lastMoveUci = move.uci
            boardView.hintOriginSquare = null
            boardView.bestArrowUci = null
            tvTrainerFeedback.text = "✓ Brilliant! $bestSan was the top move!"
            tvTrainerFeedback.setTextColor(Color.parseColor("#34D399"))
        } else {
            // Check with Stockfish if the user's alternative is ALSO strong (within 40cp of best!)
            tvTrainerFeedback.text = "Checking $attemptedSan..."
            tvTrainerFeedback.setTextColor(Color.parseColor("#F59E0B"))
            val after = ChessRules.applyMove(st, move)
            evalJob?.cancel()
            evalJob = scope.launch {
                val res = stockfish.analyzeObjective(after.toUciPositionCommand(), after.toFen(), 260L)
                val mySide = st.sideToMove
                val afterWCp = res?.scoreWhiteCp(after.sideToMove)
                val myBefore = if (mySide == 'w') m.evalBeforeCp else -m.evalBeforeCp
                val myAfter = if (afterWCp != null) (if (mySide == 'w') afterWCp else -afterWCp) else myBefore - 200
                val loss = (myBefore - myAfter).coerceAtLeast(0)
                if (loss <= 45) {
                    trainerSolved++
                    boardView.boardState = after
                    boardView.lastMoveUci = move.uci
                    boardView.hintOriginSquare = null
                    tvTrainerFeedback.text = "✓ Great find! $attemptedSan is nearly as strong as $bestSan!"
                    tvTrainerFeedback.setTextColor(Color.parseColor("#34D399"))
                } else {
                    tvTrainerFeedback.text = "✗ $attemptedSan drops ${String.format("%.1f", loss / 100.0)}. Try again or tap Hint!"
                    tvTrainerFeedback.setTextColor(Color.parseColor("#F87171"))
                }
            }
        }
    }

    private fun exitTrainerIfActive() {
        if (!trainerActive) return
        trainerActive = false
        trainerCard.visibility = View.GONE
        btnTrainer.text = "Train (${trainerMistakes.size})"
    }

    private fun copyToClipboard(label: String, text: String, msg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        evalJob?.cancel()
        fullReviewJob?.cancel()
        scope.cancel()
        stockfish.stop()
        super.onDestroy()
    }
}
