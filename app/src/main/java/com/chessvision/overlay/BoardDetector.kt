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
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class DetectedPosition(
    val fen: String,
    val uciPositionCmd: String,
    val sideToMove: Char,
    val moveHistory: List<String> = emptyList(),
    val lastMoves: List<String> = emptyList(),
    val repairedTiles: Int = 0,
    val isNewGame: Boolean = false,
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
        private const val IDX_WHITE_KING = 1
        private const val IDX_BLACK_KING = 7
        private const val START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"

        // Forgiving confidence thresholds so highlighted squares / cursor / UI badges don't stall scans
        private const val MIN_MEAN_CONFIDENCE = 0.52f
        private const val LOW_TILE_THRESHOLD = 0.22f
        private const val MAX_LOW_CONF_TILES = 4
        private const val KING_PROMOTE_MIN_PROB = 0.12f
        private const val SETTLE_FRAMES = 2
        private const val DESYNC_RESET_FRAMES = 5

        // scoriiu/fenshot detect.ts + recognize.ts constants
        private const val MAX_DETECT_DIM = 900
        private const val PEAK_KEEP_RATIO = 0.12
        private const val MAX_PEAKS = 48
        private const val MIN_SEQ_LEN = 7
        private const val ERR_PX = 5
        private const val MAX_CANDIDATE_SEQS = 5
        private const val HALF_RES_ABOVE = 1000
        private const val MAX_ASPECT_ERROR = 0.10
        private const val MIN_BOARDNESS = 0.48
        private const val SETTLED_BOARDNESS = 0.80
        private const val CONFIDENCE_FLOOR = 0.70f
        private const val MAX_SCAN_PASSES = 2
        private val BLUR_RADII = intArrayOf(1, 2, 3)
        private val HALF_RES_BLUR_RADII = intArrayOf(0, 1, 2)
    }

    private data class BoardCorners(val x0: Int, val y0: Int, val x1: Int, val y1: Int)
    private data class GrayImage(val data: FloatArray, val width: Int, val height: Int)
    private data class CandidateSequence(val trimmed: IntArray, val full: IntArray)
    private data class BoxRead(
        val corners: BoardCorners,
        val placement: String,
        val minConf: Float,
        val meanConf: Float,
        val plausible: Boolean
    )

    private data class DecodedBoard(
        val placement: String,
        val grid: Array<CharArray>,
        val fenProbs: FloatArray
    )

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null

    private var pendingPlacement: String? = null
    private var pendingFrames: Int = 0
    private var desyncPlacement: String? = null
    private var desyncFrames: Int = 0
    private var lastEmittedPlacement: String? = null
    private var lastObservedGrid: Array<CharArray>? = null
    private var trackedState: BoardState? = null

    @Volatile
    var lastDiag: String = ""
        private set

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
            lastDiag = "Model load err"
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
        desyncPlacement = null
        desyncFrames = 0
        lastEmittedPlacement = null
        lastObservedGrid = null
        trackedState = null
        lastDiag = ""
    }

    fun currentBoardState(): BoardState? = trackedState

    /**
     * Infers board orientation (White on bottom vs Black on bottom) directly from ONNX piece
     * detections so it works reliably on dark themes, web themes, and mid-game positions.
     * Returns null if ONNX is unavailable or no pieces were confidently detected.
     */
    fun inferWhiteOnBottom(boardBitmap: Bitmap): Boolean? {
        val env = ortEnv ?: return null
        val session = ortSession ?: return null
        val tiles = extractTilesFromBitmap(boardBitmap)
        val probs = runInference(env, session, tiles) ?: return null

        var whiteRankSum = 0f
        var whiteWeight = 0f
        var blackRankSum = 0f
        var blackWeight = 0f
        var whiteKingRank = -1
        var blackKingRank = -1
        var bestWK = 0f
        var bestBK = 0f

        // rank 0 = bottom row of image, rank 7 = top row of image (fenshot tiles.ts layout)
        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val base = (rank * 8 + file) * NUM_CLASSES
                var topIdx = 0
                var topVal = Float.NEGATIVE_INFINITY
                for (k in 0 until NUM_CLASSES) {
                    val v = probs[base + k]
                    if (v > topVal) {
                        topVal = v
                        topIdx = k
                    }
                }
                if (probs[base + IDX_WHITE_KING] > bestWK) {
                    bestWK = probs[base + IDX_WHITE_KING]
                    whiteKingRank = rank
                }
                if (probs[base + IDX_BLACK_KING] > bestBK) {
                    bestBK = probs[base + IDX_BLACK_KING]
                    blackKingRank = rank
                }
                if (topVal < 0.35f || topIdx == 0) continue
                if (topIdx in 1..6) {
                    whiteRankSum += rank * topVal
                    whiteWeight += topVal
                } else {
                    blackRankSum += rank * topVal
                    blackWeight += topVal
                }
            }
        }

        if (whiteWeight > 0.5f && blackWeight > 0.5f) {
            val avgWhite = whiteRankSum / whiteWeight
            val avgBlack = blackRankSum / blackWeight
            if (abs(avgWhite - avgBlack) >= 0.4f) {
                // rank 0 is bottom of screen -> White on bottom means avgWhite < avgBlack
                return avgWhite < avgBlack
            }
        }
        if (bestWK >= 0.35f && bestBK >= 0.35f && whiteKingRank != blackKingRank) {
            return whiteKingRank < blackKingRank
        }
        return null
    }

    /**
     * Snaps a user-drawn manual Fit box slightly to align pixel-accurately with the 8x8 checkerboard.
     */
    fun snapRectToBoard(fullScreen: Bitmap, screenRect: RectF): RectF {
        val fullW = fullScreen.width
        val fullH = fullScreen.height
        val scale = min(1f, MAX_DETECT_DIM.toFloat() / max(fullW, fullH).toFloat())
        val gray = bitmapToGray(fullScreen, scale)
        val raw = BoardCorners(
            x0 = (screenRect.left * scale).roundToInt(),
            y0 = (screenRect.top * scale).roundToInt(),
            x1 = (screenRect.right * scale).roundToInt(),
            y1 = (screenRect.bottom * scale).roundToInt()
        )
        val snapped = snapCorners(gray, raw)
        val rawB = boardness(gray, raw)
        val snapB = boardness(gray, snapped)
        val chosen = if (snapB > rawB + 0.03) snapped else raw
        val invScale = 1f / scale
        return RectF(
            (chosen.x0 * invScale).coerceIn(0f, fullW.toFloat()),
            (chosen.y0 * invScale).coerceIn(0f, fullH.toFloat()),
            (chosen.x1 * invScale).coerceIn(0f, fullW.toFloat()),
            (chosen.y1 * invScale).coerceIn(0f, fullH.toFloat())
        )
    }

    /**
     * Quick single-frame check used when the user taps/selects a piece (showing legal-move dots)
     * so we don't wipe the guide arrow or rethink when the pieces haven't actually moved.
     */
    fun matchesLastPlacement(boardBitmap: Bitmap, whiteOnBottom: Boolean): Boolean {
        val last = lastEmittedPlacement ?: return false
        val decoded = decodeBoardBitmap(boardBitmap, whiteOnBottom, updateDiag = false) ?: return false
        if (decoded.placement == last) return true
        val state = trackedState ?: return false
        // Ignore single-square highlight/selection flicker that doesn't correspond to any legal move
        val diffs = ChessRules.diffCount(state.grid, decoded.grid)
        if (diffs <= 1 && ChessRules.matchTransition(state, decoded.grid, decoded.fenProbs) == null) {
            return true
        }
        return false
    }

    /**
     * Fast sampled check (<1ms) to detect FLAG_SECURE black frames (e.g., Chess.com live online games
     * on Android) or blank/uniform screens so we don't burn CPU running gradients/ONNX on black pixels.
     */
    fun isProtectedOrBlankFrame(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 32 || h < 32) return true
        val cols = 16
        val rows = 16
        val xStart = (w * 0.15f).toInt()
        val xEnd = (w * 0.85f).toInt().coerceAtLeast(xStart + 1)
        val yStart = (h * 0.15f).toInt()
        val yEnd = (h * 0.85f).toInt().coerceAtLeast(yStart + 1)

        var total = 0
        var nearBlack = 0
        var sum = 0.0
        var sumSq = 0.0
        for (ry in 0 until rows) {
            val y = yStart + (ry * (yEnd - yStart)) / rows
            for (rx in 0 until cols) {
                val x = xStart + (rx * (xEnd - xStart)) / cols
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val luma = 0.299 * r + 0.587 * g + 0.114 * b
                if (r <= 6 && g <= 6 && b <= 6) nearBlack++
                sum += luma
                sumSq += luma * luma
                total++
            }
        }
        if (total == 0) return true
        if (nearBlack.toFloat() / total >= 0.92f) {
            lastDiag = "Screen blocked (FLAG_SECURE)"
            return true
        }
        val mean = sum / total
        val variance = (sumSq / total) - (mean * mean)
        if (variance < 4.0) {
            lastDiag = "Blank screen"
            return true
        }
        return false
    }

    /**
     * Universal chessboard auto-detector ported from scoriiu/fenshot (detect.ts + recognize.ts).
     * Uses signed-gradient +/- Hough responses, arithmetic sequence detection, one-axis fallback,
     * checkerboard parity repair, corner snapping, blurred-board fallback, and ONNX multi-pass
     * arbitration (masking decorative/UI false positives until a real chessboard with K+k is found).
     */
    fun autoDetectBoardRect(fullScreen: Bitmap): RectF? {
        val fullW = fullScreen.width
        val fullH = fullScreen.height
        if (min(fullW, fullH) < 128) {
            lastDiag = "Screen too small"
            return null
        }
        if (isProtectedOrBlankFrame(fullScreen)) {
            return null
        }

        val scale = min(1f, MAX_DETECT_DIM.toFloat() / max(fullW, fullH).toFloat())
        val gray = bitmapToGray(fullScreen, scale)
        val invScale = 1f / scale

        // Multi-pass fenshot recognizeGray loop: masks false-positive UI grids & rescans up to 3x
        var working = gray
        var bestFallback: BoxRead? = null
        var bestGeometric: BoardCorners? = null

        for (pass in 0 until MAX_SCAN_PASSES) {
            val firstBoxes = firstLookBoxes(working)
            val reads = mutableListOf<BoxRead>()

            if (ortSession != null && ortEnv != null) {
                for (box in firstBoxes) {
                    classifyBox(working, box)?.let { reads.add(it) }
                }
                val firstBest = reads.maxByOrNull { it.meanConf }
                if (
                    firstBest != null &&
                    firstBest.minConf >= CONFIDENCE_FLOOR &&
                    firstBest.plausible &&
                    boardness(working, firstBest.corners) >= SETTLED_BOARDNESS
                ) {
                    lastDiag = "Locked"
                    return cornersToRectF(firstBest.corners, invScale, fullW, fullH)
                }

                val blurredBoxes = findBlurredBoardCandidates(working, firstBoxes)
                for (box in blurredBoxes) {
                    classifyBox(working, box)?.let { reads.add(it) }
                }

                val passBest = reads.maxByOrNull { it.meanConf }
                if (passBest == null) break

                if (passBest.plausible && passBest.meanConf >= 0.45f) {
                    lastDiag = "Locked"
                    return cornersToRectF(passBest.corners, invScale, fullW, fullH)
                }

                val isBetterFallback = bestFallback == null ||
                    (bestFallback.placement == "8/8/8/8/8/8/8/8" && passBest.placement != "8/8/8/8/8/8/8/8") ||
                    (passBest.meanConf > bestFallback.meanConf)
                if (isBetterFallback && boardness(working, passBest.corners) >= MIN_BOARDNESS) {
                    bestFallback = passBest
                }
                working = maskRegion(working, passBest.corners)
            } else {
                // Fallback if ONNX not loaded yet: pure geometric boardness arbitration
                val allBoxes = firstBoxes + findBlurredBoardCandidates(working, firstBoxes)
                val bestBox = allBoxes.maxByOrNull { boardness(working, it) }
                if (bestBox != null && boardness(working, bestBox) >= MIN_BOARDNESS) {
                    bestGeometric = bestBox
                }
                break
            }
        }

        if (bestFallback != null) {
            lastDiag = "Locked (low K)"
            return cornersToRectF(bestFallback.corners, invScale, fullW, fullH)
        }
        if (bestGeometric != null) {
            lastDiag = "Locked (geo)"
            return cornersToRectF(bestGeometric, invScale, fullW, fullH)
        }

        lastDiag = "No board found"
        return null
    }

    private fun cornersToRectF(c: BoardCorners, invScale: Float, fullW: Int, fullH: Int): RectF {
        return RectF(
            (c.x0 * invScale).coerceIn(0f, fullW.toFloat()),
            (c.y0 * invScale).coerceIn(0f, fullH.toFloat()),
            (c.x1 * invScale).coerceIn(0f, fullW.toFloat()),
            (c.y1 * invScale).coerceIn(0f, fullH.toFloat())
        )
    }

    private fun bitmapToGray(bmp: Bitmap, scale: Float): GrayImage {
        val cw = (bmp.width * scale).roundToInt().coerceAtLeast(64)
        val ch = (bmp.height * scale).roundToInt().coerceAtLeast(64)
        val scaled = if (cw != bmp.width || ch != bmp.height) {
            Bitmap.createScaledBitmap(bmp, cw, ch, true)
        } else {
            bmp
        }
        val pixels = IntArray(cw * ch)
        scaled.getPixels(pixels, 0, cw, 0, 0, cw, ch)
        if (scaled !== bmp) scaled.recycle()

        val data = FloatArray(cw * ch)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            data[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return GrayImage(data, cw, ch)
    }

    private fun firstLookBoxes(gray: GrayImage): List<BoardCorners> {
        val corners = findChessboardCorners(gray) ?: return emptyList()
        val snapped = snapCorners(gray, corners)
        val same = snapped.x0 == corners.x0 && snapped.y0 == corners.y0 &&
            snapped.x1 == corners.x1 && snapped.y1 == corners.y1
        return if (same) listOf(corners) else listOf(corners, snapped)
    }

    private fun maskRegion(gray: GrayImage, box: BoardCorners): GrayImage {
        val data = gray.data.clone()
        val x0 = max(0, box.x0)
        val y0 = max(0, box.y0)
        val x1 = min(gray.width, box.x1)
        val y1 = min(gray.height, box.y1)
        for (y in y0 until y1) {
            val rowOff = y * gray.width
            for (x in x0 until x1) {
                data[rowOff + x] = 128f
            }
        }
        return GrayImage(data, gray.width, gray.height)
    }

    private fun classifyBox(gray: GrayImage, box: BoardCorners): BoxRead? {
        val env = ortEnv ?: return null
        val session = ortSession ?: return null
        val w = box.x1 - box.x0
        val h = box.y1 - box.y0
        if (w < 48 || h < 48) return null

        val tiles = extractTilesFromGray(gray, box)
        val probs = runInference(env, session, tiles) ?: return null

        val grid = Array(8) { CharArray(8) { '1' } }
        val secondBest = Array(8) { CharArray(8) { '1' } }
        val bestConf = Array(8) { FloatArray(8) }
        val whiteKingProb = Array(8) { FloatArray(8) }
        val blackKingProb = Array(8) { FloatArray(8) }
        var minConf = 1f
        var sumConf = 0f

        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val base = (rank * 8 + file) * NUM_CLASSES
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
                val r = 7 - rank
                grid[r][file] = LABELS[topIdx]
                secondBest[r][file] = LABELS[secIdx]
                bestConf[r][file] = topVal
                whiteKingProb[r][file] = probs[base + IDX_WHITE_KING]
                blackKingProb[r][file] = probs[base + IDX_BLACK_KING]
                if (topVal < minConf) minConf = topVal
                sumConf += topVal
            }
        }

        enforceSingleKing(grid, secondBest, bestConf, 'K')
        enforceSingleKing(grid, secondBest, bestConf, 'k')
        if (!hasKing(grid, 'K')) promoteBestKing(grid, whiteKingProb, 'K')
        if (!hasKing(grid, 'k')) promoteBestKing(grid, blackKingProb, 'k')

        val placement = gridToFenPlacement(grid)
        val plausible = hasKing(grid, 'K') && hasKing(grid, 'k')
        return BoxRead(box, placement, minConf, sumConf / 64f, plausible)
    }

    // ==================== scoriiu/fenshot detect.ts port ====================

    private fun maxRange(arr: DoubleArray, from: Int, to: Int): Double {
        var m = Double.NEGATIVE_INFINITY
        for (i in from until to) {
            if (arr[i] > m) m = arr[i]
        }
        return m
    }

    private fun gradientRows(img: GrayImage): FloatArray {
        val data = img.data
        val width = img.width
        val height = img.height
        val out = FloatArray(width * height)
        val last = (height - 1) * width
        for (x in 0 until width) {
            out[x] = data[width + x] - data[x]
            out[last + x] = data[last + x] - data[last - width + x]
        }
        for (y in 1 until height - 1) {
            val rowOff = y * width
            val prevOff = (y - 1) * width
            val nextOff = (y + 1) * width
            for (x in 0 until width) {
                out[rowOff + x] = (data[nextOff + x] - data[prevOff + x]) * 0.5f
            }
        }
        return out
    }

    private fun gradientCols(img: GrayImage): FloatArray {
        val data = img.data
        val width = img.width
        val height = img.height
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            val row = y * width
            out[row] = data[row + 1] - data[row]
            out[row + width - 1] = data[row + width - 1] - data[row + width - 2]
            for (x in 1 until width - 1) {
                out[row + x] = (data[row + x + 1] - data[row + x - 1]) * 0.5f
            }
        }
        return out
    }

    private fun houghResponse(grad: FloatArray, width: Int, height: Int, rowsAxis: Boolean): DoubleArray {
        val n = if (rowsAxis) height else width
        val pos = DoubleArray(n)
        val neg = DoubleArray(n)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val g = grad[rowOff + x].toDouble()
                val idx = if (rowsAxis) y else x
                if (g > 0.0) pos[idx] += g else neg[idx] -= g
            }
        }
        val out = DoubleArray(n)
        for (i in 0 until n) out[i] = pos[i] * neg[i]
        return out
    }

    private fun nonmaxSuppress(arr: DoubleArray, winsize: Int = 5): DoubleArray {
        val out = arr.clone()
        val n = arr.size
        for (i in 0 until n) {
            val left = if (i == 0) 0.0 else maxRange(arr, max(0, i - winsize), i)
            val right = if (i >= n - 2) 0.0 else maxRange(arr, i + 1, min(n - 1, i + winsize))
            if (arr[i] < left || arr[i] <= right) out[i] = 0.0
        }
        return out
    }

    private fun getAllSequences(seq: IntArray): List<IntArray> {
        if (seq.size < MIN_SEQ_LEN) return emptyList()
        val seqs = mutableListOf<IntArray>()
        val buf = ArrayList<Int>(16)
        for (i in 0 until seq.size - 1) {
            for (j in i + 1 until seq.size) {
                var duplicate = false
                for (prev in seqs) {
                    for (k in 0 until prev.size - 1) {
                        if (seq[i] == prev[k] && seq[j] == prev[k + 1]) {
                            duplicate = true
                            break
                        }
                    }
                    if (duplicate) break
                }
                if (duplicate) continue
                val d = seq[j] - seq[i]
                if (d < ERR_PX) continue
                buf.clear()
                buf.add(seq[i])
                buf.add(seq[j])
                var n = seq[j] + d
                while (true) {
                    var bestIdx = 0
                    var bestDist = Int.MAX_VALUE
                    for (k in seq.indices) {
                        val dist = abs(seq[k] - n)
                        if (dist < bestDist) {
                            bestDist = dist
                            bestIdx = k
                        }
                    }
                    if (bestDist >= ERR_PX) break
                    n = seq[bestIdx]
                    buf.add(n)
                    n += d
                }
                if (buf.size >= MIN_SEQ_LEN) {
                    seqs.add(buf.toIntArray())
                }
            }
        }
        return seqs
    }

    private fun trimSequence(seq: IntArray, vals: DoubleArray): Pair<IntArray, DoubleArray> {
        var start = 0
        var end = seq.size
        if (end - start > 9) {
            while (end - start > 7) {
                if (vals[start] > vals[end - 1]) {
                    end--
                } else {
                    start++
                }
            }
        }
        return Pair(seq.copyOfRange(start, end), vals.copyOfRange(start, end))
    }

    private fun medianDouble(arr: DoubleArray): Double {
        if (arr.isEmpty()) return 0.0
        val s = arr.clone()
        s.sort()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) * 0.5
    }

    private fun checkerboardScore(img: GrayImage, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return 0.0
        var score = 0.0
        val data = img.data
        val imgW = img.width
        val imgH = img.height
        for (ty in 0 until 64) {
            val sy = y0 + (ty * h) / 64
            val rowParity = ty / 8
            val validY = sy in 0 until imgH
            val rowOff = sy * imgW
            for (tx in 0 until 64) {
                val sx = x0 + (tx * w) / 64
                val px = if (validY && sx in 0 until imgW) data[rowOff + sx].toDouble() else 0.0
                val parity = if ((tx / 8 + rowParity) % 2 == 0) 1.0 else -1.0
                score += (parity * px) / 64.0
            }
        }
        return score
    }

    private fun rankedPeakSequences(hough: DoubleArray): List<CandidateSequence> {
        val suppressed = nonmaxSuppress(hough, 5)
        val peak = maxRange(suppressed, 0, suppressed.size)
        if (peak <= 0.0) return emptyList()

        data class PeakItem(val pos: Int, val normVal: Double)
        val rawPeaks = ArrayList<PeakItem>(48)
        for (i in suppressed.indices) {
            val v = suppressed[i] / peak
            if (v >= PEAK_KEEP_RATIO) {
                rawPeaks.add(PeakItem(i, v))
            }
        }
        val keptPeaks = if (rawPeaks.size > MAX_PEAKS) {
            rawPeaks.sortedByDescending { it.normVal }.take(MAX_PEAKS).sortedBy { it.pos }
        } else {
            rawPeaks
        }
        val positions = IntArray(keptPeaks.size) { keptPeaks[it].pos }
        val seqs = getAllSequences(positions)
        if (seqs.isEmpty()) return emptyList()

        val valueMap = HashMap<Int, Double>(positions.size * 2)
        for (p in keptPeaks) valueMap[p.pos] = p.normVal

        data class ScoredSeq(val candidate: CandidateSequence, val score: Double)

        val scored = seqs.map { seq ->
            val vals = DoubleArray(seq.size) { valueMap[seq[it]] ?: 0.0 }
            val (tSeq, tVals) = trimSequence(seq, vals)
            val meanVal = if (tVals.isEmpty()) 0.0 else tVals.sum() / tVals.size
            ScoredSeq(CandidateSequence(tSeq, seq), meanVal)
        }.sortedByDescending { it.score }

        val unique = ArrayList<CandidateSequence>(MAX_CANDIDATE_SEQS)
        for (item in scored) {
            val cand = item.candidate
            if (unique.none { it.full.contentEquals(cand.full) }) {
                unique.add(cand)
                if (unique.size >= MAX_CANDIDATE_SEQS) break
            }
        }
        return unique
    }

    private fun snapCorners(img: GrayImage, box: BoardCorners): BoardCorners {
        val tile = (box.x1 - box.x0) / 8.0
        val radius = max(2, (tile / 3.0).roundToInt())
        var bestDx = 0
        var bestDy = 0
        var bestScore = Double.NEGATIVE_INFINITY

        fun evalAt(dx: Int, dy: Int) {
            val score = checkerboardScore(img, box.x0 + dx, box.y0 + dy, box.x1 + dx, box.y1 + dy)
            if (score > bestScore) {
                bestScore = score
                bestDx = dx
                bestDy = dy
            }
        }

        var dy = -radius
        while (dy <= radius) {
            var dx = -radius
            while (dx <= radius) {
                evalAt(dx, dy)
                dx += 2
            }
            dy += 2
        }
        val cx = bestDx
        val cy = bestDy
        for (fy in (cy - 2)..(cy + 2)) {
            for (fx in (cx - 2)..(cx + 2)) {
                evalAt(fx, fy)
            }
        }
        return BoardCorners(box.x0 + bestDx, box.y0 + bestDy, box.x1 + bestDx, box.y1 + bestDy)
    }

    private fun reconstructSquareBoard(
        img: GrayImage,
        good: IntArray,
        xAxis: Boolean
    ): Pair<BoardCorners, Double>? {
        if (good.size < 2) return null
        val diffs = DoubleArray(good.size - 1) { (good[it + 1] - good[it]).toDouble() }
        val tile = medianDouble(diffs)
        if (tile <= 0.0) return null

        val gA = good.first()
        val gB = good.last()
        if (gB - gA <= 0) return null
        val pad = tile.roundToInt()
        val extents = mutableListOf(Pair(gA, gB))
        var k = 0
        while (k + 7 <= good.size) {
            val e0 = good[k] - pad
            val e1 = good[k + 6] + pad
            if (extents.none { abs(it.first - e0) <= 2 && abs(it.second - e1) <= 2 }) {
                extents.add(Pair(e0, e1))
            }
            k++
        }

        val limit = if (xAxis) img.height else img.width
        var best: BoardCorners? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for ((eA, eB) in extents) {
            val span = eB - eA
            val step = max(2, (tile / 8.0).roundToInt())
            var start = -span
            while (start <= limit) {
                val wA = start
                val wB = start + span
                val box = if (xAxis) BoardCorners(eA, wA, eB, wB) else BoardCorners(wA, eA, wB, eB)
                val score = checkerboardScore(img, box.x0, box.y0, box.x1, box.y1)
                if (score > bestScore) {
                    bestScore = score
                    best = box
                }
                start += step
            }
        }
        return best?.let { Pair(it, bestScore) }
    }

    private fun reconstructFromCandidates(
        img: GrayImage,
        candidates: List<CandidateSequence>,
        xAxis: Boolean
    ): BoardCorners? {
        var best: BoardCorners? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (c in candidates) {
            val r = reconstructSquareBoard(img, c.full, xAxis)
            if (r != null && r.second > bestScore) {
                bestScore = r.second
                best = r.first
            }
        }
        return best
    }

    private fun repairParity(img: GrayImage, box: BoardCorners): BoardCorners {
        val score = checkerboardScore(img, box.x0, box.y0, box.x1, box.y1)
        if (score >= 0.0) return box
        val tile = ((box.x1 - box.x0) / 8.0).roundToInt()
        var best = box
        var bestScore = score
        val shifts = arrayOf(
            intArrayOf(tile, 0),
            intArrayOf(-tile, 0),
            intArrayOf(0, tile),
            intArrayOf(0, -tile)
        )
        for (sh in shifts) {
            val c = BoardCorners(box.x0 + sh[0], box.y0 + sh[1], box.x1 + sh[0], box.y1 + sh[1])
            val s = checkerboardScore(img, c.x0, c.y0, c.x1, c.y1)
            if (s > bestScore) {
                bestScore = s
                best = c
            }
        }
        return best
    }

    private fun boxBlur(img: GrayImage, radius: Int): GrayImage {
        val w = img.width
        val h = img.height
        val data = img.data
        val span = (2 * radius + 1).toFloat()
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)

        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (x in -radius..radius) acc += data[row + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc / span
                acc += data[row + min(w - 1, x + radius + 1)] - data[row + max(0, x - radius)]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (y in -radius..radius) acc += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = acc / span
                acc += tmp[min(h - 1, y + radius + 1) * w + x] - tmp[max(0, y - radius) * w + x]
            }
        }
        return GrayImage(out, w, h)
    }

    private fun tileBackground(img: GrayImage, x: Double, y: Double, tw: Double, th: Double, patch: Int): Double? {
        val fxArr = doubleArrayOf(0.16, 0.84, 0.16, 0.84)
        val fyArr = doubleArrayOf(0.16, 0.16, 0.84, 0.84)
        val vals = DoubleArray(4)
        var count = 0
        for (i in 0 until 4) {
            val cx = (x + fxArr[i] * tw).roundToInt()
            val cy = (y + fyArr[i] * th).roundToInt()
            var sum = 0.0
            var n = 0
            val py0 = max(0, cy - patch)
            val py1 = min(img.height - 1, cy + patch)
            val px0 = max(0, cx - patch)
            val px1 = min(img.width - 1, cx + patch)
            for (py in py0..py1) {
                val rowOff = py * img.width
                for (px in px0..px1) {
                    sum += img.data[rowOff + px]
                    n++
                }
            }
            if (n > 0) vals[count++] = sum / n
        }
        if (count < 2) return null
        return medianDouble(vals.copyOf(count))
    }

    private fun boardness(img: GrayImage, box: BoardCorners): Double {
        val tw = (box.x1 - box.x0) / 8.0
        val th = (box.y1 - box.y0) / 8.0
        if (tw < 6.0 || th < 6.0) return -1.0
        val patch = max(1, (tw / 10.0).roundToInt())
        val backgrounds = DoubleArray(64)
        val colours = DoubleArray(64)
        var n = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val bg = tileBackground(img, box.x0 + c * tw, box.y0 + r * th, tw, th, patch) ?: continue
                backgrounds[n] = bg
                colours[n] = if ((r + c) % 2 == 0) 1.0 else -1.0
                n++
            }
        }
        if (n < 48) return -1.0
        var sumBg = 0.0
        var sumCol = 0.0
        for (i in 0 until n) {
            sumBg += backgrounds[i]
            sumCol += colours[i]
        }
        val meanBg = sumBg / n
        val meanCol = sumCol / n
        var cov = 0.0
        var varBg = 0.0
        var varCol = 0.0
        for (i in 0 until n) {
            val db = backgrounds[i] - meanBg
            val dc = colours[i] - meanCol
            cov += db * dc
            varBg += db * db
            varCol += dc * dc
        }
        return if (varBg > 0.0 && varCol > 0.0) cov / sqrt(varBg * varCol) else 0.0
    }

    private fun sameBox(a: BoardCorners, b: BoardCorners): Boolean {
        return abs(a.x0 - b.x0) <= 1 && abs(a.y0 - b.y0) <= 1 &&
            abs(a.x1 - b.x1) <= 1 && abs(a.y1 - b.y1) <= 1
    }

    private fun halve(img: GrayImage): GrayImage {
        val w = img.width shr 1
        val h = img.height shr 1
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val top = 2 * y * img.width
            val bottom = top + img.width
            val dst = y * w
            for (x in 0 until w) {
                val x2 = 2 * x
                out[dst + x] = (
                    img.data[top + x2] + img.data[top + x2 + 1] +
                        img.data[bottom + x2] + img.data[bottom + x2 + 1]
                    ) * 0.25f
            }
        }
        return GrayImage(out, w, h)
    }

    private fun findBlurredBoardCandidates(img: GrayImage, known: List<BoardCorners>): List<BoardCorners> {
        val found = mutableListOf<BoardCorners>()
        fun consider(box: BoardCorners) {
            val w = (box.x1 - box.x0).toDouble()
            val h = (box.y1 - box.y0).toDouble()
            if (w <= 0.0 || abs(w - h) / w > MAX_ASPECT_ERROR) return
            if (known.any { sameBox(it, box) } || found.any { sameBox(it, box) }) return
            if (boardness(img, box) < MIN_BOARDNESS) return
            found.add(box)
        }

        val half = max(img.width, img.height) > HALF_RES_ABOVE
        val base = if (half) halve(img) else img
        val scale = if (half) 2 else 1
        fun up(b: BoardCorners) = BoardCorners(b.x0 * scale, b.y0 * scale, b.x1 * scale, b.y1 * scale)

        val radii = if (half) HALF_RES_BLUR_RADII else BLUR_RADII
        for (radius in radii) {
            val blurred = if (radius > 0) boxBlur(base, radius) else base
            val box = findChessboardCorners(blurred) ?: continue
            consider(up(box))
            consider(up(snapCorners(blurred, box)))
        }
        return found
    }

    private fun findChessboardCorners(img: GrayImage): BoardCorners? {
        val gradY = gradientRows(img)
        val gradX = gradientCols(img)
        val houghRows = houghResponse(gradY, img.width, img.height, rowsAxis = true)
        val houghCols = houghResponse(gradX, img.width, img.height, rowsAxis = false)

        val candidatesY = rankedPeakSequences(houghRows)
        val candidatesX = rankedPeakSequences(houghCols)

        if (candidatesX.isNotEmpty() && candidatesY.isEmpty()) {
            val r = reconstructFromCandidates(img, candidatesX, xAxis = true)
            return r?.let { repairParity(img, it) }
        }
        if (candidatesY.isNotEmpty() && candidatesX.isEmpty()) {
            val r = reconstructFromCandidates(img, candidatesY, xAxis = false)
            return r?.let { repairParity(img, it) }
        }
        if (candidatesX.isEmpty() && candidatesY.isEmpty()) return null

        var best: BoardCorners? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for (cx in candidatesX) {
            val linesX = cx.trimmed
            if (linesX.size < 7) continue
            val dx = medianDouble(DoubleArray(linesX.size - 1) { (linesX[it + 1] - linesX[it]).toDouble() })
            if (dx < 6.0) continue

            val subX = ArrayList<IntArray>(4)
            var kx = 0
            while (kx + 7 <= linesX.size) {
                subX.add(linesX.copyOfRange(kx, kx + 7))
                kx++
            }

            for (cy in candidatesY) {
                val linesY = cy.trimmed
                if (linesY.size < 7) continue
                val dy = medianDouble(DoubleArray(linesY.size - 1) { (linesY[it + 1] - linesY[it]).toDouble() })
                if (dy < 6.0) continue
                if (abs(dx - dy) / max(dx, dy) > MAX_ASPECT_ERROR + 0.04) continue

                val subY = ArrayList<IntArray>(4)
                var ky = 0
                while (ky + 7 <= linesY.size) {
                    subY.add(linesY.copyOfRange(ky, ky + 7))
                    ky++
                }

                for (sx in subX) {
                    val x0 = (sx[0] - dx).roundToInt()
                    val x1 = (sx[6] + dx).roundToInt()
                    for (sy in subY) {
                        val y0 = (sy[0] - dy).roundToInt()
                        val y1 = (sy[6] + dy).roundToInt()
                        val score = checkerboardScore(img, x0, y0, x1, y1)
                        if (score > bestScore) {
                            bestScore = score
                            best = BoardCorners(x0, y0, x1, y1)
                        }
                    }
                }
            }
        }

        if (best != null) {
            return repairParity(img, best)
        }

        // Fallback if top X/Y sequences came from unrelated UI elements (e.g., move list / clock bars)
        val rx = reconstructFromCandidates(img, candidatesX, xAxis = true)?.let { repairParity(img, it) }
        val ry = reconstructFromCandidates(img, candidatesY, xAxis = false)?.let { repairParity(img, it) }
        return when {
            rx != null && ry != null -> if (boardness(img, rx) >= boardness(img, ry)) rx else ry
            rx != null -> rx
            else -> ry
        }
    }

    // ==================== Tile Extraction & ONNX Recognition ====================

    fun detectNewPositionIfSettled(boardBitmap: Bitmap, whiteOnBottom: Boolean): DetectedPosition? {
        val decoded = decodeBoardBitmap(boardBitmap, whiteOnBottom, updateDiag = true) ?: run {
            pendingPlacement = null
            pendingFrames = 0
            return null
        }

        val mySide = if (whiteOnBottom) 'w' else 'b'
        val enemySide = if (whiteOnBottom) 'b' else 'w'
        val state = trackedState

        // Case 1: Initial board lock (start of tracking)
        if (state == null) {
            val placement = decoded.placement
            if (placement == pendingPlacement) {
                pendingFrames++
            } else {
                pendingPlacement = placement
                pendingFrames = 1
            }
            if (pendingFrames < SETTLE_FRAMES) {
                lastDiag = "Settling..."
                return null
            }

            val initialSide = if (placement == START_PLACEMENT) 'w' else mySide
            val initialState = ChessRules.createInitialState(decoded.grid, initialSide)
            trackedState = initialState
            lastEmittedPlacement = initialState.toPlacement()
            lastObservedGrid = initialState.copyGrid()
            pendingPlacement = null
            pendingFrames = 0
            desyncPlacement = null
            desyncFrames = 0
            lastDiag = "OK"

            return DetectedPosition(
                fen = initialState.toFen(),
                uciPositionCmd = initialState.toUciPositionCommand(),
                sideToMove = initialState.sideToMove,
                moveHistory = initialState.moveHistory,
                isNewGame = true
            )
        }

        // Case 2: Exact same board as currently tracked position
        if (decoded.placement == state.toPlacement()) {
            pendingPlacement = null
            pendingFrames = 0
            desyncPlacement = null
            desyncFrames = 0
            lastDiag = "Same pos"
            return null
        }

        // Case 3: Try legal 1-ply / 2-ply chess move transition (with ONNX tile auto-repair!)
        val match = ChessRules.matchTransition(state, decoded.grid, decoded.fenProbs)
        if (match != null) {
            desyncPlacement = null
            desyncFrames = 0
            val canonicalPlacement = match.nextState.toPlacement()
            if (canonicalPlacement == pendingPlacement) {
                pendingFrames++
            } else {
                pendingPlacement = canonicalPlacement
                pendingFrames = 1
            }

            if (pendingFrames < SETTLE_FRAMES) {
                lastDiag = "Settling..."
                return null
            }

            trackedState = match.nextState
            lastEmittedPlacement = canonicalPlacement
            lastObservedGrid = match.nextState.copyGrid()
            pendingPlacement = null
            pendingFrames = 0
            lastDiag = if (match.repairedTiles > 0) "OK (fix ${match.repairedTiles})" else "OK"

            return DetectedPosition(
                fen = match.nextState.toFen(),
                uciPositionCmd = match.nextState.toUciPositionCommand(),
                sideToMove = match.nextState.sideToMove,
                moveHistory = match.nextState.moveHistory,
                lastMoves = match.matchedMoves,
                repairedTiles = match.repairedTiles,
                isNewGame = false
            )
        }

        // Case 4: Board doesn't match a legal 1-2 ply move from trackedState.
        // Could be: (a) new game reset, (b) piece mid-drag / glare glitch, or (c) takeback/puzzle jump.
        val isResetToStart = (decoded.placement == START_PLACEMENT)
        val diffSquares = ChessRules.diffCount(state.grid, decoded.grid)
        val neededFrames = if (isResetToStart) SETTLE_FRAMES else DESYNC_RESET_FRAMES

        if (decoded.placement == desyncPlacement) {
            desyncFrames++
        } else {
            desyncPlacement = decoded.placement
            desyncFrames = 1
        }
        pendingPlacement = null
        pendingFrames = 0

        if (desyncFrames < neededFrames) {
            // Suppress transient 1-2 tile glare/hover glitches instead of emitting illegal moves!
            lastDiag = if (diffSquares <= 2) "Same pos" else "Settling..."
            return null
        }

        // Re-anchor cleanly (new game, puzzle jump, or takeback)
        val isNewGame = isResetToStart || diffSquares >= 6
        val sideToMove: Char = if (isResetToStart) {
            'w'
        } else if (isNewGame) {
            mySide
        } else {
            val prevGrid = lastObservedGrid ?: state.grid
            val enemyAppeared = countEnemyAppeared(prevGrid, decoded.grid, mySide)
            if (enemyAppeared >= 1) mySide else enemySide
        }

        val reanchored = ChessRules.createInitialState(decoded.grid, sideToMove)
        trackedState = reanchored
        lastEmittedPlacement = reanchored.toPlacement()
        lastObservedGrid = reanchored.copyGrid()
        desyncPlacement = null
        desyncFrames = 0
        lastDiag = if (isNewGame) "New game" else "Resynced"

        return DetectedPosition(
            fen = reanchored.toFen(),
            uciPositionCmd = reanchored.toUciPositionCommand(),
            sideToMove = reanchored.sideToMove,
            moveHistory = reanchored.moveHistory,
            isNewGame = isNewGame
        )
    }

    private fun decodeBoardBitmap(
        boardBitmap: Bitmap,
        whiteOnBottom: Boolean,
        updateDiag: Boolean
    ): DecodedBoard? {
        val env = ortEnv ?: run {
            if (updateDiag) lastDiag = "No ONNX env"
            return null
        }
        val session = ortSession ?: run {
            if (updateDiag) lastDiag = "No ONNX model"
            return null
        }

        val tiles = extractTilesFromBitmap(boardBitmap)
        val probs = runInference(env, session, tiles) ?: run {
            if (updateDiag) lastDiag = "ONNX err"
            return null
        }

        val grid = Array(8) { CharArray(8) { '1' } }
        val secondBest = Array(8) { CharArray(8) { '1' } }
        val bestConf = Array(8) { FloatArray(8) }
        val whiteKingProb = Array(8) { FloatArray(8) }
        val blackKingProb = Array(8) { FloatArray(8) }
        val fenProbs = FloatArray(64 * NUM_CLASSES)

        var lowConfTiles = 0
        var sumConf = 0f

        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val base = (rank * 8 + file) * NUM_CLASSES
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

                System.arraycopy(probs, base, fenProbs, (fenRow * 8 + fenCol) * NUM_CLASSES, NUM_CLASSES)

                grid[fenRow][fenCol] = LABELS[topIdx]
                secondBest[fenRow][fenCol] = LABELS[secIdx]
                bestConf[fenRow][fenCol] = topVal
                whiteKingProb[fenRow][fenCol] = probs[base + IDX_WHITE_KING]
                blackKingProb[fenRow][fenCol] = probs[base + IDX_BLACK_KING]

                if (topVal < LOW_TILE_THRESHOLD) lowConfTiles++
                sumConf += topVal
            }
        }

        val meanConf = sumConf / 64f
        if (meanConf < MIN_MEAN_CONFIDENCE || lowConfTiles > MAX_LOW_CONF_TILES) {
            if (updateDiag) lastDiag = "Low conf ${(meanConf * 100).toInt()}%"
            return null
        }

        enforceSingleKing(grid, secondBest, bestConf, 'K')
        enforceSingleKing(grid, secondBest, bestConf, 'k')

        if (!hasKing(grid, 'K')) promoteBestKing(grid, whiteKingProb, 'K')
        if (!hasKing(grid, 'k')) promoteBestKing(grid, blackKingProb, 'k')

        if (!hasKing(grid, 'K') || !hasKing(grid, 'k')) {
            if (updateDiag) lastDiag = "No K/k (${(meanConf * 100).toInt()}%)"
            return null
        }

        return DecodedBoard(gridToFenPlacement(grid), grid, fenProbs)
    }

    private fun promoteBestKing(grid: Array<CharArray>, kingProb: Array<FloatArray>, king: Char) {
        var bestR = -1
        var bestC = -1
        var bestP = KING_PROMOTE_MIN_PROB
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val p = kingProb[r][c]
                if (p > bestP) {
                    bestP = p
                    bestR = r
                    bestC = c
                }
            }
        }
        if (bestR >= 0) grid[bestR][bestC] = king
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

    private fun extractTilesFromGray(gray: GrayImage, box: BoardCorners): FloatArray {
        val bw = box.x1 - box.x0
        val bh = box.y1 - box.y0
        val imgW = gray.width
        val imgH = gray.height
        val src = gray.data

        val gray256 = FloatArray(BOARD_PX * BOARD_PX)
        val inv255 = 1f / 255f
        for (ty in 0 until BOARD_PX) {
            val sy = box.y0 + ((ty + 0.5f) * bh) / BOARD_PX - 0.5f
            val y0 = floor(sy).toInt().coerceIn(0, imgH - 1)
            val y1 = (y0 + 1).coerceIn(0, imgH - 1)
            val fy = (sy - floor(sy)).coerceIn(0f, 1f)
            val row0 = y0 * imgW
            val row1 = y1 * imgW
            val dstRow = ty * BOARD_PX
            for (tx in 0 until BOARD_PX) {
                val sx = box.x0 + ((tx + 0.5f) * bw) / BOARD_PX - 0.5f
                val x0 = floor(sx).toInt().coerceIn(0, imgW - 1)
                val x1 = (x0 + 1).coerceIn(0, imgW - 1)
                val fx = (sx - floor(sx)).coerceIn(0f, 1f)
                val top = src[row0 + x0] * (1f - fx) + src[row0 + x1] * fx
                val bot = src[row1 + x0] * (1f - fx) + src[row1 + x1] * fx
                gray256[dstRow + tx] = (top * (1f - fy) + bot * fy) * inv255
            }
        }
        return sliceGray256ToTiles(gray256)
    }

    private fun extractTilesFromBitmap(boardBitmap: Bitmap): FloatArray {
        val scaled = if (boardBitmap.width != BOARD_PX || boardBitmap.height != BOARD_PX) {
            Bitmap.createScaledBitmap(boardBitmap, BOARD_PX, BOARD_PX, true)
        } else {
            boardBitmap
        }
        val pixels = IntArray(BOARD_PX * BOARD_PX)
        scaled.getPixels(pixels, 0, BOARD_PX, 0, 0, BOARD_PX, BOARD_PX)
        if (scaled !== boardBitmap) scaled.recycle()

        val gray256 = FloatArray(BOARD_PX * BOARD_PX)
        val inv255 = 1f / 255f
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            gray256[i] = (0.299f * r + 0.587f * g + 0.114f * b) * inv255
        }
        return sliceGray256ToTiles(gray256)
    }

    private fun sliceGray256ToTiles(gray256: FloatArray): FloatArray {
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
