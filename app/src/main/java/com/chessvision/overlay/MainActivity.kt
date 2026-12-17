package com.chessvision.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import java.io.File
import java.util.UUID

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "chessvision_prefs"
        const val KEY_PERSONA = "persona"
        const val KEY_HUMAN_ELO = "human_elo"
        const val KEY_TARGET_ACC = "target_accuracy"
        const val KEY_THINK_MS = "think_time_ms"
        const val KEY_COACH_HINT = "coach_hint_mode"
        const val KEY_USE_BOOK = "use_opening_book"
        const val KEY_BOARD_THEME = "board_theme"
        const val KEY_SOUND = "sound_enabled"
    }

    private lateinit var tvStatusOverlay: TextView
    private lateinit var tvStatusEngine: TextView
    private lateinit var tvStatusModel: TextView
    private lateinit var tvThinkTime: TextView
    private lateinit var seekThinkTime: SeekBar
    private lateinit var tvHumanElo: TextView
    private lateinit var seekHumanElo: SeekBar
    private lateinit var humanEloContainer: LinearLayout
    private lateinit var tvTargetAccuracy: TextView
    private lateinit var seekTargetAccuracy: SeekBar
    private lateinit var targetAccuracyContainer: LinearLayout
    private lateinit var chipCoachMode: TextView
    private lateinit var chipHumanBook: TextView
    private lateinit var btnOverlayPermission: Button
    private lateinit var btnLaunchOverlay: Button
    private lateinit var tvVaultCount: TextView
    private lateinit var vaultGamesContainer: LinearLayout
    private lateinit var homeRecentContainer: LinearLayout
    private lateinit var homeUnreviewedCard: LinearLayout
    private lateinit var tvHomeUnreviewedTitle: TextView
    private lateinit var tvHomeUnreviewedSub: TextView
    private lateinit var btnHomeReviewNow: TextView
    private lateinit var tvHomePuzzleElo: TextView
    private lateinit var tvHomeSavedGames: TextView
    private lateinit var tvTabPuzzleSummary: TextView
    private lateinit var botRosterContainer: LinearLayout
    private lateinit var btnBoardTheme: TextView
    private lateinit var btnSoundToggle: TextView
    private lateinit var stickyPlayBar: LinearLayout

    private lateinit var tabHome: LinearLayout
    private lateinit var tabBots: LinearLayout
    private lateinit var tabPuzzles: LinearLayout
    private lateinit var tabReview: LinearLayout
    private lateinit var tabOverlay: LinearLayout
    private lateinit var navViews: List<Pair<TextView, LinearLayout>>

    private var thinkTimeMs: Long = 800L
    private var selectedPersona: PlayerPersona = PlayerPersona.MAGNUS
    private var humanElo: Int = 1550
    private var targetAccuracy: Int = 86
    private var coachHintMode: Boolean = false
    private var useOpeningBook: Boolean = true
    private var boardTheme: BoardTheme = BoardTheme.CHESS_COM
    private var botPlayWhite: Boolean = true

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatus() }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            savePrefs()
            val serviceIntent = Intent(this, ChessOverlayService::class.java).apply {
                putExtra(ChessOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ChessOverlayService.EXTRA_RESULT_DATA, result.data)
                putExtra(ChessOverlayService.EXTRA_THINK_TIME_MS, thinkTimeMs)
                putExtra(ChessOverlayService.EXTRA_PERSONA, selectedPersona.name)
                putExtra(ChessOverlayService.EXTRA_HUMAN_ELO, humanElo)
                putExtra(ChessOverlayService.EXTRA_TARGET_ACCURACY, targetAccuracy)
                putExtra(ChessOverlayService.EXTRA_COACH_HINT_MODE, coachHintMode)
                putExtra(ChessOverlayService.EXTRA_USE_BOOK, useOpeningBook)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(this, "Floating HUD launched! Open your chess app.", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Screen capture permission is required.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        loadPrefs()

        tabHome = findViewById(R.id.tabHome)
        tabBots = findViewById(R.id.tabBots)
        tabPuzzles = findViewById(R.id.tabPuzzles)
        tabReview = findViewById(R.id.tabReview)
        tabOverlay = findViewById(R.id.tabOverlay)
        stickyPlayBar = findViewById(R.id.stickyPlayBar)

        navViews = listOf(
            findViewById<TextView>(R.id.navHome) to tabHome,
            findViewById<TextView>(R.id.navBots) to tabBots,
            findViewById<TextView>(R.id.navPuzzles) to tabPuzzles,
            findViewById<TextView>(R.id.navReview) to tabReview,
            findViewById<TextView>(R.id.navOverlay) to tabOverlay
        )
        for ((nav, tab) in navViews) {
            nav.setOnClickListener { selectTab(tab) }
        }

        btnBoardTheme = findViewById(R.id.btnBoardTheme)
        btnSoundToggle = findViewById(R.id.btnSoundToggle)
        refreshTopHeaderToggles()
        btnBoardTheme.setOnClickListener {
            val all = BoardTheme.values()
            boardTheme = all[(boardTheme.ordinal + 1) % all.size]
            savePrefs()
            refreshTopHeaderToggles()
        }
        btnSoundToggle.setOnClickListener {
            ChessSoundPlayer.enabled = !ChessSoundPlayer.enabled
            savePrefs()
            refreshTopHeaderToggles()
            if (ChessSoundPlayer.enabled) ChessSoundPlayer.playMove()
        }

        // Home tab views
        homeUnreviewedCard = findViewById(R.id.homeUnreviewedCard)
        tvHomeUnreviewedTitle = findViewById(R.id.tvHomeUnreviewedTitle)
        tvHomeUnreviewedSub = findViewById(R.id.tvHomeUnreviewedSub)
        btnHomeReviewNow = findViewById(R.id.btnHomeReviewNow)
        tvHomePuzzleElo = findViewById(R.id.tvHomePuzzleElo)
        tvHomeSavedGames = findViewById(R.id.tvHomeSavedGames)
        homeRecentContainer = findViewById(R.id.homeRecentContainer)

        findViewById<TextView>(R.id.btnHomePlayBots).setOnClickListener { selectTab(tabBots) }
        findViewById<TextView>(R.id.btnHomePuzzles).setOnClickListener { selectTab(tabPuzzles) }
        findViewById<TextView>(R.id.btnHomeImportPgn).setOnClickListener { showImportPgnDialog() }
        findViewById<TextView>(R.id.btnHomeQuickOverlay).setOnClickListener { launchOverlayFlow() }
        findViewById<TextView>(R.id.btnStickyPlay).setOnClickListener { selectTab(tabBots) }

        // Bots tab views
        botRosterContainer = findViewById(R.id.botRosterContainer)
        val chipSideW = findViewById<TextView>(R.id.chipBotSideWhite)
        val chipSideB = findViewById<TextView>(R.id.chipBotSideBlack)
        fun refreshBotSideChips() {
            chipSideW.setBackgroundResource(if (botPlayWhite) R.drawable.bg_cc_chip_active else R.drawable.bg_cc_chip)
            chipSideW.setTextColor(Color.parseColor(if (botPlayWhite) "#FFFFFF" else "#C3C1BE"))
            chipSideB.setBackgroundResource(if (!botPlayWhite) R.drawable.bg_cc_chip_active else R.drawable.bg_cc_chip)
            chipSideB.setTextColor(Color.parseColor(if (!botPlayWhite) "#FFFFFF" else "#C3C1BE"))
        }
        chipSideW.setOnClickListener { botPlayWhite = true; refreshBotSideChips() }
        chipSideB.setOnClickListener { botPlayWhite = false; refreshBotSideChips() }
        refreshBotSideChips()
        buildBotRoster()

        // Puzzles tab views
        tvTabPuzzleSummary = findViewById(R.id.tvTabPuzzleSummary)
        findViewById<TextView>(R.id.btnStartStandardPuzzles).setOnClickListener {
            startActivity(Intent(this, PuzzleActivity::class.java).putExtra(PuzzleActivity.EXTRA_RUSH_MODE, false))
        }
        findViewById<TextView>(R.id.btnStartPuzzleRush).setOnClickListener {
            startActivity(Intent(this, PuzzleActivity::class.java).putExtra(PuzzleActivity.EXTRA_RUSH_MODE, true))
        }

        // Review tab views
        tvVaultCount = findViewById(R.id.tvVaultCount)
        vaultGamesContainer = findViewById(R.id.vaultGamesContainer)
        findViewById<TextView>(R.id.btnReviewImportPgn).setOnClickListener { showImportPgnDialog() }
        findViewById<TextView>(R.id.btnOpenAnalysis).setOnClickListener {
            startActivity(Intent(this, AnalysisActivity::class.java))
        }

        // Overlay tab views
        tvStatusOverlay = findViewById(R.id.tvStatusOverlay)
        tvStatusEngine = findViewById(R.id.tvStatusEngine)
        tvStatusModel = findViewById(R.id.tvStatusModel)
        tvThinkTime = findViewById(R.id.tvThinkTime)
        seekThinkTime = findViewById(R.id.seekThinkTime)
        tvHumanElo = findViewById(R.id.tvHumanElo)
        seekHumanElo = findViewById(R.id.seekHumanElo)
        humanEloContainer = findViewById(R.id.humanEloContainer)
        tvTargetAccuracy = findViewById(R.id.tvTargetAccuracy)
        seekTargetAccuracy = findViewById(R.id.seekTargetAccuracy)
        targetAccuracyContainer = findViewById(R.id.targetAccuracyContainer)
        chipCoachMode = findViewById(R.id.chipCoachMode)
        chipHumanBook = findViewById(R.id.chipHumanBook)
        btnOverlayPermission = findViewById(R.id.btnOverlayPermission)
        btnLaunchOverlay = findViewById(R.id.btnLaunchOverlay)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setupOverlayTabControls()
        selectTab(tabHome)
    }

    private fun selectTab(target: LinearLayout) {
        stickyPlayBar.visibility = if (target === tabHome) View.VISIBLE else View.GONE
        for ((nav, tab) in navViews) {
            val active = (tab === target)
            val color = Color.parseColor(if (active) "#81B64C" else "#8B8987")
            tab.visibility = if (active) View.VISIBLE else View.GONE
            nav.setTextColor(color)
            nav.compoundDrawables.getOrNull(1)?.mutate()?.let { d ->
                DrawableCompat.setTint(d, color)
                nav.setCompoundDrawablesWithIntrinsicBounds(null, d, null, null)
            }
        }
    }

    private fun refreshTopHeaderToggles() {
        btnBoardTheme.text = "Board: ${boardTheme.label}"
        btnSoundToggle.text = if (ChessSoundPlayer.enabled) "Sound: ON" else "Sound: OFF"
        btnSoundToggle.setTextColor(Color.parseColor(if (ChessSoundPlayer.enabled) "#81B64C" else "#8B8987"))
    }

    private fun buildBotRoster() {
        botRosterContainer.removeAllViews()
        val bots = listOf(
            Triple(PlayerPersona.HUMAN, 1100, "Club Beginner (~72% acc) • Makes natural human slips"),
            Triple(PlayerPersona.HUMAN, 1550, "Intermediate Club (~79% acc) • Solid practical play"),
            Triple(PlayerPersona.HUMAN, 1950, "Expert Club (~85% acc) • Tactical & sharp"),
            Triple(PlayerPersona.GAMBIT, 2200, "Wild Sacrificial Gambit (~83% acc) • All-out attack"),
            Triple(PlayerPersona.TAL, 2550, "Mikhail Tal (~86% acc) • Dynamic king hunts"),
            Triple(PlayerPersona.HIKARU, 2700, "Hikaru (~87% acc) • Fast practical blitz energy"),
            Triple(PlayerPersona.KARPOV, 2720, "Karpov (~90% acc) • Positional boa constrictor"),
            Triple(PlayerPersona.KASPAROV, 2760, "Kasparov (~89% acc) • Relentless initiative"),
            Triple(PlayerPersona.FISCHER, 2780, "Fischer (~91% acc) • Crystal classical precision"),
            Triple(PlayerPersona.MAGNUS, 2830, "Magnus (~90% acc) • Universal endgame grinder"),
            Triple(PlayerPersona.MAX, 3400, "Stockfish 19 Max (100%) • Full neural engine strength")
        )
        val density = resources.displayMetrics.density
        for ((persona, elo, desc) in bots) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_cc_card_dark)
                val p = (12 * density).toInt()
                setPadding(p, p, p, p)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = (8 * density).toInt()
                layoutParams = lp
            }

            val avatarBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(
                    Color.parseColor(
                        when {
                            elo >= 2800 -> "#3B2F4A"
                            elo >= 2500 -> "#243E26"
                            elo >= 1900 -> "#25364A"
                            else -> "#383531"
                        }
                    )
                )
            }
            val avatar = ImageView(this).apply {
                setImageResource(R.drawable.ic_bot)
                background = avatarBg
                val sz = (40 * density).toInt()
                val pad = (8 * density).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginEnd = (10 * density).toInt()
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val title = TextView(this).apply {
                text = if (persona == PlayerPersona.HUMAN) "Human Bot ($elo Elo)" else "${persona.label} ($elo)"
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            }
            val sub = TextView(this).apply {
                text = desc
                setTextColor(Color.parseColor("#ABA9A6"))
                textSize = 11f
            }
            textCol.addView(title)
            textCol.addView(sub)

            val playBtn = TextView(this).apply {
                text = "Play"
                setBackgroundResource(R.drawable.bg_cc_btn_green_3d)
                setTextColor(Color.WHITE)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), (11 * density).toInt())
                setOnClickListener {
                    val acc = AccuracyGovernor.defaultAccuracyForPersona(persona, elo)
                    val intent = Intent(this@MainActivity, BotPlayActivity::class.java).apply {
                        putExtra(BotPlayActivity.EXTRA_BOT_PERSONA, persona.name)
                        putExtra(BotPlayActivity.EXTRA_BOT_ELO, elo)
                        putExtra(BotPlayActivity.EXTRA_BOT_ACC, acc)
                        putExtra(BotPlayActivity.EXTRA_PLAYER_WHITE, botPlayWhite)
                    }
                    startActivity(intent)
                }
            }
            card.addView(avatar)
            card.addView(textCol)
            card.addView(playBtn)
            botRosterContainer.addView(card)
        }
    }

    private fun showImportPgnDialog() {
        val input = EditText(this).apply {
            hint = "Paste PGN from Chess.com / Lichess or a FEN..."
            setHintTextColor(Color.parseColor("#8B8987"))
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 10
            setPadding(24, 18, 24, 18)
        }
        AlertDialog.Builder(this)
            .setTitle("Import PGN / FEN for Game Review")
            .setView(input)
            .setPositiveButton("Review Game") { _, _ ->
                val raw = input.text?.toString() ?: ""
                val parsed = ChessRules.parsePgnOrFen(raw)
                if (parsed == null) {
                    Toast.makeText(this, "Could not parse PGN or FEN.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val id = UUID.randomUUID().toString()
                val g = SavedGame(
                    id = id,
                    timestampMs = System.currentTimeMillis(),
                    initialFen = parsed.initialFen,
                    movesUci = parsed.movesUci,
                    evalsWhiteCp = List(parsed.movesUci.size + 1) { null },
                    whiteOnBottom = true,
                    persona = "${parsed.whiteName} vs ${parsed.blackName}",
                    openingName = parsed.opening.ifBlank { "Imported Game" },
                    avgAccuracy = 0,
                    avgCpl = 0,
                    mistakes = emptyList(),
                    moveGrades = List(parsed.movesUci.size) { null },
                    needsReview = true,
                    endReason = "Imported"
                )
                if (parsed.movesUci.isNotEmpty()) GameVault.upsertGame(this, g)
                val intent = Intent(this, AnalysisActivity::class.java).apply {
                    putExtra(AnalysisActivity.EXTRA_GAME_ID, id)
                    putExtra(AnalysisActivity.EXTRA_AUTO_REVIEW, parsed.movesUci.isNotEmpty())
                }
                startActivity(intent)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setupOverlayTabControls() {
        seekThinkTime.progress = ((thinkTimeMs - 200L) / 100L).toInt().coerceIn(0, 25)
        tvThinkTime.text = "${thinkTimeMs} ms"
        seekThinkTime.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                thinkTimeMs = 200L + (progress * 100L)
                tvThinkTime.text = "${thinkTimeMs} ms"
                if (fromUser) savePrefs()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        findViewById<TextView>(R.id.chipFast).setOnClickListener { seekThinkTime.progress = 2; savePrefs() }
        findViewById<TextView>(R.id.chipBalanced).setOnClickListener { seekThinkTime.progress = 6; savePrefs() }
        findViewById<TextView>(R.id.chipDeep).setOnClickListener { seekThinkTime.progress = 13; savePrefs() }

        val personaViews = mapOf(
            PlayerPersona.MAX to findViewById<TextView>(R.id.personaMax),
            PlayerPersona.MAGNUS to findViewById<TextView>(R.id.personaMagnus),
            PlayerPersona.FISCHER to findViewById<TextView>(R.id.personaFischer),
            PlayerPersona.KASPAROV to findViewById<TextView>(R.id.personaKasparov),
            PlayerPersona.KARPOV to findViewById<TextView>(R.id.personaKarpov),
            PlayerPersona.TAL to findViewById<TextView>(R.id.personaTal),
            PlayerPersona.HIKARU to findViewById<TextView>(R.id.personaHikaru),
            PlayerPersona.GAMBIT to findViewById<TextView>(R.id.personaGambit),
            PlayerPersona.HUMAN to findViewById<TextView>(R.id.personaHuman)
        )

        fun formatAccLabel(acc: Int): String = when {
            acc >= 100 -> "100% (Engine Max)"
            acc >= 91 -> "$acc% (GM)"
            acc >= 85 -> "$acc% (Master)"
            acc >= 78 -> "$acc% (Strong Human)"
            else -> "$acc% (Club Human)"
        }

        fun refreshAccuracyUi() {
            seekTargetAccuracy.progress = (targetAccuracy - 65).coerceIn(0, 35)
            tvTargetAccuracy.text = formatAccLabel(targetAccuracy)
            targetAccuracyContainer.visibility =
                if (selectedPersona == PlayerPersona.MAX) View.GONE else View.VISIBLE
        }

        fun refreshModeChips() {
            chipCoachMode.text = if (coachHintMode) "Mode: Coach Hint" else "Mode: Auto Arrows"
            chipCoachMode.setBackgroundResource(if (coachHintMode) R.drawable.bg_cc_chip_active else R.drawable.bg_cc_chip)
            chipCoachMode.setTextColor(Color.parseColor(if (coachHintMode) "#FFFFFF" else "#C3C1BE"))

            chipHumanBook.text = if (useOpeningBook) "Opening Book: ON" else "Opening Book: OFF"
            chipHumanBook.setBackgroundResource(if (useOpeningBook) R.drawable.bg_cc_chip_active else R.drawable.bg_cc_chip)
            chipHumanBook.setTextColor(Color.parseColor(if (useOpeningBook) "#FFFFFF" else "#C3C1BE"))
        }

        fun refreshPersonaChips() {
            for ((p, tv) in personaViews) {
                val active = (p == selectedPersona)
                tv.setBackgroundResource(if (active) R.drawable.bg_cc_chip_active else R.drawable.bg_cc_chip)
                tv.setTextColor(Color.parseColor(if (active) "#FFFFFF" else "#C3C1BE"))
            }
            humanEloContainer.visibility = if (selectedPersona == PlayerPersona.HUMAN) View.VISIBLE else View.GONE
            tvHumanElo.text = "$humanElo Elo"
            refreshAccuracyUi()
        }

        for ((p, tv) in personaViews) {
            tv.setOnClickListener {
                selectedPersona = p
                targetAccuracy = AccuracyGovernor.defaultAccuracyForPersona(p, humanElo)
                refreshPersonaChips()
                savePrefs()
            }
        }

        seekHumanElo.max = 15
        seekHumanElo.progress = ((humanElo - 1350) / 100).coerceIn(0, 15)
        seekHumanElo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                humanElo = 1350 + progress * 100
                tvHumanElo.text = "$humanElo Elo"
                if (fromUser && selectedPersona == PlayerPersona.HUMAN) {
                    targetAccuracy = AccuracyGovernor.eloToSuggestedAccuracy(humanElo)
                    refreshAccuracyUi()
                    savePrefs()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        seekTargetAccuracy.max = 35
        seekTargetAccuracy.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                targetAccuracy = (65 + progress).coerceIn(65, 100)
                tvTargetAccuracy.text = formatAccLabel(targetAccuracy)
                if (fromUser) savePrefs()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        findViewById<TextView>(R.id.chipAcc76).setOnClickListener { targetAccuracy = 76; refreshAccuracyUi(); savePrefs() }
        findViewById<TextView>(R.id.chipAcc84).setOnClickListener { targetAccuracy = 84; refreshAccuracyUi(); savePrefs() }
        findViewById<TextView>(R.id.chipAcc90).setOnClickListener { targetAccuracy = 90; refreshAccuracyUi(); savePrefs() }
        findViewById<TextView>(R.id.chipAccMax).setOnClickListener { targetAccuracy = 100; refreshAccuracyUi(); savePrefs() }

        chipCoachMode.setOnClickListener { coachHintMode = !coachHintMode; refreshModeChips(); savePrefs() }
        chipHumanBook.setOnClickListener { useOpeningBook = !useOpeningBook; refreshModeChips(); savePrefs() }

        refreshPersonaChips()
        refreshModeChips()

        btnOverlayPermission.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "Display over apps is already enabled.", Toast.LENGTH_SHORT).show()
            }
        }

        btnLaunchOverlay.setOnClickListener { launchOverlayFlow() }
    }

    private fun launchOverlayFlow() {
        if (!Settings.canDrawOverlays(this)) {
            selectTab(tabOverlay)
            Toast.makeText(this, "Grant Display Over Other Apps first.", Toast.LENGTH_SHORT).show()
            return
        }
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun loadPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        thinkTimeMs = prefs.getLong(KEY_THINK_MS, 800L).coerceIn(200L, 2700L)
        val pName = prefs.getString(KEY_PERSONA, PlayerPersona.MAGNUS.name) ?: PlayerPersona.MAGNUS.name
        selectedPersona = runCatching { PlayerPersona.valueOf(pName) }.getOrDefault(PlayerPersona.MAGNUS)
        humanElo = prefs.getInt(KEY_HUMAN_ELO, 1550).coerceIn(1350, 2850)
        targetAccuracy = prefs.getInt(
            KEY_TARGET_ACC,
            AccuracyGovernor.defaultAccuracyForPersona(selectedPersona, humanElo)
        ).coerceIn(65, 100)
        coachHintMode = prefs.getBoolean(KEY_COACH_HINT, false)
        useOpeningBook = prefs.getBoolean(KEY_USE_BOOK, true)
        val tName = prefs.getString(KEY_BOARD_THEME, BoardTheme.CHESS_COM.name) ?: BoardTheme.CHESS_COM.name
        boardTheme = runCatching { BoardTheme.valueOf(tName) }.getOrDefault(BoardTheme.CHESS_COM)
        ChessSoundPlayer.enabled = prefs.getBoolean(KEY_SOUND, true)
    }

    private fun savePrefs() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(KEY_THINK_MS, thinkTimeMs)
            .putString(KEY_PERSONA, selectedPersona.name)
            .putInt(KEY_HUMAN_ELO, humanElo)
            .putInt(KEY_TARGET_ACC, targetAccuracy)
            .putBoolean(KEY_COACH_HINT, coachHintMode)
            .putBoolean(KEY_USE_BOOK, useOpeningBook)
            .putString(KEY_BOARD_THEME, boardTheme.name)
            .putBoolean(KEY_SOUND, ChessSoundPlayer.enabled)
            .apply()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshDashboardAndVault()
    }

    private fun refreshDashboardAndVault() {
        val games = GameVault.loadAll(this)
        val puzzleElo = OfflinePuzzles.getPuzzleElo(this)
        val solved = OfflinePuzzles.getSolvedCount(this)
        val rushBest = OfflinePuzzles.getRushBest(this)

        tvHomePuzzleElo.text = puzzleElo.toString()
        tvHomeSavedGames.text = games.size.toString()
        tvTabPuzzleSummary.text = "Rating: $puzzleElo • Solved: $solved • Rush Best: $rushBest"
        tvVaultCount.text = if (games.size == 1) "1 game" else "${games.size} games"

        val latestUnreviewed = GameVault.getLatestUnreviewed(this)
        if (latestUnreviewed != null) {
            homeUnreviewedCard.visibility = View.VISIBLE
            tvHomeUnreviewedTitle.text = "${latestUnreviewed.openingName.ifBlank { "Recent Match" }} (${latestUnreviewed.movesUci.size} plies)"
            val accPart = if (latestUnreviewed.avgAccuracy > 0) "~${latestUnreviewed.avgAccuracy}% acc" else latestUnreviewed.endReason
            val gradePart = latestUnreviewed.formatGradeSummary().takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
            tvHomeUnreviewedSub.text = "${latestUnreviewed.formattedDate()} • ${latestUnreviewed.persona} • $accPart$gradePart"
            btnHomeReviewNow.setOnClickListener {
                startActivity(
                    Intent(this, AnalysisActivity::class.java)
                        .putExtra(AnalysisActivity.EXTRA_GAME_ID, latestUnreviewed.id)
                )
            }
        } else {
            homeUnreviewedCard.visibility = View.GONE
        }

        populateGameRows(homeRecentContainer, games.take(4))
        populateGameRows(vaultGamesContainer, games.take(25))
    }

    private fun populateGameRows(container: LinearLayout, games: List<SavedGame>) {
        container.removeAllViews()
        if (games.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Matches from your Floating Overlay, Offline Bots, or Imported PGNs automatically save here for full Chess.com-style Game Review."
                setTextColor(Color.parseColor("#8B8987"))
                textSize = 12f
                setPadding(4, 6, 4, 4)
            }
            container.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        for (g in games) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_cc_chip)
                val padH = (10 * density).toInt()
                val padV = (9 * density).toInt()
                setPadding(padH, padV, padH, padV)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = (6 * density).toInt()
                layoutParams = lp
                setOnClickListener {
                    startActivity(
                        Intent(this@MainActivity, AnalysisActivity::class.java)
                            .putExtra(AnalysisActivity.EXTRA_GAME_ID, g.id)
                    )
                }
            }

            val iconView = ImageView(this).apply {
                setImageResource(R.drawable.ic_bot)
                val sz = (28 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginEnd = (10 * density).toInt()
                }
            }

            val midCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val topLine = TextView(this).apply {
                text = g.openingName.ifBlank { "Match" }
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
            }

            val subLine = TextView(this).apply {
                val sideStr = if (g.whiteOnBottom) "White" else "Black"
                text = "${g.persona} • $sideStr • ${g.movesUci.size} plies"
                setTextColor(Color.parseColor("#ABA9A6"))
                textSize = 11f
            }
            midCol.addView(topLine)
            midCol.addView(subLine)

            val starIcon = ImageView(this).apply {
                setImageResource(R.drawable.ic_star_review)
                val sz = (22 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginEnd = (8 * density).toInt()
                }
            }

            val accTv = TextView(this).apply {
                text = if (g.avgAccuracy > 0) "${g.avgAccuracy}%" else "--"
                setTextColor(Color.parseColor(if (g.avgAccuracy >= 80) "#81B64C" else "#FFFFFF"))
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.END
                minWidth = (38 * density).toInt()
            }

            row.addView(iconView)
            row.addView(midCol)
            row.addView(starIcon)
            row.addView(accTv)
            container.addView(row)
        }
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val stockfishBinary = File(applicationInfo.nativeLibraryDir, "libstockfish.so")
        val engineOk = stockfishBinary.exists() && stockfishBinary.canExecute()
        val modelOk = try {
            assets.open("chess-tiles-v2.onnx").use { true }
        } catch (_: Exception) {
            false
        }

        setPillStatus(tvStatusOverlay, "Display Over Apps", overlayOk, "Granted", "Required")
        setPillStatus(tvStatusEngine, "MagnusStockfish 19 (9 Personas)", engineOk, "Ready", "Missing")
        setPillStatus(tvStatusModel, "ONNX Vision + Live Review", modelOk, "Loaded", "Missing")

        btnOverlayPermission.visibility = if (overlayOk) View.GONE else View.VISIBLE
        btnLaunchOverlay.isEnabled = overlayOk
        btnLaunchOverlay.alpha = if (overlayOk) 1.0f else 0.45f
    }

    private fun setPillStatus(
        view: TextView,
        label: String,
        ok: Boolean,
        okText: String,
        failText: String
    ) {
        view.text = if (ok) "● $label — $okText" else "○ $label — $failText"
        view.setTextColor(Color.parseColor(if (ok) "#81B64C" else "#EF4444"))
    }
}
