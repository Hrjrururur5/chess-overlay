package com.chessvision.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvThinkTime: TextView
    private lateinit var seekThinkTime: SeekBar
    private lateinit var btnOverlayPermission: Button
    private lateinit var btnLaunchOverlay: Button

    private var thinkTimeMs: Long = 800L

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
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(this, "Overlay started! Open your chess app.", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Screen capture permission is required.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvThinkTime = findViewById(R.id.tvThinkTime)
        seekThinkTime = findViewById(R.id.seekThinkTime)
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
                tvThinkTime.text = "Stockfish Think Time: ${thinkTimeMs} ms"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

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
                Toast.makeText(this, "Please grant Display Over Other Apps first.", Toast.LENGTH_SHORT).show()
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

        tvStatus.text = buildString {
            appendLine("Display Over Apps: ${if (overlayOk) "GRANTED" else "NOT GRANTED"}")
            append("Stockfish Binary: ${if (engineOk) "READY (libstockfish.so)" else "MISSING (see README)"}")
        }
        btnLaunchOverlay.isEnabled = overlayOk
    }
}
