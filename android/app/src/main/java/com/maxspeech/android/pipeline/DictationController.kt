package com.maxspeech.android.pipeline

import com.maxspeech.android.R
import com.maxspeech.android.data.AppLocale
import com.maxspeech.android.data.Opt
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.maxspeech.android.a11y.ScreenContext
import com.maxspeech.android.a11y.TextInjector
import com.maxspeech.android.data.AppDatabase
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.AuthRepository
import com.maxspeech.android.data.HistoryEntity
import com.maxspeech.android.data.PlanCalculator
import com.maxspeech.android.data.SettingsRepository
import com.maxspeech.android.data.UsageEntity
import com.maxspeech.android.overlay.OverlayService
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class DictationPhase { Idle, Listening, Processing, Confirm, Error, Limit }

data class DictationUi(
    val phase: DictationPhase = DictationPhase.Idle,
    val levels: List<Float> = List(BAR_COUNT) { 0.14f },
    val liveText: String = "",
    val finalText: String = "",
    val originalText: String = "",
    val error: String? = null,
    val targetApp: String = "",
)

private const val BAR_COUNT = AudioCapture.BAR_COUNT
private const val TAG = "MaxSpeechDictation"
private const val THINKING_DIG_AFTER_S = 3f
private const val STREAM_OPEN_TIMEOUT_MS = 6_000L
private const val SAVED_RETRY_WINDOW_MS = 60_000L
private const val AUTO_RETRY_PAUSE_MS = 10_000L
/** ~0.25s of 16 kHz 16-bit mono. */
private const val MIN_PCM_BYTES = 16_000 * 2 / 4
/** How long after release the whole-clip transcript may take before streaming finals win. */
private const val BATCH_RACE_MS = 900L
private const val BATCH_RACE_COMPLETE_MS = 0L
/** Several languages: the live text is mixed mode's guess, so wait for the per-language models (0.2-0.6 s, 1.5 s for a 30 s take). */
private const val BATCH_RACE_MULTI_MS = 2_500L
private const val BATCH_RACE_MULTI_MS_PER_SEC = 40L
private const val BATCH_RACE_MULTI_MAX_MS = 4_000L
/** "Okay", "Thanks so much" — not worth a round trip. */
private const val AI_MIN_WORDS = 3
private const val SILENT_MIC_CHECK_MS = 2_500L
/** ~30 recordings x up to 3.8 MB, private app storage. */
private const val KEEP_RECORDINGS = 30

class DictationController(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val auth: AuthRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audio = AudioCapture()
    private val stt = DeepgramClient()
    private val agent = AgentEnhanceClient(context.assets)
    private val soundCue = SoundCue(context)

    private val _ui = MutableStateFlow(DictationUi())
    val ui = _ui.asStateFlow()

    private var listenJob: Job? = null
    private var pcmJob: Job? = null
    private var transcriptJob: Job? = null
    private var thinkingJob: Job? = null
    private var errorDismissJob: Job? = null
    // Tracked so cancel / a new session stops a stale finish from pasting or closing the new socket.
    private var finishJob: Job? = null
    private var autoRetryJob: Job? = null
    /** History row of the last failure, replaced once its saved recording goes through. */
    @Volatile private var pendingFailedId: Long? = null
    /** Set while re-sending a saved recording: a repeat failure updates that row instead of adding one. */
    @Volatile private var retryRowId: Long? = null
    private val finals = StringBuilder()
    private val lastInterim = StringBuilder()
    private var sessionApp: String = ""
    private val smoothed = FloatArray(BAR_COUNT) { 0.14f }
    var pasteIntoFocusedApp: Boolean = false
    private var listenStartedAtMs: Long = 0L
    private val finishing = AtomicBoolean(false)
    @Volatile private var cachedSnap: AppSettings = AppSettings()
    private var lastLevelUiAt = 0L
    @Volatile private var dictionary: List<String> = emptyList()
    @Volatile private var snippets: List<Pair<String, String>> = emptyList()
    private val builtinKeyterms by lazy { Vocab.loadKeyterms(context.assets) }
    private val phraseFixes by lazy { Vocab.loadPhraseFixes(context.assets) }
    private val pcmLock = Any()
    private val pcmCapture = java.io.ByteArrayOutputStream()
    /** The same take before leveling, sample for sample: what the on-device model hears. */
    private val rawCapture = java.io.ByteArrayOutputStream()
    /** Local takes: pieces decoded while recording (up to sample [localDone]); see [LocalPieces]. */
    private var piecesJob: Job? = null
    @Volatile private var localDone = 0
    @Volatile private var piecesFailed = false
    private val localText = StringBuilder()
    private var sessionKeys: List<String> = emptyList()
    private var sessionLang: String = "en"
    private var sessionHints: List<String> = emptyList()
    /** This take is transcribed on-device (switch on, or no internet) instead of streamed. */
    @Volatile private var sessionLocal = false
    /** The on-device model covers this take's languages (used as the offline fallback). */
    private var sessionLocalOk = false
    private var lastPasteText: String? = null
    /** AI cleanup session opened when recording starts, consumed on release. */
    @Volatile private var agentSession: AgentEnhanceClient.Session? = null
    private var batchRace: kotlinx.coroutines.Deferred<String?>? = null
    private var savedPcm: ByteArray? = null
    private var savedHeldMs = 0L
    private var savedConfirmOnly = false

    init {
        scope.launch {
            settings.flow.collect { cachedSnap = it }
        }
        scope.launch { db.dictionaryDao().observe().collect { dictionary = it } }
        scope.launch {
            db.snippetDao().observe().collect { rows -> snippets = rows.map { it.trigger to it.expansion } }
        }
    }

    fun start(targetApp: String = "", paste: Boolean = false) {
        if (_ui.value.phase == DictationPhase.Listening ||
            _ui.value.phase == DictationPhase.Processing
        ) {
            return
        }
        errorDismissJob?.cancel()
        finishJob?.cancel()
        finishing.set(false)
        savedPcm = null
        pasteIntoFocusedApp = paste
        sessionApp = targetApp.ifBlank { TextInjector.foregroundPackage() ?: sessionApp.ifBlank { "MaxSpeech" } }
        listenJob?.cancel()
        thinkingJob?.cancel()
        pcmJob?.cancel()
        transcriptJob?.cancel()
        transcriptJob = null
        audio.stop()
        finals.clear()
        lastInterim.clear()
        synchronized(pcmLock) {
            pcmCapture.reset()
            rawCapture.reset()
        }
        piecesJob?.cancel()
        localDone = 0
        piecesFailed = false
        synchronized(localText) { localText.clear() }
        for (i in smoothed.indices) smoothed[i] = 0.14f
        lastLevelUiAt = 0L
        // Always enter Listening first — never flash X/Retry in place of the mic.
        listenStartedAtMs = System.currentTimeMillis()
        _ui.value = DictationUi(phase = DictationPhase.Listening, targetApp = sessionApp)
        OverlayService.notifyRecording(context, true)
        haptic(HapticKind.Start)
        playSoundCue("start")
        listenJob = scope.launch {
            try {
                // Warm path: use cached settings so STT + mic start without waiting on disk.
                val snap = cachedSnap
                val (lang, hints) = sttLanguage(snap)
                val keys = com.maxspeech.android.data.Secrets.deepgramKeys(snap.deepgramKey.ifBlank { null })
                // Handshake + mic immediately — PCM buffers until the socket opens.
                sessionKeys = keys
                sessionLang = lang
                sessionHints = hints
                val offlineAuto = snap.isOn(Opt.OfflineAuto)
                sessionLocalOk = (snap.useLocalModel || offlineAuto) && PlanCalculator.from(auth.current(), 0).tier.fastSpeech &&
                    LocalSpeech.usable(context, if (lang == "multi") hints else listOf(lang))
                val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                sessionLocal = sessionLocalOk && (snap.useLocalModel || (offlineAuto && !isOnline(cm)))
                Log.i(TAG, "start: local=$sessionLocal localOk=$sessionLocalOk")
                if (sessionLocal) {
                    LocalSpeech.prewarm(context)
                    piecesJob = scope.launch(Dispatchers.Default) { decodePiecesWhileListening() }
                } else {
                    stt.connect(keys, lang, hints, Vocab.mergeKeyterms(dictionary, builtinKeyterms))
                    if (lang == "multi") stt.prewarmBatch()
                    if (snap.aiEnhance) prewarmAgent(keys, snap, multilingual = lang == "multi")
                }
                transcriptJob = scope.launch {
                    stt.chunks.collect { chunk ->
                        if (_ui.value.phase != DictationPhase.Listening &&
                            _ui.value.phase != DictationPhase.Processing
                        ) {
                            return@collect
                        }
                        TranscriptMerge.apply(finals, lastInterim, chunk.text, chunk.isFinal)
                        val shown = TranscriptMerge.display(finals, lastInterim)
                        _ui.value = _ui.value.copy(liveText = shown)
                    }
                }
                pcmJob = launch {
                    try {
                        audio.start(
                            onRaw = { record(rawCapture, it) },
                            onPcm = {
                                // Keep a local recovery copy before attempting the live socket.
                                record(pcmCapture, it)
                                if (!sessionLocal) stt.sendPcm(it)
                            },
                            onLevel = { bands ->
                                if (_ui.value.phase != DictationPhase.Listening) return@start
                                val now = SystemClock.uptimeMillis()
                                // ~30fps — full recomposition every PCM frame was the "lag spikes".
                                if (now - lastLevelUiAt < 32L) return@start
                                lastLevelUiAt = now
                                val next = MutableList(BAR_COUNT) { 0.14f }
                                for (i in 0 until BAR_COUNT) {
                                    val src = if (bands.size == BAR_COUNT) {
                                        bands[i]
                                    } else {
                                        val t = i / (BAR_COUNT - 1).toFloat()
                                        val idx = (t * (bands.size - 1)).toInt()
                                            .coerceIn(0, bands.lastIndex)
                                        bands.getOrElse(idx) { 0.14f }
                                    }
                                    val target = src.coerceIn(0.12f, 0.98f)
                                    val prev = smoothed[i]
                                    val alpha = if (target > prev) 0.72f else 0.32f
                                    val v = prev + (target - prev) * alpha
                                    smoothed[i] = v
                                    next[i] = v
                                }
                                _ui.value = _ui.value.copy(levels = next)
                            },
                        )
                        if (isActive && _ui.value.phase == DictationPhase.Listening) {
                            handleCaptureFailure(IOException(AppLocale.text(R.string.err_mic_stopped)))
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        handleCaptureFailure(e)
                    }
                }
                // Plan / dictionary in parallel — don't block first audio.
                val planNow = async(Dispatchers.IO) {
                    val used = db.usageDao().wordsSince(PlanCalculator.weekStartUtc())
                    val fresh = settings.snapshot()
                    cachedSnap = fresh
                    PlanCalculator.from(auth.current(), used)
                }
                val plan = planNow.await()
                if (!plan.canDictate) {
                    pcmJob?.cancel()
                    audio.stop()
                    stt.close()
                    transcriptJob?.cancel()
                    transcriptJob = null
                    presentError(AppLocale.text(R.string.err_limit), autoClearMs = 2_400)
                    return@launch
                }
                launch {
                    delay(takeLimitMs(plan.tier.maxTakeMs(sessionLocal), snap))
                    if (_ui.value.phase == DictationPhase.Listening) {
                        stopAndFinish()
                    }
                }
                snap[Opt.SilenceStop].toLongOrNull()?.let { seconds ->
                    launch {
                        while (_ui.value.phase == DictationPhase.Listening) {
                            delay(200)
                            if (audio.heardVoice && audio.quietMs() >= seconds * 1_000) stopAndFinish()
                        }
                    }
                }
                launch {
                    // Android hands another app's call/recorder a silent (all-zero) mic; say so
                    // instead of recording nothing and ending with "Didn't catch that".
                    delay(SILENT_MIC_CHECK_MS)
                    if (_ui.value.phase == DictationPhase.Listening && audio.micSilent) {
                        Log.w(TAG, "silent mic after ${SILENT_MIC_CHECK_MS}ms")
                        pcmJob?.cancel()
                        audio.stop()
                        stt.close()
                        transcriptJob?.cancel()
                        transcriptJob = null
                        presentError(AppLocale.text(R.string.err_silent_mic), autoClearMs = 4_000)
                    }
                }
                // A slow or dead socket must not stop the recording: PCM is kept locally and
                // re-transcribed over HTTP when streaming didn't deliver.
                if (!sessionLocal && !stt.awaitOpen(STREAM_OPEN_TIMEOUT_MS)) Log.w(TAG, "Live stream unavailable, recording locally")
                pcmJob?.join()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                thinkingJob?.cancel()
                audio.stop()
                stt.close()
                transcriptJob?.cancel()
                transcriptJob = null
                val msg = e.message.orEmpty()
                if (msg.equals("done", ignoreCase = true) ||
                    msg.equals("closed", ignoreCase = true)
                ) {
                    return@launch
                }
                presentError(AppLocale.text(R.string.err_mic_failed))
            }
        }
    }

    private fun handleCaptureFailure(error: Exception) {
        if (_ui.value.phase != DictationPhase.Listening) return
        Log.e(TAG, "Audio capture failed", error)
        val preview = TranscriptMerge.display(finals, lastInterim)
            .ifBlank { _ui.value.liveText }
            .trim()
        if (preview.isNotBlank() || audio.heardVoice) {
            // Stop capture and let the batch path recover whatever the stream missed.
            stopAndFinish()
        } else {
            val pcm = synchronized(pcmLock) { pcmCapture.toByteArray() }
            if (pcm.size >= MIN_PCM_BYTES) {
                savedPcm = pcm
                savedHeldMs = (System.currentTimeMillis() - listenStartedAtMs).coerceAtLeast(0L)
                savedConfirmOnly = !pasteIntoFocusedApp
            }
            presentError(
                buildString {
                    append(AppLocale.text(R.string.err_mic_failed))
                    if (savedPcm != null) append(' ').append(AppLocale.text(R.string.err_saved_retry))
                },
            )
        }
    }

    /** Re-run the last session (overlay or in-app Retry). */
    fun retry() {
        if (_ui.value.phase != DictationPhase.Error) return
        savedPcm?.let {
            retrySavedAudio(it)
            return
        }
        errorDismissJob?.cancel()
        OverlayService.notifyRecording(context, true)
        start(sessionApp, paste = pasteIntoFocusedApp)
    }

    /** Drop an error the user walked away from. A recording still waiting for the network keeps its retry. */
    fun dismissError() {
        if (_ui.value.phase == DictationPhase.Error && autoRetryJob?.isActive != true) resetToIdle()
    }

    fun cancel() {
        // The UI calls cancel() on launch/sign-out; stay silent unless a session was live.
        if (_ui.value.phase != DictationPhase.Idle) {
            haptic(HapticKind.Cancel)
            playSoundCue("stop")
        }
        resetToIdle()
    }

    /** Tear down mic/STT and return to idle — no thinking wave, no error chrome. */
    private fun resetToIdle() {
        finishing.set(false)
        errorDismissJob?.cancel()
        finishJob?.cancel()
        listenJob?.cancel()
        pcmJob?.cancel()
        transcriptJob?.cancel()
        transcriptJob = null
        thinkingJob?.cancel()
        audio.stop()
        stt.close()
        closeAgent()
        OverlayService.notifyRecording(context, false)
        _ui.value = DictationUi()
    }

    /** Free plan is single-language; same rule as desktop `stt_language_from_store`. */
    private suspend fun sttLanguage(snap: AppSettings): Pair<String, List<String>> {
        val multi = snap.multilingual &&
            com.maxspeech.android.data.SttLanguages.multilingualAllowed(PlanCalculator.from(auth.current(), 0).tier)
        return com.maxspeech.android.data.SttLanguages.resolve(multi, snap.languages)
    }

    private fun prewarmAgent(keys: List<String>, snap: AppSettings, multilingual: Boolean) {
        closeAgent()
        val app = sessionApp
        scope.launch(Dispatchers.IO) {
            val tone = resolveTone(app, snap.toneOverride)
            val screen = if (pasteIntoFocusedApp) TextInjector.screenContext() else ScreenContext()
            val session = agent.prewarm(
                keys,
                AgentEnhanceClient.CleanupContext(
                    tone = tone,
                    appName = friendlyApp(app),
                    dictionary = dictionary,
                    multilingual = multilingual || snap.multilingual,
                    fieldText = screen.fieldText,
                    screenText = screen.screenText,
                    level = snap.cleanupLevel,
                ),
            )
            // A cancel or a new session may have happened while this was opening.
            if (_ui.value.phase == DictationPhase.Listening && sessionApp == app && agentSession == null) {
                agentSession = session
            } else {
                session.close()
            }
        }
    }

    private fun closeAgent() {
        agentSession?.close()
        agentSession = null
        batchRace?.cancel()
        batchRace = null
    }

    fun stopAndFinish() {
        if (_ui.value.phase != DictationPhase.Listening) return
        if (!finishing.compareAndSet(false, true)) return
        haptic(HapticKind.Stop)
        val preview = TranscriptMerge.display(finals, lastInterim)
            .ifBlank { _ui.value.liveText }
            .trim()
        // Nothing said: no voice on the mic and no words back. Vanish now instead of
        // spinning the thinking wave through the flush + batch retry.
        if (preview.isBlank() && !audio.heardVoice) {
            Log.i(TAG, "No speech detected, dismissing")
            resetToIdle()
            return
        }
        // Don't bail just because nothing has arrived yet — short dictations often
        // haven't gotten an interim/final back from Deepgram by the time the user
        // taps the checkmark. Always flush and let finishInternal decide (it already
        // bails on a still-blank transcript once the Finalize round-trip completes).
        // Kick thinking animation NOW — flush / enhance run underneath.
        _ui.value = _ui.value.copy(
            phase = DictationPhase.Processing,
            originalText = preview,
            liveText = preview,
        )
        startThinkingWave()
        finishJob = scope.launch {
            try {
                finishInternal(confirmOnly = !pasteIntoFocusedApp)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Dictation finalization failed", e)
                thinkingJob?.cancel()
                audio.stop()
                pcmJob?.cancel()
                transcriptJob?.cancel()
                transcriptJob = null
                stt.close()
                presentError(AppLocale.text(R.string.err_not_completed))
            } finally {
                finishing.set(false)
            }
        }
    }

    fun confirmPaste() {
        haptic(HapticKind.Confirm)
        scope.launch {
            val text = _ui.value.finalText
            if (text.isNotBlank() && pasteIntoFocusedApp) {
                val inserted = runCatching { typeIntoApp(text) }.getOrDefault(false)
                if (inserted) {
                    onPasted(text)
                } else {
                    val copied = copyTranscriptToClipboard(text)
                    presentError(
                        if (copied) {
                            AppLocale.text(R.string.err_paste_copied)
                        } else {
                            AppLocale.text(R.string.err_paste_failed)
                        },
                        transcript = text,
                    )
                    return@launch
                }
            }
            OverlayService.notifyRecording(context, false)
            _ui.value = DictationUi()
        }
    }

    private suspend fun finishInternal(confirmOnly: Boolean) {
        // Already flipped to Processing in stopAndFinish for instant UI.
        if (_ui.value.phase != DictationPhase.Processing &&
            _ui.value.phase != DictationPhase.Listening
        ) {
            return
        }
        if (_ui.value.phase == DictationPhase.Listening) {
            val preview = TranscriptMerge.display(finals, lastInterim)
                .ifBlank { _ui.value.liveText }
                .trim()
            _ui.value = _ui.value.copy(
                phase = DictationPhase.Processing,
                originalText = preview,
                liveText = preview,
            )
            startThinkingWave()
        }

        val snap = cachedSnap
        val heldMs = (System.currentTimeMillis() - listenStartedAtMs).coerceAtLeast(0L)
        // Keep recording briefly so the tail of a short word isn't clipped.
        val trailMs = if (heldMs < 5_000L) 200L else 120L
        delay(trailMs)
        audio.stop()
        pcmJob?.cancel()
        // After the mic is closed so the click never ends up in the recording.
        playSoundCue("stop")
        val releasedAt = SystemClock.elapsedRealtime()
        // A single pass over the whole clip is more accurate than stitched streaming finals
        // (full context, no segment seams); use it when it lands within the budget.
        val pcmAll = synchronized(pcmLock) { pcmCapture.toByteArray() }
        if (sessionLocal) {
            piecesJob?.cancelAndJoin()
            piecesJob = null
            val from = if (piecesFailed) 0 else localDone
            val head = if (from == 0) "" else synchronized(localText) { localText.toString() }
            finishLocal(pcmAll, snap, heldMs, confirmOnly, fromSample = from, head = head)
            return
        }
        batchRace = if (pcmAll.size >= MIN_PCM_BYTES) {
            scope.async(Dispatchers.IO) {
                runCatching {
                    stt.transcribeBatch(pcmAll, sessionKeys, sessionLang, sessionHints, Vocab.mergeKeyterms(dictionary, builtinKeyterms))
                }.getOrNull()
            }
        } else {
            null
        }
        val streamComplete = stt.finishAndFlush()
        // Let the chunk collector apply the last final before we merge.
        delay(80)
        transcriptJob?.cancelAndJoin()
        transcriptJob = null
        val merged = TranscriptMerge.mergeTrailing(finals.toString(), lastInterim.toString())
        // Finals are Deepgram's corrected words. The longest-string pick used to win with
        // stale interim guesses that Deepgram had already revised (words never said).
        var raw = merged.trim().ifBlank {
            listOf(_ui.value.liveText, _ui.value.originalText)
                .maxByOrNull { it.trim().length }
                ?.trim()
                .orEmpty()
        }
        // Measured on-device: a complete one-language stream matches the whole-clip text, so don't wait on it.
        val raceMs = when {
            sessionLang == "multi" ->
                (BATCH_RACE_MULTI_MS + pcmAll.size / 32_000L * BATCH_RACE_MULTI_MS_PER_SEC).coerceAtMost(BATCH_RACE_MULTI_MAX_MS)
            streamComplete -> BATCH_RACE_COMPLETE_MS
            else -> BATCH_RACE_MS
        }
        val raceBudget = (releasedAt + raceMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val raced = batchRace?.let { race -> withTimeoutOrNull(raceBudget) { race.await() } }
        batchRace?.cancel()
        batchRace = null
        if (!raced.isNullOrBlank()) {
            Log.i(TAG, "finish: using whole-clip transcript (${raced.length} chars vs stream ${raw.length})")
            raw = raced
        }
        Log.i(TAG, "finish: stream=${if (streamComplete) "complete" else "incomplete"} words=${raw.length} voice=${audio.heardVoice}")
        // Streaming missed audio (weak network) or heard nothing: re-transcribe the recording.
        if (raw.isBlank() || (!streamComplete && raced.isNullOrBlank())) {
            val pcm = synchronized(pcmLock) { pcmCapture.toByteArray() }
            val batch = batchFallback(pcm)
            Log.i(TAG, "batch: pcm=${pcm.size}B result=${batch::class.simpleName}")
            when (batch) {
                is BatchResult.Text -> {
                    if (batch.text.isNotBlank()) {
                        raw = batch.text
                    } else if (!streamComplete && raw.isNotBlank()) {
                        preservePartialTranscript(
                            raw,
                            pcm,
                            heldMs,
                            confirmOnly,
                            AppLocale.text(R.string.err_interrupted),
                            retryRecording = true,
                        )
                        return
                    }
                }
                is BatchResult.Rejected -> if (raw.isBlank()) {
                    presentError(batch.message)
                    return
                } else {
                    preservePartialTranscript(
                        raw,
                        pcm,
                        heldMs,
                        confirmOnly,
                        AppLocale.text(R.string.err_not_finished),
                        retryRecording = false,
                    )
                    return
                }
                BatchResult.Unreachable -> {
                    if (sessionLocalOk && pcm.size >= MIN_PCM_BYTES) {
                        // No connection: the on-device model takes the whole recording instead.
                        Log.w(TAG, "cloud unreachable, transcribing on-device")
                        sessionLocal = true
                        finishLocal(pcm, snap, heldMs, confirmOnly)
                        return
                    }
                    if (raw.isNotBlank()) {
                        preservePartialTranscript(
                            raw,
                            pcm,
                            heldMs,
                            confirmOnly,
                            AppLocale.text(R.string.err_connection_lost),
                            retryRecording = true,
                        )
                        return
                    }
                    if (pcm.size >= MIN_PCM_BYTES) {
                        savedPcm = pcm
                        savedHeldMs = heldMs
                        savedConfirmOnly = confirmOnly
                        presentError(AppLocale.text(R.string.err_no_connection))
                        autoRetryWhenOnline()
                        return
                    }
                    presentError(AppLocale.text(R.string.err_no_transcript))
                    return
                }
            }
        }
        if (sessionLang == "multi" && com.maxspeech.android.data.SttLanguages.offLanguage(raw, sessionHints)) {
            // Multi guessed a language the user never picked: redo it in their main language.
            val primary = sessionHints.firstOrNull() ?: "en"
            val pcm = synchronized(pcmLock) { pcmCapture.toByteArray() }
            val redo = runCatching {
                stt.transcribeBatch(pcm, sessionKeys, primary, emptyList(), Vocab.mergeKeyterms(dictionary, builtinKeyterms))
            }.getOrNull()
            Log.w(TAG, "off-language transcript, redone as $primary: ${redo?.length ?: -1} chars")
            if (!redo.isNullOrBlank()) raw = redo
        }
        processTranscript(raw, snap, heldMs, confirmOnly)
    }

    /** Decode finished pieces of a local take while the user is still talking. */
    private suspend fun decodePiecesWhileListening() {
        while (_ui.value.phase == DictationPhase.Listening && !piecesFailed) {
            delay(1_000)
            val pcm = synchronized(pcmLock) {
                if (pcmCapture.size() / 2 >= localDone + LocalPieces.PIECE_MAX) pcmCapture.toByteArray() else null
            } ?: continue
            val cut = LocalPieces.nextCut(pcm, localDone) ?: continue
            try {
                val raw = synchronized(pcmLock) { rawCapture.toByteArray() }.copyOfRange(localDone * 2, cut * 2)
                val text = LocalSpeech.transcribe(context, raw, leveled = pcm.copyOfRange(localDone * 2, cut * 2))
                synchronized(localText) { localText.append(text).append(' ') }
                localDone = cut
            } catch (e: Throwable) {
                // The whole take is decoded again after release.
                Log.w(TAG, "local piece failed", e)
                piecesFailed = true
            }
        }
    }

    /**
     * On-device transcription, then the usual cleanup and paste. [head] is the text of pieces
     * already decoded while recording; only the audio from [fromSample] on is left.
     */
    private suspend fun finishLocal(
        pcm: ByteArray,
        snap: AppSettings,
        heldMs: Long,
        confirmOnly: Boolean,
        fromSample: Int = 0,
        head: String = "",
    ) {
        stt.close()
        transcriptJob?.cancel()
        transcriptJob = null
        if (pcm.size < MIN_PCM_BYTES) {
            presentError(AppLocale.text(R.string.err_didnt_catch), autoClearMs = 1_600)
            return
        }
        val raw = try {
            val tail = pcm.copyOfRange((fromSample * 2).coerceAtMost(pcm.size), pcm.size)
            val rawTail = synchronized(pcmLock) { rawCapture.toByteArray() }
                .let { it.copyOfRange((fromSample * 2).coerceAtMost(it.size), it.size) }
            val tailText = if (tail.size < 3_200) "" else withContext(Dispatchers.Default) { LocalSpeech.transcribe(context, rawTail, leveled = tail) }
            "$head $tailText".trim()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "on-device transcription failed", e)
            savedPcm = pcm
            savedHeldMs = heldMs
            savedConfirmOnly = confirmOnly
            presentError(AppLocale.text(R.string.err_device_failed))
            return
        }
        if (raw.isBlank()) {
            presentError(AppLocale.text(R.string.err_didnt_catch), autoClearMs = 1_600)
            return
        }
        processTranscript(raw, snap, heldMs, confirmOnly)
    }

    private fun preservePartialTranscript(
        partial: String,
        pcm: ByteArray,
        heldMs: Long,
        confirmOnly: Boolean,
        reason: String,
        retryRecording: Boolean,
    ) {
        val retryAudio = pcm.takeIf { retryRecording && it.size >= MIN_PCM_BYTES }
        savedPcm = retryAudio
        savedHeldMs = heldMs
        savedConfirmOnly = confirmOnly
        val copied = copyTranscriptToClipboard(partial)
        val copyStatus = if (copied) {
            AppLocale.text(R.string.err_partial_copied)
        } else {
            AppLocale.text(R.string.err_partial_kept)
        }
        val retryStatus = if (retryAudio != null) {
            AppLocale.text(R.string.err_tap_retry)
        } else {
            AppLocale.text(R.string.err_start_new)
        }
        presentError("$reason $copyStatus $retryStatus", transcript = partial)
        if (retryAudio != null) autoRetryWhenOnline()
    }

    private suspend fun processTranscript(raw: String, snap: AppSettings, heldMs: Long, confirmOnly: Boolean) {
        if (raw.isNotBlank() && handleVoiceCommand(raw, snap)) return
        if (raw.isBlank()) {
            // The mic heard a voice but no words came back: say so instead of vanishing.
            if (audio.heardVoice) {
                thinkingJob?.cancel()
                presentError(AppLocale.text(R.string.err_didnt_catch))
                return
            }
            // Flush still empty — stop quietly; no error chip / retry delay.
            resetToIdle()
            return
        }
        _ui.value = _ui.value.copy(originalText = raw, liveText = raw)

        val tone = resolveTone(sessionApp, snap.toneOverride)
        val session = agentSession
        agentSession = null
        var out = cleanUp(raw, snap, tone, friendlyApp(sessionApp), session, sessionKeys)
        val pcm = synchronized(pcmLock) { pcmCapture.toByteArray() }

        if (!snap.isOn(Opt.FinalPeriod)) out = LocalCleanup.dropFinalPeriod(out)
        val enhanced = out.trim() != raw.trim()
        val historyText = out.trim()
        val historyApp = friendlyApp(sessionApp)
        val wordCount = PlanCalculator.wordCount(out)
        thinkingJob?.cancel()
        stt.close()

        val confirm = confirmOnly
        if (confirm) {
            _ui.value = _ui.value.copy(
                phase = DictationPhase.Confirm,
                finalText = historyText,
                originalText = raw,
                liveText = historyText,
                levels = List(BAR_COUNT) { 0.14f },
            )
            saveHistoryAndUsage(historyText, historyApp, enhanced, wordCount, pcm)
            return
        }

        var pasteFailure: String? = null
        if (pasteIntoFocusedApp && out.isNotBlank()) {
            val inserted = runCatching { typeIntoApp(historyText) }.getOrDefault(false)
            if (inserted) {
                onPasted(historyText)
            } else {
                val copied = copyTranscriptToClipboard(historyText)
                pasteFailure = if (copied) {
                    AppLocale.text(R.string.err_paste_copied)
                } else {
                    AppLocale.text(R.string.err_paste_failed)
                }
            }
        }
        OverlayService.notifyRecording(context, false)
        if (pasteFailure == null) {
            _ui.value = DictationUi()
        } else {
            // The transcript is saved as a normal entry just below; don't add a failed copy too.
            presentError(pasteFailure, transcript = historyText, record = false)
        }
        saveHistoryAndUsage(historyText, historyApp, enhanced, wordCount, pcm)
    }

    /** snippets/dictionary → local cleanup → AI cleanup → punctuation. */
    private suspend fun cleanUp(
        raw: String,
        snap: AppSettings,
        tone: String,
        appName: String,
        session: AgentEnhanceClient.Session?,
        keys: List<String>,
    ): String {
        val expanded = Vocab.expand(
            raw,
            snippets = snippets,
            dictionary = dictionary,
            phraseFixes = phraseFixes,
            learned = emptyList(),
            clipboard = ::clipboardText,
        )
        val multilingual = snap.multilingual || LocalCleanup.hasNonLatinScript(expanded)
        // Spoken self-corrections are left for the AI: the rule-based pass guesses spans and used
        // to delete words ("I need two tickets wait no three…" -> "three…") before the AI saw them.
        val corrected = if (multilingual) expanded else LocalCleanup.localAsrCleanup(expanded)
        var out = corrected
        val wholeSnippet = snippets.any { raw.trim().trimEnd('.', '!', '?').equals(it.first, ignoreCase = true) }
        var aiRan = false
        // On-device takes stay on the device: the built-in cleanup only, no cloud AI.
        if (snap.aiEnhance && !sessionLocal && !wholeSnippet && PlanCalculator.wordCount(corrected) > AI_MIN_WORDS) {
            val started = SystemClock.elapsedRealtime()
            val live = session ?: agent.prewarm(
                keys,
                AgentEnhanceClient.CleanupContext(tone, appName, dictionary, multilingual, level = snap.cleanupLevel),
            )
            val reply = live.run(corrected, AgentEnhanceClient.timeoutFor(corrected))
            val ms = SystemClock.elapsedRealtime() - started
            if (reply != null && AgentEnhanceClient.looksLikeEdit(corrected, reply)) {
                out = reply
                aiRan = true
                Log.i(TAG, "AI cleanup ${ms}ms prewarmed=${session != null}")
            } else {
                Log.w(TAG, "AI cleanup unusable after ${ms}ms (reply=${reply?.length ?: -1} chars), using local text")
            }
        } else {
            session?.close()
        }
        if (!aiRan && !multilingual) {
            out = LocalCleanup.selfCorrectMarkers(out)
            out = LocalCleanup.fixCasualAddressCommas(out)
            out = LocalCleanup.normalizeTerminalPunctuation(out, tone)
        }
        // Number words are English only, so multilingual mode is safe; other scripts are left alone.
        if (LocalCleanup.hasNonLatinScript(out)) return out
        val numbered = SpokenNumbers.digits(out)
        return if (multilingual) numbered else LocalCleanup.tidyDictationDots(numbered)
    }

    /** Re-run a saved recording through speech-to-text and cleanup, then update the entry. */
    suspend fun retranscribe(id: Long): Result<String> = withContext(Dispatchers.IO) {
        val row = db.historyDao().byId(id) ?: return@withContext Result.failure(IOException(AppLocale.text(R.string.retry_missing)))
        val file = audioFile(id)
        if (!file.exists()) {
            return@withContext Result.failure(IOException(AppLocale.text(R.string.retry_no_audio)))
        }
        val snap = settings.snapshot()
        val keys = com.maxspeech.android.data.Secrets.deepgramKeys(snap.deepgramKey.ifBlank { null })
        val (lang, hints) = sttLanguage(snap)
        val raw = try {
            stt.transcribeBatch(file.readBytes(), keys, lang, hints, Vocab.mergeKeyterms(dictionary, builtinKeyterms))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "retranscribe failed", e)
            return@withContext Result.failure(IOException(AppLocale.text(R.string.retry_unreachable)))
        }
        if (raw.isBlank()) return@withContext Result.failure(IOException(AppLocale.text(R.string.retry_no_words)))
        val text = cleanUp(raw, snap, resolveTone("", snap.toneOverride), row.appName, null, keys).trim()
        db.historyDao().update(row.copy(text = text, enhanced = text != raw.trim(), failed = false, errorMessage = ""))
        withContext(Dispatchers.Main) { copyTranscriptToClipboard(text) }
        Result.success(text)
    }

    private fun audioFile(id: Long) = java.io.File(context.filesDir, "audio/$id.pcm")

    fun deleteAudio(id: Long) {
        audioFile(id).delete()
    }

    /** Remove dictations made before [epochMs] with their recordings. */
    suspend fun deleteHistoryBefore(epochMs: Long) = withContext(Dispatchers.IO) {
        db.historyDao().idsBefore(epochMs).forEach { deleteAudio(it) }
        db.historyDao().deleteBefore(epochMs)
    }

    /** Settings → Privacy: drops dictations past their days, and every recording when recordings aren't kept. */
    suspend fun applyRetention() = withContext(Dispatchers.IO) {
        val snap = settings.snapshot()
        snap.historyCutoff().takeIf { it > 0 }?.let { deleteHistoryBefore(it) }
        if (!snap.isOn(Opt.KeepAudio)) java.io.File(context.filesDir, "audio").deleteRecursively()
    }

    private fun saveHistoryAndUsage(text: String, appName: String, enhanced: Boolean, wordCount: Int, pcm: ByteArray) {
        scope.launch(Dispatchers.IO) {
            try {
                db.usageDao().insert(UsageEntity(wordCount = wordCount))
                if (!cachedSnap.isOn(Opt.SaveHistory)) return@launch
                val id = db.historyDao().insert(HistoryEntity(text = text, appName = appName, enhanced = enhanced))
                saveAudio(id, pcm)
            } catch (e: Exception) {
                Log.e(TAG, "Could not save completed dictation", e)
                withContext(Dispatchers.Main.immediate) {
                    if (_ui.value.phase == DictationPhase.Idle || _ui.value.phase == DictationPhase.Confirm) {
                        presentError(
                            AppLocale.text(R.string.err_history_save),
                            transcript = text,
                        )
                    }
                }
            }
        }
    }

    /** Keep the newest recordings on device so Retranscribe can re-run them. */
    private fun saveAudio(id: Long, pcm: ByteArray) {
        if (pcm.size < MIN_PCM_BYTES || !cachedSnap.isOn(Opt.KeepAudio)) return
        runCatching {
            val dir = java.io.File(context.filesDir, "audio").apply { mkdirs() }
            java.io.File(dir, "$id.pcm").writeBytes(pcm)
            dir.listFiles()
                ?.sortedByDescending { it.nameWithoutExtension.toLongOrNull() ?: 0L }
                ?.drop(KEEP_RECORDINGS)
                ?.forEach { it.delete() }
        }.onFailure { Log.w(TAG, "Could not save recording for retranscribe", it) }
    }

    private fun record(to: java.io.ByteArrayOutputStream, samples: ShortArray) {
        synchronized(pcmLock) {
            // 16-bit LE, capped just past the longest plan's 10-minute take (~19 MB).
            if (to.size() > 16_000 * 2 * 605) return
            for (s in samples) {
                to.write(s.toInt() and 0xFF)
                to.write((s.toInt() shr 8) and 0xFF)
            }
        }
    }

    private sealed interface BatchResult {
        data class Text(val text: String) : BatchResult
        /** Server refused (bad key, quota, bad audio): retrying the same audio can't help. */
        data class Rejected(val message: String) : BatchResult
        object Unreachable : BatchResult
    }

    /** Re-transcribe the recording over HTTP (desktop parity). */
    private suspend fun batchFallback(pcm: ByteArray): BatchResult {
        // Need at least ~0.25s of audio to be worth a request.
        if (pcm.size < MIN_PCM_BYTES) return BatchResult.Text("")
        return try {
            BatchResult.Text(
                stt.transcribeBatch(pcm, sessionKeys, sessionLang, sessionHints, Vocab.mergeKeyterms(dictionary, builtinKeyterms)),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            Log.w(TAG, "batch transcription unreachable", e)
            BatchResult.Unreachable
        } catch (e: Exception) {
            Log.w(TAG, "batch transcription rejected", e)
            BatchResult.Rejected(AppLocale.text(R.string.err_service))
        }
    }

    /** Saved recording on screen: send it by itself once the phone is back online. */
    private fun autoRetryWhenOnline() {
        autoRetryJob?.cancel()
        autoRetryJob = scope.launch {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            val startedAt = SystemClock.elapsedRealtime()
            var wasOffline = !isOnline(cm)
            while (SystemClock.elapsedRealtime() - startedAt < SAVED_RETRY_WINDOW_MS - 5_000L) {
                delay(2_000L)
                val pcm = savedPcm ?: return@launch
                if (_ui.value.phase != DictationPhase.Error) return@launch
                val online = isOnline(cm)
                if (!online) {
                    wasOffline = true
                    continue
                }
                // Retry right when the network returns, or after a pause on a flaky link.
                if (wasOffline || SystemClock.elapsedRealtime() - startedAt >= AUTO_RETRY_PAUSE_MS) {
                    Log.i(TAG, "Network back — retrying saved recording")
                    retrySavedAudio(pcm)
                    return@launch
                }
            }
        }
    }

    private fun isOnline(cm: android.net.ConnectivityManager?): Boolean {
        cm ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Retry a recording that couldn't be sent: transcribe the saved audio instead of re-recording. */
    private fun retrySavedAudio(pcm: ByteArray) {
        errorDismissJob?.cancel()
        finishing.set(true)
        OverlayService.notifyRecording(context, true)
        _ui.value = DictationUi(phase = DictationPhase.Processing, targetApp = sessionApp)
        startThinkingWave()
        retryRowId = pendingFailedId
        finishJob = scope.launch {
            try {
                when (val batch = batchFallback(pcm)) {
                    is BatchResult.Text -> {
                        savedPcm = null
                        retryRowId = null
                        pendingFailedId?.let { id ->
                            pendingFailedId = null
                            withContext(Dispatchers.IO) { runCatching { db.historyDao().delete(id); deleteAudio(id) } }
                        }
                        processTranscript(batch.text, cachedSnap, savedHeldMs, savedConfirmOnly)
                    }
                    is BatchResult.Rejected -> {
                        savedPcm = null
                        thinkingJob?.cancel()
                        presentError(batch.message)
                    }
                    BatchResult.Unreachable -> {
                        thinkingJob?.cancel()
                        presentError(AppLocale.text(R.string.err_still_offline))
                        autoRetryWhenOnline()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Saved dictation recovery failed", e)
                thinkingJob?.cancel()
                presentError(AppLocale.text(R.string.err_not_recovered))
            } finally {
                finishing.set(false)
            }
        }
    }

    /** Returns true when [raw] was a voice command and has been handled. */
    private suspend fun handleVoiceCommand(raw: String, snap: AppSettings): Boolean {
        if (!pasteIntoFocusedApp || !snap.isOn(Opt.VoiceCommands)) return false
        val cmd = VoiceCommands.check(raw) ?: return false
        when (cmd) {
            is VoiceCommands.Result.ScratchThat -> {
                lastPasteText?.let { TextInjector.replaceLast(it, "") }
                lastPasteText = null
            }
            is VoiceCommands.Result.InsertText -> TextInjector.insert(context, cmd.text)
            is VoiceCommands.Result.Rewrite -> {
                val old = lastPasteText
                if (old != null) {
                    // Rewrite first, only then swap — a failed LLM call must never delete the text.
                    runCatching { agent.rewrite(sessionKeys, old, cmd.instruction) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { rewritten ->
                            if (TextInjector.replaceLast(old, rewritten.trim())) lastPasteText = rewritten.trim()
                        }
                }
            }
        }
        resetToIdle()
        return true
    }

    private fun typeIntoApp(text: String): Boolean {
        val copy = cachedSnap.isOn(Opt.AlsoCopy)
        val typed = TextInjector.insert(context, text, if (cachedSnap.isOn(Opt.AfterSpace)) " " else "", keepClip = copy)
        if (typed && copy) copyTranscriptToClipboard(text)
        return typed
    }

    private fun onPasted(text: String) {
        lastPasteText = text
    }

    private fun clipboardText(): String = runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull().orEmpty()

    private fun copyTranscriptToClipboard(text: String): Boolean = runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("MaxSpeech transcript", text))
        true
    }.getOrDefault(false)

    private suspend fun resolveTone(pkg: String, override: String): String {
        if (override.isNotBlank() && override != "default") return override
        val profiles = db.profileDao().all().filter { it.enabled }
        val hit = profiles
            .filter { pkg.contains(it.packagePattern, ignoreCase = true) }
            .maxByOrNull { it.packagePattern.length }
        return hit?.tone ?: "default"
    }

    private fun presentError(
        message: String,
        autoClearMs: Long? = null,
        transcript: String? = null,
        record: Boolean = true,
    ) {
        closeAgent()
        OverlayService.notifyRecording(context, false)
        val snippet = transcript?.trim()?.takeIf { it.isNotBlank() } ?: listOf(
            _ui.value.liveText.trim(),
            _ui.value.finalText.trim(),
            _ui.value.originalText.trim(),
        ).firstOrNull { it.isNotBlank() }.orEmpty()
        val appLabel = friendlyApp(sessionApp)
        _ui.value = DictationUi(
            phase = DictationPhase.Error,
            error = message,
            targetApp = sessionApp,
            liveText = snippet,
            finalText = transcript.orEmpty(),
            originalText = snippet,
        )
        val pcm = synchronized(pcmLock) { pcmCapture.toByteArray() }
        val retryRow = retryRowId
        retryRowId = null
        if (record && cachedSnap.isOn(Opt.SaveHistory)) scope.launch(Dispatchers.IO) {
            runCatching {
                if (retryRow != null) {
                    db.historyDao().byId(retryRow)?.let {
                        db.historyDao().update(it.copy(errorMessage = message))
                        return@runCatching
                    }
                }
                val id = db.historyDao().insert(
                    HistoryEntity(
                        text = snippet.ifBlank { message },
                        appName = appLabel,
                        failed = true,
                        errorMessage = message,
                    ),
                )
                // Keep the audio with the failed entry so Retry re-sends it instead of re-recording.
                saveAudio(id, pcm)
                pendingFailedId = id
            }.onFailure {
                Log.e(TAG, "Could not save dictation failure to history", it)
            }
        }
        errorDismissJob?.cancel()
        errorDismissJob = autoClearMs?.takeIf { it > 0L }?.let { clearAfter ->
            scope.launch {
                delay(clearAfter)
                if (_ui.value.phase == DictationPhase.Error) {
                    _ui.value = DictationUi()
                }
            }
        }
    }

    private fun startThinkingWave() {
        thinkingJob?.cancel()
        thinkingJob = scope.launch {
            val t0 = System.nanoTime()
            while (isActive && _ui.value.phase == DictationPhase.Processing) {
                val t = (System.nanoTime() - t0) / 1_000_000_000f
                val next = List(BAR_COUNT) { i -> thinkingBarLevel(t, i) }
                for (i in smoothed.indices) smoothed[i] = next[i]
                _ui.value = _ui.value.copy(levels = next)
                delay(20)
            }
        }
    }

    private fun haptic(kind: HapticKind = HapticKind.Start) {
        scope.launch {
            val snap = settings.snapshot()
            if (!snap.haptics) return@launch
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                val mgr = context.getSystemService(VibratorManager::class.java)
                mgr.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT < 26) return@launch
            val (ms, amp) = when (kind) {
                HapticKind.Start -> 12 to 48
                HapticKind.Stop, HapticKind.Cancel -> 10 to 40
                HapticKind.Confirm -> 7 to 26
            }
            val (longer, harder) = when (snap[Opt.HapticStrength]) {
                "medium" -> 1.5f to 2.5f
                "strong" -> 2.2f to 5f
                else -> 1f to 1f
            }
            vib.vibrate(VibrationEffect.createOneShot((ms * longer).toLong(), (amp * harder).toInt().coerceIn(1, 255)))
        }
    }

    /** Bubble-click for start / stop when Settings → Start / stop sound is on. */
    private fun playSoundCue(moment: String) {
        if (!cachedSnap.soundCue || cachedSnap[Opt.SoundWhen] !in setOf("both", moment)) return
        soundCue.play(cachedSnap.soundVolume)
    }

    /** Preview from Settings when the user enables the cue or moves the volume. */
    fun previewSoundCue() {
        scope.launch { soundCue.play(settings.snapshot().soundVolume) }
    }

    private enum class HapticKind { Start, Stop, Cancel, Confirm }

    companion object {
        /** The plan's limit, or the shorter one picked in Settings. */
        internal fun takeLimitMs(planMs: Long, snap: AppSettings): Long =
            snap[Opt.TakeLimit].toLongOrNull()?.let { minOf(planMs, it * 60_000) } ?: planMs

        fun friendlyApp(pkg: String): String = when {
            pkg.contains("gm") -> "Gmail"
            pkg.contains("whatsapp") -> "WhatsApp"
            pkg.contains("messaging") -> "Messages"
            pkg.contains("chrome") -> "Chrome"
            pkg.contains("slack") -> "Slack"
            pkg.contains("discord") -> "Discord"
            pkg.contains("instagram") -> "Instagram"
            pkg.contains("linkedin") -> "LinkedIn"
            pkg.contains("telegram") -> "Telegram"
            pkg.contains("docs") -> "Docs"
            pkg.contains("notion") -> "Notion"
            pkg.contains("maxspeech") -> "MaxSpeech"
            else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }

        /** Exact desktop Overlay.tsx thinkingBarLevel. */
        fun thinkingBarLevel(t: Float, i: Int): Float {
            val n = (BAR_COUNT - 1).toFloat()
            val pulse = pingPong01(t, 1.05f)
            val a1 = 0.14f + gaussian(i - pulse * n, 1.65f) * 0.8f
            val t2 = max(0f, t - THINKING_DIG_AFTER_S)
            val dig = pingPong01(t2, 1.9f)
            val pos = dig * n
            val wide = gaussian(i - pos, 3.5f)
            val counter = gaussian(i - (n - pos), 1.5f)
            val floor = 0.13f + 0.05f * (0.5f + 0.5f * sin(t2 * 0.9f))
            val a2 = floor + wide * 0.55f + counter * 0.28f
            if (t < THINKING_DIG_AFTER_S) return minOf(0.98f, a1)
            val k = minOf(1f, (t - THINKING_DIG_AFTER_S) / 0.4f)
            val eased = k * k * (3f - 2f * k)
            return minOf(0.98f, a1 + (a2 - a1) * eased)
        }

        private fun pingPong01(t: Float, oneWayS: Float): Float {
            val cycle = oneWayS * 2f
            val x = ((t % cycle) + cycle) % cycle
            return if (x < oneWayS) x / oneWayS else 2f - x / oneWayS
        }

        private fun gaussian(dist: Float, sigma: Float): Float =
            exp(-(dist * dist) / (2f * sigma * sigma))
    }
}
