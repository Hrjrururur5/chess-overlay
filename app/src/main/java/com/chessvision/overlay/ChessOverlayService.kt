package com.chessvision.overlay

import android.app.Activity
import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*

class ChessOverlayService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_THINK_TIME_MS = "think_time_ms"
        private const val CHANNEL_ID = "chess_overlay_channel"
        private const val NOTIF_ID = 1042
    }

    private lateinit var windowManager: WindowManager
    private lateinit var arrowOverlay: ArrowOverlayView
    private lateinit var hudView: View
    private var calibrationView: CalibrationBoxView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scanJob: Job? = null

    private val detector = BoardDetector()
    private lateinit var stockfish: StockfishEngine

    private var screenW = 1080
    private var screenH = 2400
    private var screenDpi = 420
    private var boardRect = RectF(40f, 520f, 1040f, 1520f)
    private var thinkTimeMs = 800L
    private var autoEnabled = false
    private var whiteOnBottom = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        stockfish = StockfishEngine(this)

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenW = metrics.widthPixels
        screenH = metrics.heightPixels
        screenDpi = metrics.densityDpi

        val boardSize = screenW * 0.92f
        val left = (screenW - boardSize) / 2f
        val top = (screenH - boardSize) / 2f
        boardRect = RectF(left, top, left + boardSize, top + boardSize)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        thinkTimeMs = intent?.getLongExtra(EXTRA_THINK_TIME_MS, 800L) ?: 800L
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            setupOverlays()
            try {
                setupMediaProjection(resultCode, resultData)
            } catch (e: Exception) {
                Toast.makeText(this, "Capture error: ${e.message}", Toast.LENGTH_LONG).show()
            }
            serviceScope.launch {
                val ok = stockfish.start()
                withContext(Dispatchers.Main) {
                    if (!ok) Toast.makeText(this@ChessOverlayService, "Stockfish binary missing (see README).", Toast.LENGTH_LONG).show()
                }
            }
        } else {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "ChessVision Overlay", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ChessVision Stockfish Active")
            .setContentText("Watching calibrated board region for moves")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = pm.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, Handler(Looper.getMainLooper()))

        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "ChessVisionCapture", screenW, screenH, screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader!!.surface, null, null
        )
    }

    private fun setupOverlays() {
        arrowOverlay = ArrowOverlayView(this).apply {
            this.boardRect = RectF(this@ChessOverlayService.boardRect)
            this.whiteOnBottom = this@ChessOverlayService.whiteOnBottom
        }
        val arrowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(arrowOverlay, arrowParams)

        hudView = LayoutInflater.from(this).inflate(R.layout.layout_floating_hud, null)
        val hudParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 40; y = 140 }
        windowManager.addView(hudView, hudParams)

        val dragHandle = hudView.findViewById<TextView>(R.id.tvDragHandle)
        val btnAlign = hudView.findViewById<TextView>(R.id.btnAlign)
        val btnCalibrate = hudView.findViewById<TextView>(R.id.btnCalibrate)
        val btnAuto = hudView.findViewById<TextView>(R.id.btnAuto)
        val btnSide = hudView.findViewById<TextView>(R.id.btnSide)
        val btnClose = hudView.findViewById<TextView>(R.id.btnClose)

        dragHandle.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0; private var startY = 0; private var tx = 0f; private var ty = 0f
            override fun onTouch(v: View?, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { startX = hudParams.x; startY = hudParams.y; tx = e.rawX; ty = e.rawY; return true }
                    MotionEvent.ACTION_MOVE -> {
                        hudParams.x = startX + (e.rawX - tx).toInt()
                        hudParams.y = startY + (e.rawY - ty).toInt()
                        windowManager.updateViewLayout(hudView, hudParams)
                        return true
                    }
                }
                return false
            }
        })

        btnAlign.setOnClickListener {
            if (calibrationView == null) { showCalibrationBox(); btnAlign.text = "Lock" }
            else { hideCalibrationBox(); btnAlign.text = "Align" }
        }

        btnCalibrate.setOnClickListener {
            serviceScope.launch {
                val bmp = captureBoardBitmap() ?: return@launch
                val ok = detector.calibrateFromStartPosition(bmp, whiteOnBottom)
                bmp.recycle()
                withContext(Dispatchers.Main) {
                    arrowOverlay.evalText = if (ok) "Calibrated" else "Calib Failed"
                    Toast.makeText(this@ChessOverlayService, if (ok) "Board theme calibrated!" else "Calibration failed.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnAuto.setOnClickListener {
            autoEnabled = !autoEnabled
            btnAuto.text = if (autoEnabled) "Auto: ON" else "Auto: OFF"
            if (autoEnabled) startScanLoop() else scanJob?.cancel()
        }

        btnSide.setOnClickListener {
            whiteOnBottom = !whiteOnBottom
            btnSide.text = if (whiteOnBottom) "W" else "B"
            arrowOverlay.whiteOnBottom = whiteOnBottom
        }

        btnClose.setOnClickListener { stopSelf() }
    }

    private fun showCalibrationBox() {
        val box = CalibrationBoxView(this, boardRect) { updated ->
            boardRect = updated
            arrowOverlay.boardRect = RectF(updated)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        calibrationView = box
        windowManager.addView(box, params)
        windowManager.removeView(hudView)
        windowManager.addView(hudView, hudView.layoutParams)
    }

    private fun hideCalibrationBox() {
        calibrationView?.let { windowManager.removeView(it); calibrationView = null }
    }

    private fun startScanLoop() {
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            while (isActive && autoEnabled) {
                if (detector.isCalibrated && calibrationView == null) {
                    val boardBmp = captureBoardBitmap()
                    if (boardBmp != null) {
                        val fen = detector.detectNewFenIfSettled(boardBmp, whiteOnBottom)
                        boardBmp.recycle()
                        if (fen != null) {
                            withContext(Dispatchers.Main) { arrowOverlay.evalText = "Thinking..." }
                            val result = stockfish.analyze(fen, thinkTimeMs)
                            withContext(Dispatchers.Main) {
                                if (result != null) {
                                    arrowOverlay.bestMoveUci = result.bestMove
                                    arrowOverlay.evalText = "${result.bestMove} (${result.formatEval()})"
                                }
                            }
                        }
                    }
                }
                delay(400L)
            }
        }
    }

    private fun captureBoardBitmap(): Bitmap? {
        val image = imageReader?.acquireLatestImage() ?: return null
        return try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * screenW
            val full = Bitmap.createBitmap(screenW + rowPadding / pixelStride, screenH, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val left = boardRect.left.toInt().coerceIn(0, screenW - 8)
            val top = boardRect.top.toInt().coerceIn(0, screenH - 8)
            val w = boardRect.width().toInt().coerceIn(8, screenW - left)
            val h = boardRect.height().toInt().coerceIn(8, screenH - top)
            val cropped = Bitmap.createBitmap(full, left, top, w, h)
            full.recycle()
            cropped
        } catch (_: Exception) { null } finally { image.close() }
    }

    override fun onDestroy() {
        scanJob?.cancel()
        serviceScope.cancel()
        stockfish.stop()
        hideCalibrationBox()
        runCatching { windowManager.removeView(arrowOverlay) }
        runCatching { windowManager.removeView(hudView) }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        super.onDestroy()
    }
}
