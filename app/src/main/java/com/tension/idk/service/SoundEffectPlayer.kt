package com.tension.idk.service

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/**
 * Instant & reliable sound effect player for VPN ON (High Ascending Beep) and OFF (Low Descending Boop).
 */
object SoundEffectPlayer {

    private const val TAG = "SoundEffectPlayer"
    private val scope = CoroutineScope(Dispatchers.IO)
    private const val SAMPLE_RATE = 22050

    // Pre-computed loud & distinct PCM buffers
    private val beepBuffer: ShortArray
    private val boopBuffer: ShortArray

    init {
        // High ascending double-tone for ON (880Hz -> 1320Hz, 160ms, 0.85 volume)
        beepBuffer = createDoubleToneBuffer(
            freq1 = 880.0,
            freq2 = 1320.0,
            durationMs = 160,
            volume = 0.85
        )
        // Low descending double-tone for OFF (523Hz -> 261Hz, 180ms, 0.85 volume)
        boopBuffer = createDoubleToneBuffer(
            freq1 = 523.0,
            freq2 = 261.0,
            durationMs = 180,
            volume = 0.85
        )
    }

    /**
     * Plays high-pitched "BEEP" sound when VPN is turned ON.
     */
    fun playVpnOnBeep() {
        scope.launch {
            playAudioBuffer(beepBuffer, durationMs = 160, isBeep = true)
        }
    }

    /**
     * Plays low-pitched "BOOP" sound when VPN is turned OFF.
     */
    fun playVpnOffBoop() {
        scope.launch {
            playAudioBuffer(boopBuffer, durationMs = 180, isBeep = false)
        }
    }

    private fun createDoubleToneBuffer(
        freq1: Double,
        freq2: Double,
        durationMs: Int,
        volume: Double
    ): ShortArray {
        val totalSamples = (durationMs * SAMPLE_RATE / 1000)
        val buffer = ShortArray(totalSamples)
        val halfSamples = totalSamples / 2
        val fadeSamples = (10 * SAMPLE_RATE / 1000) // 10ms smooth Hann envelope

        for (i in 0 until totalSamples) {
            val freq = if (i < halfSamples) freq1 else freq2
            val sampleIndexInHalf = if (i < halfSamples) i else i - halfSamples
            val halfDurationSamples = halfSamples

            val angle = 2.0 * Math.PI * sampleIndexInHalf * freq / SAMPLE_RATE

            val envelope = when {
                sampleIndexInHalf < fadeSamples ->
                    0.5 * (1.0 - cos(Math.PI * sampleIndexInHalf / fadeSamples))
                sampleIndexInHalf > halfDurationSamples - fadeSamples ->
                    0.5 * (1.0 - cos(Math.PI * (halfDurationSamples - sampleIndexInHalf) / fadeSamples))
                else -> 1.0
            }

            val pcm = (sin(angle) * Short.MAX_VALUE * volume * envelope).toInt().coerceIn(-32768, 32767)
            buffer[i] = pcm.toShort()
        }
        return buffer
    }

    private fun playAudioBuffer(buffer: ShortArray, durationMs: Int, isBeep: Boolean) {
        var playedSuccessfully = false
        try {
            val minBufferSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = maxOf(buffer.size * 2, minBufferSize)

            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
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
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (audioTrack.state == AudioTrack.STATE_INITIALIZED) {
                audioTrack.play()
                val written = audioTrack.write(buffer, 0, buffer.size)
                if (written > 0) {
                    playedSuccessfully = true
                    Thread.sleep(durationMs.toLong() + 40L)
                }
                audioTrack.stop()
                audioTrack.release()
            } else {
                audioTrack.release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack playback error: ${e.message}")
        }

        // Hardware ToneGenerator fallback if AudioTrack fails on particular device audio HAL
        if (!playedSuccessfully) {
            playToneGeneratorFallback(isBeep)
        }
    }

    private fun playToneGeneratorFallback(isBeep: Boolean) {
        try {
            val toneGen = ToneGenerator(AudioManager.STREAM_SYSTEM, 100)
            if (isBeep) {
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            } else {
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 180)
            }
            scope.launch {
                delay(220)
                try {
                    toneGen.release()
                } catch (e: Exception) {
                    /* ignore */
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "ToneGenerator fallback error: ${e.message}")
        }
    }
}
