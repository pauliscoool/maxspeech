package com.maxspeech.android.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Syncs dictionary + snippets with the account server's synced settings using the same
 * `dictionary_json` / `macros_json` keys as desktop `src/lib/cloudSync.ts`.
 *
 * Pull is additive (never deletes local rows); push writes the full local set, but only
 * after a successful pull this session so a fresh install can't wipe the account's data.
 */
class CloudSync(
    private val db: AppDatabase,
    private val auth: AuthRepository,
    /** Learning junk from old builds must not come back from the account copy. */
    private val isJunk: (String) -> Boolean = { false },
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile private var pulled = false
    /** The debounced push and the periodic sync must not upload the same rows twice. */
    private val historyLock = Mutex()

    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        // Pull whenever a real (non-local) account becomes active — app start or a later sign-in.
        scope.launch(Dispatchers.IO) {
            auth.user.map { it?.takeIf { u -> !u.local }?.id }.distinctUntilChanged().collect { id ->
                pulled = false
                if (id != null) runCatching { pull() }.onFailure { Log.w(TAG, "pull failed", it) }
            }
        }
        scope.launch(Dispatchers.IO) {
            combine(db.dictionaryDao().observe(), db.snippetDao().observe()) { d, s -> d to s }
                .debounce(PUSH_DEBOUNCE_MS)
                .collect { runCatching { push() }.onFailure { Log.w(TAG, "push failed", it) } }
        }
        // History: upload new dictations shortly after they land, and pull the desktop's
        // dictations on start and every few minutes.
        scope.launch(Dispatchers.IO) {
            db.historyDao().observe(limit = 1).debounce(HISTORY_DEBOUNCE_MS).collect {
                runCatching { pushHistory() }.onFailure { Log.w(TAG, "history push failed", it) }
            }
        }
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching { syncHistory() }.onFailure { Log.w(TAG, "history sync failed", it) }
                delay(HISTORY_PULL_MS)
            }
        }
    }

    suspend fun syncHistory() {
        pushHistory()
        pullHistory()
    }

    /**
     * Upload this phone's dictations to the account history. Phone rows use local_id = -id so
     * they never collide with desktop ids; the server copy decides what's already there.
     * Max plan only (see [historySession]).
     */
    suspend fun pushHistory(): Int = historyLock.withLock { withContext(Dispatchers.IO) {
        val token = historySession() ?: return@withContext 0
        val mine = db.historyDao().ownForUpload(HISTORY_WINDOW)
        if (mine.isEmpty()) return@withContext 0
        val onServer = getArray("api/me/history?side=phone", token)
            ?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).optLong("local_id") }.toSet() }
            ?: return@withContext 0
        val rows = JSONArray()
        for (h in mine) {
            if (-h.id in onServer || h.text.isBlank()) continue
            rows.put(
                JSONObject()
                    .put("local_id", -h.id)
                    .put("text", h.text)
                    .put("app_name", h.appName)
                    .put("created_at", java.time.Instant.ofEpochMilli(h.createdAt).toString()),
            )
        }
        if (rows.length() == 0) return@withContext 0
        val req = Request.Builder()
            .url("${AuthRepository.ACCOUNTS_URL}/api/me/history")
            .header("Authorization", "Bearer $token")
            .post(JSONObject().put("rows", rows).toString().toRequestBody(JSON))
            .build()
        http.newCall(req).execute().use {
            if (!it.isSuccessful) {
                Log.w(TAG, "history upload refused: ${it.code} ${it.body?.string()?.take(200)}")
                return@withContext 0
            }
        }
        Log.i(TAG, "uploaded ${rows.length()} dictations")
        rows.length()
    } }

    /** Pull dictations made on desktop (positive local_id) into local History. */
    suspend fun pullHistory(): Int = historyLock.withLock { withContext(Dispatchers.IO) {
        val token = historySession() ?: return@withContext 0
        val arr = getArray("api/me/history?side=desktop", token) ?: return@withContext 0
        var added = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val text = o.optString("text").trim()
            if (text.isEmpty()) continue
            val at = parseInstant(o.optString("created_at")) ?: System.currentTimeMillis()
            val row = HistoryEntity(
                text = text,
                appName = o.optString("app_name").ifBlank { "Desktop" },
                createdAt = at,
                cloudId = o.getString("id"),
            )
            if (db.historyDao().insertIgnore(row) > 0) added++
        }
        if (added > 0) Log.i(TAG, "pulled $added desktop dictations")
        added
    } }

    private fun getArray(path: String, token: String): JSONArray? {
        val req = Request.Builder()
            .url("${AuthRepository.ACCOUNTS_URL}/$path")
            .header("Authorization", "Bearer $token")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.w(TAG, "GET $path -> ${resp.code}")
                return null
            }
            return runCatching { JSONArray(resp.body?.string().orEmpty()) }.getOrNull()
        }
    }

    suspend fun pull(): Boolean = withContext(Dispatchers.IO) {
        val token = session() ?: return@withContext false
        val settings = fetchSettings(token) ?: return@withContext false
        val words = parseWords(settings.optString(DICT_KEY))
        val macros = parseMacros(settings.optString(MACROS_KEY))
        val haveWords = db.dictionaryDao().all().toSet()
        for (w in words) if (w !in haveWords && !isJunk(w)) db.dictionaryDao().insert(DictionaryEntity(w))
        val haveTriggers = db.snippetDao().observe().first().map { it.trigger }.toSet()
        for ((t, e) in macros) if (t !in haveTriggers) db.snippetDao().upsert(SnippetEntity(t, e))
        pulled = true
        true
    }

    suspend fun push(): Boolean = withContext(Dispatchers.IO) {
        if (!pulled && !pull()) return@withContext false
        val token = session() ?: return@withContext false
        // The server merges these two keys into the account's settings, so desktop-owned keys (hotkey, theme, …) stay.
        val settings = JSONObject()
        val words = db.dictionaryDao().all()
        val macros = db.snippetDao().observe().first()
        settings.put(DICT_KEY, JSONArray(words).toString())
        settings.put(
            MACROS_KEY,
            JSONArray(macros.map { JSONObject().put("trigger", it.trigger).put("expansion", it.expansion) }).toString(),
        )
        val body = JSONObject().put("settings", settings).toString()
        val req = Request.Builder()
            .url("${AuthRepository.ACCOUNTS_URL}/api/me/settings")
            .header("Authorization", "Bearer $token")
            .put(body.toRequestBody(JSON))
            .build()
        http.newCall(req).execute().use { it.isSuccessful }
    }

    /** History syncs on Max only (owner counts as Max), same rule as desktop. */
    private suspend fun historySession(): String? {
        if (PlanCalculator.from(auth.current(), 0).tier != PlanTier.Max) return null
        return session()
    }

    private suspend fun session(): String? {
        val user = auth.current() ?: return null
        if (user.local) return null
        return auth.freshToken()
    }

    private fun fetchSettings(token: String): JSONObject? {
        val req = Request.Builder()
            .url("${AuthRepository.ACCOUNTS_URL}/api/me/settings")
            .header("Authorization", "Bearer $token")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val obj = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: return null
            return obj.optJSONObject("settings") ?: JSONObject()
        }
    }

    private fun parseWords(raw: String): List<String> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { arr.getString(it).trim() }.filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())

    private fun parseMacros(raw: String): List<Pair<String, String>> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            o.getString("trigger") to o.getString("expansion")
        }
    }.getOrDefault(emptyList())

    companion object {
        private const val TAG = "MaxSpeechSync"
        private const val DICT_KEY = "dictionary_json"
        private const val MACROS_KEY = "macros_json"
        private const val PUSH_DEBOUNCE_MS = 5_000L
        private const val HISTORY_DEBOUNCE_MS = 3_000L
        private const val HISTORY_PULL_MS = 3 * 60_000L
        // ponytail: newest 1000 rows each way (the server's window); page if anyone outgrows it.
        private const val HISTORY_WINDOW = 1000

        /** The server returns "2026-11-24T01:02:03.456+00:00"; desktop rows may lack the zone. */
        internal fun parseInstant(raw: String): Long? {
            if (raw.isBlank()) return null
            return runCatching { java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching {
                    java.time.LocalDateTime.parse(raw.replace(' ', 'T')).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
                }.getOrNull()
        }
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
