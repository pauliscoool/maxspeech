package com.maxspeech.android.pipeline

import android.os.SystemClock
import java.io.IOException
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class AudioCapture {
    private var record: AudioRecord? = null
    private var frame: Long = 0
    private var agcGain = 1f
    @Volatile private var voicedFrames = 0

    /** ~200ms of the take rose above a quiet-speech floor (raw, before AGC). */
    val heardVoice: Boolean get() = voicedFrames >= VOICED_FRAMES_MIN

    @Volatile private var rawPeak = 0
    @Volatile private var samplesRead = 0L

    /** At least a second of audio arrived and all of it was (near) digital silence. */
    val micSilent: Boolean get() = samplesRead >= SAMPLE_RATE && rawPeak < SILENT_PEAK

    private var speechLevel = 0f
    @Volatile private var lastSpeechAt = 0L

    /** Time since the last frame that sounded like speech. */
    fun quietMs(): Long = SystemClock.elapsedRealtime() - lastSpeechAt

    /**
     * [onLevel] receives [BAR_COUNT] visual levels (0..1) — desktop-style global
     * energy + soft AGC + bell swell so phone mics jump as high as desktop.
     */
    suspend fun start(onPcm: suspend (ShortArray) -> Unit, onLevel: (FloatArray) -> Unit) {
        withContext(Dispatchers.IO) {
            frame = 0
            agcGain = 1f
            voicedFrames = 0
            rawPeak = 0
            speechLevel = 0f
            lastSpeechAt = SystemClock.elapsedRealtime()
            samplesRead = 0
            val min = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (min <= 0) throw IOException("Android could not allocate a microphone buffer ($min).")
            val bufferSize = max(min, SAMPLE_RATE / 5)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2,
            )
            record = rec
            try {
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    throw IOException("Android could not initialize microphone recording.")
                }
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IOException("Android could not start microphone recording.")
                }
                // 50ms frames — snappier bars and less speech lost before STT opens.
                val buf = ShortArray(SAMPLE_RATE / 20)
                while (isActive && rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) {
                        val slice = buf.copyOf(n)
                        samplesRead += n
                        for (s in slice) {
                            val a = abs(s.toInt())
                            if (a > rawPeak) rawPeak = a
                        }
                        onPcm(slice)
                        onLevel(visualBars(slice))
                    } else if (n < 0 && isActive) {
                        throw IOException("Microphone read failed (error $n).")
                    }
                }
                if (isActive && record === rec && rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IOException("Microphone capture stopped unexpectedly.")
                }
            } finally {
                runCatching {
                    rec.stop()
                    rec.release()
                }
                if (record === rec) record = null
            }
        }
    }

    fun stop() {
        runCatching {
            record?.stop()
            record?.release()
        }
        record = null
    }

    /** Desktop `compute_bars` + soft AGC. */
    private fun visualBars(samples: ShortArray): FloatArray {
        val count = BAR_COUNT
        val idle = FloatArray(count) { 0.12f }
        if (samples.isEmpty()) return idle

        var sumSq = 0.0
        var peak = 0f
        for (s in samples) {
            val f = s / 32768f
            sumSq += (f * f).toDouble()
            val a = abs(f)
            if (a > peak) peak = a
        }
        val rms = sqrt(sumSq / samples.size).toFloat()
        if (rms > VOICE_RMS) voicedFrames++
        speechLevel = maxOf(rms, speechLevel * 0.995f)
        if (isSpeech(rms, speechLevel)) lastSpeechAt = SystemClock.elapsedRealtime()
        val fromRms = if (rms > 1e-5f) {
            (AGC_TARGET_RMS / rms).coerceIn(1f, AGC_MAX_GAIN)
        } else {
            1f
        }
        val fromPeak = if (peak > 1e-5f) {
            (0.95f / peak).coerceIn(1f, AGC_MAX_GAIN)
        } else {
            AGC_MAX_GAIN
        }
        val target = minOf(fromRms, fromPeak)
        agcGain += (target - agcGain) * 0.18f

        val gRms = (rms * agcGain).coerceAtMost(1f)
        val gPeak = (peak * agcGain).coerceAtMost(1f)
        val energy = (gRms * 0.65f + gPeak * 0.35f).coerceAtLeast(0f)
        val f = frame++
        if (energy < NOISE_GATE) return idle

        val level = ((energy - NOISE_GATE * 0.35f).coerceAtLeast(0f) * LEVEL_GAIN)
            .toDouble()
            .pow(0.58)
            .toFloat()
            .coerceIn(0.12f, 0.98f)

        val t = f * 0.18f
        val out = FloatArray(count)
        val half = (count - 1) / 2f
        for (i in 0 until count) {
            val centerDist = (i - half) / half.coerceAtLeast(1f)
            val bell = 1f - centerDist * centerDist * 0.40f
            val wave = 0.82f + 0.18f * (
                sin((t * 1.6f + i * 0.5f).toDouble()).toFloat() * 0.5f + 0.5f
                )
            out[i] = (level * bell * wave).coerceIn(0.12f, 0.98f)
        }
        return out
    }

    companion object {
        /** Compared with how loud this speaker was, so a fan or street noise still counts as quiet. */
        internal fun isSpeech(rms: Float, speechLevel: Float): Boolean = rms > maxOf(VOICE_RMS, speechLevel * 0.2f)

        const val SAMPLE_RATE = 16_000
        /** Compact overlay pill — six bars. */
        const val BAR_COUNT = 6

        /** ~-66 dBFS in 16-bit: a silenced/blocked mic. Real rooms are far louder. */
        private const val SILENT_PEAK = 16
        private const val NOISE_GATE = 0.012f
        private const val LEVEL_GAIN = 14f
        private const val AGC_TARGET_RMS = 0.12f
        private const val AGC_MAX_GAIN = 5.2f
        /** ≈200/32768 raw RMS: soft speech clears it, a quiet room does not. */
        private const val VOICE_RMS = 0.006f
        /** 4 × 50ms frames. */
        // 3 × 50ms frames: a soft one-word "yes" still counts; a desk bump doesn't.
        private const val VOICED_FRAMES_MIN = 3
    }
}
