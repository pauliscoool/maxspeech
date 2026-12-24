package com.maxspeech.android.ui

import kotlinx.coroutines.flow.first
import com.maxspeech.android.data.FirstRun
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import com.maxspeech.android.R
import com.maxspeech.android.data.AppLocale
import com.maxspeech.android.data.Opt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.maxspeech.android.MaxSpeechApp
import com.maxspeech.android.a11y.TextInjector
import com.maxspeech.android.data.AppProfileEntity
import com.maxspeech.android.data.AppSettings
import com.maxspeech.android.data.AuthUser
import com.maxspeech.android.data.DictionaryEntity
import com.maxspeech.android.data.HistoryEntity
import com.maxspeech.android.data.HistoryTotals
import com.maxspeech.android.data.OverlayStyle
import com.maxspeech.android.data.PlanCalculator
import com.maxspeech.android.data.PlanStatus
import com.maxspeech.android.data.PlanTier
import com.maxspeech.android.data.SnippetEntity
import com.maxspeech.android.data.StyleGroupId
import com.maxspeech.android.data.StyleGroups
import com.maxspeech.android.data.LocalModels
import com.maxspeech.android.data.SttLanguages
import com.maxspeech.android.data.UiTheme
import com.maxspeech.android.pipeline.DictationUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.max

data class UiState(
    val settings: AppSettings = AppSettings(),
    val user: AuthUser? = null,
    val history: List<HistoryEntity> = emptyList(),
    val profiles: List<AppProfileEntity> = emptyList(),
    val snippets: List<SnippetEntity> = emptyList(),
    val dictionary: List<String> = emptyList(),
    val dictation: DictationUi = DictationUi(),
    val plan: PlanStatus = PlanStatus(PlanTier.Free, 0, 0),
    val appCount: Int = 0,
    val enhancedCount: Int = 0,
    val editedCount: Int = 0,
    val authBusy: Boolean = false,
    val authError: String? = null,
    val authInfo: String? = null,
    val toast: String? = null,
    val ready: Boolean = false,
)

private const val BILLING_URL = "https://maxspeech.vercel.app/checkout"

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ms = getApplication<MaxSpeechApp>()
    private val authBusy = MutableStateFlow(false)
    private val authError = MutableStateFlow<String?>(null)
    private val authInfo = MutableStateFlow<String?>(null)
    private val toast = MutableStateFlow<String?>(null)
    private val boot = MutableStateFlow(false)

    // Flat combines only — nested combine + R8 previously produced ClassCastException on launch.
    private val core = combine(
        ms.settings.flow,
        ms.auth.user,
        ms.db.historyDao().observe(),
        ms.db.profileDao().observe(),
    ) { settings, user, history, profiles ->
        Core(settings, user, history, profiles)
    }

    private val extras = combine(
        ms.db.usageDao().observeWordsSince(PlanCalculator.weekStartUtc()),
        ms.db.historyDao().observeDistinctApps(),
        ms.db.snippetDao().observe(),
        ms.db.dictionaryDao().observe(),
    ) { words, apps, snippets, dictionary ->
        Extras(words, apps, snippets, dictionary)
    }

    private val counts = combine(
        ms.db.historyDao().observeEnhanced(),
        ms.db.historyDao().observeEdited(),
        boot,
    ) { enhanced, edited, ready ->
        Counts(enhanced, edited, ready)
    }

    private val flash = combine(authBusy, authError, authInfo, toast) { busy, err, info, t ->
        Flash(busy, err, info, t)
    }

    val state: StateFlow<UiState> = combine(
        core,
        extras,
        counts,
        flash,
        ms.dictation.ui,
    ) { c, e, k, f, dictation ->
        UiState(
            settings = c.settings,
            user = c.user,
            history = c.history,
            profiles = c.profiles,
            snippets = e.snippets,
            dictionary = e.dictionary,
            dictation = dictation,
            plan = PlanCalculator.from(c.user, e.words),
            appCount = e.apps,
            enhancedCount = k.enhanced,
            editedCount = k.edited,
            authBusy = f.busy,
            authError = f.error,
            authInfo = f.info,
            toast = f.toast,
            ready = k.ready,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    val totals: StateFlow<HistoryTotals> = ms.db.historyDao().observeTotals()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HistoryTotals())
    val activeDays: StateFlow<List<Long>> = ms.db.historyDao().observeActiveDays()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** What the website said about this person's language. Only asked on a phone that never finished setup. */
    val webLanguage: StateFlow<FirstRun.Answer?> get() = _webLanguage
    private val _webLanguage = MutableStateFlow<FirstRun.Answer?>(null)

    init {
        viewModelScope.launch {
            runCatching {
                val started = System.currentTimeMillis()
                val saved = ms.settings.snapshot()
                if (!saved.onboarded && !saved.returning && AppLocale.picked(ms).isEmpty()) askWebsite()
                val user = ms.auth.current()
                if (user?.local == true) ms.auth.signOut()
                val wait = max(0L, 520L - (System.currentTimeMillis() - started))
                kotlinx.coroutines.delay(wait)
            }
            boot.value = true
        }
    }

    private fun askWebsite() {
        val request = viewModelScope.async(Dispatchers.IO) { FirstRun.ask() }
        viewModelScope.launch { _webLanguage.value = withTimeoutOrNull(FirstRun.TIMEOUT_MS.toLong()) { request.await() } }
    }

    fun refreshUsage() {
        viewModelScope.launch {
            runCatching { ms.settings.snapshot() }
        }
    }

    fun holdStart() {
        val pkg = TextInjector.foregroundPackage() ?: "com.maxspeech.android"
        ms.dictation.start(pkg, paste = false)
    }

    fun holdEnd() {
        ms.dictation.stopAndFinish()
    }

    fun cancelDictation() = ms.dictation.cancel()

    fun retryDictation() = ms.dictation.retry()

    fun confirmDictation() {
        ms.dictation.confirmPaste()
    }

    fun setChip(tone: String) = viewModelScope.launch { ms.settings.setToneOverride(tone.lowercase()) }

    fun setGlass(v: Float) = viewModelScope.launch { ms.settings.setGlassAlpha(v) }
    fun setBlur(v: Float) = viewModelScope.launch { ms.settings.setBlur(v) }
    fun setTheme(t: UiTheme) = viewModelScope.launch { ms.settings.setTheme(t) }
    fun setOverlaySize(v: Float) = viewModelScope.launch { ms.settings.setOverlaySize(v) }
    fun setOverlayAlpha(v: Float) = viewModelScope.launch { ms.settings.setOverlayAlpha(v) }
    fun setOverlayWaveScale(v: Float) = viewModelScope.launch { ms.settings.setOverlayWaveScale(v) }
    fun setOverlayMicColor(argb: Long) = viewModelScope.launch { ms.settings.setOverlayMicColor(argb) }
    fun setOverlayStyle(style: OverlayStyle) = viewModelScope.launch { ms.settings.setOverlayStyle(style) }
    fun setSoundVolume(v: Float) = viewModelScope.launch { ms.settings.setSoundVolume(v) }
    fun setCleanupLevel(level: String) = viewModelScope.launch { ms.settings.setCleanupLevel(level) }
    fun previewSound() = ms.dictation.previewSoundCue()
    fun setDeepgramKey(v: String) = viewModelScope.launch { ms.settings.setDeepgramKey(v) }
    fun resetOverlayPosition() = viewModelScope.launch {
        ms.settings.setOverlayCenter(0.82f, 0.48f)
        ms.floatingMic.resetToDefault()
        flash(AppLocale.text(R.string.mic_reset_done))
    }

    fun toggle(key: String, on: Boolean) = viewModelScope.launch {
        when (key) {
            "overlay" -> ms.settings.setOverlayEnabled(on)
            "enhance" -> ms.settings.setAiEnhance(on)
            "multi" -> {
                ms.settings.setMultilingual(on)
                if (!on) {
                    val cur = ms.settings.snapshot().languages
                    ms.settings.setLanguages(
                        if (cur.contains("en")) listOf("en") else listOf(cur.firstOrNull() ?: "en"),
                    )
                }
            }
            "local" -> ms.settings.setUseLocalModel(
                on && LocalModels.state.value.installed && PlanCalculator.from(ms.auth.current(), 0).tier.fastSpeech,
            )
            "haptics" -> ms.settings.setHaptics(on)
            "sound" -> {
                ms.settings.setSoundCue(on)
                if (on) ms.dictation.previewSoundCue()
            }
        }
    }

    fun toggleLanguage(code: String) = viewModelScope.launch {
        val allowed = SttLanguages.allowed()
        if (code !in allowed) return@launch
        val snap = ms.settings.snapshot()
        val user = ms.auth.current()
        val multi = snap.multilingual && SttLanguages.multilingualAllowed(PlanCalculator.from(user, 0).tier)
        if (!multi) {
            ms.settings.setLanguages(listOf(code))
            return@launch
        }
        val cur = snap.languages.filter { it in allowed }.toMutableList()
        if (cur.contains(code)) {
            if (cur.size > 1) cur.remove(code)
        } else if (cur.size < SttLanguages.MAX) {
            cur += code
        }
        ms.settings.setLanguages(cur.ifEmpty { SttLanguages.DEFAULT })
    }

    /** First setup: one dictation language, the one the app is shown in. Returns once [state] has it, so the list opens with it on top. */
    suspend fun preselectSpeech(code: String) {
        ms.settings.setLanguages(listOf(code))
        state.first { it.settings.languages == listOf(code) }
    }

    fun deleteHistory(id: Long) = viewModelScope.launch {
        ms.db.historyDao().delete(id)
        ms.dictation.deleteAudio(id)
    }

    /** Re-run the saved recording through speech-to-text and cleanup; the entry updates in place. */
    fun retranscribe(id: Long) = viewModelScope.launch {
        toast.value = AppLocale.text(R.string.retry_running)
        toast.value = ms.dictation.retranscribe(id).fold(
            onSuccess = { AppLocale.text(R.string.retry_done) },
            onFailure = { it.message ?: AppLocale.text(R.string.retry_failed) },
        )
        flash(toast.value.orEmpty(), 2_500)
    }

    /** Short message at the bottom of the screen. */
    private fun flash(text: String, ms: Long = 1_800) {
        toast.value = text
        viewModelScope.launch {
            kotlinx.coroutines.delay(ms)
            if (toast.value == text) toast.value = null
        }
    }

    fun setOpt(opt: Opt, value: String) = viewModelScope.launch {
        ms.settings.setOpt(opt, value)
        if (opt == Opt.KeepHistory || opt == Opt.KeepAudio) ms.dictation.applyRetention()
    }

    fun resetSettings() = viewModelScope.launch {
        ms.settings.reset()
        ms.floatingMic.resetToDefault()
        flash(AppLocale.text(R.string.general_reset_done))
    }

    fun clearHistory() = viewModelScope.launch {
        val now = System.currentTimeMillis()
        ms.settings.setHistoryClearedAt(now)
        ms.dictation.deleteHistoryBefore(now + 1)
        flash(AppLocale.text(R.string.privacy_clear_done))
    }

    /** Writes every finished dictation, newest first, to the file the user picked. */
    fun exportHistory(target: android.net.Uri) = viewModelScope.launch {
        val rows = ms.db.historyDao().finished()
        if (rows.isEmpty()) return@launch flash(AppLocale.text(R.string.privacy_export_empty))
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
                ms.contentResolver.openOutputStream(target, "wt")!!.bufferedWriter().use { out ->
                    rows.forEach { out.write("${time.format(java.util.Date(it.createdAt))} · ${it.appName}\n${it.text}\n\n") }
                }
            }.isSuccess
        }
        flash(if (ok) AppLocale.text(R.string.privacy_export_done) else AppLocale.text(R.string.something_wrong))
    }

    fun toggleProfile(p: AppProfileEntity) = viewModelScope.launch {
        ms.db.profileDao().update(p.copy(enabled = !p.enabled))
    }

    fun setProfileTone(p: AppProfileEntity, tone: String) = viewModelScope.launch {
        ms.db.profileDao().update(p.copy(tone = tone.lowercase()))
    }

    fun setHomeStyleGroup(id: StyleGroupId) = viewModelScope.launch {
        ms.settings.setHomeStyleGroup(id)
    }

    fun saveStyleGroups(messaging: String, email: String, work: String, social: String) =
        viewModelScope.launch {
            ms.settings.setStyleGroupTones(messaging, email, work, social)
            applyGroupTonesToProfiles(messaging, email, work, social)
        }

    private suspend fun applyGroupTonesToProfiles(
        messaging: String,
        email: String,
        work: String,
        social: String,
    ) {
        val toneByPkg = buildMap {
            StyleGroups.def(StyleGroupId.Messaging).brands.forEach { put(it.packageName, messaging) }
            StyleGroups.def(StyleGroupId.Email).brands.forEach { put(it.packageName, email) }
            StyleGroups.def(StyleGroupId.Work).brands.forEach { put(it.packageName, work) }
            StyleGroups.def(StyleGroupId.Social).brands.forEach { put(it.packageName, social) }
        }
        val dao = ms.db.profileDao()
        val existing = dao.all()
        for ((pkg, tone) in toneByPkg) {
            val hit = existing.firstOrNull { it.packagePattern.equals(pkg, ignoreCase = true) }
            if (hit != null) {
                dao.update(hit.copy(tone = tone.lowercase()))
            } else {
                dao.insert(AppProfileEntity(packagePattern = pkg, tone = tone.lowercase()))
            }
        }
    }

    fun signIn(email: String, password: String) = viewModelScope.launch {
        authBusy.value = true
        authError.value = null
        authInfo.value = null
        runCatching { ms.auth.signIn(email, password) }
            .onFailure { authError.value = it.message ?: AppLocale.text(R.string.auth_err_sign_in) }
        authBusy.value = false
    }

    fun signUp(email: String, password: String, username: String) = viewModelScope.launch {
        authBusy.value = true
        authError.value = null
        authInfo.value = null
        runCatching { ms.auth.signUp(email, password, username) }
            .onSuccess { (_, confirm) ->
                if (confirm) {
                    authInfo.value =
                        AppLocale.text(R.string.auth_confirm_sent)
                }
            }
            .onFailure { authError.value = it.message ?: AppLocale.text(R.string.auth_err_create) }
        authBusy.value = false
    }

    fun resetPassword(email: String) = viewModelScope.launch {
        authBusy.value = true
        authError.value = null
        authInfo.value = null
        runCatching { ms.auth.requestPasswordReset(email) }
            .onSuccess {
                authInfo.value =
                    AppLocale.text(R.string.auth_reset_sent)
            }
            .onFailure { authError.value = it.message ?: AppLocale.text(R.string.auth_err_reset) }
        authBusy.value = false
    }

    fun clearAuthFlash() {
        authError.value = null
        authInfo.value = null
    }

    fun signOut() = viewModelScope.launch {
        authBusy.value = true
        ms.auth.signOut()
        ms.settings.setReturning()
        ms.settings.setOnboarded(false)
        authBusy.value = false
    }

    fun finishOnboarding() = viewModelScope.launch {
        // Untouched tones still have to reach the app list, or email would not be formal by default.
        val s = ms.settings.snapshot()
        if (!s.styleGroupsConfigured) saveStyleGroups(s.styleToneMessaging, s.styleToneEmail, s.styleToneWork, s.styleToneSocial)
        ms.settings.setOverlayEnabled(true)
        ms.settings.setOnboarded(true)
    }

    /** Pull the latest plan_tier (e.g. right after a Stripe checkout). */
    fun refreshPlan() = viewModelScope.launch { runCatching { ms.auth.refreshProfile() } }

    /**
     * Open Stripe checkout (or the billing portal when [tier] is null) on the website.
     * The session token rides in the URL fragment, which browsers never send to servers.
     */
    fun openBilling(tier: PlanTier?) = viewModelScope.launch {
        val token = runCatching { ms.auth.freshToken() }.getOrNull()
        val query = if (tier == null) "portal=1" else "tier=${tier.key}"
        val url = "$BILLING_URL?$query" + (token?.let { "#at=$it" } ?: "")
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { getApplication<MaxSpeechApp>().startActivity(intent) }
    }

    fun copied(text: String) {
        flash(AppLocale.text(R.string.copied), 1_200)
    }

    fun addSnippet(trigger: String, expansion: String) = viewModelScope.launch {
        val t = trigger.trim()
        val e = expansion.trim()
        if (t.isEmpty() || e.isEmpty()) return@launch
        ms.db.snippetDao().upsert(SnippetEntity(t, e))
    }

    fun deleteSnippet(trigger: String) = viewModelScope.launch {
        ms.db.snippetDao().delete(trigger)
    }

    fun addWord(word: String) = viewModelScope.launch {
        val w = word.trim()
        if (w.isNotEmpty()) ms.db.dictionaryDao().insert(DictionaryEntity(w))
    }

    fun deleteWord(word: String) = viewModelScope.launch {
        ms.db.dictionaryDao().delete(word)
    }

    private data class Core(
        val settings: AppSettings,
        val user: AuthUser?,
        val history: List<HistoryEntity>,
        val profiles: List<AppProfileEntity>,
    )

    private data class Extras(
        val words: Int,
        val apps: Int,
        val snippets: List<SnippetEntity>,
        val dictionary: List<String>,
    )

    private data class Counts(
        val enhanced: Int,
        val edited: Int,
        val ready: Boolean,
    )

    private data class Flash(
        val busy: Boolean,
        val error: String?,
        val info: String?,
        val toast: String?,
    )
}
