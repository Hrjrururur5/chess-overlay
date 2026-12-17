package com.chessvision.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*

class AnalysisActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_GAME_ID = "game_id"
        const val EXTRA_AUTO_REVIEW = "auto_review"
    }

    private lateinit var boardView: ChessBoardView
    private lateinit var evalGraph: EvalGraphView
    private lateinit var tvTitle: TextView
    private lateinit var tvSubtitle: TextView
    private lateinit var tvEval: TextView
    private lateinit var tvPv: TextView
    private lateinit var tvMoveList: TextView
    private lateinit var btnTrainer: TextView
    private lateinit var btnToggleReport: TextView
    private lateinit var trainerCard: LinearLayout
    private lateinit var tvTrainerPrompt: TextView
    private lateinit var tvTrainerFeedback: TextView
    private lateinit var btnDeleteOrReset: TextView
    private lateinit var reviewSummaryCard: LinearLayout
    private lateinit var tvWhiteAccBox: TextView
    private lateinit var tvBlackAccBox: TextView
    private lateinit var tvWhiteEstElo: TextView
    private lateinit var tvBlackEstElo: TextView
    private lateinit var tvReviewStatus: TextView
    private lateinit var phaseRowContainer: LinearLayout
    private lateinit var classificationTableContainer: LinearLayout
    private lateinit var btnRunFullReview: TextView
    private lateinit var coachGradeIcon: GradeIconView
    private lateinit var tvCoachHeadline: TextView
    private lateinit var tvCoachExplanation: TextView
    private lateinit var btnShowFollowUp: TextView

    private lateinit var stockfish: StockfishEngine
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var evalJob: Job? = null
    private var fullReviewJob: Job? = null
    private var followUpJob: Job? = null

    private var savedGame: SavedGame? = null
    private var initialFen: String = ChessRules.START_FEN
    private var movesUci = mutableListOf<String>()
    private var states = mutableListOf<BoardState>()
    private var sans = mutableListOf<String>()
    private var evalsWhiteCp = mutableListOf<Int?>()
    private var moveGrades = mutableListOf<String?>()
    private var plyExplanations = HashMap<Int, String>()
    private var plyFollowUpPvs = HashMap<Int, List<String>>()
    private var plyBestUcis = HashMap<Int, String>()
    private var currentPly: Int = 0
    private var reviewMoveTimeMs: Long = 300L
    private var reviewDepth: Int = 16

    // Mistake Retry state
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
        btnToggleReport = findViewById(R.id.btnToggleReport)
        trainerCard = findViewById(R.id.trainerBannerCard)
        tvTrainerPrompt = findViewById(R.id.tvTrainerPrompt)
        tvTrainerFeedback = findViewById(R.id.tvTrainerFeedback)
        btnDeleteOrReset = findViewById(R.id.btnDeleteGame)
        reviewSummaryCard = findViewById(R.id.reviewSummaryCard)
        tvWhiteAccBox = findViewById(R.id.tvWhiteAccBox)
        tvBlackAccBox = findViewById(R.id.tvBlackAccBox)
        tvWhiteEstElo = findViewById(R.id.tvWhiteEstElo)
        tvBlackEstElo = findViewById(R.id.tvBlackEstElo)
        tvReviewStatus = findViewById(R.id.tvReviewStatus)
        phaseRowContainer = findViewById(R.id.phaseRowContainer)
        classificationTableContainer = findViewById(R.id.classificationTableContainer)
        btnRunFullReview = findViewById(R.id.btnRunFullReview)
        coachGradeIcon = findViewById(R.id.coachGradeIcon)
        tvCoachHeadline = findViewById(R.id.tvCoachHeadline)
        tvCoachExplanation = findViewById(R.id.tvCoachExplanation)
        btnShowFollowUp = findViewById(R.id.btnShowFollowUp)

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
            tvTitle.text = g.openingName.ifBlank { "Game Review" }
            tvSubtitle.text = "${g.formattedDate()} • ${g.persona} • ${g.endReason}"
            btnDeleteOrReset.text = "Delete"
            reviewSummaryCard.visibility = View.VISIBLE
            if (trainerMistakes.isNotEmpty()) {
                btnTrainer.visibility = View.VISIBLE
                btnTrainer.text = "Retry (${trainerMistakes.size})"
            }
        } else {
            initialFen = ChessRules.START_FEN
            movesUci.clear()
            evalsWhiteCp = mutableListOf(0)
            tvTitle.text = "Analysis Board"
            tvSubtitle.text = "Stockfish 19 Offline Analysis"
            btnDeleteOrReset.text = "Reset"
            btnToggleReport.visibility = View.GONE
        }

        rebuildReplay()
        currentPly = if (savedGame != null) 0 else 0
        refreshChessComReportCard()

        // Depth selector chips (Fast / Standard / Deep)
        val chipFast = findViewById<TextView>(R.id.chipDepthFast)
        val chipStd = findViewById<TextView>(R.id.chipDepthStd)
        val chipDeep = findViewById<TextView>(R.id.chipDepthDeep)
        fun selectDepth(ms: Long, active: TextView) {
            reviewMoveTimeMs = ms
            reviewDepth = when { ms <= 180L -> 12; ms >= 500L -> 20; else -> 16 }
            for (tv in listOf(chipFast, chipStd, chipDeep)) {
                val on = tv === active
                tv.setBackgroundResource(if (on) R.drawable.bg_cc_chip_active else R.drawable.bg_cc_chip)
                tv.setTextColor(Color.parseColor(if (on) "#FFFFFF" else "#C3C1BE"))
            }
        }
        chipFast.setOnClickListener { selectDepth(150L, chipFast) }
        chipStd.setOnClickListener { selectDepth(300L, chipStd) }
        chipDeep.setOnClickListener { selectDepth(600L, chipDeep) }

        btnToggleReport.setOnClickListener {
            val show = reviewSummaryCard.visibility != View.VISIBLE
            reviewSummaryCard.visibility = if (show) View.VISIBLE else View.GONE
        }

        findViewById<TextView>(R.id.btnAnalysisBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnNavStart).setOnClickListener { stopFollowUp(); exitTrainerIfActive(); goToPly(0, playSound = false) }
        findViewById<TextView>(R.id.btnNavPrev).setOnClickListener { stopFollowUp(); exitTrainerIfActive(); goToPly(currentPly - 1, playSound = true) }
        findViewById<TextView>(R.id.btnNavNext).setOnClickListener { stopFollowUp(); exitTrainerIfActive(); goToPly(currentPly + 1, playSound = true) }
        findViewById<TextView>(R.id.btnNavEnd).setOnClickListener { stopFollowUp(); exitTrainerIfActive(); goToPly(states.lastIndex, playSound = false) }
        findViewById<TextView>(R.id.btnNavFlip).setOnClickListener { boardView.whiteOnBottom = !boardView.whiteOnBottom }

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
            stopFollowUp()
            val g = savedGame
            if (g != null) {
                GameVault.deleteGame(this, g.id)
                Toast.makeText(this, "Game deleted", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                movesUci.clear()
                evalsWhiteCp = mutableListOf(0)
                moveGrades.clear()
                plyExplanations.clear()
                plyFollowUpPvs.clear()
                rebuildReplay()
                goToPly(0, playSound = false)
            }
        }

        btnShowFollowUp.setOnClickListener {
            playFollowUpAnimation()
        }

        btnTrainer.setOnClickListener {
            stopFollowUp()
            if (trainerActive) {
                exitTrainerIfActive()
                goToPly(currentPly, playSound = false)
            } else if (trainerMistakes.isNotEmpty()) {
                reviewSummaryCard.visibility = View.GONE
                trainerActive = true
                trainerIdx = 0
                trainerSolved = 0
                btnTrainer.text = "Exit"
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
                tvTrainerFeedback.text = "Hint: try moving the piece on $sq."
                tvTrainerFeedback.setTextColor(Color.parseColor("#1BADA6"))
            }
        }

        findViewById<TextView>(R.id.btnTrainerReveal).setOnClickListener {
            val m = trainerMistakes.getOrNull(trainerIdx) ?: return@setOnClickListener
            val st = ChessRules.parseFen(m.fenBefore)
            val san = if (st != null) ChessRules.uciToSan(st, m.bestUci) else m.bestUci
            boardView.bestArrowUci = m.bestUci
            tvTrainerFeedback.text = "Best move was $san (saves ${String.format("%.1f", m.cplDrop / 100.0)} pawns)."
            tvTrainerFeedback.setTextColor(Color.parseColor("#F0C15C"))
        }

        findViewById<TextView>(R.id.btnTrainerNext).setOnClickListener {
            if (trainerIdx + 1 < trainerMistakes.size) {
                trainerIdx++
                loadCurrentMistakeDrill()
            } else {
                Toast.makeText(this, "Retry complete! Solved $trainerSolved/${trainerMistakes.size}", Toast.LENGTH_LONG).show()
                exitTrainerIfActive()
                goToPly(currentPly, playSound = false)
            }
        }

        btnRunFullReview.setOnClickListener {
            runFullStockfishGameReview()
        }

        evalGraph.mistakePlies = trainerMistakes.map { it.plyIndex + 1 }.toSet()
        evalGraph.onPlySelected = { ply ->
            stopFollowUp()
            exitTrainerIfActive()
            goToPly(ply, playSound = false)
        }

        boardView.onUserMove = { move ->
            stopFollowUp()
            if (trainerActive) {
                handleTrainerAttempt(move)
            } else {
                val stBefore = states[currentPly]
                val stAfter = ChessRules.applyMove(stBefore, move)
                ChessSoundPlayer.playForMove(stBefore, move, stAfter)
                while (movesUci.size > currentPly) movesUci.removeAt(movesUci.lastIndex)
                movesUci.add(move.uci)
                while (evalsWhiteCp.size > movesUci.size + 1) evalsWhiteCp.removeAt(evalsWhiteCp.lastIndex)
                while (evalsWhiteCp.size < movesUci.size + 1) evalsWhiteCp.add(null)
                while (moveGrades.size > movesUci.size) moveGrades.removeAt(moveGrades.lastIndex)
                while (moveGrades.size < movesUci.size) moveGrades.add(null)
                rebuildReplay()
                goToPly(states.lastIndex, playSound = false)
            }
        }

        scope.launch {
            stockfish.start()
            val autoReview = intent.getBooleanExtra(EXTRA_AUTO_REVIEW, false)
            val missingGrades = savedGame != null && movesUci.size >= 2 && moveGrades.count { it != null } < movesUci.size / 2
            goToPly(if (savedGame != null) states.lastIndex else 0, playSound = false)
            if (autoReview || missingGrades) {
                runFullStockfishGameReview()
            }
        }
    }

    private fun stopFollowUp() {
        followUpJob?.cancel()
        followUpJob = null
        btnShowFollowUp.text = "Show Follow-Up"
    }

    /**
     * Chess.com-style "Show Follow-Up": animates Stockfish's top 4-5 move refutation / tactic
     * right on the board with sounds, then cleanly restores the reviewed position.
     */
    private fun playFollowUpAnimation() {
        if (followUpJob?.isActive == true) {
            stopFollowUp()
            goToPly(currentPly, playSound = false)
            return
        }
        val baseState = states.getOrNull(currentPly) ?: return
        val pv = plyFollowUpPvs[currentPly]
        if (pv.isNullOrEmpty()) {
            Toast.makeText(this, "Wait for engine line to finish analyzing...", Toast.LENGTH_SHORT).show()
            return
        }

        btnShowFollowUp.text = "Stop Line"
        followUpJob = scope.launch {
            var cur = baseState
            val maxSteps = minOf(5, pv.size)
            for (i in 0 until maxSteps) {
                if (!isActive) break
                val uci = pv[i]
                val legal = ChessRules.findLegalMove(cur, uci) ?: break
                val next = ChessRules.applyMove(cur, legal)
                boardView.bestArrowUci = null
                boardView.moveGradeBadge = null
                boardView.boardState = next
                boardView.lastMoveUci = legal.uci
                ChessSoundPlayer.playForMove(cur, legal, next)
                cur = next
                delay(720L)
            }
            delay(650L)
            btnShowFollowUp.text = "Show Follow-Up"
            goToPly(currentPly, playSound = false)
        }
    }

    private fun rebuildReplay() {
        val (stList, sanList) = ChessRules.replayMoves(initialFen, movesUci)
        states = stList.toMutableList()
        sans = sanList.toMutableList()
        while (evalsWhiteCp.size < states.size) evalsWhiteCp.add(null)
        while (moveGrades.size < movesUci.size) moveGrades.add(null)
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
            val gSym = moveGrades.getOrNull(i)?.let { runCatching { MoveGrade.valueOf(it) }.getOrNull() }?.let {
                when (it) {
                    MoveGrade.BRILLIANT -> "!!"
                    MoveGrade.GREAT -> "!"
                    MoveGrade.TRICKY -> "⚡"
                    MoveGrade.INACCURACY -> "?!"
                    MoveGrade.MISTAKE -> "?"
                    MoveGrade.BLUNDER -> "??"
                    else -> ""
                }
            } ?: ""
            val tok = "${sans[i]}$gSym"
            sb.append(if (i == currentPly - 1) "[$tok]" else tok)
        }
        tvMoveList.text = sb.toString()
    }

    private fun goToPly(ply: Int, playSound: Boolean) {
        val prevPly = currentPly
        currentPly = ply.coerceIn(0, states.lastIndex)
        val st = states[currentPly]
        boardView.boardState = st
        val lastUci = if (currentPly > 0) movesUci.getOrNull(currentPly - 1) else null
        boardView.lastMoveUci = lastUci
        boardView.hintOriginSquare = null
        boardView.bestArrowUci = plyBestUcis[currentPly]

        val gradeName = if (currentPly > 0) moveGrades.getOrNull(currentPly - 1) else null
        val gradeEnum = gradeName?.let { runCatching { MoveGrade.valueOf(it) }.getOrNull() }
        boardView.moveGradeBadge = if (lastUci != null && lastUci.length >= 4 && gradeEnum != null) {
            lastUci.substring(2, 4) to gradeEnum
        } else null

        if (playSound && currentPly != prevPly && currentPly > 0 && lastUci != null) {
            val stBefore = states[currentPly - 1]
            val legal = ChessRules.findLegalMove(stBefore, lastUci)
            if (legal != null) {
                if (gradeEnum == MoveGrade.BRILLIANT || gradeEnum == MoveGrade.GREAT) {
                    ChessSoundPlayer.playBrilliant()
                } else {
                    ChessSoundPlayer.playForMove(stBefore, legal, st)
                }
            }
        }

        evalGraph.currentPly = currentPly
        renderMoveListText()
        updateCoachCardForCurrentPly(gradeEnum)

        val opening = OpeningBook.detectOpeningName(initialFen, movesUci.take(currentPly))
        if (savedGame == null && opening.isNotBlank()) {
            tvTitle.text = opening
        }

        analyzeCurrentState(st)
    }

    private fun updateCoachCardForCurrentPly(gradeEnum: MoveGrade?) {
        if (currentPly == 0) {
            coachGradeIcon.grade = MoveGrade.BOOK
            tvCoachHeadline.text = "Starting Position"
            tvCoachExplanation.text = "Step forward with > or tap Start Game Review to inspect every move."
            return
        }
        val moveIdx = currentPly - 1
        val san = sans.getOrNull(moveIdx) ?: movesUci.getOrNull(moveIdx) ?: ""
        val grade = gradeEnum ?: MoveGrade.GOOD
        coachGradeIcon.grade = grade
        tvCoachHeadline.text = "$san is ${grade.title}"
        tvCoachHeadline.setTextColor(Color.parseColor(grade.colorHex))

        val cached = plyExplanations[moveIdx]
        if (cached != null) {
            tvCoachExplanation.text = cached
        } else {
            val before = states.getOrNull(moveIdx)
            val after = states.getOrNull(currentPly)
            val uci = movesUci.getOrNull(moveIdx)
            if (before != null && after != null && uci != null) {
                val explain = CoachExplainer.explainMove(
                    stateBefore = before,
                    stateAfter = after,
                    playedUci = uci,
                    bestUci = plyBestUcis[moveIdx],
                    grade = grade,
                    moverSide = before.sideToMove,
                    isMyMove = (before.sideToMove == 'w') == boardView.whiteOnBottom,
                    cplDrop = 0,
                    pvAfterMove = plyFollowUpPvs[currentPly] ?: emptyList(),
                    bestPvBefore = plyFollowUpPvs[moveIdx] ?: emptyList(),
                    myAfterCp = (evalsWhiteCp.getOrNull(currentPly) ?: 0) * if (before.sideToMove == 'w') 1 else -1
                )
                tvCoachExplanation.text = explain
            } else {
                tvCoachExplanation.text = "Tap Start Game Review for deep tactical coaching."
            }
        }
    }

    private fun refreshChessComReportCard() {
        val g = savedGame ?: return
        val stats = CoachExplainer.computeFullStats(
            initialFen = initialFen,
            movesUci = movesUci,
            evalsWhiteCp = evalsWhiteCp,
            moveGrades = moveGrades,
            states = states
        )

        tvWhiteAccBox.text = if (stats.whiteAccuracy > 0) "${stats.whiteAccuracy}%" else "--"
        tvBlackAccBox.text = if (stats.blackAccuracy > 0) "${stats.blackAccuracy}%" else "--"
        tvWhiteEstElo.text = if (stats.whiteEstElo > 0) "Game Rating: ${stats.whiteEstElo}" else "Est. --"
        tvBlackEstElo.text = if (stats.blackEstElo > 0) "Game Rating: ${stats.blackEstElo}" else "Est. --"
        tvReviewStatus.text = g.endReason

        // Opening / Middlegame / Endgame phase chips
        phaseRowContainer.removeAllViews()
        val density = resources.displayMetrics.density
        for ((idx, ph) in stats.phases.withIndex()) {
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_cc_chip)
                val pad = (6 * density).toInt()
                setPadding(pad, pad, pad, pad)
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                if (idx < stats.phases.lastIndex) lp.marginEnd = (6 * density).toInt()
                layoutParams = lp
            }
            val tName = TextView(this).apply {
                text = ph.phaseName
                setTextColor(Color.parseColor("#ABA9A6"))
                textSize = 10f
            }
            val tVal = TextView(this).apply {
                text = "${ph.label} (${ph.accuracy}%)"
                setTextColor(Color.parseColor(ph.colorHex))
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
            }
            chip.addView(tName)
            chip.addView(tVal)
            phaseRowContainer.addView(chip)
        }

        // Side-by-side Move Classification Table (exact Chess.com layout!)
        classificationTableContainer.removeAllViews()
        val order = listOf(
            MoveGrade.BRILLIANT,
            MoveGrade.GREAT,
            MoveGrade.TRICKY,
            MoveGrade.BEST,
            MoveGrade.EXCELLENT,
            MoveGrade.GOOD,
            MoveGrade.BOOK,
            MoveGrade.INACCURACY,
            MoveGrade.MISTAKE,
            MoveGrade.MISS,
            MoveGrade.BLUNDER
        )
        for (grade in order) {
            val wc = stats.whiteCounts[grade] ?: 0
            val bc = stats.blackCounts[grade] ?: 0
            if (wc == 0 && bc == 0 && (grade == MoveGrade.BRILLIANT || grade == MoveGrade.TRICKY || grade == MoveGrade.MISS)) {
                continue
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pv = (3 * density).toInt()
                setPadding(4, pv, 4, pv)
            }
            val wTv = TextView(this).apply {
                text = wc.toString()
                setTextColor(if (wc > 0) Color.parseColor(grade.colorHex) else Color.parseColor("#6E6C6A"))
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val labelBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams((142 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val icon = GradeIconView(this).apply {
                this.grade = grade
                val sz = (22 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (6 * density).toInt() }
            }
            val lTv = TextView(this).apply {
                text = grade.title
                setTextColor(Color.parseColor("#E2E2E2"))
                textSize = 12f
            }
            labelBox.addView(icon)
            labelBox.addView(lTv)

            val bTv = TextView(this).apply {
                text = bc.toString()
                setTextColor(if (bc > 0) Color.parseColor(grade.colorHex) else Color.parseColor("#6E6C6A"))
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.START
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(wTv)
            row.addView(labelBox)
            row.addView(bTv)
            classificationTableContainer.addView(row)
        }
    }

    private fun runFullStockfishGameReview() {
        val g = savedGame ?: return
        if (states.size <= 1) return
        stopFollowUp()
        evalJob?.cancel()
        fullReviewJob?.cancel()
        btnRunFullReview.isEnabled = false
        btnRunFullReview.text = "Reviewing..."

        fullReviewJob = scope.launch {
            val totalPlies = states.size
            val topCps = arrayOfNulls<Int>(totalPlies)
            val secCps = arrayOfNulls<Int>(totalPlies)
            val bestUcis = arrayOfNulls<String>(totalPlies)
            val pvs = arrayOfNulls<List<String>>(totalPlies)

            for (i in 0 until totalPlies) {
                if (!isActive) break
                tvReviewStatus.text = "Move ${i + 1}/$totalPlies"
                val st = states[i]
                val res = stockfish.analyzeObjectiveDepth(st.toUciPositionCommand(), st.toFen(), reviewDepth)
                if (res != null) {
                    topCps[i] = res.topWhiteCp(st.sideToMove)
                    secCps[i] = res.secondWhiteCp(st.sideToMove)
                    bestUcis[i] = res.topEngineMove
                    pvs[i] = res.pvMoves
                    plyBestUcis[i] = res.topEngineMove
                    plyFollowUpPvs[i] = res.pvMoves
                    if (i < evalsWhiteCp.size) evalsWhiteCp[i] = topCps[i]
                }
            }

            val reviewer = LiveMoveReviewer()
            val newGrades = ArrayList<String?>(movesUci.size)
            val newMistakes = ArrayList<MistakeEntry>()
            val myAccs = ArrayList<Double>()
            val myCpls = ArrayList<Int>()
            plyExplanations.clear()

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
                    pvAfterMove = pvs[plyIdx + 1] ?: emptyList(),
                    bestPvBefore = pvs[plyIdx] ?: emptyList(),
                    isBookPosition = isBook,
                    recordIntoSession = isMine
                )
                newGrades.add(rev.grade.name)
                plyExplanations[plyIdx] = rev.detail

                if (isMine && topCps[plyIdx] != null && rev.grade != MoveGrade.BOOK) {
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
            refreshChessComReportCard()
            tvReviewStatus.text = "Done"
            if (newMistakes.isNotEmpty()) {
                btnTrainer.visibility = View.VISIBLE
                btnTrainer.text = "Retry (${newMistakes.size})"
            }
            btnRunFullReview.isEnabled = true
            btnRunFullReview.text = "Re-Run Game Review"
            goToPly(currentPly, playSound = false)
            ChessSoundPlayer.playBrilliant()
        }
    }

    private fun analyzeCurrentState(st: BoardState) {
        evalJob?.cancel()
        tvPv.text = "Analyzing..."
        evalJob = scope.launch {
            val res = stockfish.analyzeObjective(
                positionCmd = st.toUciPositionCommand(),
                fen = st.toFen(),
                moveTimeMs = 420L,
                onProgress = { partial ->
                    launch(Dispatchers.Main) {
                        if (!trainerActive && followUpJob?.isActive != true) showEngineOutput(st, partial)
                    }
                }
            )
            if (res != null && !trainerActive && followUpJob?.isActive != true) {
                val wCp = res.topWhiteCp(st.sideToMove)
                plyBestUcis[currentPly] = res.bestMove
                plyFollowUpPvs[currentPly] = res.pvMoves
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
        val wCp = res.topWhiteCp(st.sideToMove)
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
                    wCp >= 80 -> "#81B64C"
                    wCp <= -80 -> "#EF4444"
                    else -> "#FFFFFF"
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
        boardView.moveGradeBadge = null

        val playedSan = ChessRules.uciToSan(st, m.playedUci)
        tvTrainerPrompt.text =
            "Retry ${trainerIdx + 1}/${trainerMistakes.size}  •  You played $playedSan (-${String.format("%.1f", m.cplDrop / 100.0)})"
        tvTrainerFeedback.text = "Tap a piece to find a stronger move."
        tvTrainerFeedback.setTextColor(Color.parseColor("#C3C1BE"))
        tvEval.text = "?"
        tvPv.text = "Retry Mistake active"
    }

    private fun handleTrainerAttempt(move: LegalMove) {
        val m = trainerMistakes.getOrNull(trainerIdx) ?: return
        val st = ChessRules.parseFen(m.fenBefore) ?: return
        val attemptedSan = ChessRules.uciToSan(st, move.uci)
        val bestSan = ChessRules.uciToSan(st, m.bestUci)

        if (move.uci == m.bestUci) {
            trainerSolved++
            val after = ChessRules.applyMove(st, move)
            boardView.boardState = after
            boardView.lastMoveUci = move.uci
            boardView.hintOriginSquare = null
            boardView.bestArrowUci = null
            boardView.moveGradeBadge = move.uci.substring(2, 4) to MoveGrade.BEST
            ChessSoundPlayer.playBrilliant()
            tvTrainerFeedback.text = "✓ Best move! $bestSan was Stockfish's top choice."
            tvTrainerFeedback.setTextColor(Color.parseColor("#81B64C"))
        } else {
            tvTrainerFeedback.text = "Checking $attemptedSan..."
            tvTrainerFeedback.setTextColor(Color.parseColor("#F0C15C"))
            val after = ChessRules.applyMove(st, move)
            evalJob?.cancel()
            evalJob = scope.launch {
                val res = stockfish.analyzeObjective(after.toUciPositionCommand(), after.toFen(), 240L)
                val mySide = st.sideToMove
                val afterWCp = res?.topWhiteCp(after.sideToMove)
                val myBefore = if (mySide == 'w') m.evalBeforeCp else -m.evalBeforeCp
                val myAfter = if (afterWCp != null) (if (mySide == 'w') afterWCp else -afterWCp) else myBefore - 200
                val loss = (myBefore - myAfter).coerceAtLeast(0)
                if (loss <= 45) {
                    trainerSolved++
                    boardView.boardState = after
                    boardView.lastMoveUci = move.uci
                    boardView.hintOriginSquare = null
                    boardView.moveGradeBadge = move.uci.substring(2, 4) to MoveGrade.EXCELLENT
                    ChessSoundPlayer.playBrilliant()
                    tvTrainerFeedback.text = "✓ Excellent! $attemptedSan is nearly as strong as $bestSan."
                    tvTrainerFeedback.setTextColor(Color.parseColor("#81B64C"))
                } else {
                    ChessSoundPlayer.playError()
                    tvTrainerFeedback.text = "✗ $attemptedSan drops ${String.format("%.1f", loss / 100.0)}. Try again or tap Hint."
                    tvTrainerFeedback.setTextColor(Color.parseColor("#EF4444"))
                }
            }
        }
    }

    private fun exitTrainerIfActive() {
        if (!trainerActive) return
        trainerActive = false
        trainerCard.visibility = View.GONE
        btnTrainer.text = "Retry (${trainerMistakes.size})"
    }

    private fun copyToClipboard(label: String, text: String, msg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        stopFollowUp()
        evalJob?.cancel()
        fullReviewJob?.cancel()
        scope.cancel()
        stockfish.stop()
        super.onDestroy()
    }
}
