package com.chessvision.overlay

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*
import java.util.UUID

/**
 * Clean offline Play vs Bot match screen (NO in-game coach face or interruptions).
 * Auto-saves every move to GameVault and launches full Chess.com Game Review when finished.
 */
class BotPlayActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOT_PERSONA = "bot_persona"
        const val EXTRA_BOT_ELO = "bot_elo"
        const val EXTRA_BOT_ACC = "bot_acc"
        const val EXTRA_PLAYER_WHITE = "player_white"
    }

    private lateinit var boardView: ChessBoardView
    private lateinit var tvBotName: TextView
    private lateinit var tvBotStatus: TextView
    private lateinit var tvBotOpening: TextView
    private lateinit var tvBotMoves: TextView
    private lateinit var gameOverCard: LinearLayout
    private lateinit var tvBotResult: TextView

    private lateinit var stockfish: StockfishEngine
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var thinkJob: Job? = null

    private var botPersona = PlayerPersona.MAGNUS
    private var botElo = 1550
    private var botAcc = 86
    private var playerWhite = true

    private var gameId = UUID.randomUUID().toString()
    private var startMs = System.currentTimeMillis()
    private var stateHistory = mutableListOf<BoardState>()
    private var sanHistory = mutableListOf<String>()
    private var gameOver = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_bot_play)

        boardView = findViewById(R.id.botBoard)
        tvBotName = findViewById(R.id.tvBotName)
        tvBotStatus = findViewById(R.id.tvBotStatus)
        tvBotOpening = findViewById(R.id.tvBotOpening)
        tvBotMoves = findViewById(R.id.tvBotMoves)
        gameOverCard = findViewById(R.id.botGameOverCard)
        tvBotResult = findViewById(R.id.tvBotResult)

        val pName = intent.getStringExtra(EXTRA_BOT_PERSONA) ?: PlayerPersona.MAGNUS.name
        botPersona = runCatching { PlayerPersona.valueOf(pName) }.getOrDefault(PlayerPersona.MAGNUS)
        botElo = intent.getIntExtra(EXTRA_BOT_ELO, 1550)
        botAcc = intent.getIntExtra(EXTRA_BOT_ACC, AccuracyGovernor.defaultAccuracyForPersona(botPersona, botElo))
        playerWhite = intent.getBooleanExtra(EXTRA_PLAYER_WHITE, true)

        stockfish = StockfishEngine(this).apply {
            persona = botPersona
            humanElo = botElo
            targetAccuracy = botAcc
            useOpeningBook = true
        }

        val eloLabel = if (botPersona == PlayerPersona.HUMAN) " ($botElo)" else " ($botAcc%)"
        tvBotName.text = "vs ${botPersona.label}$eloLabel"

        findViewById<TextView>(R.id.btnBotBack).setOnClickListener {
            saveCurrentGame(needsReview = stateHistory.size >= 5, reason = if (gameOver) "Finished" else "Exited")
            finish()
        }
        findViewById<TextView>(R.id.btnBotNewGame).setOnClickListener { startNewGame() }
        findViewById<TextView>(R.id.btnBotFlip).setOnClickListener { boardView.whiteOnBottom = !boardView.whiteOnBottom }
        findViewById<TextView>(R.id.btnBotTakeback).setOnClickListener { doTakeback() }
        findViewById<TextView>(R.id.btnBotResign).setOnClickListener {
            if (!gameOver) finishGame("You Resigned", "Resigned")
        }
        findViewById<TextView>(R.id.btnBotGameReview).setOnClickListener {
            val intent = Intent(this, AnalysisActivity::class.java).apply {
                putExtra(AnalysisActivity.EXTRA_GAME_ID, gameId)
                putExtra(AnalysisActivity.EXTRA_AUTO_REVIEW, true)
            }
            startActivity(intent)
        }

        boardView.onUserMove = { move -> onPlayerMove(move) }

        scope.launch {
            stockfish.start()
            startNewGame()
        }
    }

    private fun startNewGame() {
        thinkJob?.cancel()
        stockfish.resetGameSession()
        gameId = UUID.randomUUID().toString()
        startMs = System.currentTimeMillis()
        gameOver = false
        gameOverCard.visibility = View.GONE

        val start = ChessRules.parseFen(ChessRules.START_FEN)!!
        stateHistory = mutableListOf(start)
        sanHistory = mutableListOf()

        boardView.whiteOnBottom = playerWhite
        boardView.boardState = start
        boardView.lastMoveUci = null
        boardView.bestArrowUci = null
        boardView.moveGradeBadge = null
        boardView.interactive = playerWhite
        tvBotOpening.text = "OPENING"
        tvBotMoves.text = "Play your first move."
        tvBotStatus.text = if (playerWhite) "Your turn (White)" else "${botPersona.label} thinking..."

        if (!playerWhite) triggerBotTurn()
    }

    private fun onPlayerMove(move: LegalMove) {
        if (gameOver) return
        val cur = stateHistory.last()
        val mySide = if (playerWhite) 'w' else 'b'
        if (cur.sideToMove != mySide) return

        val san = ChessRules.uciToSan(cur, move.uci)
        val next = ChessRules.applyMove(cur, move)
        ChessSoundPlayer.playForMove(cur, move, next)
        stateHistory.add(next)
        sanHistory.add(san)

        boardView.boardState = next
        boardView.lastMoveUci = move.uci
        boardView.interactive = false
        updateMoveStrip(next)
        saveCurrentGame(needsReview = next.moveHistory.size >= 4, reason = "In Progress")

        if (checkGameEnd(next)) return
        triggerBotTurn()
    }

    private fun triggerBotTurn() {
        val cur = stateHistory.last()
        tvBotStatus.text = "${botPersona.label} is thinking..."
        thinkJob?.cancel()
        thinkJob = scope.launch {
            delay(260L)
            val res = stockfish.analyze(
                positionCmd = cur.toUciPositionCommand(),
                fen = cur.toFen(),
                moveTimeMs = 520L,
                boardState = cur
            )
            if (!isActive || gameOver) return@launch
            val legal = res?.bestMove?.let { ChessRules.findLegalMove(cur, it) }
                ?: ChessRules.generateLegalMoves(cur).firstOrNull()
            if (legal == null) {
                checkGameEnd(cur)
                return@launch
            }
            val san = ChessRules.uciToSan(cur, legal.uci)
            val next = ChessRules.applyMove(cur, legal)
            ChessSoundPlayer.playForMove(cur, legal, next)
            stateHistory.add(next)
            sanHistory.add(san)

            boardView.boardState = next
            boardView.lastMoveUci = legal.uci
            updateMoveStrip(next)
            saveCurrentGame(needsReview = next.moveHistory.size >= 4, reason = "In Progress")

            if (!checkGameEnd(next)) {
                boardView.interactive = true
                tvBotStatus.text = "Your turn"
            }
        }
    }

    private fun checkGameEnd(st: BoardState): Boolean {
        val legal = ChessRules.generateLegalMoves(st)
        if (legal.isEmpty()) {
            val inCheck = ChessRules.isKingInCheck(st.grid, st.sideToMove)
            if (inCheck) {
                val winner = if (st.sideToMove == 'w') "Black" else "White"
                val myWin = (winner == "White" && playerWhite) || (winner == "Black" && !playerWhite)
                finishGame(if (myWin) "Checkmate — You Won!" else "Checkmate — ${botPersona.label} Won", "Checkmate")
            } else {
                finishGame("Draw by Stalemate", "Stalemate")
            }
            return true
        }
        if (st.halfMoveClock >= 100) {
            finishGame("Draw (50-Move Rule)", "Draw")
            return true
        }
        return false
    }

    private fun finishGame(headline: String, reason: String) {
        gameOver = true
        thinkJob?.cancel()
        boardView.interactive = false
        tvBotStatus.text = headline
        tvBotResult.text = headline
        gameOverCard.visibility = View.VISIBLE
        saveCurrentGame(needsReview = true, reason = reason)
        ChessSoundPlayer.playBrilliant()
    }

    private fun doTakeback() {
        if (stateHistory.size <= 1) return
        thinkJob?.cancel()
        gameOver = false
        gameOverCard.visibility = View.GONE
        val steps = if (stateHistory.size >= 3) 2 else 1
        repeat(steps) {
            if (stateHistory.size > 1) {
                stateHistory.removeAt(stateHistory.lastIndex)
                if (sanHistory.isNotEmpty()) sanHistory.removeAt(sanHistory.lastIndex)
            }
        }
        val st = stateHistory.last()
        boardView.boardState = st
        boardView.lastMoveUci = st.moveHistory.lastOrNull()
        boardView.interactive = true
        updateMoveStrip(st)
        tvBotStatus.text = "Your turn"
    }

    private fun updateMoveStrip(st: BoardState) {
        val op = OpeningBook.detectOpeningName(st.initialFen, st.moveHistory)
        tvBotOpening.text = if (op.isNotBlank()) op.uppercase() else "BOT MATCH"
        val sb = StringBuilder()
        for (i in sanHistory.indices) {
            if (i % 2 == 0) {
                if (i > 0) sb.append("  ")
                sb.append("${i / 2 + 1}. ")
            } else {
                sb.append(' ')
            }
            sb.append(sanHistory[i])
        }
        tvBotMoves.text = sb.toString().ifBlank { "Play your first move." }
    }

    private fun saveCurrentGame(needsReview: Boolean, reason: String) {
        val st = stateHistory.lastOrNull() ?: return
        if (st.moveHistory.size < 2) return
        val op = OpeningBook.detectOpeningName(st.initialFen, st.moveHistory)
        val g = SavedGame(
            id = gameId,
            timestampMs = startMs,
            initialFen = st.initialFen,
            movesUci = st.moveHistory.toList(),
            evalsWhiteCp = List(st.moveHistory.size + 1) { null },
            whiteOnBottom = playerWhite,
            persona = "vs ${botPersona.label}",
            openingName = op.ifBlank { "Bot Match" },
            avgAccuracy = 0,
            avgCpl = 0,
            mistakes = emptyList(),
            moveGrades = List(st.moveHistory.size) { null },
            needsReview = needsReview,
            endReason = reason
        )
        GameVault.upsertGame(this, g)
    }

    override fun onDestroy() {
        saveCurrentGame(needsReview = stateHistory.size >= 5, reason = if (gameOver) "Finished" else "Exited")
        thinkJob?.cancel()
        scope.cancel()
        stockfish.stop()
        super.onDestroy()
    }
}
