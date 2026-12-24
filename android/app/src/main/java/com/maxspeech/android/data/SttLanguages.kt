package com.maxspeech.android.data

import java.util.Locale

data class SttLanguage(
    val code: String,
    val label: String,
    val multi: Boolean,
)

object SttLanguages {
    const val MAX = 5
    val DEFAULT = listOf("en")

    /** Nova-3 languages that work alone and inside `multi`; the desktop list (sttLanguages.ts, deepgram.rs) must match. */
    val ALL = listOf(
        SttLanguage("en", "English", true),
        SttLanguage("es", "Spanish", true),
        SttLanguage("zh", "Chinese (Mandarin)", false),
        SttLanguage("hi", "Hindi", true),
        SttLanguage("ar", "Arabic", false),
        SttLanguage("fr", "French", true),
        SttLanguage("pt", "Portuguese", true),
        SttLanguage("ru", "Russian", true),
        SttLanguage("de", "German", true),
        SttLanguage("ja", "Japanese", true),
        SttLanguage("ko", "Korean", false),
        SttLanguage("it", "Italian", true),
        SttLanguage("tr", "Turkish", false),
        SttLanguage("vi", "Vietnamese", false),
        SttLanguage("pl", "Polish", false),
        SttLanguage("uk", "Ukrainian", false),
        SttLanguage("nl", "Dutch", true),
        SttLanguage("id", "Indonesian", false),
        SttLanguage("th", "Thai", false),
        SttLanguage("bg", "Bulgarian", false),
        SttLanguage("af", "Afrikaans", false),
        SttLanguage("be", "Belarusian", false),
        SttLanguage("bn", "Bengali", false),
        SttLanguage("bs", "Bosnian", false),
        SttLanguage("ca", "Catalan", false),
        SttLanguage("zh-hk", "Chinese (Cantonese)", false),
        SttLanguage("hr", "Croatian", false),
        SttLanguage("cs", "Czech", false),
        SttLanguage("da", "Danish", false),
        SttLanguage("et", "Estonian", false),
        SttLanguage("fi", "Finnish", false),
        SttLanguage("gl", "Galician", false),
        SttLanguage("el", "Greek", false),
        SttLanguage("gu", "Gujarati", false),
        SttLanguage("he", "Hebrew", false),
        SttLanguage("hu", "Hungarian", false),
        SttLanguage("kn", "Kannada", false),
        SttLanguage("lv", "Latvian", false),
        SttLanguage("lt", "Lithuanian", false),
        SttLanguage("mk", "Macedonian", false),
        SttLanguage("ms", "Malay", false),
        SttLanguage("mr", "Marathi", false),
        SttLanguage("no", "Norwegian", false),
        SttLanguage("fa", "Persian", false),
        SttLanguage("ro", "Romanian", false),
        SttLanguage("sr", "Serbian", false),
        SttLanguage("sk", "Slovak", false),
        SttLanguage("sl", "Slovenian", false),
        SttLanguage("sv", "Swedish", false),
        SttLanguage("tl", "Tagalog", false),
        SttLanguage("ta", "Tamil", false),
        SttLanguage("te", "Telugu", false),
        SttLanguage("zu", "Zulu", false),
    )

    /** The language's name in [locale], from the phone's own language data. English keeps our labels. */
    fun nameIn(locale: Locale, lang: SttLanguage): String {
        if (locale.language == "en") return lang.label
        val tag = if (lang.code == "zh-hk") "yue" else lang.code
        return Locale.forLanguageTag(tag).getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
    }

    fun allowed(): Set<String> = ALL.map { it.code }.toSet()

    fun multilingualAllowed(tier: PlanTier): Boolean = tier != PlanTier.Free

    /** Mirrors desktop `effective_languages`: valid, deduped, max 5; one code unless multilingual. */
    fun effective(multilingual: Boolean, languages: List<String>): List<String> {
        val allowed = allowed()
        val unique = languages.map { it.trim().lowercase() }.filter { it in allowed }.distinct().take(MAX)
            .ifEmpty { DEFAULT }
        if (multilingual && unique.size >= 2) return unique.filter { it == "en" } + unique.filter { it != "en" }
        if (unique.size == 1) return unique
        // A stale multi-select with multilingual off: English speech forced through e.g. `ru` is gibberish.
        return listOf(if ("en" in unique) "en" else unique.first())
    }

    /**
     * Deepgram `language` plus `language_hint`s, mirroring desktop `resolve_language` / `language_hints`.
     * One pick uses its own model (more accurate than multi); two or more use `multi` biased to the picks,
     * since unhinted multi chooses from 55 languages (German came back as Norwegian in ml-eval.mjs).
     */
    fun resolve(multilingual: Boolean, languages: List<String>): Pair<String, List<String>> {
        val langs = effective(multilingual, languages)
        return if (langs.size == 1) langs.first() to emptyList() else "multi" to langs
    }

    private val CYRILLIC = setOf("ru", "uk", "bg", "be", "mk")

    private fun scriptOf(code: String): Set<Character.UnicodeScript> = when (code) {
        in CYRILLIC -> setOf(Character.UnicodeScript.CYRILLIC)
        "sr" -> setOf(Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.LATIN)
        "ar", "fa" -> setOf(Character.UnicodeScript.ARABIC)
        "hi", "mr" -> setOf(Character.UnicodeScript.DEVANAGARI)
        "bn" -> setOf(Character.UnicodeScript.BENGALI)
        "gu" -> setOf(Character.UnicodeScript.GUJARATI)
        "kn" -> setOf(Character.UnicodeScript.KANNADA)
        "ta" -> setOf(Character.UnicodeScript.TAMIL)
        "te" -> setOf(Character.UnicodeScript.TELUGU)
        "el" -> setOf(Character.UnicodeScript.GREEK)
        "he" -> setOf(Character.UnicodeScript.HEBREW)
        "zh", "zh-hk" -> setOf(Character.UnicodeScript.HAN)
        "ja" -> setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)
        "ko" -> setOf(Character.UnicodeScript.HANGUL, Character.UnicodeScript.HAN)
        "th" -> setOf(Character.UnicodeScript.THAI)
        else -> setOf(Character.UnicodeScript.LATIN)
    }

    /** The word has a letter from an alphabet none of the picked languages use. */
    fun strayScript(word: String, picked: List<String>): Boolean {
        val allowed = picked.flatMap { scriptOf(it) }.toSet() + Character.UnicodeScript.LATIN
        return word.any { Character.isLetter(it) && Character.UnicodeScript.of(it.code) !in allowed + Character.UnicodeScript.COMMON }
    }

    /**
     * True when `multi` came back mostly in a script none of the picked languages use, e.g. quiet
     * English typed as Persian. language_hint only biases detection, so this is the hard stop.
     */
    fun offLanguage(text: String, picked: List<String>): Boolean {
        // Latin always passes: names, links and code show up in every language.
        val allowed = picked.flatMap { scriptOf(it) }.toSet() + Character.UnicodeScript.LATIN
        var letters = 0
        var off = 0
        for (ch in text) {
            if (!Character.isLetter(ch)) continue
            letters++
            if (Character.UnicodeScript.of(ch.code) !in allowed) off++
        }
        return letters > 0 && off * 10 > letters * 3
    }
}
