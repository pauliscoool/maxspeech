package com.maxspeech.android.bench

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maxspeech.android.data.LocalModels
import com.maxspeech.android.pipeline.LocalSpeech
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real on-device run of the Parakeet model. Needs the model files in filesDir/models and a
 * 16 kHz mono WAV at filesDir/bench.wav (pushed with run-as on a debug build). Emulator only.
 */
@RunWith(AndroidJUnit4::class)
class LocalSpeechDeviceTest {
    @Test fun parakeetTranscribesOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File(ctx.filesDir, "bench.wav")
        assumeTrue("models not pushed", LocalModels.speechInstalled(ctx) && wav.exists())
        val pcm = wav.readBytes().copyOfRange(44, wav.length().toInt())

        val t0 = SystemClock.elapsedRealtime()
        LocalSpeech.transcribe(ctx, ByteArray(3_200)) // load
        val loadMs = SystemClock.elapsedRealtime() - t0
        val t1 = SystemClock.elapsedRealtime()
        val text = LocalSpeech.transcribe(ctx, pcm)
        val ms = SystemClock.elapsedRealtime() - t1
        val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        Log.i("LocalSpeechBench", "load=${loadMs}ms audio=${pcm.size / 32_000.0}s decode=${ms}ms pss=${mem.totalPss / 1024}MB text=$text")
        assertTrue(text, text.lowercase().contains("wednesday") && text.lowercase().contains("mobile app"))
        LocalSpeech.release()
    }
}
