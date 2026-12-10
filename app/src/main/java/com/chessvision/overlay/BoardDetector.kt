package com.chessvision.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.sqrt

data class DetectedPosition(
    val fen: String,
    val sideToMove: Char
)

class BoardDetector {

    companion object {
        private const val SAMPLE_SIZE = 20
        private const val CROP_MARGIN = 0.14f

        private val START_BOARD_WHITE_BOTTOM = arrayOf(
            charArrayOf('r', 'n', 'b', 'q', 'k', 'b', 'n', 'r'),
            charArrayOf('p', 'p', 'p', 'p', 'p', 'p', 'p', 'p'),
            charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
            charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
            charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
            charArrayOf('.', '.', '.', '.', '.', '.', '.', '.'),
            charArrayOf('P', 'P', 'P', 'P', 'P', 'P', 'P', 'P'),
            charArrayOf('R', 'N', 'B', 'Q', 'K', 'B', 'N', 'R')
        )
    }

    private val lightTemplates = mutableMapOf<Char, FloatArray>()
    private val darkTemplates = mutableMapOf<Char, FloatArray>()

    var isCalibrated: Boolean = false
        private set

    private var lastBoardPlacement: String? = null
    private var lastStableGrid: Array<CharArray>? = null
    private var pendingPlacement: String? = null
    private var sideToMove: Char = 'w'

    /**
     * Automatically locates a square 8x8 chessboard on the full screen by scoring
     * internal 8x8 gridline contrast across candidate centered square regions.
     */
    fun autoDetectBoardRect(fullScreen: Bitmap): RectF? {
        val scale = 4
        val sw = (fullScreen.width / scale).coerceAtLeast(64)
        val sh = (fullScreen.height / scale).coerceAtLeast(64)
        val small = Bitmap.createScaledBitmap(fullScreen, sw, sh, true)
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        small.recycle()

        val luma = FloatArray(sw * sh)
        for (i in pixels.indices) {
            val c = pixels[i]
            luma[i] = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }

        var bestScore = 0f
        var bestLeft = 0
        var bestTop = 0
        var bestSize = 0

        // Test board widths from 84% to 100% of screen width (centered)
        val minSize = (sw * 0.84f).toInt()
        val maxSize = sw
        var size = maxSize
        while (size >= minSize) {
            val left = (sw - size) / 2
            val yMin = (sh * 0.08f).toInt()
            val yMax = (sh - size - (sh * 0.04f).toInt()).coerceAtLeast(yMin + 1)
            val sq = size / 8f

            var top = yMin
            while (top <= yMax) {
                val score = scoreGrid(luma, sw, left, top, size, sq)
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                    bestTop = top
                    bestSize = size
                }
                top += 2
            }
            size -= 4
        }

        // Require a clear checkerboard grid signal
        if (bestScore < 14f || bestSize <= 0) return null

        // Fine-tune top by +/- 3px at downscaled resolution
        val sq = bestSize / 8f
        var refinedTop = bestTop
        var refinedScore = bestScore
        for (t in (bestTop - 3).coerceAtLeast(0)..(bestTop + 3).coerceAtMost(sh - bestSize - 1)) {
            val sc = scoreGrid(luma, sw, bestLeft, t, bestSize, sq)
            if (sc > refinedScore) {
                refinedScore = sc
                refinedTop = t
            }
        }

        return RectF(
            (bestLeft * scale).toFloat(),
            (refinedTop * scale).toFloat(),
            ((bestLeft + bestSize) * scale).toFloat(),
            ((refinedTop + bestSize) * scale).toFloat()
        )
    }

    private fun scoreGrid(luma: FloatArray, sw: Int, left: Int, top: Int, size: Int, sq: Float): Float {
        var edgeSum = 0f
        var edgeCount = 0

        // Score the 7 internal horizontal gridlines
        for (r in 1..7) {
            val y = (top + r * sq).toInt()
            if (y <= 1 || y >= (luma.size / sw) - 2) continue
            for (c in 0..7) {
                val x = (left + (c + 0.5f) * sq).toInt().coerceIn(0, sw - 1)
                val diff = abs(luma[(y - 1) * sw + x] - luma[(y + 1) * sw + x])
                edgeSum += diff
                edgeCount++
            }
        }

        // Score the 7 internal vertical gridlines
        for (c in 1..7) {
            val x = (left + c * sq).toInt()
            if (x <= 1 || x >= sw - 2) continue
            for (r in 0..7) {
                val y = (top + (r + 0.5f) * sq).toInt().coerceIn(0, (luma.size / sw) - 1)
                val diff = abs(luma[y * sw + (x - 1)] - luma[y * sw + (x + 1)])
                edgeSum += diff
                edgeCount++
            }
        }

        // Penalize non-grid center lines (real chess squares are uniform at their center)
        var centerNoise = 0f
        var centerCount = 0
        for (r in 2..5) {
            val y = (top + (r + 0.5f) * sq).toInt().coerceIn(1, (luma.size / sw) - 2)
            for (c in 0..7) {
                val x = (left + (c + 0.5f) * sq).toInt().coerceIn(1, sw - 2)
                centerNoise += abs(luma[y * sw + (x - 1)] - luma[y * sw + (x + 1)])
                centerCount++
            }
        }

        if (edgeCount == 0 || centerCount == 0) return 0f
        return (edgeSum / edgeCount) - (centerNoise / centerCount) * 0.7f
    }

    /**
     * Checks if a cropped board looks like a fresh starting position:
     * middle 4 ranks have low internal variance (empty), while outer 4 ranks have high variance (pieces).
     */
    fun looksLikeStartingBoard(boardBitmap: Bitmap): Boolean {
        var outerStd = 0f
        var middleStd = 0f
        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val std = squareStdDev(boardBitmap, row, col)
                if (row in 2..5) middleStd += std else outerStd += std
            }
        }
        val avgOuter = outerStd / 32f
        val avgMiddle = middleStd / 32f
        return avgOuter > 0.08f && avgMiddle < avgOuter * 0.45f
    }

    fun calibrateFromStartPosition(boardBitmap: Bitmap, whiteOnBottom: Boolean): Boolean {
        if (boardBitmap.width < 64 || boardBitmap.height < 64) return false

        val lightSamples = mutableMapOf<Char, MutableList<FloatArray>>()
        val darkSamples = mutableMapOf<Char, MutableList<FloatArray>>()

        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val standardRow = if (whiteOnBottom) row else 7 - row
                val standardCol = if (whiteOnBottom) col else 7 - col
                val piece = START_BOARD_WHITE_BOTTOM[standardRow][standardCol]
                val isLightSquare = ((standardRow + standardCol) % 2 == 0)
                val vec = extractSquareFeature(boardBitmap, row, col)
                val map = if (isLightSquare) lightSamples else darkSamples
                map.getOrPut(piece) { mutableListOf() }.add(vec)
            }
        }

        lightTemplates.clear()
        darkTemplates.clear()
        for ((piece, samples) in lightSamples) lightTemplates[piece] = averageVectors(samples)
        for ((piece, samples) in darkSamples) darkTemplates[piece] = averageVectors(samples)

        val allPieces = listOf('.', 'P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')
        for (p in allPieces) {
            if (!lightTemplates.containsKey(p) && darkTemplates.containsKey(p)) lightTemplates[p] = darkTemplates[p]!!
            if (!darkTemplates.containsKey(p) && lightTemplates.containsKey(p)) darkTemplates[p] = lightTemplates[p]!!
        }

        isCalibrated = true
        lastBoardPlacement = null
        lastStableGrid = null
        pendingPlacement = null
        sideToMove = 'w'
        return true
    }

    fun resetTracking() {
        lastBoardPlacement = null
        pendingPlacement = null
    }

    fun detectNewPositionIfSettled(boardBitmap: Bitmap, whiteOnBottom: Boolean): DetectedPosition? {
        if (!isCalibrated) return null

        val grid = Array(8) { CharArray(8) { '.' } }
        var whiteKings = 0
        var blackKings = 0

        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val standardRow = if (whiteOnBottom) row else 7 - row
                val standardCol = if (whiteOnBottom) col else 7 - col
                val isLightSquare = ((standardRow + standardCol) % 2 == 0)
                val vec = extractSquareFeature(boardBitmap, row, col)
                val piece = findBestMatch(vec, if (isLightSquare) lightTemplates else darkTemplates)
                grid[standardRow][standardCol] = piece
                if (piece == 'K') whiteKings++
                if (piece == 'k') blackKings++
            }
        }

        if (whiteKings != 1 || blackKings != 1) return null

        val placement = gridToFenPlacement(grid)
        if (placement == lastBoardPlacement) {
            pendingPlacement = null
            return null
        }

        if (placement != pendingPlacement) {
            pendingPlacement = placement
            return null
        }

        lastStableGrid?.let { prev ->
            sideToMove = inferNextTurn(prev, grid, sideToMove)
        }

        lastBoardPlacement = placement
        lastStableGrid = grid
        pendingPlacement = null

        val castling = computeCastlingRights(grid)
        return DetectedPosition("$placement $sideToMove $castling - 0 1", sideToMove)
    }

    private fun computeCastlingRights(grid: Array<CharArray>): String {
        val sb = StringBuilder()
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

    private fun inferNextTurn(prev: Array<CharArray>, curr: Array<CharArray>, fallback: Char): Char {
        var whiteAppeared = 0
        var blackAppeared = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                if (prev[r][c] != curr[r][c]) {
                    val p = curr[r][c]
                    if (p in 'A'..'Z') whiteAppeared++
                    if (p in 'a'..'z') blackAppeared++
                }
            }
        }
        return when {
            whiteAppeared > blackAppeared -> 'b'
            blackAppeared > whiteAppeared -> 'w'
            else -> if (fallback == 'w') 'b' else 'w'
        }
    }

    private fun squareStdDev(board: Bitmap, row: Int, col: Int): Float {
        val pixels = cropSquarePixels(board, row, col)
        var sum = 0f
        val lumas = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val l = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
            lumas[i] = l
            sum += l
        }
        val mean = sum / lumas.size
        var varSum = 0f
        for (l in lumas) { val d = l - mean; varSum += d * d }
        return sqrt(varSum / lumas.size)
    }

    private fun cropSquarePixels(board: Bitmap, row: Int, col: Int): IntArray {
        val sqW = board.width / 8f
        val sqH = board.height / 8f
        val left = (col * sqW + sqW * CROP_MARGIN).toInt().coerceIn(0, board.width - 2)
        val top = (row * sqH + sqH * CROP_MARGIN).toInt().coerceIn(0, board.height - 2)
        val w = (sqW * (1f - 2f * CROP_MARGIN)).toInt().coerceAtLeast(2).coerceAtMost(board.width - left)
        val h = (sqH * (1f - 2f * CROP_MARGIN)).toInt().coerceAtLeast(2).coerceAtMost(board.height - top)

        val crop = Bitmap.createBitmap(board, left, top, w, h)
        val scaled = Bitmap.createScaledBitmap(crop, SAMPLE_SIZE, SAMPLE_SIZE, true)
        crop.recycle()

        val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
        scaled.getPixels(pixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
        scaled.recycle()
        return pixels
    }

    /**
     * Combines raw luminance + mean-centered contrast so yellow/green last-move highlights
     * don't break piece matching while preserving white vs black piece distinction.
     */
    private fun extractSquareFeature(board: Bitmap, row: Int, col: Int): FloatArray {
        val pixels = cropSquarePixels(board, row, col)
        val lumas = FloatArray(pixels.size)
        var meanL = 0f
        for (i in pixels.indices) {
            val c = pixels[i]
            val l = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
            lumas[i] = l
            meanL += l
        }
        meanL /= lumas.size

        val features = FloatArray(pixels.size * 2)
        for (i in pixels.indices) {
            features[i * 2] = lumas[i] * 0.6f
            features[i * 2 + 1] = (lumas[i] - meanL) * 1.4f
        }
        return features
    }

    private fun averageVectors(list: List<FloatArray>): FloatArray {
        val len = list[0].size
        val out = FloatArray(len)
        for (vec in list) for (i in 0 until len) out[i] += vec[i]
        val n = list.size.toFloat()
        for (i in 0 until len) out[i] /= n
        return out
    }

    private fun findBestMatch(vec: FloatArray, templates: Map<Char, FloatArray>): Char {
        var bestChar = '.'
        var bestDist = Float.MAX_VALUE
        for ((piece, tmpl) in templates) {
            var dist = 0f
            for (i in vec.indices) dist += abs(vec[i] - tmpl[i])
            if (dist < bestDist) {
                bestDist = dist
                bestChar = piece
            }
        }
        return bestChar
    }

    private fun gridToFenPlacement(grid: Array<CharArray>): String {
        val sb = StringBuilder()
        for (r in 0 until 8) {
            var empty = 0
            for (c in 0 until 8) {
                val ch = grid[r][c]
                if (ch == '.') empty++ else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(ch)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        return sb.toString()
    }
}
