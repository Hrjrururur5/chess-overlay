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

    private lateinit var tvStatusOverlay: TextView
    private lateinit var tvStatusEngine: TextView
    private lateinit var tvStatusModel: TextView
    private lateinit var tvThinkTime: TextView
    private lateinit var seekThinkTime: SeekBar
    private lateinit var tvHumanElo: TextView
    private lateinit var seekHumanElo: SeekBar
    private lateinit var humanEloContainer: LinearLayout
    private lateinit var btnOverlayPermission: Button
    private lateinit var btnLaunchOverlay: Button

    private var thinkTimeMs: Long = 800L
    private var selectedPersona: PlayerPersona = PlayerPersona.MAX
    private var humanElo: Int = 1550

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatus() }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ChessOverlayService::class.java).apply {
                putExtra(ChessOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ChessOverlayService.EXTRA_RESULT_DATA, result.data)
                putExtra(ChessOverlayService.EXTRA_THINK_TIME_MS, thinkTimeMs)
                putExtra(ChessOverlayService.EXTRA_PERSONA, selectedPersona.name)
                putExtra(ChessOverlayService.EXTRA_HUMAN_ELO, humanElo)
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

        tvStatusOverlay = findViewById(R.id.tvStatusOverlay)
        tvStatusEngine = findViewById(R.id.tvStatusEngine)
        tvStatusModel = findViewById(R.id.tvStatusModel)
        tvThinkTime = findViewById(R.id.tvThinkTime)
        seekThinkTime = findViewById(R.id.seekThinkTime)
        tvHumanElo = findViewById(R.id.tvHumanElo)
        seekHumanElo = findViewById(R.id.seekHumanElo)
        humanEloContainer = findViewById(R.id.humanEloContainer)
        btnOverlayPermission = findViewById(R.id.btnOverlayPermission)
        btnLaunchOverlay = findViewById(R.id.btnLaunchOverlay)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        seekThinkTime.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                thinkTimeMs = 200L + (progress * 100L)
                tvThinkTime.text = "${thinkTimeMs} ms"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        findViewById<TextView>(R.id.chipFast).setOnClickListener { seekThinkTime.progress = 2 }
        findViewById<TextView>(R.id.chipBalanced).setOnClickListener { seekThinkTime.progress = 6 }
        findViewById<TextView>(R.id.chipDeep).setOnClickListener { seekThinkTime.progress = 13 }

        val personaViews = mapOf(
            PlayerPersona.MAX to findViewById<TextView>(R.id.personaMax),
            PlayerPersona.MAGNUS to findViewById<TextView>(R.id.personaMagnus),
            PlayerPersona.TAL to findViewById<TextView>(R.id.personaTal),
            PlayerPersona.HIKARU to findViewById<TextView>(R.id.personaHikaru),
            PlayerPersona.HUMAN to findViewById<TextView>(R.id.personaHuman)
        )

        fun refreshPersonaChips() {
            for ((p, tv) in personaViews) {
                val active = (p == selectedPersona)
                tv.setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                tv.setTextColor(Color.parseColor(if (active) "#F8FAFC" else "#94A3B8"))
            }
            humanEloContainer.visibility = if (selectedPersona == PlayerPersona.HUMAN) View.VISIBLE else View.GONE
            tvHumanElo.text = "$humanElo Elo"
        }

        for ((p, tv) in personaViews) {
            tv.setOnClickListener {
                selectedPersona = p
                refreshPersonaChips()
            }
        }

        seekHumanElo.max = 15
        seekHumanElo.progress = 2 // 1550 Elo
        seekHumanElo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                humanElo = 1350 + progress * 100
                tvHumanElo.text = "$humanElo Elo"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        refreshPersonaChips()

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
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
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
        setPillStatus(tvStatusEngine, "Stockfish 19 ARM64", engineOk, "Ready", "Missing")
        setPillStatus(tvStatusModel, "Fenshot ONNX CNN", modelOk, "Loaded", "Missing")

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
