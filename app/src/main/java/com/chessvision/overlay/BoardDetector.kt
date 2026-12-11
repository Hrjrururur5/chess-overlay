package com.chessvision.overlay

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import java.nio.FloatBuffer
import java.util.Collections
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class DetectedPosition(
    val fen: String,
    val sideToMove: Char,
    val unchanged: Boolean = false
)

class BoardDetector {

    companion object {
        private const val TAG = "BoardDetector"
        private const val MODEL_ASSET = "chess-tiles-v2.onnx"
        private const val BOARD_PX = 256
        private const val TILE_PX = 32
        private const val TILE_INPUT_SIZE = TILE_PX * TILE_PX // 1024
        private const val NUM_CLASSES = 13

        // Exact class order from scoriiu/fenshot (packages/fenshot/src/fen.ts)
        private const val LABELS = "1KQRBNPkqrbnp"
        private const val START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"

        private const val MIN_TILE_CONFIDENCE = 0.25f
        private const val MIN_MEAN_CONFIDENCE = 0.60f
        private const val SETTLE_FRAMES = 2
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null

    private var pendingPlacement: String? = null
    private var pendingFrames: Int = 0
    private var lastEmittedPlacement: String? = null
    private var lastObservedGrid: Array<CharArray>? = null

    @Synchronized
    fun initModel(context: Context): Boolean {
        if (ortSession != null) return true
        return try {
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
            }
            val modelBytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            ortEnv = env
            ortSession = env.createSession(modelBytes, opts)
            Log.i(TAG, "Loaded $MODEL_ASSET (${modelBytes.size} bytes)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load $MODEL_ASSET", e)
            false
        }
    }

    @Synchronized
    fun close() {
        try {
            ortSession?.close()
        } catch (_: Exception) {
        } finally {
            ortSession = null
        }
    }

    fun calibrateFromStartPosition(boardBitmap: Bitmap, whiteOnBottom: Boolean): Boolean {
        return ortSession != null
    }

    fun resetTracking() {
        pendingPlacement = null
        pendingFrames = 0
        lastEmittedPlacement = null
        lastObservedGrid = null
    }

    /**
     * Quick single-frame check used when the user taps/selects a piece (showing legal-move dots)
     * so we don't wipe the guide arrow or rethink when the pieces haven't actually moved.
     */
    fun matchesLastPlacement(boardBitmap: Bitmap, whiteOnBottom: Boolean): Boolean {
        val last = lastEmittedPlacement ?: return false
        val placement = classifyPlacementOnly(boardBitmap, whiteOnBottom) ?: return false
        return placement == last
    }

    private fun classifyPlacementOnly(boardBitmap: Bitmap, whiteOnBottom: Boolean): String? {
        val env = ortEnv ?: return null
        val session = ortSession ?: return null
        val tiles = extractTilesInput(boardBitmap)
        val probs = runInference(env, session, tiles) ?: return null

        val grid = Array(8) { CharArray(8) { '1' } }
        val secondBest = Array(8) { CharArray(8) { '1' } }
        val bestConf = Array(8) { FloatArray(8) }
        var minConf = 1f
        var sumConf = 0f

        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val base = (rank * 8 + file) * NUM_CLASSES
                var topIdx = 0; var topVal = Float.NEGATIVE_INFINITY
                var secIdx = 0; var secVal = Float.NEGATIVE_INFINITY
                for (k in 0 until NUM_CLASSES) {
                    val v = probs[base + k]
                    if (v > topVal) {
                        secIdx = topIdx; secVal = topVal; topIdx = k; topVal = v
                    } else if (v > secVal) {
                        secIdx = k; secVal = v
                    }
                }
                val fenRow = if (whiteOnBottom) 7 - rank else rank
                val fenCol = if (whiteOnBottom) file else 7 - file
                grid[fenRow][fenCol] = LABELS[topIdx]
                secondBest[fenRow][fenCol] = LABELS[secIdx]
                bestConf[fenRow][fenCol] = topVal
                if (topVal < minConf) minConf = topVal
                sumConf += topVal
            }
        }
        if (minConf < MIN_TILE_CONFIDENCE || sumConf / 64f < MIN_MEAN_CONFIDENCE) return null
        enforceSingleKing(grid, secondBest, bestConf, 'K')
        enforceSingleKing(grid, secondBest, bestConf, 'k')
        if (!hasKing(grid, 'K') || !hasKing(grid, 'k')) return null
        return gridToFenPlacement(grid)
    }

    /**
     * Universal scale-independent chessboard finder (25% to 100% of screen, portrait or landscape,
     * any DPI/resolution). Uses 1D gradient-comb periodicity to locate 8x8 grid lines quickly,
     * verifies with checkerboard parity, and snaps pixel-accurately with coarse-to-fine refinement.
     */
    fun autoDetectBoardRect(fullScreen: Bitmap): RectF? {
        val fullW = fullScreen.width
        val fullH = fullScreen.height
        val shortSide = min(fullW, fullH)
        if (shortSide < 128) return null

        // Normalize to ~320px on the shorter side so behavior & speed are identical on 720p, 1080p, 1440p, or tablets
        val targetShort = 320f
        val scale = (shortSide / targetShort).coerceAtLeast(1f)
        val sw = (fullW / scale).toInt().coerceAtLeast(64)
        val sh = (fullH / scale).toInt().coerceAtLeast(64)

        val small = Bitmap.createScaledBitmap(fullScreen, sw, sh, true)
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        if (small !== fullScreen) small.recycle()

        val luma = FloatArray(sw * sh)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        // Stage 1: 1D horizontal & vertical gradient projections
        val gradX = FloatArray(sw)
        val gradY = FloatArray(sh)
        for (y in 1 until sh - 1) {
            val rowOff = y * sw
            val upOff = (y - 1) * sw
            val dnOff = (y + 1) * sw
            var rowGradSum = 0f
            for (x in 1 until sw - 1) {
                gradX[x] += abs(luma[rowOff + x + 1] - luma[rowOff + x - 1])
                rowGradSum += abs(luma[dnOff + x] - luma[upOff + x])
            }
            gradY[y] = rowGradSum
        }

        val maxSize = min(sw, sh)
        val minSize = (maxSize * 0.28f).toInt().coerceAtLeast(56)

        var bestScore = Float.NEGATIVE_INFINITY
        var bestLeft = 0
        var bestTop = 0
        var bestSize = minSize

        // For each candidate board size (28%..100%), pick top-3 X & top-4 Y periodic comb alignments
        val sizeStep = max(2, (maxSize - minSize) / 28)
        var size = maxSize
        while (size >= minSize) {
            val sq = size / 8f
            val topXs = findTopCombStarts(gradX, sw, size, sq, 3)
            val topYs = findTopCombStarts(gradY, sh, size, sq, 4)

            for (lx in topXs) {
                for (ty in topYs) {
                    val score = scoreCheckerboard(luma, sw, sh, lx, ty, size)
                    if (score > bestScore) {
                        bestScore = score
                        bestLeft = lx
                        bestTop = ty
                        bestSize = size
                    }
                }
            }
            size -= sizeStep
        }

        // Stage 2: Coarse fallback sweep in case a board has very faint interior grid edges
        if (bestScore < 8.0f) {
            val fbSizeStep = max(4, (maxSize - minSize) / 14)
            var fbSize = maxSize
            while (fbSize >= minSize) {
                val maxL = sw - fbSize
                val maxT = sh - fbSize
                val lStep = max(4, maxL / 8)
                val tStep = max(4, maxT / 16)
                var lx = 0
                while (lx <= maxL) {
                    var ty = 0
                    while (ty <= maxT) {
                        val score = scoreCheckerboard(luma, sw, sh, lx, ty, fbSize)
                        if (score > bestScore) {
                            bestScore = score
                            bestLeft = lx
                            bestTop = ty
                            bestSize = fbSize
                        }
                        ty += tStep
                    }
                    lx += lStep
                }
                fbSize -= fbSizeStep
            }
        }

        if (bestScore < 4.5f) return null

        // Stage 3: Two-pass coarse-to-fine snap around best (left, top, size)
        var rLeft = bestLeft
        var rTop = bestTop
        var rSize = bestSize
        var rScore = bestScore

        for (ds in -6..6 step 2) {
            val candSize = (bestSize + ds).coerceIn(minSize, maxSize)
            for (dl in -6..6 step 2) {
                val candLeft = (bestLeft + dl).coerceIn(0, sw - candSize)
                for (dt in -6..6 step 2) {
                    val candTop = (bestTop + dt).coerceIn(0, sh - candSize)
                    val score = scoreCheckerboard(luma, sw, sh, candLeft, candTop, candSize)
                    if (score > rScore) {
                        rScore = score
                        rLeft = candLeft
                        rTop = candTop
                        rSize = candSize
                    }
                }
            }
        }

        val fLeft = rLeft
        val fTop = rTop
        val fSize = rSize
        for (ds in -2..2) {
            val candSize = (fSize + ds).coerceIn(minSize, maxSize)
            for (dl in -2..2) {
                val candLeft = (fLeft + dl).coerceIn(0, sw - candSize)
                for (dt in -2..2) {
                    val candTop = (fTop + dt).coerceIn(0, sh - candSize)
                    val score = scoreCheckerboard(luma, sw, sh, candLeft, candTop, candSize)
                    if (score > rScore) {
                        rScore = score
                        rLeft = candLeft
                        rTop = candTop
                        rSize = candSize
                    }
                }
            }
        }

        val l = (rLeft * scale).coerceIn(0f, fullW.toFloat())
        val t = (rTop * scale).coerceIn(0f, fullH.toFloat())
        val s = rSize * scale
        return RectF(
            l,
            t,
            min(l + s, fullW.toFloat()),
            min(t + s, fullH.toFloat())
        )
    }

    /**
     * Finds the top K start positions along a 1D gradient profile where 7 interior grid lines
     * (start + 1*sq .. start + 7*sq) produce the strongest periodic comb response.
     */
    private fun findTopCombStarts(
        grad: FloatArray,
        len: Int,
        boardSize: Int,
        sq: Float,
        kCount: Int
    ): IntArray {
        val maxStart = (len - boardSize).coerceAtLeast(0)
        if (maxStart == 0) return intArrayOf(0)

        val scores = FloatArray(maxStart + 1)
        for (s in 0..maxStart) {
            var sum = 0f
            for (k in 1..7) {
                val idx = (s + k * sq).toInt().coerceIn(0, len - 1)
                sum += grad[idx]
            }
            scores[s] = sum
        }

        val minSep = max(3, (sq * 0.45f).toInt())
        val picked = IntArray(kCount)
        var pickedCount = 0
        for (n in 0 until kCount) {
            var bestIdx = -1
            var bestVal = Float.NEGATIVE_INFINITY
            for (s in 0..maxStart) {
                val v = scores[s]
                if (v <= bestVal) continue
                var tooClose = false
                for (p in 0 until pickedCount) {
                    if (abs(s - picked[p]) < minSep) {
                        tooClose = true
                        break
                    }
                }
                if (!tooClose) {
                    bestVal = v
                    bestIdx = s
                }
            }
            if (bestIdx == -1) break
            picked[pickedCount++] = bestIdx
        }
        return picked.copyOf(pickedCount)
    }

    private fun scoreCheckerboard(
        luma: FloatArray,
        sw: Int,
        sh: Int,
        left: Int,
        top: Int,
        size: Int
    ): Float {
        val sq = size / 8f
        if (sq < 4f) return Float.NEGATIVE_INFINITY

        val means = FloatArray(64)
        var lightSum = 0f
        var darkSum = 0f

        for (r in 0 until 8) {
            val y0 = (top + (r + 0.12f) * sq).toInt().coerceIn(0, sh - 1)
            val y1 = (top + (r + 0.88f) * sq).toInt().coerceIn(y0 + 1, sh)
            for (c in 0 until 8) {
                val x0 = (left + (c + 0.12f) * sq).toInt().coerceIn(0, sw - 1)
                val x1 = (left + (c + 0.88f) * sq).toInt().coerceIn(x0 + 1, sw)

                var sum = 0f
                var count = 0
                val yStep = max(1, (y1 - y0) / 3)
                val xStep = max(1, (x1 - x0) / 3)
                var y = y0
                while (y < y1) {
                    val rowOff = y * sw
                    var x = x0
                    while (x < x1) {
                        sum += luma[rowOff + x]
                        count++
                        x += xStep
                    }
                    y += yStep
                }
                val mean = if (count > 0) sum / count else 0f
                means[r * 8 + c] = mean
                if ((r + c) % 2 == 0) lightSum += mean else darkSum += mean
            }
        }

        val lightMean = lightSum / 32f
        val darkMean = darkSum / 32f
        val contrast = abs(lightMean - darkMean)
        if (contrast < 5.5f) return -100f

        var adjDiffSum = 0f
        var adjCount = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val cur = means[r * 8 + c]
                if (c < 7) {
                    adjDiffSum += abs(cur - means[r * 8 + c + 1])
                    adjCount++
                }
                if (r < 7) {
                    adjDiffSum += abs(cur - means[(r + 1) * 8 + c])
                    adjCount++
                }
            }
        }
        val avgAdj = adjDiffSum / adjCount

        var varSum = 0f
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val target = if ((r + c) % 2 == 0) lightMean else darkMean
                val d = means[r * 8 + c] - target
                varSum += d * d
            }
        }
        val std = kotlin.math.sqrt(varSum / 64f)
        return (contrast * 0.6f + avgAdj * 0.4f) - std * 0.35f
    }

    fun detectNewPositionIfSettled(boardBitmap: Bitmap, whiteOnBottom: Boolean): DetectedPosition? {
        val env = ortEnv ?: return null
        val session = ortSession ?: return null

        val tiles = extractTilesInput(boardBitmap)
        val probs = runInference(env, session, tiles) ?: return null

        val grid = Array(8) { CharArray(8) { '1' } }
        val secondBest = Array(8) { CharArray(8) { '1' } }
        val bestConf = Array(8) { FloatArray(8) }

        var minConf = 1f
        var sumConf = 0f

        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val tileIdx = rank * 8 + file
                val base = tileIdx * NUM_CLASSES

                var topIdx = 0
                var topVal = Float.NEGATIVE_INFINITY
                var secIdx = 0
                var secVal = Float.NEGATIVE_INFINITY

                for (k in 0 until NUM_CLASSES) {
                    val v = probs[base + k]
                    if (v > topVal) {
                        secIdx = topIdx
                        secVal = topVal
                        topIdx = k
                        topVal = v
                    } else if (v > secVal) {
                        secIdx = k
                        secVal = v
                    }
                }

                val fenRow = if (whiteOnBottom) 7 - rank else rank
                val fenCol = if (whiteOnBottom) file else 7 - file

                grid[fenRow][fenCol] = LABELS[topIdx]
                secondBest[fenRow][fenCol] = LABELS[secIdx]
                bestConf[fenRow][fenCol] = topVal

                if (topVal < minConf) minConf = topVal
                sumConf += topVal
            }
        }

        val meanConf = sumConf / 64f
        if (minConf < MIN_TILE_CONFIDENCE || meanConf < MIN_MEAN_CONFIDENCE) {
            pendingPlacement = null
            pendingFrames = 0
            return null
        }

        enforceSingleKing(grid, secondBest, bestConf, 'K')
        enforceSingleKing(grid, secondBest, bestConf, 'k')

        if (!hasKing(grid, 'K') || !hasKing(grid, 'k')) {
            return null
        }

        val placement = gridToFenPlacement(grid)
        if (placement == lastEmittedPlacement) {
            pendingPlacement = null
            pendingFrames = 0
            return null
        }

        if (placement == pendingPlacement) {
            pendingFrames++
        } else {
            pendingPlacement = placement
            pendingFrames = 1
        }

        if (pendingFrames < SETTLE_FRAMES) return null

        val mySide = if (whiteOnBottom) 'w' else 'b'
        val enemySide = if (whiteOnBottom) 'b' else 'w'
        val prevGrid = lastObservedGrid

        val sideToMove: Char = if (prevGrid == null) {
            if (placement == START_PLACEMENT && mySide == 'b') 'w' else mySide
        } else {
            val enemyAppeared = countEnemyAppeared(prevGrid, grid, mySide)
            if (enemyAppeared >= 1) mySide else enemySide
        }

        val castling = computeCastling(grid)
        val fen = "$placement $sideToMove $castling - 0 1"

        lastEmittedPlacement = placement
        lastObservedGrid = Array(8) { r -> grid[r].clone() }
        pendingPlacement = null
        pendingFrames = 0

        return DetectedPosition(fen = fen, sideToMove = sideToMove)
    }

    private fun countEnemyAppeared(
        prev: Array<CharArray>,
        curr: Array<CharArray>,
        mySide: Char
    ): Int {
        var count = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val p = prev[r][c]
                val q = curr[r][c]
                if (p == q) continue
                val isEnemyNow = if (mySide == 'w') (q in 'a'..'z') else (q in 'A'..'Z')
                if (isEnemyNow) count++
            }
        }
        return count
    }

    private fun extractTilesInput(boardBitmap: Bitmap): FloatArray {
        val w = boardBitmap.width
        val h = boardBitmap.height
        val pixels = IntArray(w * h)
        boardBitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val srcGray = FloatArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            srcGray[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        val gray256 = FloatArray(BOARD_PX * BOARD_PX)
        val inv255 = 1f / 255f
        for (ty in 0 until BOARD_PX) {
            val sy = ((ty + 0.5f) * h) / BOARD_PX - 0.5f
            val y0 = floor(sy).toInt().coerceIn(0, h - 1)
            val y1 = (y0 + 1).coerceIn(0, h - 1)
            val fy = (sy - floor(sy)).coerceIn(0f, 1f)
            val row0 = y0 * w
            val row1 = y1 * w
            val dstRow = ty * BOARD_PX

            for (tx in 0 until BOARD_PX) {
                val sx = ((tx + 0.5f) * w) / BOARD_PX - 0.5f
                val x0 = floor(sx).toInt().coerceIn(0, w - 1)
                val x1 = (x0 + 1).coerceIn(0, w - 1)
                val fx = (sx - floor(sx)).coerceIn(0f, 1f)

                val top = srcGray[row0 + x0] * (1f - fx) + srcGray[row0 + x1] * fx
                val bot = srcGray[row1 + x0] * (1f - fx) + srcGray[row1 + x1] * fx
                gray256[dstRow + tx] = (top * (1f - fy) + bot * fy) * inv255
            }
        }

        val tiles = FloatArray(64 * TILE_INPUT_SIZE)
        for (rank in 0 until 8) {
            val srcY0 = (7 - rank) * TILE_PX
            for (file in 0 until 8) {
                val srcX0 = file * TILE_PX
                val dstBase = (rank * 8 + file) * TILE_INPUT_SIZE
                for (y in 0 until TILE_PX) {
                    val srcOff = (srcY0 + y) * BOARD_PX + srcX0
                    val dstOff = dstBase + y * TILE_PX
                    System.arraycopy(gray256, srcOff, tiles, dstOff, TILE_PX)
                }
            }
        }
        return tiles
    }

    private fun runInference(
        env: OrtEnvironment,
        session: OrtSession,
        tiles: FloatArray
    ): FloatArray? {
        return try {
            val inputTensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(tiles),
                longArrayOf(64L, TILE_INPUT_SIZE.toLong())
            )
            val probs = FloatArray(64 * NUM_CLASSES)
            inputTensor.use { tensor ->
                session.run(Collections.singletonMap("tiles", tensor)).use { result ->
                    val outVal = result.get("probs").orElse(result[0]).value
                    when (outVal) {
                        is Array<*> -> {
                            for (t in 0 until 64) {
                                val row = outVal[t] as FloatArray
                                System.arraycopy(row, 0, probs, t * NUM_CLASSES, NUM_CLASSES)
                            }
                        }
                        is FloatArray -> {
                            System.arraycopy(outVal, 0, probs, 0, min(outVal.size, probs.size))
                        }
                        else -> return null
                    }
                }
            }

            for (t in 0 until 64) {
                val base = t * NUM_CLASSES
                var sum = 0f
                var hasNeg = false
                for (k in 0 until NUM_CLASSES) {
                    val v = probs[base + k]
                    if (v < 0f) hasNeg = true
                    sum += v
                }
                if (hasNeg || sum < 0.9f || sum > 1.1f) {
                    var maxLogit = Float.NEGATIVE_INFINITY
                    for (k in 0 until NUM_CLASSES) {
                        if (probs[base + k] > maxLogit) maxLogit = probs[base + k]
                    }
                    var expSum = 0f
                    for (k in 0 until NUM_CLASSES) {
                        val e = exp((probs[base + k] - maxLogit).toDouble()).toFloat()
                        probs[base + k] = e
                        expSum += e
                    }
                    if (expSum > 0f) {
                        for (k in 0 until NUM_CLASSES) probs[base + k] /= expSum
                    }
                }
            }
            probs
        } catch (e: Exception) {
            Log.e(TAG, "ONNX inference failed", e)
            null
        }
    }

    private fun enforceSingleKing(
        grid: Array<CharArray>,
        secondBest: Array<CharArray>,
        conf: Array<FloatArray>,
        king: Char
    ) {
        var bestR = -1
        var bestC = -1
        var bestScore = Float.NEGATIVE_INFINITY
        var count = 0

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                if (grid[r][c] == king) {
                    count++
                    if (conf[r][c] > bestScore) {
                        bestScore = conf[r][c]
                        bestR = r
                        bestC = c
                    }
                }
            }
        }
        if (count <= 1) return

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                if (grid[r][c] == king && (r != bestR || c != bestC)) {
                    val alt = secondBest[r][c]
                    grid[r][c] = if (alt == king) '1' else alt
                }
            }
        }
    }

    private fun hasKing(grid: Array<CharArray>, king: Char): Boolean {
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                if (grid[r][c] == king) return true
            }
        }
        return false
    }

    private fun computeCastling(grid: Array<CharArray>): String {
        val sb = StringBuilder(4)
        if (grid[7][4] == 'K') {
            if (grid[7][7] == 'R') sb.append('K')
            if (grid[7][0] == 'R') sb.append('Q')
        }
        if (grid[0][4] == 'k') {
            if (grid[0][7] == 'r') sb.append('k')
            if (grid[0][0] == 'r') sb.append('q')
        }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    private fun gridToFenPlacement(grid: Array<CharArray>): String {
        val sb = StringBuilder(72)
        for (r in 0 until 8) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (c in 0 until 8) {
                val ch = grid[r][c]
                if (ch == '1') {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(ch)
                }
            }
            if (empty > 0) sb.append(empty)
        }
        return sb.toString()
    }
}
