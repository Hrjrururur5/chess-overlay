package com.chessvision.overlay

import android.graphics.Color
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*

class PuzzleActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_RUSH_MODE = "rush_mode"
    }

    private lateinit var boardView: ChessBoardView
    private lateinit var tvTitle: TextView
    private lateinit var tvStats: TextView
    private lateinit var tvPrompt: TextView
    private lateinit var tvFeedback: TextView
    private lateinit var btnToggleRush: TextView

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var stockfish: StockfishEngine

    private var puzzles: List<TacticalPuzzle> = emptyList()
    private var puzzleIndex = 0
    private var stepIndex = 0
    private var currentState: BoardState? = null
    private var failedCurrent = false
    private var rushMode = false
    private var rushScore = 0
    private var rushStrikes = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_puzzle)

        boardView = findViewById(R.id.puzzleBoard)
        tvTitle = findViewById(R.id.tvPuzzleTitle)
        tvStats = findViewById(R.id.tvPuzzleStats)
        tvPrompt = findViewById(R.id.tvPuzzlePrompt)
        tvFeedback = findViewById(R.id.tvPuzzleFeedback)
        btnToggleRush = findViewById(R.id.btnToggleRush)

        stockfish = StockfishEngine(this)
        scope.launch { stockfish.start() }

        rushMode = intent.getBooleanExtra(EXTRA_RUSH_MODE, false)
        puzzles = OfflinePuzzles.loadAllPuzzles(this).shuffled()

        findViewById<TextView>(R.id.btnPuzzleBack).setOnClickListener { finish() }
        btnToggleRush.setOnClickListener {
            rushMode = !rushMode
            rushScore = 0
            rushStrikes = 0
            puzzles = OfflinePuzzles.loadAllPuzzles(this).shuffled()
            puzzleIndex = 0
            loadPuzzle()
        }

        findViewById<TextView>(R.id.btnPuzzleHint).setOnClickListener {
            val p = puzzles.getOrNull(puzzleIndex) ?: return@setOnClickListener
            val expected = p.solutionUci.getOrNull(stepIndex) ?: return@setOnClickListener
            if (expected.length >= 2) {
                val c = expected[0] - 'a'
                val r = '8' - expected[1]
                if (r in 0..7 && c in 0..7) {
                    boardView.hintOriginSquare = r to c
                    tvFeedback.text = "Hint: move the piece on ${expected.substring(0, 2)}."
                    tvFeedback.setTextColor(Color.parseColor("#1BADA6"))
                }
            }
        }

        findViewById<TextView>(R.id.btnPuzzleSolution).setOnClickListener {
            val p = puzzles.getOrNull(puzzleIndex) ?: return@setOnClickListener
            val expected = p.solutionUci.getOrNull(stepIndex) ?: return@setOnClickListener
            val st = currentState
            val san = if (st != null) ChessRules.uciToSan(st, expected) else expected
            boardView.bestArrowUci = expected
            failedCurrent = true
            tvFeedback.text = "Solution: $san"
            tvFeedback.setTextColor(Color.parseColor("#F0C15C"))
        }

        findViewById<TextView>(R.id.btnPuzzleNext).setOnClickListener {
            puzzleIndex = (puzzleIndex + 1) % puzzles.size
            loadPuzzle()
        }

        boardView.onUserMove = { move -> handleUserMove(move) }
        loadPuzzle()
    }

    private fun refreshHeader() {
        btnToggleRush.text = if (rushMode) "Standard" else "Rush Mode"
        if (rushMode) {
            val hearts = "✗".repeat(rushStrikes) + "♥".repeat((3 - rushStrikes).coerceAtLeast(0))
            tvStats.text = "Puzzle Rush: $rushScore  •  Lives: $hearts  •  Best: ${OfflinePuzzles.getRushBest(this)}"
        } else {
            tvStats.text = "Puzzle Elo: ${OfflinePuzzles.getPuzzleElo(this)}  •  Streak: ${OfflinePuzzles.getStreak(this)}"
        }
    }

    private fun loadPuzzle() {
        if (puzzles.isEmpty()) return
        val p = puzzles[puzzleIndex]
        val st = ChessRules.parseFen(p.fen) ?: return
        currentState = st
        stepIndex = 0
        failedCurrent = false
        boardView.whiteOnBottom = (st.sideToMove == 'w')
        boardView.boardState = st
        boardView.lastMoveUci = null
        boardView.bestArrowUci = null
        boardView.hintOriginSquare = null
        boardView.moveGradeBadge = null
        boardView.interactive = true

        tvTitle.text = "${p.title} (${p.rating})"
        val sideStr = if (st.sideToMove == 'w') "White" else "Black"
        tvPrompt.text = "$sideStr to move  •  ${p.theme}"
        tvFeedback.text = "Find the winning move!"
        tvFeedback.setTextColor(Color.parseColor("#C3C1BE"))
        refreshHeader()
    }

    private fun handleUserMove(move: LegalMove) {
        val p = puzzles.getOrNull(puzzleIndex) ?: return
        val st = currentState ?: return
        val expected = p.solutionUci.getOrNull(stepIndex) ?: return

        val after = ChessRules.applyMove(st, move)
        val isMateNow = ChessRules.generateLegalMoves(after).isEmpty() && ChessRules.isKingInCheck(after.grid, after.sideToMove)

        if (move.uci.equals(expected, ignoreCase = true) || isMateNow) {
            ChessSoundPlayer.playForMove(st, move, after)
            currentState = after
            boardView.boardState = after
            boardView.lastMoveUci = move.uci
            boardView.hintOriginSquare = null
            boardView.bestArrowUci = null
            boardView.moveGradeBadge = move.uci.substring(2, 4) to MoveGrade.BEST
            stepIndex++

            if (stepIndex >= p.solutionUci.size || isMateNow) {
                boardView.interactive = false
                ChessSoundPlayer.playBrilliant()
                if (rushMode) {
                    if (!failedCurrent) rushScore++
                    OfflinePuzzles.updateRushBest(this, rushScore)
                    tvFeedback.text = "✓ Solved! Rush score: $rushScore — tap Next!"
                } else {
                    val delta = OfflinePuzzles.recordResult(this, !failedCurrent, p.rating)
                    val dStr = if (delta >= 0) "+$delta" else "$delta"
                    tvFeedback.text = "✓ Solved! Puzzle Rating $dStr"
                }
                tvFeedback.setTextColor(Color.parseColor("#81B64C"))
                refreshHeader()
            } else {
                // Play opponent's forced reply after short beat
                boardView.interactive = false
                tvFeedback.text = "✓ Good move! Keep going..."
                tvFeedback.setTextColor(Color.parseColor("#81B64C"))
                scope.launch {
                    delay(420L)
                    val oppUci = p.solutionUci.getOrNull(stepIndex) ?: return@launch
                    val cur = currentState ?: return@launch
                    val oppMove = ChessRules.findLegalMove(cur, oppUci) ?: return@launch
                    val nextSt = ChessRules.applyMove(cur, oppMove)
                    ChessSoundPlayer.playForMove(cur, oppMove, nextSt)
                    currentState = nextSt
                    boardView.boardState = nextSt
                    boardView.lastMoveUci = oppMove.uci
                    boardView.moveGradeBadge = null
                    stepIndex++
                    boardView.interactive = true
                }
            }
        } else {
            ChessSoundPlayer.playError()
            failedCurrent = true
            val san = ChessRules.uciToSan(st, move.uci)
            if (rushMode) {
                rushStrikes++
                refreshHeader()
                if (rushStrikes >= 3) {
                    boardView.interactive = false
                    OfflinePuzzles.updateRushBest(this, rushScore)
                    tvFeedback.text = "Game Over! Final Rush Score: $rushScore. Tap Rush Mode to restart."
                    tvFeedback.setTextColor(Color.parseColor("#EF4444"))
                    Toast.makeText(this, "Puzzle Rush finished: $rushScore solved!", Toast.LENGTH_LONG).show()
                    return
                }
                tvFeedback.text = "✗ $san is wrong (${3 - rushStrikes} lives left). Try again!"
            } else {
                OfflinePuzzles.recordResult(this, false, p.rating)
                refreshHeader()
                tvFeedback.text = "✗ $san isn't the tactic. Try again or tap Hint!"
            }
            tvFeedback.setTextColor(Color.parseColor("#EF4444"))
        }
    }

    override fun onDestroy() {
        scope.cancel()
        stockfish.stop()
        super.onDestroy()
    }
}
