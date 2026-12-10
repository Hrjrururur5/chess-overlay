package com.chessvision.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.sqrt

data class DetectedPosition(val fen: String, val sideToMove: Char)

class BoardDetector {

    companion object {
        private const val SAMPLE_SIZE = 20
        private const val CROP_MARGIN = 0.14f

        private val START_BOARD = arrayOf(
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
    var isCalibrated: Boolean = false; private set

    private var lastBoardPlacement: String? = null
    private var lastStableGrid: Array<CharArray>? = null
    private var pendingPlacement: String? = null
    private var sideToMove: Char = 'w'

    fun autoDetectBoardRect(fullScreen: Bitmap): RectF? {
        val scale = 4
        val sw = (fullScreen.width / scale).coerceAtLeast(64)
        val sh = (fullScreen.height / scale).coerceAtLeast(64)
        val small = Bitmap.createScaledBitmap(fullScreen, sw, sh, true)
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        small.recycle()

        val luma = FloatArray(sw * sh) { i ->
            val c = pixels[i]
            0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }

        var bestScore = 0f; var bestLeft = 0; var bestTop = 0; var bestSize = 0
        val minSize = (sw * 0.78f).toInt()
        var size = sw
        while (size >= minSize) {
            val left = (sw - size) / 2
            val yMin = (sh * 0.06f).toInt()
            val yMax = (sh - size - (sh * 0.03f).toInt()).coerceAtLeast(yMin + 1)
            var top = yMin
            while (top <= yMax) {
                val sc = scoreCheckerboard(luma, sw, sh, left, top, size)
                if (sc > bestScore) { bestScore = sc; bestLeft = left; bestTop = top; bestSize = size }
                top += 3
            }
            size -= 4
        }
        if (bestScore <= 0f || bestSize <= 0) return null

        var refTop = bestTop; var refSize = bestSize; var refLeft = bestLeft; var refScore = bestScore
        for (ds in -3..3) {
            val s = (bestSize + ds).coerceIn(minSize, sw)
            val l = (sw - s) / 2
            for (dt in -4..4) {
                val t = (bestTop + dt).coerceIn(0, sh - s - 1)
                val sc = scoreCheckerboard(luma, sw, sh, l, t, s)
                if (sc > refScore) { refScore = sc; refTop = t; refSize = s; refLeft = l }
            }
        }
        return RectF((refLeft * scale).toFloat(), (refTop * scale).toFloat(), ((refLeft + refSize) * scale).toFloat(), ((refTop + refSize) * scale).toFloat())
    }

    private fun scoreCheckerboard(luma: FloatArray, sw: Int, sh: Int, left: Int, top: Int, size: Int): Float {
        val sq = size / 8f
        val bg = FloatArray(64)
        var lightSum = 0f; var darkSum = 0f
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
        val meanLight = lightSum / 32f; val meanDark = darkSum / 32f
        val contrast = abs(meanLight - meanDark)
        if (contrast < 16f) return 0f

        val mid = (meanLight + meanDark) * 0.5f
        val lightBrighter = meanLight > meanDark
        var matches = 0
        for (r in 0 until 8) for (c in 0 until 8) {
            if ((bg[r * 8 + c] > mid) == (((r + c) % 2 == 0) == lightBrighter)) matches++
        }
        if (matches < 54) return 0f

        var edgeSum = 0f; var edgeCnt = 0
        for (r in 1..7) {
            val y = (top + r * sq).toInt().coerceIn(1, sh - 2)
            for (c in 0..7) {
                val x = (left + (c + 0.5f) * sq).toInt().coerceIn(0, sw - 1)
                edgeSum += abs(luma[(y - 1) * sw + x] - luma[(y + 1) * sw + x]); edgeCnt++
            }
        }
        return (matches / 64f) * (contrast + (if (edgeCnt > 0) edgeSum / edgeCnt else 0f) * 0.6f)
    }

    fun calibrateFromStartPosition(boardBitmap: Bitmap, whiteOnBottom: Boolean): Boolean {
        if (boardBitmap.width < 64 || boardBitmap.height < 64) return false
        val lightSamples = mutableMapOf<Char, MutableList<FloatArray>>()
        val darkSamples = mutableMapOf<Char, MutableList<FloatArray>>()
        for (row in 0 until 8) for (col in 0 until 8) {
            val sr = if (whiteOnBottom) row else 7 - row
            val sc = if (whiteOnBottom) col else 7 - col
            val piece = START_BOARD[sr][sc]
            val vec = extractSquareFeature(boardBitmap, row, col)
            val map = if ((sr + sc) % 2 == 0) lightSamples else darkSamples
            map.getOrPut(piece) { mutableListOf() }.add(vec)
        }
        lightTemplates.clear(); darkTemplates.clear()
        for ((p, s) in lightSamples) lightTemplates[p] = averageVectors(s)
        for ((p, s) in darkSamples) darkTemplates[p] = averageVectors(s)
        for (p in listOf('.', 'P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')) {
            if (!lightTemplates.containsKey(p) && darkTemplates.containsKey(p)) lightTemplates[p] = darkTemplates[p]!!
            if (!darkTemplates.containsKey(p) && lightTemplates.containsKey(p)) darkTemplates[p] = lightTemplates[p]!!
        }
        isCalibrated = true; lastBoardPlacement = null; lastStableGrid = null; pendingPlacement = null; sideToMove = 'w'
        return true
    }

    fun resetTracking() { lastBoardPlacement = null; pendingPlacement = null }

    fun detectNewPositionIfSettled(boardBitmap: Bitmap, whiteOnBottom: Boolean): DetectedPosition? {
        if (!isCalibrated) return null
        val grid = Array(8) { CharArray(8) { '.' } }
        val secondBest = Array(8) { CharArray(8) { '.' } }
        val kingDistW = Array(8) { FloatArray(8) { Float.MAX_VALUE } }
        val kingDistB = Array(8) { FloatArray(8) { Float.MAX_VALUE } }

        for (row in 0 until 8) for (col in 0 until 8) {
            val sr = if (whiteOnBottom) row else 7 - row
            val sc = if (whiteOnBottom) col else 7 - col
            val tmpls = if ((sr + sc) % 2 == 0) lightTemplates else darkTemplates
            val vec = extractSquareFeature(boardBitmap, row, col)
            var bestC = '.'; var bestD = Float.MAX_VALUE
            var secC = '.'; var secD = Float.MAX_VALUE
            for ((p, t) in tmpls) {
                var d = 0f; for (i in vec.indices) d += abs(vec[i] - t[i])
                if (p == 'K') kingDistW[sr][sc] = d
                if (p == 'k') kingDistB[sr][sc] = d
                if (d < bestD) { secD = bestD; secC = bestC; bestD = d; bestC = p }
                else if (d < secD) { secD = d; secC = p }
            }
            grid[sr][sc] = bestC; secondBest[sr][sc] = secC
        }

        enforceSingleKing(grid, secondBest, kingDistW, 'K')
        enforceSingleKing(grid, secondBest, kingDistB, 'k')

        val placement = gridToFenPlacement(grid)
        if (placement == lastBoardPlacement) { pendingPlacement = null; return null }
        if (placement != pendingPlacement) { pendingPlacement = placement; return null }

        val mySide = if (whiteOnBottom) 'w' else 'b'
        lastStableGrid?.let { prev -> sideToMove = inferNextTurn(prev, grid, mySide) }

        lastBoardPlacement = placement
        lastStableGrid = grid
        pendingPlacement = null
        return DetectedPosition("$placement $sideToMove ${computeCastling(grid)} - 0 1", sideToMove)
    }

    private fun enforceSingleKing(grid: Array<CharArray>, secondBest: Array<CharArray>, dists: Array<FloatArray>, king: Char) {
        val found = mutableListOf<Pair<Int, Int>>()
        for (r in 0 until 8) for (c in 0 until 8) if (grid[r][c] == king) found.add(r to c)
        if (found.size == 1) return
        if (found.size > 1) {
            val keep = found.minByOrNull { dists[it.first][it.second] }!!
            for (pos in found) if (pos != keep) grid[pos.first][pos.second] = secondBest[pos.first][pos.second]
        } else {
            var bestR = 0; var bestC = 0; var bestD = Float.MAX_VALUE
            for (r in 0 until 8) for (c in 0 until 8) {
                if (dists[r][c] < bestD) { bestD = dists[r][c]; bestR = r; bestC = c }
            }
            grid[bestR][bestC] = king
        }
    }

    private fun inferNextTurn(prev: Array<CharArray>, curr: Array<CharArray>, mySide: Char): Char {
        var whiteAppeared = 0; var blackAppeared = 0
        for (r in 0 until 8) for (c in 0 until 8) {
            if (prev[r][c] != curr[r][c]) {
                val p = curr[r][c]
                if (p in 'A'..'Z') whiteAppeared++
                if (p in 'a'..'z') blackAppeared++
            }
        }
        return when {
            whiteAppeared > 0 && blackAppeared > 0 -> mySide // Both moved (fast AI): your turn again
            whiteAppeared > 0 -> 'b'
            blackAppeared > 0 -> 'w'
            else -> mySide
        }
    }

    private fun computeCastling(grid: Array<CharArray>): String {
        val sb = StringBuilder()
        if (grid[7][4] == 'K') { if (grid[7][7] == 'R') sb.append('K'); if (grid[7][0] == 'R') sb.append('Q') }
        if (grid[0][4] == 'k') { if (grid[0][7] == 'r') sb.append('k'); if (grid[0][0] == 'r') sb.append('q') }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    private fun extractSquareFeature(board: Bitmap, row: Int, col: Int): FloatArray {
        val sqW = board.width / 8f; val sqH = board.height / 8f
        val left = (col * sqW + sqW * CROP_MARGIN).toInt().coerceIn(0, board.width - 2)
        val top = (row * sqH + sqH * CROP_MARGIN).toInt().coerceIn(0, board.height - 2)
        val w = (sqW * (1f - 2f * CROP_MARGIN)).toInt().coerceAtLeast(2).coerceAtMost(board.width - left)
        val h = (sqH * (1f - 2f * CROP_MARGIN)).toInt().coerceAtLeast(2).coerceAtMost(board.height - top)
        val crop = Bitmap.createBitmap(board, left, top, w, h)
        val scaled = Bitmap.createScaledBitmap(crop, SAMPLE_SIZE, SAMPLE_SIZE, true)
        crop.recycle()
        val px = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
        scaled.getPixels(px, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
        scaled.recycle()

        val lumas = FloatArray(px.size)
        var meanL = 0f
        for (i in px.indices) {
            val c = px[i]
            val l = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
            lumas[i] = l; meanL += l
        }
        meanL /= lumas.size
        val out = FloatArray(px.size * 2)
        for (i in px.indices) { out[i * 2] = lumas[i] * 0.6f; out[i * 2 + 1] = (lumas[i] - meanL) * 1.4f }
        return out
    }

    private fun averageVectors(list: List<FloatArray>): FloatArray {
        val len = list[0].size; val out = FloatArray(len)
        for (v in list) for (i in 0 until len) out[i] += v[i]
        val n = list.size.toFloat(); for (i in 0 until len) out[i] /= n
        return out
    }

    private fun gridToFenPlacement(grid: Array<CharArray>): String {
        val sb = StringBuilder()
        for (r in 0 until 8) {
            var empty = 0
            for (c in 0 until 8) {
                val ch = grid[r][c]
                if (ch == '.') empty++ else { if (empty > 0) { sb.append(empty); empty = 0 }; sb.append(ch) }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        return sb.toString()
    }
}
