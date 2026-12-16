package com.chessvision.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "chessvision_prefs"
        const val KEY_PERSONA = "persona"
        const val KEY_HUMAN_ELO = "human_elo"
        const val KEY_TARGET_ACC = "target_accuracy"
        const val KEY_THINK_MS = "think_time_ms"
        const val KEY_COACH_HINT = "coach_hint_mode"
        const val KEY_USE_BOOK = "use_opening_book"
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

    private var thinkTimeMs: Long = 800L
    private var selectedPersona: PlayerPersona = PlayerPersona.MAGNUS
    private var humanElo: Int = 1550
    private var targetAccuracy: Int = 86
    private var coachHintMode: Boolean = false
    private var useOpeningBook: Boolean = true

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
        tvVaultCount = findViewById(R.id.tvVaultCount)
        vaultGamesContainer = findViewById(R.id.vaultGamesContainer)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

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
            chipCoachMode.setBackgroundResource(if (coachHintMode) R.drawable.bg_chip_active else R.drawable.bg_chip)
            chipCoachMode.setTextColor(Color.parseColor(if (coachHintMode) "#F8FAFC" else "#CBD5E1"))

            chipHumanBook.text = if (useOpeningBook) "Opening Book: ON" else "Opening Book: OFF"
            chipHumanBook.setBackgroundResource(if (useOpeningBook) R.drawable.bg_chip_active else R.drawable.bg_chip)
            chipHumanBook.setTextColor(Color.parseColor(if (useOpeningBook) "#F8FAFC" else "#94A3B8"))
        }

        fun refreshPersonaChips() {
            for ((p, tv) in personaViews) {
                val active = (p == selectedPersona)
                tv.setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                tv.setTextColor(Color.parseColor(if (active) "#F8FAFC" else "#94A3B8"))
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

        chipCoachMode.setOnClickListener {
            coachHintMode = !coachHintMode
            refreshModeChips()
            savePrefs()
        }
        chipHumanBook.setOnClickListener {
            useOpeningBook = !useOpeningBook
            refreshModeChips()
            savePrefs()
        }

        refreshPersonaChips()
        refreshModeChips()

        btnOverlayPermission.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Display over apps is already enabled.", Toast.LENGTH_SHORT).show()
            }
        }

        btnLaunchOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant Display Over Other Apps first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val projectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
        }

        findViewById<Button>(R.id.btnOpenAnalysis).setOnClickListener {
            startActivity(Intent(this, AnalysisActivity::class.java))
        }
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
    }

    private fun savePrefs() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(KEY_THINK_MS, thinkTimeMs)
            .putString(KEY_PERSONA, selectedPersona.name)
            .putInt(KEY_HUMAN_ELO, humanElo)
            .putInt(KEY_TARGET_ACC, targetAccuracy)
            .putBoolean(KEY_COACH_HINT, coachHintMode)
            .putBoolean(KEY_USE_BOOK, useOpeningBook)
            .apply()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshGameVault()
    }

    private fun refreshGameVault() {
        val games = GameVault.loadAll(this)
        tvVaultCount.text = if (games.size == 1) "1 game" else "${games.size} games"
        vaultGamesContainer.removeAllViews()

        if (games.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Matches watched by the floating overlay auto-save here with full eval graphs, PGN export, and Mistake Trainer drills."
                setTextColor(Color.parseColor("#64748B"))
                textSize = 12f
                setPadding(4, 6, 4, 4)
            }
            vaultGamesContainer.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        for (g in games.take(12)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_chip)
                val padH = (12 * density).toInt()
                val padV = (9 * density).toInt()
                setPadding(padH, padV, padH, padV)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = (7 * density).toInt()
                layoutParams = lp
                setOnClickListener {
                    val intent = Intent(this@MainActivity, AnalysisActivity::class.java).apply {
                        putExtra(AnalysisActivity.EXTRA_GAME_ID, g.id)
                    }
                    startActivity(intent)
                }
            }

            val topLine = TextView(this).apply {
                val sideStr = if (g.whiteOnBottom) "♔ W" else "♚ B"
                val reviewTag = if (g.needsReview) "★ REVIEW  •  " else ""
                text = "$reviewTag${g.openingName.ifBlank { "Match" }}  •  $sideStr  •  ${g.movesUci.size} plies"
                setTextColor(Color.parseColor(if (g.needsReview) "#34D399" else "#F8FAFC"))
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }

            val subLine = TextView(this).apply {
                val accStr = if (g.avgAccuracy > 0) "~${g.avgAccuracy}% acc" else g.endReason
                val gradeStr = g.formatGradeSummary().takeIf { it.isNotBlank() }?.let { "  •  $it" } ?: ""
                val mistakeStr = if (g.mistakes.isNotEmpty()) "  •  ${g.mistakes.size} mistake(s)" else ""
                text = "${g.formattedDate()}  •  ${g.persona}  •  $accStr$gradeStr$mistakeStr"
                setTextColor(Color.parseColor(if (g.needsReview || g.mistakes.isNotEmpty()) "#CBD5E1" else "#94A3B8"))
                textSize = 11f
                setPadding(0, (2 * density).toInt(), 0, 0)
            }

            row.addView(topLine)
            row.addView(subLine)
            vaultGamesContainer.addView(row)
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
        setPillStatus(tvStatusModel, "ONNX Vision + Legal Move Tracker", modelOk, "Loaded", "Missing")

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
        view.text = if (ok) "●  $label — $okText" else "○  $label — $failText"
        view.setTextColor(Color.parseColor(if (ok) "#34D399" else "#F87171"))
    }
}
