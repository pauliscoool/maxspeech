package com.maxspeech.android.data

data class SttLanguage(
    val code: String,
    val label: String,
    val multi: Boolean,
)

object SttLanguages {
    const val MAX = 5
    val DEFAULT = listOf("en")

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
    )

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

    private val CYRILLIC = setOf("ru", "uk", "bg")

    private fun scriptOf(code: String): Set<Character.UnicodeScript> = when (code) {
        in CYRILLIC -> setOf(Character.UnicodeScript.CYRILLIC)
        "ar" -> setOf(Character.UnicodeScript.ARABIC)
        "hi" -> setOf(Character.UnicodeScript.DEVANAGARI)
        "zh" -> setOf(Character.UnicodeScript.HAN)
        "ja" -> setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)
        "ko" -> setOf(Character.UnicodeScript.HANGUL, Character.UnicodeScript.HAN)
        "th" -> setOf(Character.UnicodeScript.THAI)
        else -> setOf(Character.UnicodeScript.LATIN)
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
