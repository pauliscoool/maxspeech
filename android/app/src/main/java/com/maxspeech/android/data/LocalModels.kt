package com.maxspeech.android.data

import android.util.Log
import com.maxspeech.android.R
import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * On-device models: size shown before download, resumable download with SHA-256 check, delete.
 * Cloud speech/cleanup stays the fallback. Keep the manifest in step with desktop `local_models.rs`.
 */
object LocalModels {
    data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String?)

    private const val HF = "https://huggingface.co"

    /** Pinned commit, never `main`: the owner replaced the encoder there twice and every download then failed its size check. */
    private const val REV = "ed5d745623472f97cfc2e6c2916ee248798fc5a8"
    private const val PARAKEET = "$HF/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/$REV"

    /**
     * NVIDIA Parakeet TDT 0.6B v3 (int8, sherpa-onnx): English + 24 European languages.
     * Whisper small ran at real time on a 4-core laptop CPU, far slower on phones; Parakeet is ~5x faster.
     */
    val SPEECH = listOf(
        ModelFile("encoder.int8.onnx", "$PARAKEET/encoder.int8.onnx", 652_282_294, "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479"),
        ModelFile("decoder.int8.onnx", "$PARAKEET/decoder.int8.onnx", 11_845_274, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
        ModelFile("joiner.int8.onnx", "$PARAKEET/joiner.int8.onnx", 6_355_277, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
        // Small git file on Hugging Face: no SHA-256 published, size-checked only.
        ModelFile("tokens.txt", "$PARAKEET/tokens.txt", 93_939, null),
    )

    /** Languages Parakeet v3 transcribes; anything else stays on the cloud. */
    val LANGUAGES = setOf(
        "bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt", "mt",
        "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk",
    )

    fun supportsLanguage(code: String) = code.lowercase().substringBefore('-').substringBefore('_') in LANGUAGES

    val ALL = SPEECH
    val totalBytes = ALL.sumOf { it.bytes }

    data class State(
        val installedBytes: Long = 0,
        val downloading: Boolean = false,
        val done: Long = 0,
        val error: String? = null,
    ) {
        val installed: Boolean get() = installedBytes == totalBytes
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun dir(ctx: Context) = File(ctx.filesDir, "models")
    fun fileOf(ctx: Context, f: ModelFile) = File(dir(ctx), f.name)
    /** Named after the pinned commit, so a half download of another version is never resumed. */
    private fun partOf(ctx: Context, f: ModelFile) = File(dir(ctx), "${f.name}.${REV.take(8)}.part")
    private fun complete(ctx: Context, f: ModelFile) = fileOf(ctx, f).length() == f.bytes

    fun speechInstalled(ctx: Context) = SPEECH.all { complete(ctx, it) }

    fun refresh(ctx: Context) {
        val have = ALL.filter { complete(ctx, it) }.sumOf { it.bytes }
        _state.value = _state.value.copy(installedBytes = have, done = if (_state.value.downloading) _state.value.done else have)
    }

    fun download(ctx: Context, scope: CoroutineScope, wifiOnly: Boolean) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        val net = app.getSystemService(android.net.ConnectivityManager::class.java)
        if (wifiOnly && net.isActiveNetworkMetered) {
            _state.value = _state.value.copy(error = AppLocale.text(R.string.fast_need_wifi))
            return
        }
        _state.value = _state.value.copy(downloading = true, error = null)
        job = scope.launch(Dispatchers.IO) {
            val error = try {
                dir(app).mkdirs()
                val parts = ALL.map { partOf(app, it) }
                dir(app).listFiles { f -> f.name.endsWith(".part") && f !in parts }?.forEach { it.delete() }
                var done = ALL.filter { complete(app, it) }.sumOf { it.bytes }
                for (f in ALL.filterNot { complete(app, it) }) {
                    var tries = 0
                    while (true) {
                        val before = partOf(app, f).length()
                        try {
                            done = downloadFile(app, f, done)
                            break
                        } catch (e: IOException) {
                            // Only a dropped connection leaves a partial file worth resuming. Progress earns fresh tries.
                            if (partOf(app, f).length() > before) tries = 0
                            if (++tries > 4 || partOf(app, f).length() !in 1 until f.bytes) throw e
                            Log.w("LocalModels", "connection dropped, resuming (try $tries)", e)
                            delay(3_000L * tries)
                            if (wifiOnly && net.activeNetwork != null && net.isActiveNetworkMetered) throw e
                        }
                    }
                }
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                AppLocale.text(R.string.fast_cancelled)
            } catch (e: IOException) {
                Log.w("LocalModels", "download failed", e)
                AppLocale.text(R.string.fast_failed)
            }
            _state.value = _state.value.copy(downloading = false, error = error)
            refresh(app)
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun delete(ctx: Context) {
        if (job?.isActive == true) return
        com.maxspeech.android.pipeline.LocalSpeech.release()
        dir(ctx).deleteRecursively()
        _state.value = State()
        refresh(ctx)
    }

    private suspend fun downloadFile(ctx: Context, f: ModelFile, doneBefore: Long): Long {
        val part = partOf(ctx, f)
        if (part.length() > f.bytes) part.delete()
        // Resume: hash what is already on disk, then ask for the rest.
        val digest = MessageDigest.getInstance("SHA-256")
        var have = 0L
        if (part.exists()) part.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                have += n
            }
        }
        val req = Request.Builder().url(f.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        var done = doneBefore
        // A finished file that was never renamed has nothing left to ask for (the server answers 416).
        if (have == f.bytes) done += have else http.newCall(req).execute().use { resp ->
            if (have > 0 && resp.code == 200) {
                // Server ignored the range: start this file over.
                digest.reset()
                have = 0
                part.delete()
            } else if (!resp.isSuccessful) {
                throw IOException("Download failed (${resp.code}) for ${f.name}")
            }
            done += have
            val body = resp.body ?: throw IOException("Empty response for ${f.name}")
            java.io.FileOutputStream(part, have > 0).use { out ->
                val input = body.byteStream()
                val buf = ByteArray(256 * 1024)
                var lastEmit = 0L
                while (true) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw kotlinx.coroutines.CancellationException()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    have += n
                    done += n
                    if (done - lastEmit > 2_000_000) {
                        lastEmit = done
                        _state.value = _state.value.copy(done = done)
                    }
                }
            }
        }
        if (have != f.bytes) throw IOException("${f.name} is incomplete. Tap download to resume.")
        f.sha256?.let { want ->
            val got = digest.digest().joinToString("") { "%02x".format(it) }
            if (got != want) {
                part.delete()
                throw IOException("${f.name} failed its checksum and was removed. Try again.")
            }
        }
        if (!part.renameTo(fileOf(ctx, f))) throw IOException("Couldn't save ${f.name}")
        return done
    }
}
