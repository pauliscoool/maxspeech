package com.maxspeech.android.data

import android.util.Log
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

private const val TAG = "MaxSpeechFirstRun"

/** Picks the language of the very first start. */
object FirstRun {
    const val TIMEOUT_MS = 2_500

    /** [source] is "download" (picked on our website) or "country" (where the download came from). */
    data class Answer(val lang: String, val source: String)

    /**
     * The language to switch to, or null to leave the app as it is: nothing better is known, or the person already
     * [moved] on. Order: picked on the website, the phone's own language ([phone] is its tag), the country, English.
     */
    fun suggest(phone: String, answer: Answer?, moved: Boolean): String? {
        if (moved) return null
        val own = AppLocale.codeOf(phone).ifEmpty { "en" }
        val web = answer?.takeIf { a -> AppLocale.ALL.any { it.first == a.lang } } ?: return null
        val wins = web.source == "download" || (web.source == "country" && own == "en")
        return web.lang.takeIf { wins && it != own }
    }

    /** The dictation language that goes with a phone or app language tag, or null when we can't hear that one. */
    fun speechFor(tag: String): String? {
        val code = when (val lang = tag.substringBefore('-').lowercase()) {
            "in" -> "id"
            "iw" -> "he"
            "nb", "nn" -> "no"
            "fil" -> "tl"
            else -> lang
        }
        return code.takeIf { it in SttLanguages.allowed() }
    }

    /** Asks our website once. Every failure is fine: the app then starts in the phone's language. */
    fun ask(): Answer? = try {
        val json = Updater.open("/api/first-run", TIMEOUT_MS, TIMEOUT_MS) { JSONObject(it.inputStream.bufferedReader().readText()) }
        Answer(json.optString("lang"), json.optString("source"))
    } catch (e: IOException) {
        Log.i(TAG, "no language from the website: $e")
        null
    } catch (e: JSONException) {
        Log.i(TAG, "unreadable language answer: $e")
        null
    }
}
