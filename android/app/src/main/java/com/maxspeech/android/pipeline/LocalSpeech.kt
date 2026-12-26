package com.maxspeech.android.pipeline

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.maxspeech.android.data.LocalModels

/**
 * On-device speech: Parakeet v3 through sherpa-onnx. Loaded on first use, kept warm between
 * dictations, released after a quiet spell so the phone gets its ~1 GB of RAM back.
 */
object LocalSpeech {
    private const val TAG = "LocalSpeech"
    private const val IDLE_RELEASE_MS = 10 * 60_000L

    private var recognizer: OfflineRecognizer? = null
    private var lastUsedAt = 0L

    /** Switched on or offline, installed, and every picked language is one the model knows. */
    fun usable(ctx: Context, languages: List<String>): Boolean =
        LocalModels.speechInstalled(ctx) && languages.isNotEmpty() && languages.all(LocalModels::supportsLanguage)

    @Synchronized
    private fun engine(ctx: Context): OfflineRecognizer {
        recognizer?.let { return it }
        val file = { i: Int -> LocalModels.fileOf(ctx, LocalModels.SPEECH[i]).absolutePath }
        val config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder = file(0), decoder = file(1), joiner = file(2)),
                tokens = file(3),
                modelType = "nemo_transducer",
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
            ),
        )
        val started = SystemClock.elapsedRealtime()
        // Null AssetManager: model paths are plain files under filesDir.
        return OfflineRecognizer(null, config).also {
            recognizer = it
            Log.i(TAG, "loaded in ${SystemClock.elapsedRealtime() - started} ms")
        }
    }

    /** Load in the background while the user is still talking. */
    fun prewarm(ctx: Context) {
        Thread {
            runCatching { engine(ctx) }.onFailure { Log.w(TAG, "prewarm failed", it) }
            lastUsedAt = SystemClock.elapsedRealtime()
            scheduleIdleRelease()
        }.start()
    }

    /**
     * 16 kHz mono 16-bit little-endian PCM → text. Blocking. The model evens out loudness itself
     * and any gain costs it words, so [pcm] is the untouched mic; [leveled] is the same stretch
     * leveled, to tell whether anyone spoke.
     */
    @Synchronized
    fun transcribe(ctx: Context, pcm: ByteArray, leveled: ByteArray = pcm): String {
        val samples = floats(pcm)
        val started = SystemClock.elapsedRealtime()
        val r = engine(ctx)
        try {
            var text = decode(r, samples)
            // The model now and then returns nothing at all for clear speech (3% of real pieces),
            // depending on where the piece starts. Moving the start by 60 ms brings it back.
            if (text.isEmpty() && hasVoice(floats(leveled))) text = decode(r, FloatArray(960) + samples)
            Log.i(TAG, "%.1fs audio in %d ms (%d chars)".format(samples.size / 16_000f, SystemClock.elapsedRealtime() - started, text.length))
            return text
        } finally {
            lastUsedAt = SystemClock.elapsedRealtime()
            scheduleIdleRelease()
        }
    }

    private fun floats(pcm: ByteArray) = FloatArray(pcm.size / 2) { i ->
        ((pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)).toShort() / 32768f
    }

    private fun decode(r: OfflineRecognizer, samples: FloatArray): String {
        val stream = r.createStream()
        try {
            stream.acceptWaveform(samples, 16_000)
            r.decode(stream)
            return r.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /** ~300 ms at leveled speech level, same as desktop `recovery::has_voice`. */
    internal fun hasVoice(samples: FloatArray): Boolean =
        samples.toList().chunked(1_600).count { w -> w.sumOf { (it * it).toDouble() } / w.size > 0.0107 * 0.0107 } >= 3

    private val idle = android.os.Handler(android.os.Looper.getMainLooper())

    /** Free the model once it has sat unused (off the main thread: a decode may hold the lock). */
    private fun scheduleIdleRelease() {
        idle.removeCallbacksAndMessages(null)
        idle.postDelayed({ Thread { releaseIfIdle() }.start() }, IDLE_RELEASE_MS + 1_000L)
    }

    @Synchronized
    private fun releaseIfIdle() {
        if (recognizer != null && SystemClock.elapsedRealtime() - lastUsedAt > IDLE_RELEASE_MS) release()
    }

    @Synchronized
    fun release() {
        recognizer?.release()
        recognizer = null
    }
}
