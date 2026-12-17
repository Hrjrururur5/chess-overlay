package com.chessvision.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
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
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random

class ChessOverlayService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_THINK_TIME_MS = "think_time_ms"
        const val EXTRA_PERSONA = "persona"
        const val EXTRA_HUMAN_ELO = "human_elo"
        const val EXTRA_TARGET_ACCURACY = "target_accuracy"
        const val EXTRA_COACH_HINT_MODE = "coach_hint_mode"
        const val EXTRA_USE_BOOK = "use_book"

        private const val KEY_SHOW_ALT = "show_alt_arrow"
        private const val KEY_SHOW_BAR = "show_eval_bar"
        private const val KEY_SHOW_THREAT = "show_threat_arrow"
        private const val KEY_SHOW_PV = "show_pv_bar"
        private const val KEY_SHOW_REVIEW = "show_live_review"
        private const val KEY_COACH_HINT = "coach_hint_mode"
        private const val KEY_USE_BOOK = "use_opening_book"
        private const val KEY_HUMAN_PACING = "human_pacing"
        private const val KEY_OPACITY = "overlay_opacity"
        private const val KEY_LOCKED_BOX = "locked_box"
        private const val KEY_BOX_LEFT = "box_left"
        private const val KEY_BOX_TOP = "box_top"
        private const val KEY_BOX_RIGHT = "box_right"
        private const val KEY_BOX_BOTTOM = "box_bottom"

        private const val CHANNEL_ID = "chess_overlay_channel"
        private const val REVIEW_CHANNEL_ID = "chess_review_channel"
        private const val NOTIF_ID = 1042
        private const val REVIEW_NOTIF_ID = 1043
        private const val MIN_FRAME_INTERVAL_MS = 220L
        private const val AUTO_RELOCK_COOLDOWN_MS = 5000L
    }

    private lateinit var windowManager: WindowManager
    private lateinit var arrowOverlay: ArrowOverlayView
    private lateinit var arrowParams: WindowManager.LayoutParams
    private var manualBoardLocked = false
    private lateinit var hudView: View
    private var statusDot: View? = null
    private var hudMiniEval: TextView? = null
    private var tvHudGradeBadge: TextView? = null
    private var tvHudReviewSummary: TextView? = null
    private var tvHudLiveAcc: TextView? = null
    private var btnHudHint: TextView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val frameLock = Any()
    private var latestFullScreen: Bitmap? = null
    @Volatile private var captureActive = false
    @Volatile private var forceNextFrame = false
    @Volatile private var lastFrameCopyMs = 0L
    @Volatile private var overlayOffsetX = 0
    @Volatile private var overlayOffsetY = 0

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scanJob: Job? = null

    private val detector = BoardDetector()
    private lateinit var stockfish: StockfishEngine

    private var screenW = 1080
    private var screenH = 2400
    private var screenDpi = 420
    private var boardRect = RectF(40f, 520f, 1040f, 1520f)
    private var thinkTimeMs = 800L
    private var running = false
    private var whiteOnBottom = true
    private var coachHintMode = false
    private var humanPacing = true
    private var overlayOpacityPct = 100
    private var hintRevealStage = 0 // 0=hidden, 1=origin only, 2=full arrow

    private var arrowBoardFingerprint: FloatArray? = null
    private var idleBoardFingerprint: FloatArray? = null
    private var idleSkipCount = 0
    private var lastAutoRelockMs = 0L
    private var lastShownResult: EngineResult? = null
    private var lastShownState: BoardState? = null
    private var lastShownSide: Char = 'w'

    private val liveReviewer = LiveMoveReviewer()

    // Live GameVault recording & blunder/review detection state
    private var activeGameId: String = UUID.randomUUID().toString()
    private var activeGameStartMs: Long = System.currentTimeMillis()
    private var lastNotifiedGameId: String? = null
    private var lastTrackedState: BoardState? = null
    private val gameEvalsWhiteCp = ArrayList<Int?>()
    private val gameMoveGrades = ArrayList<String?>()
    private val gameMistakes = ArrayList<MistakeEntry>()
    private var lastMyTurnState: BoardState? = null
    private var lastMyTurnBestUci: String? = null
    private var lastMyTurnWhiteCp: Int? = null
    private var lastMyTurnSecondWhiteCp: Int? = null
    private var lastMyTurnWasBook: Boolean = false
    private var lastEnemyTurnState: BoardState? = null
    private var lastEnemyBestUci: String? = null
    private var lastEnemyWhiteCp: Int? = null
    private var lastEnemySecondWhiteCp: Int? = null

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

        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_LOCKED_BOX, false)) {
            val l = prefs.getFloat(KEY_BOX_LEFT, left)
            val t = prefs.getFloat(KEY_BOX_TOP, top)
            val r = prefs.getFloat(KEY_BOX_RIGHT, left + boardSize)
            val b = prefs.getFloat(KEY_BOX_BOTTOM, top + boardSize)
            if (r - l >= 180f && b - t >= 180f) {
                boardRect = RectF(l, t, r, b)
                manualBoardLocked = true
            }
        }
        coachHintMode = prefs.getBoolean(KEY_COACH_HINT, false)
        humanPacing = prefs.getBoolean(KEY_HUMAN_PACING, true)
        overlayOpacityPct = prefs.getInt(KEY_OPACITY, 100).coerceIn(25, 100)
        stockfish.useOpeningBook = prefs.getBoolean(KEY_USE_BOOK, true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        thinkTimeMs = intent?.getLongExtra(EXTRA_THINK_TIME_MS, 800L) ?: 800L
        val personaName = intent?.getStringExtra(EXTRA_PERSONA) ?: PlayerPersona.MAGNUS.name
        stockfish.persona = runCatching { PlayerPersona.valueOf(personaName) }.getOrDefault(PlayerPersona.MAGNUS)
        stockfish.humanElo = intent?.getIntExtra(EXTRA_HUMAN_ELO, 1550) ?: 1550
        val defaultAcc = AccuracyGovernor.defaultAccuracyForPersona(stockfish.persona, stockfish.humanElo)
        stockfish.targetAccuracy = (intent?.getIntExtra(EXTRA_TARGET_ACCURACY, defaultAcc) ?: defaultAcc).coerceIn(65, 100)
        if (intent?.hasExtra(EXTRA_COACH_HINT_MODE) == true) {
            coachHintMode = intent.getBooleanExtra(EXTRA_COACH_HINT_MODE, coachHintMode)
        }
        if (intent?.hasExtra(EXTRA_USE_BOOK) == true) {
            stockfish.useOpeningBook = intent.getBooleanExtra(EXTRA_USE_BOOK, stockfish.useOpeningBook)
        }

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
                val sfOk = stockfish.start()
                val modelOk = detector.initModel(this@ChessOverlayService)
                withContext(Dispatchers.Main) {
                    arrowOverlay.evalText = when {
                        !sfOk -> "SF Binary Error"
                        !modelOk -> "ONNX Model Error"
                        else -> "Tap Start on board"
                    }
                    setDotColor(if (sfOk && modelOk) "#10B981" else "#EF4444")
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
            .setContentTitle("ChessVision v3 Stockfish")
            .setContentText("Floating HUD active — auto-saving games to Vault")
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
            override fun onStop() {
                finalizeAndNotifyGameReview("Capture Ended")
                stopSelf()
            }
        }, Handler(Looper.getMainLooper()))

        captureThread = HandlerThread("ScreenCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val img = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    val shouldCopy = forceNextFrame || (captureActive && (now - lastFrameCopyMs >= MIN_FRAME_INTERVAL_MS))
                    if (!shouldCopy) return@setOnImageAvailableListener
                    lastFrameCopyMs = now
                    forceNextFrame = false

                    val plane = img.planes[0]
                    val pixelStride = plane.pixelStride
                    val rowPadding = plane.rowStride - pixelStride * screenW
                    val raw = Bitmap.createBitmap(screenW + rowPadding / pixelStride, screenH, Bitmap.Config.ARGB_8888)
                    raw.copyPixelsFromBuffer(plane.buffer)
                    val clean = if (raw.width > screenW) {
                        val c = Bitmap.createBitmap(raw, 0, 0, screenW, screenH); raw.recycle(); c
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

    private fun setupOverlays() {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        arrowOverlay = ArrowOverlayView(this).apply {
            this.boardRect = RectF(this@ChessOverlayService.boardRect)
            this.whiteOnBottom = this@ChessOverlayService.whiteOnBottom
            this.showAltArrow = prefs.getBoolean(KEY_SHOW_ALT, true)
            this.showEvalBar = prefs.getBoolean(KEY_SHOW_BAR, true)
            this.showThreatArrow = prefs.getBoolean(KEY_SHOW_THREAT, true)
            this.showPvBar = prefs.getBoolean(KEY_SHOW_PV, true)
            this.showLiveReview = prefs.getBoolean(KEY_SHOW_REVIEW, true)
            this.alpha = overlayOpacityPct / 100f
        }
        arrowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        windowManager.addView(arrowOverlay, arrowParams)
        arrowOverlay.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateOverlayOffsetOnMain()
        }
        arrowOverlay.post { updateOverlayOffsetOnMain() }

        hudView = LayoutInflater.from(this).inflate(R.layout.layout_floating_hud, null)
        statusDot = hudView.findViewById(R.id.statusDot)
        hudMiniEval = hudView.findViewById(R.id.tvHudMiniEval)
        tvHudGradeBadge = hudView.findViewById(R.id.tvHudGradeBadge)
        tvHudReviewSummary = hudView.findViewById(R.id.tvHudReviewSummary)
        btnHudHint = hudView.findViewById(R.id.btnHudHint)

        val hudParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 30; y = 126 }
        windowManager.addView(hudView, hudParams)

        val btnStart = hudView.findViewById<TextView>(R.id.btnStart)
        val btnStealth = hudView.findViewById<TextView>(R.id.btnStealth)
        val btnFit = hudView.findViewById<TextView>(R.id.btnFit)
        val btnMenu = hudView.findViewById<TextView>(R.id.btnMenu)
        val btnRescan = hudView.findViewById<TextView>(R.id.btnRescan)
        val btnClose = hudView.findViewById<TextView>(R.id.btnClose)
        val drawerScroll = hudView.findViewById<ScrollView>(R.id.hudDrawerScroll)

        arrowOverlay.onBoardRectAdjusted = { rect ->
            boardRect = RectF(rect)
        }

        // Coach Hint button on top pill (cycles Hidden -> Piece Highlight -> Full Arrow)
        btnHudHint?.visibility = if (coachHintMode) View.VISIBLE else View.GONE
        btnHudHint?.setOnClickListener {
            val res = lastShownResult ?: return@setOnClickListener
            val st = lastShownState
            hintRevealStage = when (hintRevealStage) {
                0 -> 1
                1 -> 2
                else -> 0
            }
            applyDisplayForResult(res, st, lastShownSide)
        }

        // Stealth Peek / Hide button on top pill
        btnStealth.setOnClickListener {
            arrowOverlay.stealthHidden = !arrowOverlay.stealthHidden
            btnStealth.alpha = if (arrowOverlay.stealthHidden) 0.42f else 1.0f
            Toast.makeText(
                this,
                if (arrowOverlay.stealthHidden) "Stealth Hide ON (still tracking)" else "Overlay visible",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnFit.setOnClickListener {
            val entering = !arrowOverlay.alignMode
            arrowOverlay.alignMode = entering
            if (entering) {
                arrowOverlay.stealthHidden = false
                btnFit.text = "Lock"
                btnFit.setTextColor(Color.parseColor("#10B981"))
                arrowParams.flags = arrowParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                windowManager.updateViewLayout(arrowOverlay, arrowParams)
                captureActive = false
                if (running) {
                    scanJob?.cancel()
                    arrowOverlay.bestMoveUci = null
                    arrowOverlay.secondMoveUci = null
                    arrowOverlay.threatMoveUci = null
                }
            } else {
                btnFit.text = "Fit"
                btnFit.setTextColor(Color.parseColor("#F472B6"))
                arrowParams.flags = arrowParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                windowManager.updateViewLayout(arrowOverlay, arrowParams)
                manualBoardLocked = true
                saveLockedBoxPref(true, boardRect)

                serviceScope.launch {
                    delay(140L)
                    forceNextFrame = true
                    withContext(Dispatchers.Main) { arrowOverlay.invalidate() }
                    delay(140L)
                    val full = copyLatestFullScreen()
                    var blockedDiag: String? = null
                    if (full != null) {
                        withContext(Dispatchers.Main) { updateOverlayOffsetOnMain() }
                        if (detector.isProtectedOrBlankFrame(full)) {
                            blockedDiag = detector.lastDiag
                            full.recycle()
                        } else {
                            val screenRect = RectF(
                                boardRect.left + overlayOffsetX, boardRect.top + overlayOffsetY,
                                boardRect.right + overlayOffsetX, boardRect.bottom + overlayOffsetY
                            )
                            val snapped = detector.snapRectToBoard(full, screenRect)
                            full.recycle()
                            val overlayRect = RectF(
                                snapped.left - overlayOffsetX, snapped.top - overlayOffsetY,
                                snapped.right - overlayOffsetX, snapped.bottom - overlayOffsetY
                            )
                            boardRect = overlayRect
                            saveLockedBoxPref(true, overlayRect)
                            withContext(Dispatchers.Main) {
                                arrowOverlay.boardRect = RectF(overlayRect)
                            }
                        }
                    }
                    withContext(Dispatchers.Main) {
                        if (running) {
                            detector.resetTracking()
                            arrowBoardFingerprint = null
                            idleBoardFingerprint = null
                            idleSkipCount = 0
                            startAutoLoop()
                        } else if (blockedDiag != null) {
                            arrowOverlay.evalText = blockedDiag
                            setDotColor("#EF4444")
                        } else {
                            arrowOverlay.evalText = "Box snapped — tap Start"
                        }
                    }
                }
            }
        }

        val dragTouchListener = object : View.OnTouchListener {
            private var startX = 0; private var startY = 0
            private var downX = 0f; private var downY = 0f
            private var moved = false
            override fun onTouch(v: View?, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = hudParams.x; startY = hudParams.y
                        downX = e.rawX; downY = e.rawY; moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (abs(dx) > 12f || abs(dy) > 12f) moved = true
                        if (moved) {
                            hudParams.x = startX + dx.toInt()
                            hudParams.y = startY + dy.toInt()
                            windowManager.updateViewLayout(hudView, hudParams)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved && v?.id == R.id.btnStart) toggleStart(btnStart)
                        return true
                    }
                }
                return false
            }
        }
        btnStart.setOnTouchListener(dragTouchListener)
        hudMiniEval?.setOnTouchListener(dragTouchListener)

        btnMenu.setOnClickListener {
            val open = drawerScroll.visibility != View.VISIBLE
            drawerScroll.visibility = if (open) View.VISIBLE else View.GONE
            btnMenu.setTextColor(Color.parseColor(if (open) "#F472B6" else "#CBD5E1"))
        }

        // 9 GM Personas
        val personaChips = mapOf(
            PlayerPersona.MAX to hudView.findViewById<TextView>(R.id.hudPersonaMax),
            PlayerPersona.MAGNUS to hudView.findViewById<TextView>(R.id.hudPersonaMagnus),
            PlayerPersona.FISCHER to hudView.findViewById<TextView>(R.id.hudPersonaFischer),
            PlayerPersona.KASPAROV to hudView.findViewById<TextView>(R.id.hudPersonaKasparov),
            PlayerPersona.KARPOV to hudView.findViewById<TextView>(R.id.hudPersonaKarpov),
            PlayerPersona.TAL to hudView.findViewById<TextView>(R.id.hudPersonaTal),
            PlayerPersona.HIKARU to hudView.findViewById<TextView>(R.id.hudPersonaHikaru),
            PlayerPersona.GAMBIT to hudView.findViewById<TextView>(R.id.hudPersonaGambit),
            PlayerPersona.HUMAN to hudView.findViewById<TextView>(R.id.hudPersonaHuman)
        )
        val eloRow = hudView.findViewById<LinearLayout>(R.id.hudEloRow)
        val tvHudElo = hudView.findViewById<TextView>(R.id.tvHudElo)
        val seekHudElo = hudView.findViewById<SeekBar>(R.id.seekHudElo)
        val accRow = hudView.findViewById<LinearLayout>(R.id.hudAccRow)
        val tvHudTargetAcc = hudView.findViewById<TextView>(R.id.tvHudTargetAcc)
        val seekHudAcc = hudView.findViewById<SeekBar>(R.id.seekHudAcc)
        tvHudLiveAcc = hudView.findViewById(R.id.tvHudLiveAcc)
        val btnHudCopyFen = hudView.findViewById<TextView>(R.id.btnHudCopyFen)
        val btnHudCopyPgn = hudView.findViewById<TextView>(R.id.btnHudCopyPgn)

        fun refreshAccUi() {
            accRow.visibility = if (stockfish.persona == PlayerPersona.MAX) View.GONE else View.VISIBLE
            seekHudAcc.progress = (stockfish.targetAccuracy - 65).coerceIn(0, 35)
            tvHudTargetAcc.text = if (stockfish.targetAccuracy >= 100) "100% Max" else "${stockfish.targetAccuracy}%"
            tvHudLiveAcc?.text = stockfish.governor.formatHudSummary()
        }

        fun refreshPersonaUi() {
            for ((p, tv) in personaChips) {
                val active = (p == stockfish.persona)
                tv.setBackgroundResource(if (active) R.drawable.bg_hud_chip_active else R.drawable.bg_hud_chip)
                tv.setTextColor(Color.parseColor(if (active) "#F8FAFC" else "#94A3B8"))
            }
            eloRow.visibility = if (stockfish.persona == PlayerPersona.HUMAN) View.VISIBLE else View.GONE
            tvHudElo.text = "Human Elo: ${stockfish.humanElo}"
            refreshAccUi()
        }

        seekHudElo.max = 15
        seekHudElo.progress = ((stockfish.humanElo - 1350) / 100).coerceIn(0, 15)
        seekHudElo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                stockfish.humanElo = 1350 + progress * 100
                tvHudElo.text = "Human Elo: ${stockfish.humanElo}"
                if (fromUser && stockfish.persona == PlayerPersona.HUMAN) {
                    stockfish.targetAccuracy = AccuracyGovernor.eloToSuggestedAccuracy(stockfish.humanElo)
                    refreshAccUi()
                    saveEnginePrefs()
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) = Unit
            override fun onStopTrackingTouch(s: SeekBar?) = Unit
        })

        seekHudAcc.max = 35
        seekHudAcc.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                stockfish.targetAccuracy = (65 + progress).coerceIn(65, 100)
                tvHudTargetAcc.text = if (stockfish.targetAccuracy >= 100) "100% Max" else "${stockfish.targetAccuracy}%"
                if (fromUser) saveEnginePrefs()
            }
            override fun onStartTrackingTouch(s: SeekBar?) = Unit
            override fun onStopTrackingTouch(s: SeekBar?) = Unit
        })

        btnHudCopyFen.setOnClickListener {
            val fen = detector.currentBoardState()?.toFen()
            if (fen != null) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ChessVision FEN", fen))
                Toast.makeText(this, "FEN copied!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "No board locked yet", Toast.LENGTH_SHORT).show()
            }
        }

        btnHudCopyPgn.setOnClickListener {
            val st = detector.currentBoardState()
            if (st != null && st.moveHistory.isNotEmpty()) {
                val opening = OpeningBook.detectOpeningName(st.initialFen, st.moveHistory)
                val pgn = ChessRules.buildPgn(
                    initialFen = st.initialFen,
                    movesUci = st.moveHistory,
                    whiteName = if (whiteOnBottom) "You (${stockfish.persona.label})" else "Opponent",
                    blackName = if (!whiteOnBottom) "You (${stockfish.persona.label})" else "Opponent",
                    opening = opening
                )
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ChessVision PGN", pgn))
                Toast.makeText(this, "PGN copied (${st.moveHistory.size} plies)!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Play a few moves first", Toast.LENGTH_SHORT).show()
            }
        }

        for ((p, tv) in personaChips) {
            tv.setOnClickListener {
                stockfish.persona = p
                stockfish.targetAccuracy = AccuracyGovernor.defaultAccuracyForPersona(p, stockfish.humanElo)
                refreshPersonaUi()
                saveEnginePrefs()
                if (running) triggerForceRescan()
            }
        }
        refreshPersonaUi()

        val btnToggleReview = hudView.findViewById<TextView>(R.id.btnHudToggleReview)
        val btnToggleAlt = hudView.findViewById<TextView>(R.id.btnHudToggleAlt)
        val btnToggleBar = hudView.findViewById<TextView>(R.id.btnHudToggleBar)
        val btnToggleThreat = hudView.findViewById<TextView>(R.id.btnHudToggleThreat)
        val btnFlipSide = hudView.findViewById<TextView>(R.id.btnHudFlipSide)
        val btnCoachMode = hudView.findViewById<TextView>(R.id.btnHudCoachMode)
        val btnToggleBook = hudView.findViewById<TextView>(R.id.btnHudToggleBook)
        val btnTogglePace = hudView.findViewById<TextView>(R.id.btnHudTogglePace)
        val btnTogglePv = hudView.findViewById<TextView>(R.id.btnHudTogglePv)
        val tvHudOpacity = hudView.findViewById<TextView>(R.id.tvHudOpacity)
        val seekHudOpacity = hudView.findViewById<SeekBar>(R.id.seekHudOpacity)

        fun styleChip(tv: TextView, active: Boolean) {
            tv.setBackgroundResource(if (active) R.drawable.bg_hud_chip_active else R.drawable.bg_hud_chip)
            tv.setTextColor(Color.parseColor(if (active) "#F8FAFC" else "#94A3B8"))
        }

        fun refreshToggles() {
            btnToggleReview.text = if (arrowOverlay.showLiveReview) "Review: ON" else "Review: OFF"
            styleChip(btnToggleReview, arrowOverlay.showLiveReview)
            styleChip(btnToggleAlt, arrowOverlay.showAltArrow)
            styleChip(btnToggleBar, arrowOverlay.showEvalBar)
            styleChip(btnToggleThreat, arrowOverlay.showThreatArrow)
            btnFlipSide.text = if (whiteOnBottom) "Side:W" else "Side:B"
            btnCoachMode.text = if (coachHintMode) "Hint" else "Auto"
            styleChip(btnCoachMode, coachHintMode)
            btnHudHint?.visibility = if (coachHintMode) View.VISIBLE else View.GONE
            styleChip(btnToggleBook, stockfish.useOpeningBook)
            styleChip(btnTogglePace, humanPacing)
            styleChip(btnTogglePv, arrowOverlay.showPvBar)
            tvHudOpacity.text = "Opacity: $overlayOpacityPct%"
        }

        btnToggleReview.setOnClickListener {
            arrowOverlay.showLiveReview = !arrowOverlay.showLiveReview
            if (!arrowOverlay.showLiveReview) {
                arrowOverlay.liveReview = null
                tvHudGradeBadge?.visibility = View.GONE
            }
            prefs.edit().putBoolean(KEY_SHOW_REVIEW, arrowOverlay.showLiveReview).apply()
            refreshToggles()
        }

        btnToggleAlt.setOnClickListener {
            arrowOverlay.showAltArrow = !arrowOverlay.showAltArrow
            prefs.edit().putBoolean(KEY_SHOW_ALT, arrowOverlay.showAltArrow).apply()
            refreshToggles()
        }
        btnToggleBar.setOnClickListener {
            arrowOverlay.showEvalBar = !arrowOverlay.showEvalBar
            prefs.edit().putBoolean(KEY_SHOW_BAR, arrowOverlay.showEvalBar).apply()
            refreshToggles()
        }
        btnToggleThreat.setOnClickListener {
            arrowOverlay.showThreatArrow = !arrowOverlay.showThreatArrow
            if (!arrowOverlay.showThreatArrow) arrowOverlay.threatMoveUci = null
            prefs.edit().putBoolean(KEY_SHOW_THREAT, arrowOverlay.showThreatArrow).apply()
            refreshToggles()
        }
        btnFlipSide.setOnClickListener {
            whiteOnBottom = !whiteOnBottom
            arrowOverlay.whiteOnBottom = whiteOnBottom
            refreshToggles()
            if (running) triggerForceRescan()
        }
        btnCoachMode.setOnClickListener {
            coachHintMode = !coachHintMode
            hintRevealStage = if (coachHintMode) 0 else 2
            prefs.edit().putBoolean(KEY_COACH_HINT, coachHintMode).apply()
            refreshToggles()
            lastShownResult?.let { applyDisplayForResult(it, lastShownState, lastShownSide) }
        }
        btnToggleBook.setOnClickListener {
            stockfish.useOpeningBook = !stockfish.useOpeningBook
            prefs.edit().putBoolean(KEY_USE_BOOK, stockfish.useOpeningBook).apply()
            refreshToggles()
        }
        btnTogglePace.setOnClickListener {
            humanPacing = !humanPacing
            prefs.edit().putBoolean(KEY_HUMAN_PACING, humanPacing).apply()
            refreshToggles()
        }
        btnTogglePv.setOnClickListener {
            arrowOverlay.showPvBar = !arrowOverlay.showPvBar
            prefs.edit().putBoolean(KEY_SHOW_PV, arrowOverlay.showPvBar).apply()
            refreshToggles()
        }

        seekHudOpacity.max = 75
        seekHudOpacity.progress = (overlayOpacityPct - 25).coerceIn(0, 75)
        seekHudOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                overlayOpacityPct = (25 + progress).coerceIn(25, 100)
                arrowOverlay.alpha = overlayOpacityPct / 100f
                tvHudOpacity.text = "Opacity: $overlayOpacityPct%"
                if (fromUser) prefs.edit().putInt(KEY_OPACITY, overlayOpacityPct).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar?) = Unit
            override fun onStopTrackingTouch(s: SeekBar?) = Unit
        })
        refreshToggles()

        btnRescan.setOnClickListener {
            if (running) {
                manualBoardLocked = false
                saveLockedBoxPref(false, boardRect)
                resetActiveGameRecording()
                tvHudLiveAcc?.text = stockfish.governor.formatHudSummary()
                triggerForceRescan()
                startAutoLoop()
            }
        }

        btnClose.setOnClickListener { stopSelf() }
    }

    private fun resetActiveGameRecording() {
        stockfish.resetGameSession()
        liveReviewer.reset()
        activeGameId = UUID.randomUUID().toString()
        activeGameStartMs = System.currentTimeMillis()
        lastTrackedState = null
        gameEvalsWhiteCp.clear()
        gameMoveGrades.clear()
        gameMistakes.clear()
        lastMyTurnState = null
        lastMyTurnBestUci = null
        lastMyTurnWhiteCp = null
        lastMyTurnSecondWhiteCp = null
        lastMyTurnWasBook = false
        lastEnemyTurnState = null
        lastEnemyBestUci = null
        lastEnemyWhiteCp = null
        lastEnemySecondWhiteCp = null
        hintRevealStage = 0
    }

    private fun recordGradeAtPly(moveIdx: Int, grade: MoveGrade) {
        if (moveIdx < 0) return
        while (gameMoveGrades.size <= moveIdx) {
            gameMoveGrades.add(null)
        }
        gameMoveGrades[moveIdx] = grade.name
    }

    private fun finalizeAndNotifyGameReview(reason: String) {
        val st = lastTrackedState ?: return
        if (st.moveHistory.size < 4) return
        saveActiveGameToVault(st, needsReview = true, endReason = reason)
        if (lastNotifiedGameId == activeGameId) return
        lastNotifiedGameId = activeGameId

        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        REVIEW_CHANNEL_ID,
                        "ChessVision Game Reviews",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val openIntent = Intent(this, AnalysisActivity::class.java).apply {
                putExtra(AnalysisActivity.EXTRA_GAME_ID, activeGameId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
            val pendingIntent = PendingIntent.getActivity(this, activeGameId.hashCode(), openIntent, pendingFlags)

            val opening = OpeningBook.detectOpeningName(st.initialFen, st.moveHistory).ifBlank { "Chess Match" }
            val accText = if (stockfish.governor.moveCount > 0) "~${stockfish.governor.runningAccuracy.toInt()}% acc" else "${st.moveHistory.size} plies"
            val summary = liveReviewer.formatSummaryStrip()
            val body = "$opening ($reason) • $accText" + if (summary.startsWith("Review:")) "" else " • $summary"

            val notif = NotificationCompat.Builder(this, REVIEW_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("Game Review Ready — Tap to Review")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            manager.notify(REVIEW_NOTIF_ID, notif)
        } catch (_: Exception) {
        }
    }

    private fun updateHudGradeBadge(review: LiveMoveReview?) {
        if (review == null || !arrowOverlay.showLiveReview) {
            tvHudGradeBadge?.visibility = View.GONE
            return
        }
        tvHudGradeBadge?.apply {
            visibility = View.VISIBLE
            text = review.grade.badgeSymbol
            val bg = background?.mutate()
            if (bg is GradientDrawable) {
                bg.setColor(Color.parseColor(review.grade.colorHex))
                background = bg
            }
        }
        tvHudReviewSummary?.text = liveReviewer.formatSummaryStrip()
    }

    private fun formatShortBarEval(res: EngineResult, side: Char): String {
        val sign = if (side == 'w') 1 else -1
        res.mateIn?.let { m ->
            val wm = abs(m)
            return "M$wm"
        }
        val cp = abs((res.evalCp ?: 0) * sign)
        return String.format("%.1f", cp / 100.0)
    }

    private fun saveActiveGameToVault(
        state: BoardState,
        needsReview: Boolean = (state.moveHistory.size >= 4),
        endReason: String = "In Progress"
    ) {
        if (state.moveHistory.isEmpty()) return
        lastTrackedState = state
        val opening = OpeningBook.detectOpeningName(state.initialFen, state.moveHistory)
        while (gameEvalsWhiteCp.size < state.moveHistory.size + 1) {
            gameEvalsWhiteCp.add(null)
        }
        while (gameMoveGrades.size < state.moveHistory.size) {
            gameMoveGrades.add(null)
        }
        val evalSlice = gameEvalsWhiteCp.take(state.moveHistory.size + 1)
        val gradeSlice = gameMoveGrades.take(state.moveHistory.size)
        val avgAcc = if (stockfish.governor.moveCount > 0) stockfish.governor.runningAccuracy.toInt() else 0
        val avgCpl = if (stockfish.governor.moveCount > 0) stockfish.governor.averageCpl.toInt() else 0

        val game = SavedGame(
            id = activeGameId,
            timestampMs = activeGameStartMs,
            initialFen = state.initialFen,
            movesUci = state.moveHistory.toList(),
            evalsWhiteCp = evalSlice,
            whiteOnBottom = whiteOnBottom,
            persona = stockfish.persona.label,
            openingName = opening.ifBlank { "Custom Match" },
            avgAccuracy = avgAcc,
            avgCpl = avgCpl,
            mistakes = gameMistakes.toList(),
            moveGrades = gradeSlice,
            needsReview = needsReview,
            endReason = endReason
        )
        GameVault.upsertGame(this, game)
    }

    private fun recordEvalAtPly(plyCount: Int, whiteCp: Int) {
        while (gameEvalsWhiteCp.size <= plyCount) {
            gameEvalsWhiteCp.add(null)
        }
        gameEvalsWhiteCp[plyCount] = whiteCp
    }

    private fun applyDisplayForResult(result: EngineResult, state: BoardState?, side: Char) {
        val sanBest = if (state != null) ChessRules.uciToSan(state, result.bestMove) else result.bestMove
        val opening = if (state != null) OpeningBook.detectOpeningName(state.initialFen, state.moveHistory) else ""
        val pvSan = if (state != null && result.pvMoves.size >= 2) {
            ChessRules.pvToSanLine(state, result.pvMoves, 5)
        } else ""
        val pTag = if (result.isBookMove) "BOOK" else stockfish.persona.shortTag
        val dTag = if (result.depth > 0) " d${result.depth}" else ""
        val accTag = if (stockfish.persona != PlayerPersona.MAX && stockfish.governor.moveCount > 0) {
            " ~${stockfish.governor.runningAccuracy.toInt()}%"
        } else ""

        arrowOverlay.threatMoveUci = null
        arrowOverlay.whiteAdvantage = result.whiteAdvantageFraction(side)
        arrowOverlay.evalBarLabel = formatShortBarEval(result, side)

        if (coachHintMode && hintRevealStage == 0) {
            arrowOverlay.bestMoveUci = null
            arrowOverlay.secondMoveUci = null
            arrowOverlay.hintOnlyOrigin = false
            arrowOverlay.evalText = "Coach ready • ${result.formatEval()} (tap Hint)"
            hudMiniEval?.text = result.formatEval()
            btnHudHint?.text = "Hint"
            arrowOverlay.pvInfoText = opening.ifBlank { null }
            setDotColor("#10B981")
        } else if (coachHintMode && hintRevealStage == 1) {
            arrowOverlay.hintOnlyOrigin = true
            arrowOverlay.bestMoveUci = result.bestMove
            arrowOverlay.secondMoveUci = null
            arrowOverlay.evalText = "Hint: move piece on ${result.bestMove.substring(0, 2)} (tap Hint for arrow)"
            hudMiniEval?.text = "${result.bestMove.substring(0, 2)}?"
            btnHudHint?.text = "Show"
            arrowOverlay.pvInfoText = opening.ifBlank { null }
            setDotColor("#34D399")
        } else {
            arrowOverlay.hintOnlyOrigin = false
            arrowOverlay.bestMoveUci = result.bestMove
            arrowOverlay.secondMoveUci = result.secondMove
            arrowOverlay.evalText = "$pTag  $sanBest  ${result.formatEval()}$accTag$dTag"
            hudMiniEval?.text = "$sanBest ${result.formatEval()}"
            btnHudHint?.text = "Hide"
            arrowOverlay.pvInfoText = buildPvBanner(opening, pvSan)
            setDotColor("#EC4899")
        }
    }

    private fun buildPvBanner(opening: String, pvSan: String): String? {
        return when {
            opening.isNotBlank() && pvSan.isNotBlank() -> "$opening  •  $pvSan"
            pvSan.isNotBlank() -> pvSan
            opening.isNotBlank() -> opening
            else -> null
        }
    }

    private fun saveEnginePrefs() {
        getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(MainActivity.KEY_PERSONA, stockfish.persona.name)
            .putInt(MainActivity.KEY_HUMAN_ELO, stockfish.humanElo)
            .putInt(MainActivity.KEY_TARGET_ACC, stockfish.targetAccuracy)
            .apply()
    }

    private fun saveLockedBoxPref(locked: Boolean, rect: RectF) {
        getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_LOCKED_BOX, locked)
            .putFloat(KEY_BOX_LEFT, rect.left)
            .putFloat(KEY_BOX_TOP, rect.top)
            .putFloat(KEY_BOX_RIGHT, rect.right)
            .putFloat(KEY_BOX_BOTTOM, rect.bottom)
            .apply()
    }

    private fun updateOverlayOffsetOnMain() {
        val loc = IntArray(2)
        arrowOverlay.getLocationOnScreen(loc)
        overlayOffsetX = loc[0]
        overlayOffsetY = loc[1]
    }

    private fun triggerForceRescan() {
        arrowBoardFingerprint = null
        idleBoardFingerprint = null
        idleSkipCount = 0
        lastShownResult = null
        lastShownState = null
        hintRevealStage = 0
        detector.resetTracking()
        arrowOverlay.bestMoveUci = null
        arrowOverlay.secondMoveUci = null
        arrowOverlay.threatMoveUci = null
        arrowOverlay.liveReview = null
        arrowOverlay.alertBannerText = null
        updateHudGradeBadge(null)
        arrowOverlay.evalText = "Rescanning..."
        hudMiniEval?.text = "..."
        setDotColor("#F59E0B")
    }

    private fun setDotColor(hex: String) {
        val bg = statusDot?.background
        if (bg is GradientDrawable) {
            bg.setColor(Color.parseColor(hex))
        }
    }

    private fun toggleStart(btnStart: TextView) {
        running = !running
        captureActive = running
        if (running) {
            forceNextFrame = true
            btnStart.text = "Stop"
            btnStart.setTextColor(Color.parseColor("#F87171"))
            arrowOverlay.bestMoveUci = null
            arrowOverlay.secondMoveUci = null
            arrowOverlay.threatMoveUci = null
            arrowOverlay.alertBannerText = null
            arrowOverlay.whiteAdvantage = null
            arrowOverlay.evalText = "Auto-finding board..."
            hudMiniEval?.text = "Scan"
            setDotColor("#F59E0B")
            arrowBoardFingerprint = null
            idleBoardFingerprint = null
            idleSkipCount = 0
            lastShownResult = null
            lastShownState = null
            resetActiveGameRecording()
            detector.resetTracking()
            startAutoLoop()
        } else {
            finalizeAndNotifyGameReview("Stopped")
            btnStart.text = "Start"
            btnStart.setTextColor(Color.parseColor("#10B981"))
            scanJob?.cancel()
            arrowOverlay.bestMoveUci = null
            arrowOverlay.secondMoveUci = null
            arrowOverlay.threatMoveUci = null
            arrowOverlay.alertBannerText = null
            arrowOverlay.evalText = "Paused"
            hudMiniEval?.text = "Idle"
            setDotColor("#64748B")
            arrowBoardFingerprint = null
            idleBoardFingerprint = null
            idleSkipCount = 0
        }
    }

    private fun startAutoLoop() {
        scanJob?.cancel()
        captureActive = true
        forceNextFrame = true
        scanJob = serviceScope.launch {
            if (!detector.initModel(this@ChessOverlayService)) {
                withContext(Dispatchers.Main) {
                    arrowOverlay.evalText = "ONNX Model Error"
                    setDotColor("#EF4444")
                }
                return@launch
            }

            withContext(Dispatchers.Main) { updateOverlayOffsetOnMain() }

            var ready = false
            while (isActive && running && manualBoardLocked && !ready) {
                val crop = captureBoardBitmap()
                if (crop == null) {
                    forceNextFrame = true
                    delay(200L)
                    continue
                }
                if (detector.isProtectedOrBlankFrame(crop)) {
                    val diag = detector.lastDiag
                    crop.recycle()
                    withContext(Dispatchers.Main) {
                        arrowOverlay.evalText = diag
                        hudMiniEval?.text = "Blocked"
                        setDotColor("#EF4444")
                    }
                    delay(1500L)
                    continue
                }
                whiteOnBottom = detector.inferWhiteOnBottom(crop) ?: detectWhiteOnBottomFallback(crop)
                detector.calibrateFromStartPosition(crop, whiteOnBottom)
                crop.recycle()
                withContext(Dispatchers.Main) {
                    arrowOverlay.boardRect = RectF(boardRect)
                    arrowOverlay.whiteOnBottom = whiteOnBottom
                    arrowOverlay.evalText = if (whiteOnBottom) "White ready" else "Black ready"
                    hudView.findViewById<TextView>(R.id.btnHudFlipSide)?.text =
                        if (whiteOnBottom) "Side:W" else "Side:B"
                    setDotColor("#10B981")
                }
                ready = true
            }

            var detectFailCount = 0
            while (isActive && running && !ready) {
                val full = copyLatestFullScreen()
                if (full != null) {
                    if (detector.isProtectedOrBlankFrame(full)) {
                        val diag = detector.lastDiag
                        full.recycle()
                        withContext(Dispatchers.Main) {
                            arrowOverlay.evalText = diag
                            hudMiniEval?.text = "Blocked"
                            setDotColor("#EF4444")
                        }
                        delay(1500L)
                        continue
                    }
                    val detected = detector.autoDetectBoardRect(full)
                    if (detected != null) {
                        withContext(Dispatchers.Main) { updateOverlayOffsetOnMain() }
                        val overlayRect = RectF(
                            detected.left - overlayOffsetX, detected.top - overlayOffsetY,
                            detected.right - overlayOffsetX, detected.bottom - overlayOffsetY
                        )
                        boardRect = overlayRect
                        val crop = cropFromFull(full, detected)
                        if (crop != null) {
                            whiteOnBottom = detector.inferWhiteOnBottom(crop) ?: detectWhiteOnBottomFallback(crop)
                            detector.calibrateFromStartPosition(crop, whiteOnBottom)
                            crop.recycle()
                            withContext(Dispatchers.Main) {
                                arrowOverlay.boardRect = RectF(overlayRect)
                                arrowOverlay.whiteOnBottom = whiteOnBottom
                                arrowOverlay.evalText = if (whiteOnBottom) "White ready" else "Black ready"
                                hudView.findViewById<TextView>(R.id.btnHudFlipSide)?.text =
                                    if (whiteOnBottom) "Side:W" else "Side:B"
                                setDotColor("#10B981")
                            }
                            ready = true
                        }
                    } else {
                        detectFailCount++
                        val diag = detector.lastDiag
                        if (diag.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                arrowOverlay.evalText = diag
                            }
                        }
                    }
                    full.recycle()
                } else {
                    forceNextFrame = true
                }
                if (!ready) delay(min(2000L, 450L + detectFailCount * 350L))
            }

            var emptyCycles = 0
            while (isActive && running) {
                val boardBmp = captureBoardBitmap()
                if (boardBmp != null) {
                    if (detector.isProtectedOrBlankFrame(boardBmp)) {
                        val diag = detector.lastDiag
                        boardBmp.recycle()
                        arrowBoardFingerprint = null
                        idleBoardFingerprint = null
                        idleSkipCount = 0
                        withContext(Dispatchers.Main) {
                            arrowOverlay.bestMoveUci = null
                            arrowOverlay.secondMoveUci = null
                            arrowOverlay.threatMoveUci = null
                            arrowOverlay.evalText = diag
                            hudMiniEval?.text = "Blocked"
                            setDotColor("#EF4444")
                        }
                        delay(1500L)
                        continue
                    }

                    val fp = boardFingerprint(boardBmp)
                    val prevArrowFp = arrowBoardFingerprint

                    if (prevArrowFp != null) {
                        emptyCycles = 0
                        val changedSq = countChangedSquares(fp, prevArrowFp, 18.0f)
                        if (changedSq >= 2) {
                            val stillSame = detector.matchesLastPlacement(boardBmp, whiteOnBottom)
                            boardBmp.recycle()
                            if (stillSame) {
                                delay(240L)
                                continue
                            }
                            arrowBoardFingerprint = null
                            idleBoardFingerprint = null
                            idleSkipCount = 0
                            withContext(Dispatchers.Main) {
                                arrowOverlay.bestMoveUci = null
                                arrowOverlay.secondMoveUci = null
                                arrowOverlay.threatMoveUci = null
                                arrowOverlay.liveReview = null
                                arrowOverlay.alertBannerText = null
                                arrowOverlay.evalText = "Reading..."
                                setDotColor("#F59E0B")
                            }
                            delay(320L)
                        } else {
                            boardBmp.recycle()
                            delay(240L)
                        }
                        continue
                    }

                    val prevIdleFp = idleBoardFingerprint
                    if (prevIdleFp != null && (detector.lastDiag == "Same pos" || detector.lastDiag == "OK")) {
                        val idleChanged = countChangedSquares(fp, prevIdleFp, 10.0f)
                        if (idleChanged == 0 && idleSkipCount < 8) {
                            idleSkipCount++
                            boardBmp.recycle()
                            delay(280L)
                            continue
                        }
                        // CRITICAL: If a red Threat Arrow or on-board Review Badge was painted over
                        // the board and pixels just changed, clear them FIRST and grab a clean
                        // overlay-free frame so ONNX never misreads a piece under the overlay!
                        if (idleChanged >= 1 && (arrowOverlay.threatMoveUci != null || arrowOverlay.liveReview != null)) {
                            boardBmp.recycle()
                            idleBoardFingerprint = null
                            idleSkipCount = 0
                            withContext(Dispatchers.Main) {
                                arrowOverlay.threatMoveUci = null
                                arrowOverlay.liveReview = null
                                arrowOverlay.evalText = "Reading..."
                                setDotColor("#F59E0B")
                            }
                            delay(180L)
                            forceNextFrame = true
                            delay(80L)
                            continue
                        }
                    }
                    idleSkipCount = 0

                    val pos = detector.detectNewPositionIfSettled(boardBmp, whiteOnBottom)
                    boardBmp.recycle()
                    if (pos != null) {
                        emptyCycles = 0
                        idleBoardFingerprint = fp
                        val curState = detector.currentBoardState()
                        if (pos.isNewGame) {
                            // If a real game was just played before resetting to a new board, finalize & notify review!
                            finalizeAndNotifyGameReview("Finished")
                            resetActiveGameRecording()
                            withContext(Dispatchers.Main) {
                                tvHudLiveAcc?.text = stockfish.governor.formatHudSummary()
                                tvHudReviewSummary?.text = liveReviewer.formatSummaryStrip()
                                arrowOverlay.liveReview = null
                                updateHudGradeBadge(null)
                                arrowOverlay.alertBannerText = null
                                arrowOverlay.pvInfoText = null
                            }
                        }
                        if (curState != null) {
                            lastTrackedState = curState
                            // Auto-detect checkmate or stalemate -> immediately save & pop Game Review!
                            if (curState.moveHistory.size >= 4 && ChessRules.generateLegalMoves(curState).isEmpty()) {
                                val reason = if (ChessRules.isKingInCheck(curState.grid, curState.sideToMove)) "Checkmate" else "Stalemate"
                                finalizeAndNotifyGameReview(reason)
                            }
                        }

                        val mySide = if (whiteOnBottom) 'w' else 'b'
                        val enemySide = if (whiteOnBottom) 'b' else 'w'

                        if (pos.sideToMove != mySide) {
                            // Opponent's turn!
                            // 1) Check if WE just played a move and evaluate for Mistake Trainer + Threat Vision
                            val opening = if (curState != null) {
                                OpeningBook.detectOpeningName(curState.initialFen, curState.moveHistory)
                            } else ""

                            withContext(Dispatchers.Main) {
                                arrowOverlay.bestMoveUci = null
                                arrowOverlay.secondMoveUci = null
                                arrowOverlay.hintOnlyOrigin = false
                                arrowOverlay.evalText = "Enemy turn..."
                                hudMiniEval?.text = "Wait"
                                arrowOverlay.pvInfoText = opening.ifBlank { null }
                                setDotColor("#64748B")
                            }

                            // Quick objective scan: Threat Vision + LIVE Game Review of OUR move!
                            if (arrowOverlay.showThreatArrow || arrowOverlay.showLiveReview || lastMyTurnState != null) {
                                val threatRes = stockfish.analyzeObjective(pos.uciPositionCmd, pos.fen, 220L)
                                if (threatRes != null && curState != null) {
                                    val nowWhiteCp = threatRes.topWhiteCp(enemySide)
                                    val nowSecondWhiteCp = threatRes.secondWhiteCp(enemySide)
                                    recordEvalAtPly(curState.moveHistory.size, nowWhiteCp)
                                    lastEnemyTurnState = curState
                                    lastEnemyBestUci = threatRes.bestMove
                                    lastEnemyWhiteCp = nowWhiteCp
                                    lastEnemySecondWhiteCp = nowSecondWhiteCp

                                    // Classify OUR just-played move (Brilliant / Great / Tricky / Best / Excellent / etc.!)
                                    val prevSt = lastMyTurnState
                                    val prevBest = lastMyTurnBestUci
                                    val prevWCp = lastMyTurnWhiteCp
                                    val prevSecWCp = lastMyTurnSecondWhiteCp
                                    val playedUci = pos.lastMoves.lastOrNull()
                                    var myReview: LiveMoveReview? = null

                                    if (prevSt != null && playedUci != null) {
                                        myReview = liveReviewer.classifyMove(
                                            stateBefore = prevSt,
                                            stateAfter = curState,
                                            playedUci = playedUci,
                                            moverSide = mySide,
                                            isMyMove = true,
                                            prevBestUci = prevBest,
                                            prevBestWhiteCp = prevWCp,
                                            prevSecondWhiteCp = prevSecWCp,
                                            afterBestWhiteCp = nowWhiteCp,
                                            afterSecondWhiteCp = nowSecondWhiteCp,
                                            pvAfterMove = threatRes.pvMoves,
                                            isBookPosition = lastMyTurnWasBook
                                        )
                                        recordGradeAtPly(curState.moveHistory.size - 1, myReview.grade)
                                        if (prevBest != null && prevWCp != null && playedUci != prevBest && myReview.cplDrop >= 135) {
                                            gameMistakes.add(
                                                MistakeEntry(
                                                    plyIndex = (curState.moveHistory.size - 1).coerceAtLeast(0),
                                                    fenBefore = prevSt.toFen(),
                                                    playedUci = playedUci,
                                                    bestUci = prevBest,
                                                    cplDrop = myReview.cplDrop,
                                                    evalBeforeCp = prevWCp,
                                                    evalAfterCp = nowWhiteCp
                                                )
                                            )
                                        }
                                    }
                                    saveActiveGameToVault(curState)

                                    val threatSan = ChessRules.uciToSan(curState, threatRes.bestMove)
                                    withContext(Dispatchers.Main) {
                                        arrowOverlay.whiteAdvantage = threatRes.whiteAdvantageFraction(enemySide)
                                        arrowOverlay.evalBarLabel = formatShortBarEval(threatRes, enemySide)
                                        if (arrowOverlay.showThreatArrow) {
                                            arrowOverlay.threatMoveUci = threatRes.bestMove
                                            arrowOverlay.evalText = "Threat: $threatSan  ${threatRes.formatEval()}"
                                            hudMiniEval?.text = "!$threatSan"
                                            setDotColor("#EF4444")
                                        }
                                        if (myReview != null && arrowOverlay.showLiveReview) {
                                            arrowOverlay.liveReview = myReview
                                            updateHudGradeBadge(myReview)
                                        }
                                    }
                                    // Refresh idle fingerprint after threat arrow + review badge draw
                                    delay(200L)
                                    forceNextFrame = true
                                    delay(80L)
                                    captureBoardBitmap()?.let { afterThreat ->
                                        idleBoardFingerprint = boardFingerprint(afterThreat)
                                        afterThreat.recycle()
                                    }
                                }
                            } else if (curState != null) {
                                saveActiveGameToVault(curState)
                            }
                        } else {
                            // OUR TURN!
                            hintRevealStage = if (coachHintMode) 0 else 2
                            withContext(Dispatchers.Main) {
                                arrowOverlay.threatMoveUci = null
                                arrowOverlay.alertBannerText = null
                                arrowOverlay.evalText = "Thinking..."
                                setDotColor("#F59E0B")
                            }

                            val startThinkMs = SystemClock.elapsedRealtime()
                            var progressUiJob: Job? = null
                            val result = stockfish.analyze(
                                positionCmd = pos.uciPositionCmd,
                                fen = pos.fen,
                                moveTimeMs = thinkTimeMs,
                                boardState = curState,
                                onProgress = if (!coachHintMode) { partial ->
                                    progressUiJob?.cancel()
                                    progressUiJob = serviceScope.launch(Dispatchers.Main) {
                                        if (running && arrowOverlay.bestMoveUci != partial.bestMove) {
                                            applyDisplayForResult(partial, curState, mySide)
                                        }
                                    }
                                } else null
                            )
                            progressUiJob?.cancel()

                            // Natural human pacing: realistic beat on book & middlegame moves
                            if (result != null && humanPacing && stockfish.persona != PlayerPersona.MAX && !coachHintMode) {
                                val elapsed = SystemClock.elapsedRealtime() - startThinkMs
                                val desiredMs = when {
                                    result.isBookMove -> Random.nextLong(360L, 680L)
                                    (curState?.moveHistory?.size ?: 0) < 8 -> Random.nextLong(380L, 700L)
                                    else -> Random.nextLong(480L, 950L)
                                }
                                if (elapsed < desiredMs) {
                                    delay((desiredMs - elapsed).coerceAtMost(750L))
                                }
                            }

                            var oppReview: LiveMoveReview? = null
                            if (result != null && curState != null) {
                                val evalSource = if (result.isBookMove || stockfish.persona != PlayerPersona.MAX) {
                                    stockfish.analyzeObjective(pos.uciPositionCmd, pos.fen, 220L) ?: result
                                } else {
                                    result
                                }
                                val nowWhiteCp = evalSource.topWhiteCp(mySide)
                                val nowSecWhiteCp = evalSource.secondWhiteCp(mySide)
                                recordEvalAtPly(curState.moveHistory.size, nowWhiteCp)

                                // Live Game Review of OPPONENT'S move (spots Opp Blunder ??, Tricky ⚡, Brilliant !!, etc.)
                                val prevEnemySt = lastEnemyTurnState
                                val oppMoveUci = pos.lastMoves.lastOrNull()
                                if (prevEnemySt != null && oppMoveUci != null) {
                                    oppReview = liveReviewer.classifyMove(
                                        stateBefore = prevEnemySt,
                                        stateAfter = curState,
                                        playedUci = oppMoveUci,
                                        moverSide = enemySide,
                                        isMyMove = false,
                                        prevBestUci = lastEnemyBestUci,
                                        prevBestWhiteCp = lastEnemyWhiteCp,
                                        prevSecondWhiteCp = lastEnemySecondWhiteCp,
                                        afterBestWhiteCp = nowWhiteCp,
                                        afterSecondWhiteCp = nowSecWhiteCp,
                                        pvAfterMove = evalSource.pvMoves,
                                        isBookPosition = false
                                    )
                                    recordGradeAtPly(curState.moveHistory.size - 1, oppReview.grade)
                                }

                                lastMyTurnState = curState
                                lastMyTurnBestUci = evalSource.topEngineMove
                                lastMyTurnWhiteCp = nowWhiteCp
                                lastMyTurnSecondWhiteCp = nowSecWhiteCp
                                lastMyTurnWasBook = result.isBookMove
                                saveActiveGameToVault(curState)
                            }

                            withContext(Dispatchers.Main) {
                                if (result != null) {
                                    lastShownResult = result
                                    lastShownState = curState
                                    lastShownSide = mySide
                                    applyDisplayForResult(result, curState, mySide)
                                    if (oppReview != null && arrowOverlay.showLiveReview) {
                                        arrowOverlay.liveReview = oppReview
                                        updateHudGradeBadge(oppReview)
                                    }
                                    tvHudLiveAcc?.text = stockfish.governor.formatHudSummary()
                                } else {
                                    arrowOverlay.evalText = "Retrying..."
                                    setDotColor("#F59E0B")
                                    detector.resetTracking()
                                    idleBoardFingerprint = null
                                }
                            }
                            if (result != null) {
                                delay(220L)
                                forceNextFrame = true
                                delay(75L)
                                captureBoardBitmap()?.let { afterArrow ->
                                    arrowBoardFingerprint = boardFingerprint(afterArrow)
                                    afterArrow.recycle()
                                }
                            }
                        }
                    } else {
                        val diag = detector.lastDiag
                        if (diag == "Same pos") {
                            idleBoardFingerprint = fp
                        } else if (diag != "Settling...") {
                            idleBoardFingerprint = null
                            emptyCycles++
                            if (emptyCycles == 6 && diag.isNotEmpty()) {
                                withContext(Dispatchers.Main) {
                                    arrowOverlay.evalText = diag
                                    setDotColor("#F59E0B")
                                }
                            } else if (
                                emptyCycles >= 20 &&
                                !manualBoardLocked &&
                                SystemClock.elapsedRealtime() - lastAutoRelockMs >= AUTO_RELOCK_COOLDOWN_MS
                            ) {
                                emptyCycles = 0
                                lastAutoRelockMs = SystemClock.elapsedRealtime()
                                val full = copyLatestFullScreen()
                                if (full != null) {
                                    if (!detector.isProtectedOrBlankFrame(full)) {
                                        val redetected = detector.autoDetectBoardRect(full)
                                        if (redetected != null) {
                                            withContext(Dispatchers.Main) { updateOverlayOffsetOnMain() }
                                            val overlayRect = RectF(
                                                redetected.left - overlayOffsetX, redetected.top - overlayOffsetY,
                                                redetected.right - overlayOffsetX, redetected.bottom - overlayOffsetY
                                            )
                                            boardRect = overlayRect
                                            val crop = cropFromFull(full, redetected)
                                            if (crop != null) {
                                                whiteOnBottom = detector.inferWhiteOnBottom(crop) ?: whiteOnBottom
                                                crop.recycle()
                                            }
                                            detector.resetTracking()
                                            withContext(Dispatchers.Main) {
                                                arrowOverlay.boardRect = RectF(overlayRect)
                                                arrowOverlay.whiteOnBottom = whiteOnBottom
                                                arrowOverlay.evalText = "Re-locked"
                                                setDotColor("#10B981")
                                            }
                                        }
                                    }
                                    full.recycle()
                                }
                            }
                        }
                    }
                } else {
                    forceNextFrame = true
                }
                delay(210L)
            }
        }
    }

    private fun detectWhiteOnBottomFallback(board: Bitmap): Boolean {
        val w = board.width; val h = board.height
        val topCrop = Bitmap.createBitmap(board, 0, 0, w, h / 4)
        val botCrop = Bitmap.createBitmap(board, 0, (h * 3) / 4, w, h / 4)
        val topBright = averageBrightness(topCrop)
        val botBright = averageBrightness(botCrop)
        topCrop.recycle(); botCrop.recycle()
        return botBright >= topBright
    }

    private fun averageBrightness(bmp: Bitmap): Float {
        val small = Bitmap.createScaledBitmap(bmp, 32, 16, true)
        val px = IntArray(32 * 16)
        small.getPixels(px, 0, 32, 0, 0, 32, 16)
        small.recycle()
        var sum = 0f
        for (c in px) sum += 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        return sum / px.size
    }

    private fun boardFingerprint(bmp: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(bmp, 32, 32, true)
        val px = IntArray(32 * 32)
        small.getPixels(px, 0, 32, 0, 0, 32, 32)
        small.recycle()
        return FloatArray(px.size) { i ->
            val c = px[i]
            0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }
    }

    private fun countChangedSquares(a: FloatArray, b: FloatArray, threshold: Float): Int {
        var changed = 0
        for (sr in 0 until 8) {
            for (sc in 0 until 8) {
                var sum = 0f
                val y0 = sr * 4
                val x0 = sc * 4
                for (dy in 0 until 4) {
                    val rowOff = (y0 + dy) * 32 + x0
                    for (dx in 0 until 4) {
                        sum += abs(a[rowOff + dx] - b[rowOff + dx])
                    }
                }
                if (sum / 16f > threshold) changed++
            }
        }
        return changed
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
        val screenRect = RectF(
            boardRect.left + overlayOffsetX, boardRect.top + overlayOffsetY,
            boardRect.right + overlayOffsetX, boardRect.bottom + overlayOffsetY
        )
        return synchronized(frameLock) {
            val full = latestFullScreen ?: return@synchronized null
            if (full.isRecycled) return@synchronized null
            cropFromFull(full, screenRect)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        finalizeAndNotifyGameReview("App Closed")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        finalizeAndNotifyGameReview("Exited")
        captureActive = false
        scanJob?.cancel()
        serviceScope.cancel()
        stockfish.stop()
        detector.close()
        synchronized(frameLock) { latestFullScreen?.recycle(); latestFullScreen = null }
        runCatching { windowManager.removeView(arrowOverlay) }
        runCatching { windowManager.removeView(hudView) }
        virtualDisplay?.release()
        imageReader?.close()
        captureThread?.quitSafely()
        mediaProjection?.stop()
        super.onDestroy()
    }
}
