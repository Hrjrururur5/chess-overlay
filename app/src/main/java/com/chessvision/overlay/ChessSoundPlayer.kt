package com.chessvision.overlay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight zero-asset synthesized Chess.com-style board sound effects:
 * wooden move clack, capture thud, check alert, double-tap castle, and Brilliant chime.
 */
object ChessSoundPlayer {

    private const val SAMPLE_RATE = 22050
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    var enabled: Boolean = true

    private val movePcm by lazy { synthWoodTap(freqHz = 295.0, durationMs = 52, punch = 0.85) }
    private val capturePcm by lazy { synthWoodTap(freqHz = 175.0, durationMs = 74, punch = 1.0) }
    private val checkPcm by lazy { synthCheckAlert() }
    private val castlePcm by lazy { synthCastleDoubleTap() }
    private val brilliantPcm by lazy { synthBrilliantChime() }
    private val errorPcm by lazy { synthWoodTap(freqHz = 115.0, durationMs = 85, punch = 0.65) }

    fun playMove() = playAsync(movePcm)
    fun playCapture() = playAsync(capturePcm)
    fun playCheck() = playAsync(checkPcm)
    fun playCastle() = playAsync(castlePcm)
    fun playBrilliant() = playAsync(brilliantPcm)
    fun playError() = playAsync(errorPcm)

    fun playForMove(stateBefore: BoardState, move: LegalMove, stateAfter: BoardState) {
        if (!enabled) return
        when {
            ChessRules.isKingInCheck(stateAfter.grid, stateAfter.sideToMove) -> playCheck()
            move.isCastle -> playCastle()
            stateBefore.grid[move.toR][move.toC] != '1' || move.isEnPassant -> playCapture()
            else -> playMove()
        }
    }

    private fun playAsync(pcm: ShortArray) {
        if (!enabled) return
        executor.execute {
            try {
                val byteSize = pcm.size * 2
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(byteSize)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((pcm.size * 1000L) / SAMPLE_RATE + 25L)
                track.stop()
                track.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun synthWoodTap(freqHz: Double, durationMs: Int, punch: Double): ShortArray {
        val n = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(n)
        val rng = Random(42)
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val env = exp(-t * 62.0)
            val body = sin(2.0 * PI * freqHz * t) * 0.62 +
                sin(2.0 * PI * (freqHz * 2.35) * t) * 0.28 * exp(-t * 110.0)
            val click = (rng.nextDouble() * 2.0 - 1.0) * 0.35 * exp(-t * 240.0)
            val sample = ((body + click) * env * punch).coerceIn(-1.0, 1.0)
            out[i] = (sample * 27000.0).toInt().toShort()
        }
        return out
    }

    private fun synthCastleDoubleTap(): ShortArray {
        val tap1 = synthWoodTap(285.0, 48, 0.80)
        val tap2 = synthWoodTap(330.0, 52, 0.88)
        val gap = (SAMPLE_RATE * 60) / 1000
        val out = ShortArray(tap1.size + gap + tap2.size)
        System.arraycopy(tap1, 0, out, 0, tap1.size)
        System.arraycopy(tap2, 0, out, tap1.size + gap, tap2.size)
        return out
    }

    private fun synthCheckAlert(): ShortArray {
        val n = (SAMPLE_RATE * 115) / 1000
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val env = exp(-t * 24.0)
            val s = sin(2.0 * PI * 640.0 * t) * 0.55 + sin(2.0 * PI * 960.0 * t) * 0.35
            out[i] = ((s * env).coerceIn(-1.0, 1.0) * 24000.0).toInt().toShort()
        }
        return out
    }

    private fun synthBrilliantChime(): ShortArray {
        val n = (SAMPLE_RATE * 230) / 1000
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val env1 = exp(-t * 12.0)
            val env2 = if (t >= 0.055) exp(-(t - 0.055) * 10.0) else 0.0
            val note1 = sin(2.0 * PI * 880.0 * t) * env1 * 0.45
            val note2 = sin(2.0 * PI * 1318.5 * t) * env2 * 0.50
            out[i] = ((note1 + note2).coerceIn(-1.0, 1.0) * 24000.0).toInt().toShort()
        }
        return out
    }
}
