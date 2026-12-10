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
     * Locates a real 8x8 chessboard by checking that >= 54 of 64 squares strictly alternate
     * light/dark at their corners, then refining to the exact grid boundaries.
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

        val minSize = (sw * 0.78f).toInt()
        val maxSize = sw
        var size = maxSize
        while (size >= minSize) {
            val left = (sw - size) / 2
            val yMin = (sh * 0.06f).toInt()
            val yMax = (sh - size - (sh * 0.03f).toInt()).coerceAtLeast(yMin + 1)

            var top = yMin
            while (top <= yMax) {
                val score = scoreCheckerboard(luma, sw, sh, left, top, size)
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                    bestTop = top
                    bestSize = size
                }
                top += 3
            }
            size -= 4
        }

        if (bestScore <= 0f || bestSize <= 0) return null

        // Fine-tune size and top around the winner
        var refTop = bestTop
        var refSize = bestSize
        var refLeft = bestLeft
        var refScore = bestScore
        for (ds in -3..3) {
            val s = (bestSize + ds).coerceIn(minSize, maxSize)
            val l = (sw - s) / 2
            for (dt in -4..4) {
                val t = (bestTop + dt).coerceIn(0, sh - s - 1)
                val sc = scoreCheckerboard(luma, sw, sh, l, t, s)
                if (sc > refScore) {
                    refScore = sc; refTop = t; refSize = s; refLeft = l
                }
            }
        }

        return RectF(
            (refLeft * scale).toFloat(),
            (refTop * scale).toFloat(),
            ((refLeft + refSize) * scale).toFloat(),
            ((refTop + refSize) * scale).toFloat()
        )
    }

    private fun scoreCheckerboard(luma: FloatArray, sw: Int, sh: Int, left: Int, top: Int, size: Int): Float {
        val sq = size / 8f
        val bg = FloatArray(64)
        var lightSum = 0f
        var darkSum = 0f

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val x1 = (left + (c + 0.14f) * sq).toInt().coerceIn(0, sw - 1)
                val y1 = (top + (r + 0.14f) * sq).toInt().coerceIn(0, sh - 1)
                val x2 = (left + (c + 0.86f) * sq).toInt().coerceIn(0, sw - 1)
                val y2 = (top + (r + 0.86f) * sq).toInt().coerceIn(0, sh - 1)
                val v = (luma[y1 * sw + x1] + luma[y2 * sw + x2]) * 0.5f
                bg[r * 8 + c] = v
                if ((r + c) % 2 == 0) lightSum += v else darkSum += v
            }
        }

        val meanLight = lightSum / 32f
        val meanDark = darkSum / 32f
        val contrast = abs(meanLight - meanDark)
        if (contrast < 16f) return 0f

        val mid = (meanLight + meanDark) * 0.5f
        val lightIsBrighter = meanLight > meanDark
        var matches = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val isLight = ((r + c) % 2 == 0)
                val brighter = bg[r * 8 + c] > mid
                if (brighter == (isLight == lightIsBrighter)) matches++
            }
        }

        // Real chessboards match >= 54/64 squares; menus and UI fail this check
        if (matches < 54) return 0f

        // Bonus for sharp internal gridline transitions so box snaps to exact borders
        var edgeSum = 0f
        var edgeCnt = 0
        for (r in 1..7) {
            val y = (top + r * sq).toInt().coerceIn(1, sh - 2)
            for (c in 0..7) {
                val x = (left + (c + 0.5f) * sq).toInt().coerceIn(0, sw - 1)
                edgeSum += abs(luma[(y - 1) * sw + x] - luma[(y + 1) * sw + x])
                edgeCnt++
            }
        }
        val avgEdge = if (edgeCnt > 0) edgeSum / edgeCnt else 0f
        return (matches / 64f) * (contrast + avgEdge * 0.6f)
    }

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
        return avgOuter > 0.06f && avgMiddle < avgOuter * 0.55f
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
