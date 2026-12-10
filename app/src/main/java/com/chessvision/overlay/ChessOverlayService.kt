package com.chessvision.overlay

import android.app.Activity
import android.app.Notification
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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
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
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val frameLock = Any()
    private var latestFullScreen: Bitmap? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scanJob: Job? = null

    private val detector = BoardDetector()
    private lateinit var stockfish: StockfishEngine

    private var screenW = 1080
    private var screenH = 2400
    private var screenDpi = 420
    private var boardRect = RectF(40f, 520f, 1040f, 1520f)
    private var boardLocked = false
    private var thinkTimeMs = 800L
    private var autoEnabled = true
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
                arrowOverlay.evalText = "Capture err"
                Toast.makeText(this, "Capture error: ${e.message}", Toast.LENGTH_LONG).show()
            }
            serviceScope.launch {
                val ok = stockfish.start()
                withContext(Dispatchers.Main) {
                    arrowOverlay.evalText = if (ok) "Scanning for board..." else "SF Binary Error"
                }
                if (ok && autoEnabled) startScanLoop()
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
            .setContentText("Auto-detecting board and your best moves")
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

        val mainHandler = Handler(Looper.getMainLooper())
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, mainHandler)

        captureThread = HandlerThread("ScreenCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val img = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                try {
                    val plane = img.planes[0]
                    val pixelStride = plane.pixelStride
                    val rowPadding = plane.rowStride - pixelStride * screenW
                    val raw = Bitmap.createBitmap(
                        screenW + rowPadding / pixelStride,
                        screenH,
                        Bitmap.Config.ARGB_8888
                    )
                    raw.copyPixelsFromBuffer(plane.buffer)
                    val clean = if (raw.width > screenW) {
                        val cropped = Bitmap.createBitmap(raw, 0, 0, screenW, screenH)
                        raw.recycle()
                        cropped
                    } else raw
                    synchronized(frameLock) {
                        latestFullScreen?.recycle()
                        latestFullScreen = clean
                    }
                } catch (_: Exception) {
                } finally {
                    img.close()
                }
            }, captureHandler)
        }

        virtualDisplay = projection.createVirtualDisplay(
            "ChessVisionCapture", screenW, screenH, screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader!!.surface, null, captureHandler
        )
    }

    private fun fullScreenOverlayParams(touchable: Boolean): WindowManager.LayoutParams {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val flags = if (touchable) baseFlags else (baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun setupOverlays() {
        arrowOverlay = ArrowOverlayView(this).apply {
            this.boardRect = RectF(this@ChessOverlayService.boardRect)
            this.whiteOnBottom = this@ChessOverlayService.whiteOnBottom
        }
        windowManager.addView(arrowOverlay, fullScreenOverlayParams(touchable = false))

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

        btnAuto.text = "Auto: ON"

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
            if (calibrationView == null) {
                boardLocked = true
                showCalibrationBox()
                btnAlign.text = "Lock"
            } else {
                hideCalibrationBox()
                btnAlign.text = "Align"
            }
        }

        btnCalibrate.setOnClickListener {
            serviceScope.launch {
                val bmp = captureBoardBitmap() ?: return@launch
                val ok = detector.calibrateFromStartPosition(bmp, whiteOnBottom)
                bmp.recycle()
                withContext(Dispatchers.Main) {
                    arrowOverlay.bestMoveUci = null
                    arrowOverlay.evalText = if (ok) "Calibrated" else "Calib Failed"
                }
            }
        }

        btnAuto.setOnClickListener {
            autoEnabled = !autoEnabled
            btnAuto.text = if (autoEnabled) "Auto: ON" else "Auto: OFF"
            if (autoEnabled) {
                boardLocked = false
                detector.resetTracking()
                startScanLoop()
            } else {
                scanJob?.cancel()
                arrowOverlay.bestMoveUci = null
                arrowOverlay.evalText = "Paused"
            }
        }

        btnSide.setOnClickListener {
            whiteOnBottom = !whiteOnBottom
            btnSide.text = if (whiteOnBottom) "W" else "B"
            arrowOverlay.whiteOnBottom = whiteOnBottom
            arrowOverlay.bestMoveUci = null
            detector.resetTracking()
        }

        btnClose.setOnClickListener { stopSelf() }
    }

    private fun showCalibrationBox() {
        val box = CalibrationBoxView(this, boardRect) { updated ->
            boardRect = updated
            arrowOverlay.boardRect = RectF(updated)
        }
        calibrationView = box
        windowManager.addView(box, fullScreenOverlayParams(touchable = true))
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
                if (calibrationView == null) {
                    if (!detector.isCalibrated && !boardLocked) {
                        val fullCopy = copyLatestFullScreen()
                        if (fullCopy != null) {
                            val detected = detector.autoDetectBoardRect(fullCopy)
                            if (detected != null) {
                                val loc = IntArray(2)
                                withContext(Dispatchers.Main) { arrowOverlay.getLocationOnScreen(loc) }
                                val overlayRect = RectF(
                                    detected.left - loc[0],
                                    detected.top - loc[1],
                                    detected.right - loc[0],
                                    detected.bottom - loc[1]
                                )
                                boardRect = overlayRect
                                withContext(Dispatchers.Main) { arrowOverlay.boardRect = RectF(overlayRect) }

                                val crop = cropFromFull(fullCopy, detected)
                                if (crop != null) {
                                    if (detector.looksLikeStartingBoard(crop)) {
                                        detector.calibrateFromStartPosition(crop, whiteOnBottom)
                                        withContext(Dispatchers.Main) { arrowOverlay.evalText = "Board locked! Ready" }
                                    } else {
                                        withContext(Dispatchers.Main) { arrowOverlay.evalText = "Board found - start new game" }
                                    }
                                    crop.recycle()
                                }
                            }
                            fullCopy.recycle()
                        }
                    }

                    if (detector.isCalibrated) {
                        val boardBmp = captureBoardBitmap()
                        if (boardBmp != null) {
                            val pos = detector.detectNewPositionIfSettled(boardBmp, whiteOnBottom)
                            boardBmp.recycle()
                            if (pos != null) {
                                val mySide = if (whiteOnBottom) 'w' else 'b'
                                if (pos.sideToMove != mySide) {
                                    withContext(Dispatchers.Main) {
                                        arrowOverlay.bestMoveUci = null
                                        arrowOverlay.evalText = "Enemy turn..."
                                    }
                                } else {
                                    withContext(Dispatchers.Main) { arrowOverlay.evalText = "Thinking..." }
                                    val result = stockfish.analyze(pos.fen, thinkTimeMs)
                                    withContext(Dispatchers.Main) {
                                        if (result != null) {
                                            arrowOverlay.bestMoveUci = result.bestMove
                                            arrowOverlay.evalText = "${result.bestMove} (${result.formatEval()})"
                                        } else {
                                            arrowOverlay.evalText = "Retrying..."
                                            detector.resetTracking()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                delay(350L)
            }
        }
    }

    private fun copyLatestFullScreen(): Bitmap? = synchronized(frameLock) {
        val full = latestFullScreen ?: return@synchronized null
        if (full.isRecycled) return@synchronized null
        full.copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun cropFromFull(full: Bitmap, rect: RectF): Bitmap? {
        val left = rect.left.toInt().coerceIn(0, full.width - 8)
        val top = rect.top.toInt().coerceIn(0, full.height - 8)
        val w = rect.width().toInt().coerceIn(8, full.width - left)
        val h = rect.height().toInt().coerceIn(8, full.height - top)
        return Bitmap.createBitmap(full, left, top, w, h)
    }

    private fun captureBoardBitmap(): Bitmap? {
        val loc = IntArray(2)
        arrowOverlay.getLocationOnScreen(loc)
        val screenRect = RectF(
            boardRect.left + loc[0],
            boardRect.top + loc[1],
            boardRect.right + loc[0],
            boardRect.bottom + loc[1]
        )
        return synchronized(frameLock) {
            val full = latestFullScreen ?: return@synchronized null
            if (full.isRecycled) return@synchronized null
            cropFromFull(full, screenRect)
        }
    }

    override fun onDestroy() {
        scanJob?.cancel()
        serviceScope.cancel()
        stockfish.stop()
        hideCalibrationBox()
        synchronized(frameLock) {
            latestFullScreen?.recycle()
            latestFullScreen = null
        }
        runCatching { windowManager.removeView(arrowOverlay) }
        runCatching { windowManager.removeView(hudView) }
        virtualDisplay?.release()
        imageReader?.close()
        captureThread?.quitSafely()
        mediaProjection?.stop()
        super.onDestroy()
    }
}
