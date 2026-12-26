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
    /** The room's noise in the last take, so the next one can open mid-word. */
    private var roomDb: Float? = null
    @Volatile private var voicedFrames = 0

    /** ~150ms of the take came out of the leveler at speech level. */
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
     * energy + bell swell. Both callbacks get the leveled voice, so near and far look and sound the
     * same. [onRaw] gets the same samples first, untouched, for the on-device model.
     */
    suspend fun start(
        onPcm: suspend (ShortArray) -> Unit,
        onLevel: (FloatArray) -> Unit,
        onRaw: (ShortArray) -> Unit = {},
    ) {
        withContext(Dispatchers.IO) {
            frame = 0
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
            val leveler = VoiceLeveler(roomDb)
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
                        onRaw(slice)
                        val leveled = leveler.process(slice)
                        // Deepgram reads an empty message as the end of the stream.
                        if (leveled.isEmpty()) continue
                        onPcm(leveled)
                        onLevel(visualBars(leveled))
                    } else if (n < 0 && isActive) {
                        throw IOException("Microphone read failed (error $n).")
                    }
                }
                if (isActive && record === rec && rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IOException("Microphone capture stopped unexpectedly.")
                }
            } finally {
                roomDb = leveler.roomDb ?: roomDb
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

    /** Desktop `compute_bars`. */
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
        val energy = rms * 0.65f + peak * 0.35f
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
        /** 350/32768, same as desktop `recovery`: leveled speech clears it, a leveled quiet room does not. */
        private const val VOICE_RMS = 0.0107f
        /** 4 × 50ms frames. */
        // 3 × 50ms frames: a soft one-word "yes" still counts; a desk bump doesn't.
        private const val VOICED_FRAMES_MIN = 3
    }
}
