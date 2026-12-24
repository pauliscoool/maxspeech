package com.maxspeech.android.data

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.maxspeech.android.MaxSpeechApp
import java.util.Locale

/** The language MaxSpeech itself is shown in. Android 13+ keeps the choice; older phones get it from [wrap]. */
object AppLocale {
    /** Tag to the language's own name. Every tag needs a res/values-xx/strings.xml and a line in locales_config.xml. */
    val ALL = listOf(
        "en" to "English",
        "es" to "Español",
        "zh" to "简体中文",
        "hi" to "हिन्दी",
        "ar" to "العربية",
        "fr" to "Français",
        "pt" to "Português",
        "ru" to "Русский",
        "de" to "Deutsch",
        "ja" to "日本語",
        "ko" to "한국어",
        "it" to "Italiano",
        "tr" to "Türkçe",
        "vi" to "Tiếng Việt",
        "pl" to "Polski",
        "uk" to "Українська",
        "nl" to "Nederlands",
        "id" to "Bahasa Indonesia",
        "th" to "ไทย",
        "bg" to "Български",
    )

    private const val PREFS = "maxspeech_locale"

    /** The picked tag, or "" when the app follows the phone. */
    fun picked(ctx: Context): String {
        val tag = if (Build.VERSION.SDK_INT >= 33) {
            ctx.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        } else {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tag", "").orEmpty()
        }
        return codeOf(tag.substringBefore(','))
    }

    /** Our code for a tag like "de-AT", or "" when the app has no such language. */
    fun codeOf(tag: String): String {
        val lang = tag.substringBefore('-').lowercase().let { if (it == "in") "id" else it }
        return ALL.firstOrNull { it.first == lang }?.first.orEmpty()
    }

    fun set(activity: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) { putString("tag", tag) }
            // It attaches again with the new language when the screen comes back.
            MaxSpeechApp.instance.floatingMic.hide()
            activity.recreate()
        }
    }

    /** For shown numbers and dates. Arabic keeps 0-9, so they match the digits inside its sentences. */
    fun forNumbers(locale: Locale = Locale.getDefault()): Locale =
        if (locale.language == "ar") Locale.forLanguageTag("ar-u-nu-latn") else locale

    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = picked(base)
        val locale = if (tag.isEmpty()) Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        if (tag.isEmpty()) return base
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocales(LocaleList(locale)) })
    }

    /** Text for code that has no screen of its own (errors, notifications, toasts). */
    fun text(@StringRes id: Int, vararg args: Any): String = wrap(MaxSpeechApp.instance).getString(id, *args)
}
