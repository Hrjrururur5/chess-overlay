package com.chessvision.overlay

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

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

    fun detectNewFenIfSettled(boardBitmap: Bitmap, whiteOnBottom: Boolean): String? {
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
        return "$placement $sideToMove KQkq - 0 1"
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

    private fun extractSquareFeature(board: Bitmap, row: Int, col: Int): FloatArray {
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

        val features = FloatArray(pixels.size * 3)
        for (i in pixels.indices) {
            val px = pixels[i]
            features[i * 3] = Color.red(px) / 255f
            features[i * 3 + 1] = Color.green(px) / 255f
            features[i * 3 + 2] = Color.blue(px) / 255f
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
